pipeline {

    agent any

    options {
        disableConcurrentBuilds(abortPrevious: true)
    }

    stages {

        stage('Build') {

            steps {

                script {

                    load('jenkins/buildPipeline.groovy').run(
                        platform: 'linux',
                        javaVersion: '25',
                        runtime: 'ol'
                    )
                }
            }
        }
    }
}
