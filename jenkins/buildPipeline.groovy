// Posts a per-combination commit status. account/repo/credentialsId/sha are intentionally
// omitted so the step infers them from the job's GitHub branch source (the same credentials
// used for the SCM checkout). A notification problem must never fail the build.
def notifyGithub(String context, String status, String description) {
    try {
        githubNotify(
            context: context,
            status: status,
            description: description
        )
    } catch (Throwable e) {
        echo "WARNING: could not post GitHub status '${context}' (${status}): ${e.message}"
    }
}

// Runs the body with the Liberty Tools Artifactory mirror configured for Maven.
// Credentials are exposed as env vars read by the mirror's settings.xml, and the settings
// file path is exposed as LT_ARTIFACTORY_SETTINGS_FILE for use with -s.
def withArtifactory(Closure body) {
    withCredentials([
        string(credentialsId: 'wasdev.artifactory.username', variable: 'LT_ARTIFACTORY_USERNAME'),
        string(credentialsId: 'wasdev.artifactory.password', variable: 'LT_ARTIFACTORY_PASSWORD')
    ]) {
        configFileProvider([
            configFile(fileId: 'liberty.tools.artifactory.settings.xml', variable: 'LT_ARTIFACTORY_SETTINGS_FILE')
        ]) {
            body()
        }
    }
}

// Maven argument that routes a build through the mirror. The nested invoker-plugin ITs
// inherit the outer build's effective settings, so they use the mirror as well.
def artifactoryArgs() {
    return isUnix()
        ? '-s "$LT_ARTIFACTORY_SETTINGS_FILE"'
        : '-s "%LT_ARTIFACTORY_SETTINGS_FILE%"'
}

// Runs Maven (from the managed Maven tool on PATH) with a shell suited to the agent OS.
def mvn(String args) {
    if (isUnix()) {
        sh "mvn ${args}"
    } else {
        bat "mvn ${args}"
    }
}

// The IT groups that run for one platform / runtime / Java version, from jenkins/it-groups.yaml
// (generated and validated by jenkins/tools/it_groups.py, see jenkins/PARALLEL_IT_PLAN.md).
// invoker.test replaces the pomExcludes of the profiles, so a group must only list ITs that are
// not excluded for this combination. Each group also gets its own port block.
def selectItGroups(Map groupsCfg, String platform, String runtime, String javaVersion) {

    def skip = [] as Set
    skip.addAll(groupsCfg.never)
    skip.addAll(groupsCfg.excluded["${platform}-${runtime}".toString()])
    if (javaVersion.toInteger() < 17) {
        skip.addAll(groupsCfg.java17Plus)
    }

    def p = groupsCfg.ports
    def selected = []
    for (g in groupsCfg.platforms[platform].groups) {
        def its = []
        for (name in g.its) {
            if (!skip.contains(name)) {
                its << name
            }
        }
        if (its) {
            selected << [
                name        : g.name,
                its         : its,
                devItClasses: g.devItClasses ?: [],
                http        : p.httpBase + g.index * p.httpStep,
                https       : p.httpsBase + g.index * p.httpsStep,
                debug       : p.debugBase + g.index * p.debugStep
            ]
        }
    }
    return selected
}

// Maven arguments shared by the setup run and every group run.
def itCommonArgs(Map config, String runtimeVersion) {
    return "${artifactoryArgs()} " +
        '-Ponline-its ' +
        '-Dinvoker.streamLogsOnFailures=true ' +
        "-Druntime=${config.runtime} " +
        "-DruntimeVersion=${runtimeVersion}"
}

def run(Map config) {

    def cfg = readYaml(
        file: 'jenkins/ci-config.yaml'
    )

    def statusContext = "ci.maven/${config.platform}-java${config.javaVersion}-${config.runtime}"
    def finalStatus = 'SUCCESS'

    notifyGithub(statusContext, 'PENDING', 'Build started')

    // Windows is raised from 270 to 360 minutes as a stop-gap until the ITs run in parallel
    // (jenkins/PARALLEL_IT_PLAN.md); the serial run takes 4.5+ hours there.
    timeout(
        time: config.platform == 'windows' ? 360 : 240,
        unit: 'MINUTES'
    ) {
        // Windows runs the integration tests as parallel groups (see jenkins/PARALLEL_IT_PLAN.md);
        // Linux still runs them as one serial invoker run until its topology is decided.
        def parallelGroups = config.platform == 'windows'
        def itGroups = []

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
            }

            stage('Checkout Project') {

                checkout scm
            }

            // Shared Windows agents can hold Liberty servers or listeners from earlier runs,
            // which show up later as 404s in unrelated ITs. Linux pods are fresh per build.
            if (parallelGroups) {

                itGroups = selectItGroups(
                    readYaml(file: 'jenkins/it-groups.yaml'),
                    config.platform, config.runtime, config.javaVersion
                )
                for (g in itGroups) {
                    echo "IT group ${g.name}: ${g.its.size()} ITs, http ${g.http}, https ${g.https}, debug ${g.debug}"
                }
            }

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

                def prefix =
                    config.platform == 'windows'
                        ? 'windows-jdk'
                        : 'jdk'

                def jdk8 =
                    tool(type: 'jdk', name: "${prefix}8")

                def jdk11 =
                    tool(type: 'jdk', name: "${prefix}11")

                def jdk25 =
                    tool(type: 'jdk', name: "${prefix}25")

                def jdks = [
                    '8' : jdk8,
                    '11': jdk11,
                    '25': jdk25
                ]

                env.JAVA_HOME =
                    jdks[config.javaVersion]

                env.JAVA_BIN =
                    isUnix()
                        ? "${env.JAVA_HOME}/bin"
                        : "${env.JAVA_HOME}\\bin"

                writeFile(
                    file: 'toolchains.xml',
                    text: """<?xml version="1.0" encoding="UTF-8"?>
<toolchains>

  <toolchain>
    <type>jdk</type>
    <provides><version>8</version></provides>
    <configuration>
      <jdkHome>${jdk8}</jdkHome>
    </configuration>
  </toolchain>

  <toolchain>
    <type>jdk</type>
    <provides><version>11</version></provides>
    <configuration>
      <jdkHome>${jdk11}</jdkHome>
    </configuration>
  </toolchain>

  <toolchain>
    <type>jdk</type>
    <provides><version>25</version></provides>
    <configuration>
      <jdkHome>${jdk25}</jdkHome>
    </configuration>
  </toolchain>

</toolchains>
"""
                )

                if (isUnix()) {

                    sh '''
                        mkdir -p $HOME/.m2
                        cp toolchains.xml $HOME/.m2/toolchains.xml
                    '''

                } else {

                    bat '''
                        if not exist "%USERPROFILE%\\.m2" (
                            mkdir "%USERPROFILE%\\.m2"
                        )

                        copy /Y toolchains.xml "%USERPROFILE%\\.m2\\toolchains.xml"
                    '''
                }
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

            withArtifactory {

                for (project in ['ci.ant', 'ci.common']) {

                    stage("Install ${project}") {

                        withEnv([
                            "JAVA_HOME=${env.JAVA_HOME}",
                            "PATH+JDK=${env.JAVA_BIN}",
                            "PATH+MAVEN=${mavenHome}/bin"
                        ]) {

                            mvn(
                                "-V clean install -f ${project} ${artifactoryArgs()} " +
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

                if (!parallelGroups && !(config.javaVersion in ['8', '11'])) {

                    stage('Java 17+ Integration Tests') {

                        withEnv([
                            "JAVA_HOME=${env.JAVA_HOME}",
                            "PATH+JDK=${env.JAVA_BIN}",
                            "MAVEN_USER_HOME=${wrapperHome}"
                        ]) {

                            // Only the ITs that the profiles exclude from the full run below.
                            // The springboot-{3,4}-appsdirectory-apps-fail-* ITs are not excluded
                            // there, so matching them here as well ran each of them twice.
                            def cmd =
                                "${artifactoryArgs()} " +
                                '-Ponline-its ' +
                                '-Dinvoker.streamLogsOnFailures=true ' +
                                '-Dinvoker.test="*setup*,springboot-3-tests,springboot-4-tests,*compile-jsp-source-17-*,*toolchain-java-warning-jvmoption*" ' +
                                "-Druntime=${config.runtime} " +
                                "-DruntimeVersion=${env.RUNTIME_VERSION}"

                            if (isUnix()) {
                                sh "./mvnw -V verify ${cmd}"
                            } else {
                                bat ".\\mvnw.cmd -V verify ${cmd}"
                            }
                        }
                    }
                }

                if (parallelGroups) {

                    // MAVEN_ARGS reaches every mvn the ITs start as well. The file-lock factory makes
                    // concurrent Maven processes coordinate access to the shared local repository.
                    def jdkEnv = [
                        "JAVA_HOME=${env.JAVA_HOME}",
                        "PATH+JDK=${env.JAVA_BIN}",
                        "MAVEN_USER_HOME=${wrapperHome}",
                        'MAVEN_ARGS=-Daether.syncContext.named.factory=file-lock -Daether.syncContext.named.nameMapper=file-gav'
                    ]
                    def common = itCommonArgs(config, env.RUNTIME_VERSION)

                    // Build and install the plugin and its unit tests once, without the ITs. This also
                    // unpacks the Maven wrapper into wrapperHome, so the groups below do not race on it.
                    stage('Build Plugin') {
                        withEnv(jdkEnv) {
                            bat ".\\mvnw.cmd -V install ${common} -Dinvoker.skip=true"
                        }
                    }

                    // The setup IT installs shared artifacts into ~/.m2 and downloads the Liberty runtime.
                    // Run it once here; the groups are told not to run it (it.setup.include).
                    stage('Setup IT') {
                        withEnv(jdkEnv) {
                            bat ".\\mvnw.cmd -V invoker:run -pl liberty-maven-plugin ${common} " +
                                '-Dinvoker.test=setup ' +
                                '-Dit.clone.dir=\${project.build.directory}/it-setup ' +
                                '-Dit.reports.dir=\${project.build.directory}/invoker-reports-setup'
                        }
                    }

                    // Groups run side by side, each in its own clone directory (exactly one level under
                    // target/) and port block. failFast stays off so every group reports its result.
                    def branches = [failFast: false]
                    for (g in itGroups) {
                        def group = g
                        branches[group.name] = {
                            stage("ITs ${group.name}") {
                                timeout(time: 150, unit: 'MINUTES') {
                                    withEnv(jdkEnv) {
                                        def devIt = group.devItClasses ?
                                            "-Ddev.it.classes=\"${group.devItClasses.join(',')}\" " : ''
                                        bat ".\\mvnw.cmd -V invoker:run -pl liberty-maven-plugin ${common} " +
                                            '-Dit.setup.include=none/pom.xml ' +
                                            "-Dinvoker.test=\"${group.its.join(',')}\" " +
                                            devIt +
                                            "-Dit.http.port=${group.http} -Dit.https.port=${group.https} " +
                                            "-Dit.debug.port=${group.debug} " +
                                            "-Dit.clone.dir=\${project.build.directory}/it-${group.name} " +
                                            "-Dit.reports.dir=\${project.build.directory}/invoker-reports-${group.name}"
                                    }
                                }
                            }
                        }
                    }
                    parallel branches

                } else {

                    stage('Full Verification Tests') {

                        withEnv([
                            "JAVA_HOME=${env.JAVA_HOME}",
                            "PATH+JDK=${env.JAVA_BIN}",
                            "MAVEN_USER_HOME=${wrapperHome}"
                        ]) {

                            def cmd = itCommonArgs(config, env.RUNTIME_VERSION)

                            if (isUnix()) {
                                sh "./mvnw -V verify ${cmd}"
                            } else {
                                bat ".\\mvnw.cmd -V verify ${cmd}"
                            }
                        }
                    }
                }
            }
        } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException e) {
            finalStatus = 'ERROR'
            throw e
        } catch (Throwable e) {
            finalStatus = 'FAILURE'
            throw e
        } finally {

            // Reporting/archiving problems must never skip the final commit status below,
            // otherwise the per-combination context stays PENDING on the PR.
            // The reporting steps get their own timeout so a hang here cannot hold the agent
            // after the build itself has finished or been aborted.
            try {
                timeout(time: 15, unit: 'MINUTES') {
                    // The nested ITs leave zero-byte TEST-*.xml files behind; the junit step reports
                    // each one as a failed test named "[empty]", which marks a passing build UNSTABLE.
                    def reports = findFiles(glob: '**/surefire-reports/TEST-*.xml,**/failsafe-reports/TEST-*.xml')
                    for (report in reports) {
                        if (report.length == 0) {
                            if (isUnix()) {
                                sh "rm -f '${report.path}'"
                            } else {
                                bat "del /q \"${report.path.replace('/', '\\')}\""
                            }
                        }
                    }

                    // Maven already fails the build on a real test failure, so the report step must
                    // not also downgrade a green build to UNSTABLE (that turns the PR check red).
                    junit(
                        allowEmptyResults: true,
                        skipMarkingBuildUnstable: true,
                        checksName: env.CELL_NAME,
                        testResults: '''
                        **/surefire-reports/TEST-*.xml,
                        **/failsafe-reports/TEST-*.xml
                        '''.trim()
                    )
                }
            } catch (Throwable e) {
                echo "WARNING: could not record test results: ${e.message}"
            }
            echo "Build result after junit: ${currentBuild.currentResult}"

            // Only archive logs when the build did not succeed: they are only needed to debug a
            // failure, and skipping the step on success keeps a passing build from being marked
            // UNSTABLE (the nested ITs' cleanTest.bsh deletes files while Jenkins copies them).
            if (finalStatus != 'SUCCESS') {
                try {
                    timeout(time: 15, unit: 'MINUTES') {
                        archiveArtifacts(
                            allowEmptyArchive: true,
                            followSymlinks: false,
                            artifacts: '''
                            **/target/it*/**/build.log,
                            **/target/it*/**/logFile*.txt,
                            **/failsafe-reports/**
                            '''.trim()
                        )
                    }
                } catch (Throwable e) {
                    echo "WARNING: could not archive artifacts: ${e.message}"
                }
            }

            // UNSTABLE is not a failure of the build itself (Maven passed), so it must not
            // turn the GitHub status red; only FAILURE/ABORTED/NOT_BUILT do.
            if (finalStatus == 'SUCCESS' && !(currentBuild.currentResult in ['SUCCESS', 'UNSTABLE'])) {
                finalStatus = 'FAILURE'
            }

            notifyGithub(
                statusContext,
                finalStatus,
                finalStatus == 'SUCCESS' ? 'Build succeeded' : "Build ${finalStatus.toLowerCase()}"
            )
        }
    }
}

return this