// Entry point of the PR-check pipeline, loaded by the jenkins/Jenkinsfile.* files after `checkout scm`.
// The steps live in jenkins/pipeline/: common (status, Maven), toolchains, integrationTests, reporting.
// See jenkins/INTEGRATION_TESTS.md.

def run(Map config) {

    def common = load('jenkins/pipeline/common.groovy')
    def toolchains = load('jenkins/pipeline/toolchains.groovy')
    def integrationTests = load('jenkins/pipeline/integrationTests.groovy')
    def reporting = load('jenkins/pipeline/reporting.groovy')

    def cfg = readYaml(
        file: 'jenkins/ci-config.yaml'
    )

    def statusContext = "ci.maven/${config.platform}-java${config.javaVersion}-${config.runtime}"
    def finalStatus = 'SUCCESS'

    common.notifyGithub(statusContext, 'PENDING', 'Build started')

    // Windows gets a longer limit: setup takes about 15 minutes and the slowest IT group has taken up to
    // 150 minutes (jenkins/INTEGRATION_TESTS.md).
    timeout(
        time: config.platform == 'windows' ? 360 : 240,
        unit: 'MINUTES'
    ) {
        // The integration tests run as groups (see jenkins/INTEGRATION_TESTS.md) on Windows;
        // Linux runs them as one serial invoker run unless IT_PARALLEL=true.
        def parallelGroups = integrationTests.useGroups(config.platform)
        def itGroups = parallelGroups ? integrationTests.planGroups(config) : []

        try {

            stage('Initialize') {

                env.PLATFORM = config.platform
                env.JAVA_VERSION = config.javaVersion
                env.RUNTIME = config.runtime

                env.RUNTIME_VERSION =
                    cfg.runtimeVersion

                env.CELL_NAME =
                    "${config.platform.toUpperCase()} | Java ${config.javaVersion} | ${config.runtime}"

                echo "Running ${env.CELL_NAME}"
                echo "IT mode: ${parallelGroups ? 'groups' : 'serial'}, " +
                    "IT_PARALLEL='${env.IT_PARALLEL ?: ''}', IT_CONCURRENCY='${env.IT_CONCURRENCY ?: ''}'"
            }

            stage('Checkout Project') {

                checkout scm
            }

            // Shared Windows agents can hold Liberty servers or listeners from earlier runs,
            // which show up later as 404s in unrelated ITs. Linux pods are fresh per build.
            if (!isUnix()) {

                stage('Pre-flight') {

                    // Every group binds its own ports, so check all of them, not just the defaults.
                    def ports = []
                    for (g in itGroups) {
                        ports << g.http << g.https << g.debug
                    }
                    if (!ports) {
                        ports = [9080, 9443, 7777]
                    }

                    bat 'powershell -NoProfile -ExecutionPolicy RemoteSigned -File jenkins\\preflight-windows.ps1 ' +
                        "-Ports \"${ports.join(',')}\""
                }
            }

            stage('Checkout ci.common') {

                dir('ci.common') {

                    git(
                        url: cfg.ciCommon.url,
                        branch: cfg.ciCommon.branch
                    )
                }
            }

            stage('Checkout ci.ant') {

                dir('ci.ant') {

                    git(
                        url: cfg.ciAnt.url,
                        branch: cfg.ciAnt.branch
                    )
                }
            }

            stage('Configure Toolchains') {

                toolchains.configure(config)
            }

            stage('Verify Java') {

                withEnv([
                    "JAVA_HOME=${env.JAVA_HOME}",
                    "PATH+JDK=${env.JAVA_BIN}"
                ]) {

                    if (isUnix()) {
                        sh 'java -version'
                    } else {
                        bat 'java -version'
                    }
                }
            }

            def mavenHome

            stage('Configure Maven') {

                mavenHome = tool(type: 'maven', name: 'Maven 3.9.6')
            }

            common.withArtifactory {

                for (project in ['ci.ant', 'ci.common']) {

                    stage("Install ${project}") {

                        withEnv([
                            "JAVA_HOME=${env.JAVA_HOME}",
                            "PATH+JDK=${env.JAVA_BIN}",
                            "PATH+MAVEN=${mavenHome}/bin"
                        ]) {

                            common.mvn(
                                "-V clean install -f ${project} ${common.artifactoryArgs()} " +
                                '--batch-mode --no-transfer-progress --errors ' +
                                '-DtrimStackTrace=false -DskipTests'
                            )
                        }
                    }
                }

                // The Maven wrapper unpacks Maven into $MAVEN_USER_HOME/wrapper/dists. Jobs
                // running concurrently on one agent would otherwise share ~/.m2/wrapper and
                // corrupt each other's install, so give every job its own wrapper home.
                def wrapperHome = "${env.WORKSPACE}/.mvn-user-home"

                // The ITs that need Java 17 or newer are excluded by the it-before-java17 profile in
                // liberty-maven-plugin/pom.xml, which activates on the JDK. Every combination therefore
                // runs them in the one verification run below, and the setup IT runs only once.

                if (parallelGroups) {

                    integrationTests.runGroups(common, config, itGroups, wrapperHome)

                } else {

                    integrationTests.runSerial(common, config, wrapperHome)
                }
            }
        } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException e) {
            finalStatus = 'ERROR'
            throw e
        } catch (Throwable e) {
            finalStatus = 'FAILURE'
            throw e
        } finally {

            reporting.finish(common, statusContext, finalStatus)
        }
    }
}

return this
