// The integration tests: how they are grouped, run and diagnosed. See jenkins/INTEGRATION_TESTS.md.
// Loaded by jenkins/buildPipeline.groovy. The common parameter is jenkins/pipeline/common.groovy.

// Number of numbered IT groups per platform. A group is a Maven profile (it-<platform>-<n>) in
// liberty-maven-plugin/pom.xml that lists the ITs it runs, so this must match the profiles there.
// The Java 17+ ITs are one more group (it-<platform>-java17), added when the JDK is 17 or newer.
// A group's ports are derived from its position, so groups running side by side never share one.
def groupCount(String platform) {
    return platform == 'windows' ? 4 : 6
}

// Windows runs the ITs as parallel groups. Linux runs them as the one serial invoker run, as before,
// because the groups made its ITs time out under load (dev-it, generate-features-it). A Linux job
// that sets IT_PARALLEL=true (a job or folder environment variable) tries the groups.
def useGroups(String platform) {
    return platform == 'windows' || env.IT_PARALLEL == 'true'
}

// How many groups run at the same time. Linux defaults to 3 because the pod size is not known;
// Windows runs all of its groups. IT_CONCURRENCY (a job or folder environment variable)
// overrides either default; the remaining groups then wait for a free slot.
def concurrency(int groups, String platform) {
    def requested = (env.IT_CONCURRENCY ?: '').trim()
    def limit = requested.isInteger() ? requested.toInteger() : (platform == 'linux' ? 3 : groups)
    return Math.max(1, Math.min(groups, limit))
}

// The groups of a combination, each with its profile and port block.
// Group n (counting from 1) uses http 9080+100n, https 9443+100n and debug 7777+10n, so no
// group uses the default ports 9080, 9443 and 7777: a stray process or server left on a
// default port then cannot disturb a group. The debug step is 10 because dev-it derives
// further debug ports from its own (-700, +300 and +1).
def planGroups(Map config) {
    def profiles = []
    for (n in 0..<groupCount(config.platform)) {
        profiles << "it-${config.platform}-${n + 1}".toString()
    }
    // The ITs that need Java 17 or newer have a group of their own, with the next port block.
    // On older JDKs the it-before-java17 profile excludes them, so there is nothing to run.
    if (config.javaVersion.toString().toInteger() >= 17) {
        profiles << "it-${config.platform}-java17".toString()
    }
    def groups = []
    for (n in 0..<profiles.size()) {
        groups << [
            profile: profiles[n],
            http   : 9080 + 100 * (n + 1),
            https  : 9443 + 100 * (n + 1),
            debug  : 7777 + 10 * (n + 1)
        ]
    }
    return groups
}

// Maven arguments shared by the setup run and every group run.
def commonArgs(Object common, Map config, String runtimeVersion) {
    return "${common.artifactoryArgs()} " +
        '-Ponline-its ' +
        '-Dinvoker.streamLogsOnFailures=true ' +
        "-Druntime=${config.runtime} " +
        "-DruntimeVersion=${runtimeVersion}"
}

// Builds the plugin, runs the setup IT once, then runs the groups side by side. Fails the build
// if a group failed. The caller provides the Artifactory settings (common.withArtifactory) and the
// Maven wrapper home of this job.
def runGroups(Object common, Map config, List groups, String wrapperHome) {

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
    def args = commonArgs(common, config, env.RUNTIME_VERSION)

    // Build and install the plugin and its unit tests once, without the ITs. This also
    // unpacks the Maven wrapper into wrapperHome, so the groups below do not race on it.
    stage('Build Plugin') {
        withEnv(jdkEnv) {
            common.mvnw("-V install ${args} -Dinvoker.skip=true")
        }
    }

    // The setup IT installs shared artifacts into ~/.m2 and downloads the Liberty runtime.
    // Run it once here; the it-<platform>-<n> profiles do not run it again.
    stage('Setup IT') {
        withEnv(jdkEnv) {
            common.mvnw("-V invoker:run -pl liberty-maven-plugin ${args} " +
                '-Dinvoker.test=setup -Dit.group=-setup')
        }
    }

    // Groups run side by side, each in its own clone directory (exactly one level under
    // target/) and port block. IT_CONCURRENCY workers take groups from a shared queue.
    // failFast stays off so every group reports its result, then a failed group fails
    // the build below.
    def queue = []
    queue.addAll(groups)
    def results = [:]
    def workers = [failFast: false]
    int workerCount = concurrency(groups.size(), config.platform)

    for (int w = 1; w <= workerCount; w++) {
        workers["worker-${w}"] = {
            while (queue) {
                def group = queue.remove(0)
                def started = System.currentTimeMillis()
                def groupArgs = "-V invoker:run -pl liberty-maven-plugin ${args} " +
                    "-P${group.profile} " +
                    "-Dit.http.port=${group.http} -Dit.https.port=${group.https} " +
                    "-Dit.debug.port=${group.debug}"
                try {
                    stage("ITs ${group.profile}") {
                        timeout(time: 180, unit: 'MINUTES') {
                            withEnv(jdkEnv) {
                                common.mvnw(groupArgs)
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

                    // Print the end of the server logs of the failed ITs: the invoker log only says
                    // that a server failed to start or a page was missing, not why.
                    try {
                        printServerLogsOf(group.profile, failedItsOfGroup(group.profile))
                    } catch (Throwable diagnoseError) {
                        echo "Could not read the failed ITs of ${group.profile}: ${diagnoseError.message}"
                    }
                }
                echo "IT group ${group.profile}: ${results[group.profile]} in " +
                    "${((System.currentTimeMillis() - started) / 60000).toInteger()} min"
            }
        }
    }

    parallel workers

    echo 'IT group results: ' + results.toString()
    def failedGroups = []
    for (entry in results) {
        if (entry.value != 'SUCCESS') {
            failedGroups << entry.key
        }
    }
    if (failedGroups) {
        error "Integration test groups failed: ${failedGroups.join(', ')}"
    }
}

// Runs all the ITs as the one serial invoker run (mvnw verify).
def runSerial(Object common, Map config, String wrapperHome) {

    stage('Full Verification Tests') {

        withEnv([
            "JAVA_HOME=${env.JAVA_HOME}",
            "PATH+JDK=${env.JAVA_BIN}",
            "MAVEN_USER_HOME=${wrapperHome}"
        ]) {

            def cmd = commonArgs(common, config, env.RUNTIME_VERSION)

            if (isUnix()) {
                sh "./mvnw -V verify ${cmd}"
            } else {
                bat ".\\mvnw.cmd -V verify ${cmd}"
            }
        }
    }
}

// The directory suffix of a group's profile: the it.group value of that profile in liberty-maven-plugin/pom.xml.
// The group's ITs are cloned to target/it<suffix> and its invoker reports are in target/invoker-reports<suffix>.
def groupSuffix(String profile) {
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
    def reports = findFiles(glob: "liberty-maven-plugin/target/invoker-reports${groupSuffix(profile)}/BUILD-*.xml")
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
        def logs = findFiles(glob: "liberty-maven-plugin/target/it${groupSuffix(profile)}/${name}/**/servers/*/logs/*.log")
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

return this
