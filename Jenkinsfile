// CI pipeline (Phase 6, ADR 0013): build, test and scan every branch; main also publishes to Artifactory.
// The job itself is defined in jenkins/casc/jenkins.yaml (multibranch, polls GitHub every 2 minutes).
// Every gate is a command a developer can run too: ./mvnw verify, scripts/check-infra.sh, scripts/security-scan.sh.

// Maven with the Artifactory settings and credentials (Jenkins injects both; nothing secret is in the repo).
def mvn(String args) {
  configFileProvider([configFile(fileId: 'maven-settings-artifactory', variable: 'MAVEN_SETTINGS')]) {
    withCredentials([usernamePassword(credentialsId: 'artifactory',
        usernameVariable: 'MVNW_USERNAME', passwordVariable: 'MVNW_PASSWORD')]) {
      dir('app') {
        sh "./mvnw -B -ntp -s \"\$MAVEN_SETTINGS\" ${args}"
      }
    }
  }
}

pipeline {
  agent any

  options {
    timeout(time: 30, unit: 'MINUTES')       // a hung build must not block the executor forever
    timestamps()
    disableConcurrentBuilds()                 // two builds of one branch would race on the same version later
    buildDiscarder(logRotator(numToKeepStr: '20'))
  }

  tools {
    jdk 'jdk25'                               // JAVA_HOME for mvnw; the controller itself runs on JDK 21
  }

  environment {
    // The Maven wrapper downloads Maven itself through Artifactory too (not straight from Maven Central).
    MVNW_REPOURL = 'http://artifactory:8081/artifactory/libs-virtual'
    RELEASE_LINE = '0.1'                      // major.minor; raise it deliberately, in a reviewed commit
    CD_JOB = '/csv-pipeline-cd'               // started after each fresh release on main
  }

  stages {
    stage('Identify') {
      steps {
        script {
          env.GIT_SHA = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
          // The version: <release line>.<number of commits>. Deterministic (the same commit always gets the same
          // number), increasing on main, readable, and independent of Jenkins build numbers (which restart when
          // the job is recreated). Only main publishes; other branches keep the POM's SNAPSHOT default.
          if (sh(script: 'git rev-parse --is-shallow-repository', returnStdout: true).trim() == 'true') {
            error 'Shallow clone: the commit count, and so the version, would be wrong.'
          }
          def count = sh(script: 'git rev-list --count HEAD', returnStdout: true).trim()
          env.VERSION = env.BRANCH_NAME == 'main' ? "${env.RELEASE_LINE}.${count}" : '0.1.0-SNAPSHOT'
          currentBuild.description = "${env.VERSION} @ ${env.GIT_SHA.take(12)}"
        }
      }
    }

    stage('Build + unit tests') {
      steps {
        // clean: copy-dependencies never removes stale jars from target/lib (CLAUDE.md).
        // -DskipITs: the integration tests are their own gate below, run on these same compiled classes.
        mvn "clean verify -DskipITs -Drevision=${env.VERSION} -Dgit.sha=${env.GIT_SHA}"
      }
    }

    // Independent gates in parallel: same workspace, none writes what another reads.
    stage('Quality gates') {
      parallel {
        stage('Integration tests') {
          steps {
            // Testcontainers starts Floci next to Jenkins (TESTCONTAINERS_HOST_OVERRIDE in docker-compose.yml).
            // Goals, not a lifecycle phase: nothing is compiled or packaged a second time.
            mvn 'failsafe:integration-test failsafe:verify'
          }
        }
        stage('Infrastructure') {
          steps {
            sh 'scripts/check-infra.sh'       // tofu fmt/validate/test, mocked provider: no Floci needed
          }
        }
        stage('Security scans') {
          steps {
            sh 'scripts/security-scan.sh'     // Trivy: shipped jars, IaC, secrets
          }
        }
      }
    }

    // Only main, and only when every gate above is green: Artifactory holds releasable versions only.
    stage('Publish') {
      when { branch 'main' }
      steps {
        withCredentials([usernamePassword(credentialsId: 'artifactory',
            usernameVariable: 'ARTIFACTORY_USER', passwordVariable: 'ARTIFACTORY_PASSWORD')]) {
          sh 'scripts/publish-artifact.sh'   // VERSION, GIT_SHA, BUILD_URL, BUILD_NUMBER come from the environment
        }
      }
    }

    // Continuous deployment to local (ADR 0014): a FRESH release starts the CD job. A rebuild of an already
    // published commit does not redeploy. wait: false - CD has its own result; CI does not hold an executor.
    stage('Trigger CD') {
      when { branch 'main' }
      steps {
        script {
          def status = readFile('app/target/publish-status').trim()
          if (status == 'published') {
            build job: env.CD_JOB, wait: false, parameters: [string(name: 'VERSION', value: env.VERSION)]
            echo "Started ${env.CD_JOB} for ${env.VERSION}"
          } else {
            echo "Not deploying: ${env.VERSION} was ${status}."
          }
        }
      }
    }
  }

  post {
    always {
      junit testResults: 'app/target/surefire-reports/TEST-*.xml, app/target/failsafe-reports/TEST-*.xml', allowEmptyResults: true
      recordCoverage(tools: [[parser: 'JACOCO', pattern: 'app/target/site/jacoco/jacoco.xml']],
                     sourceDirectories: [[path: 'app/src/main/java']])
      archiveArtifacts artifacts: 'app/target/security/*.json', allowEmptyArchive: true
      cleanWs()
    }
  }
}
