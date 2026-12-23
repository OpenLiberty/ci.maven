// Test reports, failure artifacts and the final commit status. Loaded by jenkins/buildPipeline.groovy.

// Publishes the test results, archives the logs of a failed build and posts the final commit status.
// Reporting/archiving problems must never skip the final commit status, otherwise the
// per-combination context stays PENDING on the PR. common is jenkins/pipeline/common.groovy.
def finish(Object common, String statusContext, String finalStatus) {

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

    common.notifyGithub(
        statusContext,
        finalStatus,
        finalStatus == 'SUCCESS' ? 'Build succeeded' : "Build ${finalStatus.toLowerCase()}"
    )
}

return this
