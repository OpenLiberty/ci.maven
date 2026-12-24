pipeline {

    // No agent is allocated up front: the script below picks a Windows agent that no other
    // ci.maven job is using, and only then allocates it.
    agent none

    options {
        disableConcurrentBuilds(abortPrevious: true)
    }

    stages {

        stage('Build') {

            steps {

                script {

                    // Each agent has a lock named after it. Take the first agent whose lock is
                    // free (skipIfLocked) and run the whole build on it while holding the lock,
                    // so two ci.maven jobs never share a machine (and its .m2 and ports).
                    // If every agent is taken, wait without holding an executor and retry.
                    def started = false

                    timeout(time: 16, unit: 'HOURS') {

                        while (!started) {

                            for (agentName in nodesByLabel(label: 'common-components-windows', offline: false)) {

                                if (started) {
                                    break
                                }

                                def candidate = agentName

                                lock(resource: "ci-maven-agent-${candidate}", skipIfLocked: true) {

                                    started = true

                                    node(candidate) {

                                        checkout scm

                                        load('jenkins/buildPipeline.groovy').run(
                                            platform: 'windows',
                                            javaVersion: '25',
                                            runtime: 'ol'
                                        )
                                    }
                                }
                            }

                            if (!started) {
                                echo 'All Windows agents are in use by other ci.maven jobs; retrying in 30s'
                                sleep(time: 30, unit: 'SECONDS')
                            }
                        }
                    }
                }
            }
        }
    }
}
