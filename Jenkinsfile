// Jenkins pipeline: the same checks as .github/workflows/ci.yml, in the same four groups.
//
//   Backend verify                 tests, JaCoCo threshold, Checkstyle, SpotBugs, "Testcontainers not skipped" check
//   Frontend lint, test, build     npm ci, lint, test with coverage, build
//   Docker build (backend)         docker build, nothing is pushed
//   Docker build (frontend)        docker build, nothing is pushed; also the production compose check and web image
//   Deploy                         off unless the DEPLOY parameter is ticked (and not implemented yet)
//
// Each group is wrapped in catchError: a failing group turns the build red but the next group still runs, like the
// four independent jobs in GitHub Actions. The groups run one after the other (one executor, limited memory).
// Needs the tools of jenkins/Dockerfile: JDK 17 in $JAVA17_HOME, Node 22, the docker CLI and a reachable Docker engine.

// Runs a step, prints how long it took and collects the duration for the summary at the end of the build.
def timed(String name, Closure body) {
    long started = System.currentTimeMillis()
    try {
        body()
    } finally {
        long seconds = (System.currentTimeMillis() - started) / 1000
        echo "TIMING ${name}: ${seconds}s"
        env.TIMINGS = (env.TIMINGS ?: '') + "${name}: ${seconds}s\n"
    }
}

pipeline {
    agent any

    options {
        timestamps()
        skipDefaultCheckout(true)
        // A newer commit on the same branch replaces the build that is still running.
        disableConcurrentBuilds(abortPrevious: true)
        timeout(time: 45, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20', artifactNumToKeepStr: '5'))
    }

    parameters {
        booleanParam(name: 'DEPLOY', defaultValue: false,
                description: 'Run the Deploy stage. Not implemented yet: ticking it makes the build fail with a clear message.')
    }

    environment {
        // Must equal <java.version> in backend/pom.xml; ci/check-java-version.sh enforces it.
        JAVA_VERSION = '17'
        NODE_MAJOR = '22'
        // Same as GitHub Actions, which sets CI=true.
        CI = 'true'
        // Number of Vitest workers (--maxWorkers). Empty = Vitest's default, one worker per CPU. On the 22-CPU
        // Windows machine this was measured: default = 3.4 GiB peak in the Jenkins container and 22 s; 4 workers =
        // 2.0 GiB and 24 s. Only this pipeline's command line changes, not the test configuration in the repository.
        FRONTEND_TEST_WORKERS = '4'
        BACKEND_IMAGE = "careplan-backend:jenkins-${BUILD_NUMBER}"
        FRONTEND_IMAGE = "careplan-frontend:jenkins-${BUILD_NUMBER}"
        WEB_IMAGE = "careplan-web:jenkins-${BUILD_NUMBER}"
        KEYCLOAK_IMAGE = "careplan-keycloak:jenkins-${BUILD_NUMBER}"
    }

    stages {
        stage('Checkout') {
            steps {
                // A clean workspace on every build, like a fresh GitHub runner.
                deleteDir()
                checkout scm
                sh 'git log -1 --format="commit %h on this build"'
            }
        }

        stage('Backend verify') {
            steps {
                catchError(buildResult: 'FAILURE', stageResult: 'FAILURE') {
                    withEnv(["JAVA_HOME=${env.JAVA17_HOME}", "PATH+JDK=${env.JAVA17_HOME}/bin"]) {
                        timed('Backend: check Java version') {
                            sh '''
                                java -version
                                java -version 2>&1 | head -n 1 | grep -q "\\"${JAVA_VERSION}\\."
                                bash ci/check-java-version.sh "${JAVA_VERSION}"
                            '''
                        }
                        // @Testcontainers(disabledWithoutDocker = true) would skip the *PostgresTest classes silently.
                        timed('Backend: check Docker is available') {
                            sh '''
                                if ! docker info > /dev/null 2>&1; then
                                    echo "::error::Docker is not reachable from this build, so the Testcontainers tests would be skipped silently."
                                    exit 1
                                fi
                                docker version
                            '''
                        }
                        timed('Backend: Maven verify (tests, JaCoCo threshold, Checkstyle, SpotBugs)') {
                            dir('backend') {
                                // mvnw is committed without the executable bit.
                                sh 'chmod +x mvnw && ./mvnw -B -ntp verify'
                            }
                        }
                        timed('Backend: check Testcontainers tests were not skipped') {
                            sh 'bash ci/check-testcontainers-ran.sh backend/target/surefire-reports'
                        }
                    }
                }
            }
            post {
                always {
                    junit testResults: 'backend/target/surefire-reports/TEST-*.xml', allowEmptyResults: true
                    archiveArtifacts artifacts: 'backend/target/site/jacoco/**', allowEmptyArchive: true
                    script {
                        if (currentBuild.currentResult != 'SUCCESS') {
                            // Why a test failed, plus the Checkstyle and SpotBugs results.
                            archiveArtifacts artifacts: 'backend/target/surefire-reports/**, backend/target/checkstyle-result.xml, backend/target/spotbugsXml.xml', allowEmptyArchive: true
                        }
                    }
                }
            }
        }

        stage('Frontend lint, test, build') {
            steps {
                catchError(buildResult: 'FAILURE', stageResult: 'FAILURE') {
                    dir('frontend') {
                        sh 'node --version | grep -q "^v${NODE_MAJOR}\\." && npm --version'
                        timed('Frontend: install dependencies') {
                            sh 'npm ci'
                        }
                        timed('Frontend: lint') {
                            sh 'npm run lint'
                        }
                        // Vitest with the coverage thresholds from vitest.config.ts; the junit file is for Jenkins only.
                        timed('Frontend: test with coverage') {
                            sh '''
                                workers=""
                                if [ -n "${FRONTEND_TEST_WORKERS}" ]; then workers="--maxWorkers=${FRONTEND_TEST_WORKERS}"; fi
                                npm run test:coverage -- --reporter=default --reporter=junit --outputFile.junit=reports/vitest-junit.xml ${workers}
                            '''
                        }
                        timed('Frontend: build') {
                            sh 'npm run build'
                        }
                    }
                }
            }
            post {
                always {
                    junit testResults: 'frontend/reports/vitest-junit.xml', allowEmptyResults: true
                    archiveArtifacts artifacts: 'frontend/coverage/**', allowEmptyArchive: true
                }
            }
        }

        // Build only, never push: proves each Dockerfile still builds from a clean checkout.
        stage('Docker build (backend)') {
            steps {
                catchError(buildResult: 'FAILURE', stageResult: 'FAILURE') {
                    timed('Docker build: backend image') {
                        sh 'docker build --pull --tag "${BACKEND_IMAGE}" ./backend'
                    }
                }
            }
        }

        stage('Docker build (frontend)') {
            steps {
                catchError(buildResult: 'FAILURE', stageResult: 'FAILURE') {
                    timed('Docker build: frontend image') {
                        sh 'docker build --pull --tag "${FRONTEND_IMAGE}" ./frontend'
                    }
                    // docker-compose.prod.yml: configuration only, nothing is started.
                    timed('Docker build: production compose check') {
                        sh 'bash ci/check-prod-compose.sh'
                    }
                    timed('Docker build: production web image and Caddy configuration') {
                        sh '''
                            docker build --pull --file frontend/Dockerfile.prod --build-arg VITE_KEYCLOAK_URL=https://careplan.invalid --tag "${WEB_IMAGE}" ./frontend
                            docker run --rm --env SITE_DOMAIN=careplan.invalid --env SITE_TLS=internal "${WEB_IMAGE}" caddy validate --config /etc/caddy/Caddyfile
                            docker build --pull --file keycloak/Dockerfile.prod --tag "${KEYCLOAK_IMAGE}" ./keycloak
                        '''
                    }
                }
            }
        }

        stage('Deploy') {
            when {
                allOf {
                    expression { params.DEPLOY }
                    expression { currentBuild.currentResult == 'SUCCESS' }
                }
            }
            steps {
                // Placeholder: the target (AWS) is not decided yet. Fail loudly instead of pretending to deploy.
                error('DEPLOY was ticked, but no deployment is implemented yet.')
            }
        }
    }

    post {
        always {
            // Remove only the tags this build created, so images do not pile up. Never a global prune: the same
            // Docker engine holds other projects' images and volumes.
            sh 'docker rmi "${BACKEND_IMAGE}" "${FRONTEND_IMAGE}" "${WEB_IMAGE}" "${KEYCLOAK_IMAGE}" > /dev/null 2>&1 || true'
            script {
                if (env.TIMINGS) {
                    echo "Timing summary (seconds per step):\n${env.TIMINGS}"
                    writeFile file: 'timings.txt', text: env.TIMINGS
                    archiveArtifacts artifacts: 'timings.txt', allowEmptyArchive: true
                }
            }
        }
    }
}
