// CI pipeline (Phase 6, ADR 0013): build and test every branch. Quality gates and publishing follow in later slices.
// The job itself is defined in jenkins/casc/jenkins.yaml (multibranch, polls GitHub every 2 minutes).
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
        dir('app') {
          configFileProvider([configFile(fileId: 'maven-settings-artifactory', variable: 'MAVEN_SETTINGS')]) {
            withCredentials([usernamePassword(credentialsId: 'artifactory',
                usernameVariable: 'MVNW_USERNAME', passwordVariable: 'MVNW_PASSWORD')]) {
              // clean: copy-dependencies never removes stale jars from target/lib (CLAUDE.md).
              // -DskipITs: the Testcontainers ITs become their own stage in slice B.
              sh './mvnw -B -ntp -s "$MAVEN_SETTINGS" clean verify -DskipITs'
            }
          }
        }
      }
    }
  }

  post {
    always {
      junit testResults: 'app/target/surefire-reports/*.xml', allowEmptyResults: true
      recordCoverage(tools: [[parser: 'JACOCO', pattern: 'app/target/site/jacoco/jacoco.xml']],
                     sourceDirectories: [[path: 'app/src/main/java']])
      cleanWs()
    }
  }
}
