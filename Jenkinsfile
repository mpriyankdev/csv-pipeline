// CI pipeline (Phase 6, ADR 0013): build, test and scan every branch. Publishing follows in slice C.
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
  }

  stages {
    stage('Identify') {
      steps {
        script {
          env.GIT_SHA = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
          currentBuild.description = "${env.GIT_SHA.take(12)}"
        }
      }
    }

    stage('Build + unit tests') {
      steps {
        // clean: copy-dependencies never removes stale jars from target/lib (CLAUDE.md).
        // -DskipITs: the integration tests are their own gate below, run on these same compiled classes.
        mvn 'clean verify -DskipITs'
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
