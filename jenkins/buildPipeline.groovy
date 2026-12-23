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

// Number of numbered IT groups per platform. A group is a Maven profile (it-<platform>-<n>) in
// liberty-maven-plugin/pom.xml that lists the ITs it runs, so this must match the profiles there.
// The Java 17+ ITs are one more group (it-<platform>-java17), added when the JDK is 17 or newer.
// A group's ports are derived from its position, so groups running side by side never share one.
def itGroupCount(String platform) {
    return platform == 'windows' ? 4 : 6
}

// Windows runs the ITs as parallel groups. Linux runs them as the one serial invoker run, as before,
// because the groups made its ITs time out under load (dev-it, generate-features-it). A Linux job
// that sets IT_PARALLEL=true (a job or folder environment variable) tries the groups.
def useItGroups(String platform) {
    return platform == 'windows' || env.IT_PARALLEL == 'true'
}

// How many groups run at the same time. Linux defaults to 3 because the pod size is not known;
// Windows runs all of its groups. IT_CONCURRENCY (a job or folder environment variable)
// overrides either default; the remaining groups then wait for a free slot.
def itConcurrency(int groups, String platform) {
    def requested = (env.IT_CONCURRENCY ?: '').trim()
    def limit = requested.isInteger() ? requested.toInteger() : (platform == 'linux' ? 3 : groups)
    return Math.max(1, Math.min(groups, limit))
}

// Runs Maven through the wrapper with a shell suited to the agent OS.
def mvnw(String args) {
    if (isUnix()) {
        sh "./mvnw ${args}"
    } else {
        bat ".\\mvnw.cmd ${args}"
    }
}

// Maven arguments shared by the setup run and every group run.
def itCommonArgs(Map config, String runtimeVersion) {
    return "${artifactoryArgs()} " +
        '-Ponline-its ' +
        '-Dinvoker.streamLogsOnFailures=true ' +
        "-Druntime=${config.runtime} " +
        "-DruntimeVersion=${runtimeVersion}"
}

// The directory suffix of a group's profile: the it.group value of that profile in liberty-maven-plugin/pom.xml.
// The group's ITs are cloned to target/it<suffix> and its invoker reports are in target/invoker-reports<suffix>.
def itGroupSuffix(String profile) {
    if (profile == 'it-windows-java17') {
        return '-j'
    }
    if (profile.startsWith('it-windows-')) {
        return '-w' + profile.substring('it-windows-'.length())
    }
    return profile.substring(2)
}

// The name of the IT an invoker report (BUILD-<it>.xml) says did not pass, or null if it passed or was skipped.
// An IT that is meant to fail (invoker.buildResult = failure) is reported as a success.
def failedItOfReport(String xml) {
    if (xml.contains(' result="success"') || xml.contains(' result="skipped"')) {
        return null
    }
    // The project is "<it>/pom.xml" on Linux and "<it>\pom.xml" on Windows.
    int start = xml.indexOf('project="')
    int end = start < 0 ? -1 : xml.indexOf('pom.xml"', start)
    return end < 0 ? null : xml.substring(start + 'project="'.length(), end - 1)
}

// The ITs of a finished group that did not pass, from the group's invoker reports.
def failedItsOfGroup(String profile) {
    def names = []
    def reports = findFiles(glob: "liberty-maven-plugin/target/invoker-reports${itGroupSuffix(profile)}/BUILD-*.xml")
    for (report in reports) {
        def name = failedItOfReport(readFile(report.path))
        if (name) {
            names << name
        }
    }
    return names
}

// Prints the end of the Liberty server logs of the given ITs of a group. The invoker's own log of a failed
// IT only says that the server failed to start or that a page was missing, not why.
def printServerLogsOf(String profile, List names) {
    for (name in names) {
        int printed = 0
        def logs = findFiles(glob: "liberty-maven-plugin/target/it${itGroupSuffix(profile)}/${name}/**/servers/*/logs/*.log")
        for (log in logs) {
            if (printed < 4 && (log.name == 'console.log' || log.name == 'messages.log') && log.length < 20000000) {
                def lines = readFile(log.path).readLines()
                int from = Math.max(0, lines.size() - 60)
                echo "*** last ${lines.size() - from} lines of ${log.path} ***\n" +
                    lines.subList(from, lines.size()).join('\n') + "\n*** end of ${log.name} ***"
                printed++
            }
        }
    }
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
        // The integration tests run as groups (see jenkins/PARALLEL_IT_PLAN.md) on Windows;
        // Linux runs them as one serial invoker run unless IT_PARALLEL=true.
        def parallelGroups = useItGroups(config.platform)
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
                echo "IT mode: ${parallelGroups ? 'groups' : 'serial'}, " +
                    "IT_PARALLEL='${env.IT_PARALLEL ?: ''}', IT_CONCURRENCY='${env.IT_CONCURRENCY ?: ''}'"
            }

            stage('Checkout Project') {

                checkout scm
            }

            // Cheap source checks. A literal 9080/9443 in an IT would make parallel groups collide.
            if (isUnix()) {

                stage('Check IT ports') {

                    sh 'bash jenkins/check-no-hardcoded-ports.sh'
                }
            }

            // Shared Windows agents can hold Liberty servers or listeners from earlier runs,
            // which show up later as 404s in unrelated ITs. Linux pods are fresh per build.
            if (parallelGroups) {

                // Group n (counting from 1) uses http 9080+100n, https 9443+100n and debug 7777+10n, so no
                // group uses the default ports 9080, 9443 and 7777: a stray process or server left on a
                // default port then cannot disturb a group. The debug step is 10 because dev-it derives
                // further debug ports from its own (-700, +300 and +1).
                def profiles = []
                for (n in 0..<itGroupCount(config.platform)) {
                    profiles << "it-${config.platform}-${n + 1}".toString()
                }
                // The ITs that need Java 17 or newer have a group of their own, with the next port block.
                // On older JDKs the it-before-java17 profile excludes them, so there is nothing to run.
                if (config.javaVersion.toString().toInteger() >= 17) {
                    profiles << "it-${config.platform}-java17".toString()
                }
                for (n in 0..<profiles.size()) {
                    itGroups << [
                        profile: profiles[n],
                        http   : 9080 + 100 * (n + 1),
                        https  : 9443 + 100 * (n + 1),
                        debug  : 7777 + 10 * (n + 1)
                    ]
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

                // The ITs that need Java 17 or newer are excluded by the it-before-java17 profile in
                // liberty-maven-plugin/pom.xml, which activates on the JDK. Every combination therefore
                // runs them in the one verification run below, and the setup IT runs only once.

                if (parallelGroups) {

                    // MAVEN_ARGS reaches every mvn the ITs start as well. The file-lock factory makes
                    // concurrent Maven processes coordinate access to the shared local repository.
                    // Its defaults (5 attempts, 50 ms apart) are too short on Windows, where another
                    // process holding a lock file fails the open with "Could not open file channel";
                    // wait up to 20 s, and leave lock files in place so one process never deletes a
                    // file another is about to open.
                    def jdkEnv = [
                        "JAVA_HOME=${env.JAVA_HOME}",
                        "PATH+JDK=${env.JAVA_BIN}",
                        "MAVEN_USER_HOME=${wrapperHome}",
                        'MAVEN_ARGS=-Daether.syncContext.named.factory=file-lock ' +
                            '-Daether.syncContext.named.nameMapper=file-gav ' +
                            '-Daether.named.file-lock.attempts=100 ' +
                            '-Daether.named.file-lock.sleepMillis=200 ' +
                            '-Daether.named.file-lock.deleteLockFiles=false'
                    ]
                    def common = itCommonArgs(config, env.RUNTIME_VERSION)

                    // Build and install the plugin and its unit tests once, without the ITs. This also
                    // unpacks the Maven wrapper into wrapperHome, so the groups below do not race on it.
                    stage('Build Plugin') {
                        withEnv(jdkEnv) {
                            mvnw("-V install ${common} -Dinvoker.skip=true")
                        }
                    }

                    // The setup IT installs shared artifacts into ~/.m2 and downloads the Liberty runtime.
                    // Run it once here; the it-<platform>-<n> profiles do not run it again.
                    stage('Setup IT') {
                        withEnv(jdkEnv) {
                            mvnw("-V invoker:run -pl liberty-maven-plugin ${common} " +
                                '-Dinvoker.test=setup -Dit.group=-setup')
                        }
                    }

                    // Groups run side by side, each in its own clone directory (exactly one level under
                    // target/) and port block. IT_CONCURRENCY workers take groups from a shared queue.
                    // failFast stays off so every group reports its result, then a failed group fails
                    // the build below.
                    def queue = []
                    queue.addAll(itGroups)
                    def results = [:]
                    def retried = [:]
                    def workers = [failFast: false]
                    int workerCount = itConcurrency(itGroups.size(), config.platform)

                    for (int w = 1; w <= workerCount; w++) {
                        workers["worker-${w}"] = {
                            while (queue) {
                                def group = queue.remove(0)
                                def started = System.currentTimeMillis()
                                def groupArgs = "-V invoker:run -pl liberty-maven-plugin ${common} " +
                                    "-P${group.profile} " +
                                    "-Dit.http.port=${group.http} -Dit.https.port=${group.https} " +
                                    "-Dit.debug.port=${group.debug}"
                                try {
                                    stage("ITs ${group.profile}") {
                                        timeout(time: 180, unit: 'MINUTES') {
                                            withEnv(jdkEnv) {
                                                mvnw(groupArgs)
                                            }
                                        }
                                    }
                                    results[group.profile] = 'SUCCESS'
                                } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException e) {
                                    // Build aborted or a timeout fired: stop taking groups.
                                    results[group.profile] = 'ABORTED'
                                    throw e
                                } catch (Throwable e) {
                                    // Record it and carry on, so the other groups still run and report.
                                    results[group.profile] = 'FAILED'
                                    echo "IT group ${group.profile} failed: ${e.message}"

                                    // Show why the failed ITs failed, then run just those ITs once more in the
                                    // same group (same ports, fresh clone). A flaky IT then costs minutes, not
                                    // a rerun of the build. A retry that passes is reported as such in the summary.
                                    def failedIts = []
                                    try {
                                        failedIts = failedItsOfGroup(group.profile)
                                        printServerLogsOf(group.profile, failedIts)
                                    } catch (Throwable diagnoseError) {
                                        echo "Could not read the failed ITs of ${group.profile}: ${diagnoseError.message}"
                                    }
                                    if (failedIts) {
                                        echo "IT group ${group.profile}: retrying ${failedIts.size()} failed IT(s): ${failedIts.join(', ')}"
                                        try {
                                            stage("ITs ${group.profile} retry") {
                                                timeout(time: 90, unit: 'MINUTES') {
                                                    withEnv(jdkEnv) {
                                                        mvnw(groupArgs + " -Dinvoker.test=\"${failedIts.join(',')}\"")
                                                    }
                                                }
                                            }
                                            results[group.profile] = 'SUCCESS'
                                            retried[group.profile] = failedIts
                                        } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException e2) {
                                            results[group.profile] = 'ABORTED'
                                            throw e2
                                        } catch (Throwable e2) {
                                            echo "IT group ${group.profile} failed again: ${e2.message}"
                                            try {
                                                printServerLogsOf(group.profile, failedItsOfGroup(group.profile))
                                            } catch (Throwable diagnoseError) {
                                                echo "Could not read the failed ITs of ${group.profile}: ${diagnoseError.message}"
                                            }
                                        }
                                    }
                                }
                                echo "IT group ${group.profile}: ${results[group.profile]} in " +
                                    "${((System.currentTimeMillis() - started) / 60000).toInteger()} min"
                            }
                        }
                    }

                    parallel workers

                    echo 'IT group results: ' + results.toString()
                    if (retried) {
                        echo 'ITs that failed at first and passed on the retry (look at them, they may be flaky): ' +
                            retried.toString()
                    }
                    def failedGroups = []
                    for (entry in results) {
                        if (entry.value != 'SUCCESS') {
                            failedGroups << entry.key
                        }
                    }
                    if (failedGroups) {
                        error "Integration test groups failed: ${failedGroups.join(', ')}"
                    }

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