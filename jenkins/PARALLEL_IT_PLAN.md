# Plan: port-isolated test groups and parallel integration tests

Branch: `jenkins-pr-checks-windows` (all work stays on this branch).

Status legend: `[ ]` todo, `[~]` in progress, `[x]` done.

Data sources: 4 Linux logs (`jenkins/#2 (3).txt`, `#2 (4).txt`, `#3 (4).txt`, `#4.txt`, all from PR-2171, all SUCCESS) and 3 Windows logs (`jenkins/run-windows-1/`). Per-IT timings are in `jenkins/it-durations.csv`.

## 0. What changed from the first version of this plan

The first version was written from Windows logs only. The Linux logs disproved several assumptions:

| First version said | Linux data shows |
|---|---|
| Keep `dev-it` and the other dev-mode ITs in one serial "legacy" group on Linux | `dev-it` alone takes 3,147-3,990 s, which is **45-48% of all Linux IT time**. A serial group would cap Linux at about 56 min no matter how many cores are used. `dev-it` must be sharded. |
| The 16-core machine is the lever | The Linux pods are limited to **2 CPUs and 4 GiB** (`limits: cpu "2", memory "4Gi"`; requests `250m` / `1Gi`) and still run 4-7x faster per IT than Windows. CPU count is not the main cause of the Windows slowness. |
| `deploy-loose-config-exploded-it` writes fixed `~/.m2` coordinates | Wrong. It only mentions `.m2` in a commented-out line. The real `~/.m2` collision set is `kernel-install-feature-test` (4 sub-modules) plus `verify-user-feature-it`. |
| The suite runs about 75-85 ITs per job | Correct for Windows (about 62-81 ITs, `dev-it` family excluded). Linux also runs `dev-it`, `generate-features-it`, `toolchain-run-it` and `toolchain-autodiscovery-it`, which are 56-58% of Linux main-run IT time. |
| Windows has about 5-6 h of IT work | The Maven stage measured 4h23 on java8-wlp. Two of the three Windows runs were aborted by the 4h30 timeout part-way, so their totals are lower bounds. |
| Indicative grouping from guesses | Replaced by groups computed from measured timings (appendix A). |

## 1. Problem and measurements

### 1.1 Wall-clock

| Job | Platform | Maven time | Result |
|---|---|---|---|
| java8-wlp | Linux | 1h49 | SUCCESS |
| java8-ol | Linux | 2h02 | SUCCESS |
| java25-ol | Linux | 2h04 | SUCCESS |
| java25-wlp | Linux | 2h25 | SUCCESS |
| java8-wlp | Windows | 4h23 | FAILURE (13 IT failures, 4h30 timeout nearly hit) |
| java8-ol | Windows | aborted at 4h30 | ABORTED (62 ITs done) |
| java25-wlp | Windows | aborted at 4h30 | ABORTED (67 ITs done) |
| java25-ol | Windows | no log provided | unknown |

In every run the ITs are about 99% of the Maven time (build and install take about a minute), so IT sharding is the only lever that matters.

### 1.2 Which ITs run where

- The same `maven-invoker-plugin` 3.8.0 runs all ITs from `liberty-maven-plugin/src/it` one after another. `parallelThreads` is not set.
- The pipeline has up to three invoker runs per job:
  1. `ci.ant`'s own 2 ITs (15-40 s).
  2. On Java 17+ only: a "Java 17+ Integration Tests" stage with `-Dinvoker.test="*setup*,*springboot-3-*,*springboot-4-*,*compile-jsp-source-17-*,*toolchain-java-warning-jvmoption*"` (12 ITs).
  3. "Full Verification Tests": everything not excluded by `pomExcludes` in the `wlp-its`, `ol-its`, `windows-wlp-its`, `windows-ol-its` profiles (62-79 ITs).
- Linux-only ITs (excluded on Windows): `dev-it`, `generate-features-it`, `toolchain-run-it`, `toolchain-autodiscovery-it`. Also not run on Windows in the logs: `toolchain-java-warning-jvmoption-*` outside Java 17+.
- The `ol` runtime additionally excludes 7 ITs: `assembly-it`, `assembly-with-code-it`, `basic-it`, `server-config-props-it`, `server-param-configdir-not-override-it`, `server-param-default-it`, `server-param-pom-override-it`.
- **Two ITs never run in any PR pipeline:** `dev-container-it` and `feature-generator-it` are excluded in every profile and are not matched by the Java 17+ pattern. This is existing behavior; the plan keeps it and flags it.
- **Waste on Java 25:** the `setup` IT runs twice per job, and the four `springboot-{3,4}-appsdirectory-apps-fail-*` ITs run twice (once per stage). On Windows that is about 700 s per Java 25 job (setup 287 s plus 412 s of duplicated ITs). On Linux it is about 110-150 s.

### 1.3 Biggest ITs (median seconds over successful runs)

| IT | Linux | Windows |
|---|---|---|
| `dev-it` | 3,147-3,990 | not run |
| `toolchain-run-it` | 459-622 | not run |
| `kernel-install-feature-test` | 283-436 | 1,552-1,996 |
| `ear-project-it` | 237-322 | 538-1,759 |
| `arquillian-tests` | 166-287 | 1,018-1,583 |
| `generate-features-it` | 197-278 | not run |
| `springboot-tests` | 80-108 | 213-564 |
| `assembly-it` | 89-101 | 390-492 |

### 1.4 Windows is slower per IT, not just per count

- On ITs that ran on both platforms with the same Java and runtime, Windows takes a median of 3.9x-6.8x longer. A linear fit gives `windows = 19 s + 4.57 x linux` (184 data points).
- Even ITs that never start a server are slower: `preserve-usr-dir-it` 7-17 s on Linux versus 37-51 s on Windows, and `kernel-install-versionless-feature-fail-*` 10-18 s versus 30-45 s.
- The `setup` IT takes 36-56 s on Linux and 269-435 s on Windows.
- Because the Linux pods have only 2 CPUs, this gap is most likely file I/O and process start-up cost (Defender scanning, NTFS, `mvnw clean` per IT) and not CPU. Phase 0 must confirm this before sizing hardware.

### 1.5 Windows failures (java8-wlp)

- 13 ITs failed, and each of them passed in at least one other Windows or Linux run. Twelve failures were `HTTP GET ... expected:<200> but was:<404>` or a `FileNotFound` on `localhost:9080` after the server had reported `CWWKF0011I`; one (`compile-jsp-it`) failed to start the server.
- No port conflict is proven. The likely causes (a leftover Liberty process on the agent, another job on 9080) are checked in Phase 0.

### 1.6 Limits of the current data

- No `java25-ol` Windows log.
- The java8-ol and java25-wlp Windows runs were cut off, so about 5 ITs (the `toolchain-*` family, `toolchain-start-status-it`, and `verify-user-feature-it` on some runs) have no clean Windows measurement. Their Windows time in the grouping is estimated with the fit above.
- Per-class timings inside `dev-it` are not in the console logs (`redirectTestOutputToFile=true`), so the `dev-it` shard sizes are assumed equal until the failsafe XML reports are collected (task 0.3).

## 2. Findings: how ports and shared state are used

Classification of the 85 IT directories (excluding `setup`). It was produced with a grep script, so Phase 0 re-verifies it.

| Category | ITs | Meaning |
|---|---|---|
| `LITERAL` | 32 | `httpPort="9080"` hardcoded in `server.xml` and `localhost:9080` hardcoded in Java tests |
| `IMPLICIT_DEFAULT` | 34 | Start a server with no port set and rely on Liberty's default 9080 |
| `MIXED` | 8 | Partly parameterized: `arquillian-tests`, `server-config-props-it`, `dev-it`, `toolchain-run-it`, `dev-container-it`, `dev-skip-install-feature-it`, `feature-generator-it`, `generate-features-it` |
| `NO_SERVER` | 10 | Never bind a port |
| `PARAM` | 1 | `alt-outputdir-it` already reads `${default.http.port}` |

Facts that shape the design:

- Convention already in use: 25 `server.xml` files use `${default.http.port}` and about 20 Java tests read `System.getProperty("default.http.port")`. `arquillian-tests` already passes `liberty.var.default.http.port`. We standardize on it.
- **`dev-it` internals** (the largest item on Linux): 50 test classes, 77 `@Test` methods, `forkCount=1`, `runOrder=alphabetical`, `forkedProcessTimeoutInSeconds=5400`. Each class copies a project into its own temp directory (`Files.createTempDirectory("temp")`), so files are already isolated. Tests start `mvn liberty:dev` / `liberty:run` as a subprocess (`BaseDevTest.buildProcess`, line 407).
- **`dev-it` ports:** `basic-dev-project` and the multi-module resources use `${default.http.port}` with a default of 9080 (`testServerHttpPort` property in the project POM). About 9 test classes hardcode `localhost:9080`; `MultipleConcurrentLibertyModulesPlTest` uses 9080 and 9081; some pass debug ports 7077, 8077 and 7777; `DevTest` references 9000. **Dev mode's default debug port is 7777** (`DevMojo`, `debugPort` default 7777), so any two dev-mode tests running at the same time collide on 7777 even if the HTTP ports differ.
- Other dev-family ITs also fix ports: `toolchain-run-it` (7077), `dev-container-it` (9090/9453, excluded in CI), `generate-features-it`.
- **`~/.m2` shared coordinates:** `kernel-install-feature-test` (4 sub-modules write `test/user/test/...`) and `verify-user-feature-it` use the same fixed paths, so they must run in the same group. `deploy-loose-config-exploded-it` is not part of this set.
- `test-parent/pom.xml` and `cleanTest.bsh` use `../../../..` relative paths from `target/it/<name>`, so a per-group clone directory must stay exactly one level under `target/`.
- The `setup` IT installs assembly artifacts into the local repository. It must run once per node before any group starts.

## 3. Design

A group is the unit of isolation.

- Each group runs its ITs one after another and owns one port block. Different groups run at the same time, so no two ITs share a port.
- The invoker's `parallelThreads` is a flat pool and cannot express "serial inside a group, parallel across groups". So each group becomes its own invoker run with `-Dinvoker.test=<patterns>` and its own `cloneProjectsTo`.
- Ports are passed as `-Dliberty.var.default.http.port=...`, `-Dliberty.var.default.https.port=...` and `-DdebugPort=...`, with `9080`, `9443` and `7777` as defaults. A standalone run behaves as it does today.
- Port scheme (confirm against excluded port ranges on the agents):

| Group k | http | https | debug | secondary |
|---|---|---|---|---|
| 0 | 9080 | 9443 | 7777 | 9081/9444, 7077, 8077, 9090/9453 |
| k >= 1 | 9080 + 100k | 9443 + 100k | 7777 + 100k | same offset |

- `dev-it` is split by test class into several shards. Each shard is its own group. Because the tests spawn `mvn` as a subprocess, the per-group ports reach that subprocess through the environment or through `buildProcess`, not through failsafe system properties. This is a spike (task 1.6).

### 3.1 Execution topology (decision needed)

| Option | Fits | Needs |
|---|---|---|
| A. One agent runs all groups for a job | Windows (16-core machine) | Agent with enough RAM (about 2 GB per active group). Windows has only 5 agents and a per-agent lock, so 4 jobs need 4 big agents. |
| B. Fan the groups out to separate agents | Linux (elastic Kubernetes pods) | Every pod repeats checkout, ci.ant/ci.common install and the `setup` IT (about 1-2 minutes on Linux). The pod template stays 2 CPU / 4 GiB. |
| C. Linux pod template with more CPUs | Linux | A new pod template (for example 8 CPU / 16 GiB) and cluster quota. |

Proposed default: A on Windows, B on Linux. The group definitions are the same for both; only the way groups are started differs (Jenkins `parallel` inside one node versus one `node` per group).

## 4. Open questions and answers

| # | Question | Answer | Effect on the plan |
|---|---|---|---|
| Q1 | Windows `java25-ol` log | Not available. Assume it matches `java25-wlp`. | Windows `ol` estimates are provisional. The `ol` runtime skips 7 ITs, so the real time is probably a little lower. |
| Q2 | Windows agent specs | 5 machines, 16 cores, 64 GB each. Each has 4 executors that also run external jobs, so the machines are shared. | Topology A is feasible on RAM (6 groups need about 12 GB). CPU is the risk, because up to 3 external jobs can run beside ours. Cap group count at 6 and measure. See 3.2. |
| Q3 | More than one pod per Linux job, or a larger template | "We can try." Quota unknown. | Added task 0.8: ask for a trial of a larger pod template (option C). Option B stays the fallback. Linux Phase 3 starts after this answer. |
| Q4 | Ports 9180-9980 and 7877-8577 free | Yes. | Port scheme in section 3 is confirmed. Task 0.5 is reduced to a pre-flight check that fails the build if a port is taken. |
| Q5 | Per-class `dev-it` timings | Not available. | Task 0.3 must generate them: a one-off run with `redirectTestOutputToFile=false` or a collected failsafe XML. Until then shards are assumed equal. |
| Q6 | Never-run ITs `dev-container-it`, `feature-generator-it` | Keep excluded. | They stay in the exclusion list. The group validation script treats them as explicitly excluded. |

### 3.2 Windows capacity (from Q2)

- The pipeline lock allows one of our builds per machine, so up to 4 of our jobs use 4 of the 5 machines at once. Each machine also has up to 3 other executors running external jobs.
- Per machine we would run 6 groups at once: 6 Liberty servers plus Maven JVMs, about 12 GB of 64 GB.
- 16 cores are shared by our 6 groups and up to 3 external jobs. If the machine is busy, group times will stretch beyond the 1.5x allowance in section 6.
- Decision: start with K=4 on Windows, measure CPU and wall time, then move to K=6 only if the machine has headroom. A fixed K=6 is not assumed.
- Ask the agent owners whether the lock can be taken per machine for our builds only (it already is), and whether external jobs can be paused during trial runs.

## 5. Phases and tasks

### Phase 0: baseline, measurement and safety nets (no behavior change)

- [x] 0.1 Logs stay untracked: `jenkins/#*.txt` and `jenkins/run-windows-1/` are listed in `.git/info/exclude` (local only, nothing committed).
- [x] 0.2 Extract per-IT timings from the 7 logs into `jenkins/it-durations.csv` (done: 546 rows).
- [~] 0.3 Per-class timings for `dev-it` exist from the macOS trap run (`jenkins/dev-it-class-durations.csv`); `toolchain-run-it` and `generate-features-it` have none. Original: generate per-class timings for `dev-it`, `toolchain-run-it` and `generate-features-it` (Q5: not available). Do a one-off Linux run of those ITs with `redirectTestOutputToFile=false`, or archive `target/it/*/target/failsafe-reports/*.xml`.
- [-] 0.4 Dropped: no timing script is committed. `jenkins/it-durations.csv` is the saved result of the one-off extraction from the 7 logs.
- [x] 0.5 Superseded: no inventory CSV. The port behaviour of every IT was verified by the trap runs (default ports held by dummy listeners, ITs on shifted ports), which is a stronger check than a hand-made list. Original: re-verify the port classification by hand for every IT: starts a server, ports bound, debug/JMX ports, `~/.m2` writes, absolute paths. Save as `jenkins/it-port-inventory.csv`.
- [x] 0.6a Windows agent facts (Q2): 5 machines, 16 cores, 64 GB, 4 shared executors each. Ports 9180-9980 and 7877-8577 reported free (Q4).
- [ ] 0.6b Linux pod quota and a trial of a larger pod template (Q3, option C).
- [ ] 0.7 Profile why Windows is 4-7x slower on a no-server IT (for example `preserve-usr-dir-it`): time `mvnw clean`, Maven start-up, file copy and delete, with and without Defender exclusions for the workspace and `.m2`.
- [ ] 0.8 Investigate the java8-wlp `404` failures: look for leftover Liberty/Java processes on agent5, another process on 9080, and read the server `messages.log`.
- [x] 0.9 Added `jenkins/preflight-windows.ps1` and a Windows-only `Pre-flight` stage: stops Liberty processes under `target\it` and fails if 9080, 9443 or 7777 is listening. Not yet run on an agent. It fails the build when an external job holds one of those ports.
- [x] 0.10 `junit` and `archiveArtifacts` now each run inside a 15-minute `timeout` in the existing `finally`. Caveat: after the outer pipeline timeout fires, whether the `finally` still gets to run is unverified. Check on the first timed-out build.
- [x] 0.11 Windows pipeline timeout raised from 270 to 360 minutes. The wrapper timeout in each Windows `Jenkinsfile` is 16 hours, so it does not cap this.
- [x] 0.12a Java 17+ stage pattern changed from `*springboot-3-*,*springboot-4-*` to `springboot-3-tests,springboot-4-tests`, so the four `springboot-{3,4}-appsdirectory-apps-fail-*` ITs no longer run twice (those are not excluded by any profile, so the full run still covers them).
- [x] 0.12b `setup` now runs once per combination: the Java 17+ stage is gone, and on Windows (and Linux with `IT_PARALLEL=true`) `setup` runs once before the groups.
- [ ] 0.13 Record the baseline in the PR description (table 1.1). Done when the PR is opened (5.6).
- [ ] 0.14 Windows capacity check: during one build, record CPU and memory on the agent, including the external jobs' share (3.2).

### Phase 1: make every IT honor the port properties

Defaults stay 9080/9443/7777, so nothing changes until a port is passed in. Work in small commits, one per IT family.

- [x] 1.1 Convention (verified on `loose-config-it`):
  - Maven properties `it.http.port` / `it.https.port` (defaults 9080 / 9443) are defined in `liberty-maven-plugin/pom.xml`.
  - The `online-its` invoker config exports them to every IT as the **environment variables** `default_http_port` / `default_https_port`.
  - Liberty reads those variables itself, so `server.xml` uses `<variable name="default.http.port" defaultValue="9080"/>` and `${default.http.port}`. No plugin change is needed.
  - Test code reads `System.getenv("default_http_port")` and falls back to 9080.
  - Why environment variables and not `-D`: they pass through the invoker, Maven, failsafe's forked JVM and `bash -c` subprocesses (the `dev-it` case) without any wiring. Debug port is not covered yet (1.6.3).
- [x] 1.2 Spike done on a bare Open Liberty 26.0.0.6 server. Results:
  - A per-server `configDropins/overrides/*.xml` declaring `<variable>` + `<httpEndpoint id="defaultHttpEndpoint">` works. Env vars `default_http_port` / `default_https_port` moved it from 9080 to 9180 (checked in `messages.log`, `CWWKO0219I`).
  - **Does not work:** `usr/shared/config/configDropins` (ignored), `bootstrap.properties` with `httpPort` or `default.http.port` for a server with no `httpEndpoint` (stays on 9080).
  - So ITs with **no** `httpEndpoint` in their `server.xml` (the `IMPLICIT_DEFAULT` group) need a per-server dropin file, which is not copied automatically. Remaining question for 1.4: how to put one into each IT's server directory (a shared file copied by the IT's `configDirectory`, or a one-line `<httpEndpoint>` added to each `server.xml`). The one-line edit is the simpler option.
- [x] 1.3 Converted 29 ITs that start a server on 9080/9443 (list below), plus the pilot `loose-config-it`. Trap run on macOS with Open Liberty 26.0.0.6: IT port 9180/9543, dummy listeners on 9080 and 9443, all 29 passed. `basic-it`, `assembly-it` and `assembly-with-code-it` are excluded from the `ol` profile, so they were run with `wlp` 25.0.0.12 (passed). Not yet run on Windows or against the Java 8/WLP matrix. Original list:
  - [x] 1.3.1 `appsdirectory-apps-configured-*` (3)
  - [x] 1.3.2 `assembly-it`, `assembly-with-code-it`, `basic-it`
  - [x] 1.3.3 `config-packagefile-multi-module-runnable-it`
  - [x] 1.3.4 `deploy-loose-config-*` (4)
  - [x] 1.3.5 `ear-project-it`, `install-apps-project-it`, `loose-config-it`
  - [x] 1.3.6 `kernel-install-feature-test` (about 24 sub-modules)
  - [x] 1.3.7 `package-type-config-it`, `package-type-config-new-posix-it`, `skip-start-server-it`
  - [x] 1.3.8 `springboot-*` (7)
  - [x] 1.3.9 `toolchain-java-warning-*` and `toolchain-start-status-it` (7)
- [x] 1.4a Done for the 14 ITs whose test code connects to the port and whose `server.xml` had no `httpEndpoint`: a 3-line `<variable>` + `<httpEndpoint>` block was added. The other ITs without an endpoint never connect to a port (`no-test` in the inventory), so they were left alone.
- [x] 1.4 (rest) Convert the `IMPLICIT_DEFAULT` ITs (34) using the mechanism chosen in 1.2. Handle `appsdirectory-configdropins-it` and `server-config-props-it` by hand because they test config merging.
- [x] 1.5 Converted and trap-run on macOS (wlp 25.0.0.12, ports 9180/9543/7877, listeners on 9080/9443/7777; all 5 passed): `arquillian-tests` (`liberty.var.default.http.port=${testServerHttpPort}`, because `HttpPortUtil` reads the plugin variable file and ignores `defaultVar`; `${env.default_http_port:9080}` in `arquillian.xml`), `server-config-props-it` (the invoker passes `http.port`/`https.port`, because its `bootstrapProperties` beat the environment), `dev-skip-install-feature-it`, `generate-features-it`, `toolchain-run-it` (their `buildProcess` now adds the port block to `mvn`).
- [x] 1.6 **`dev-it`** (largest Linux item). Converted. Full trap run on macOS (ol 26.0.0.6, ports 9180/9543/7877, listeners on 9080/9443/7777): SUCCESS, 48 classes, 1,508 s serial. Per-class times are in `jenkins/dev-it-class-durations.csv` (macOS; `DevToolchainTest` alone is 511 s, so it needs its own shard). `MultipleConcurrentLibertyModulesPlTest` is `@Ignore`d, so its 9081/7778 handling is untested:
  - [x] 1.6.1 Done: `BaseDevTest.buildProcess` rewrites a leading `mvn ` to `mvn -DtestServerHttpPort=.. -Dliberty.var.default.http.port=.. -DdebugPort=..`. Spike: decide how per-shard ports reach the `mvn liberty:dev` subprocess (env var such as `MAVEN_OPTS`, or appending `-D` flags in `BaseDevTest.buildProcess`).
  - [x] 1.6.2 Replace the hardcoded `localhost:9080` in about 9 classes and `MultipleConcurrentLibertyModulesPlTest` (9080/9081) with property lookups.
  - [x] 1.6.3 `default_debug_port` (property `it.debug.port`, default 7777) is the base. `basic-dev-project` uses base-700 (7077) via `hotTestDebugPort`, `basic-dev-project-umbrella-deps` uses base+300 (8077) via `umbrellaDebugPort`, and the second concurrent server uses base+1 (7778). Note: the debug ports of the other ITs are shifted too: `toolchain-run-it` uses base-700 via `toolchainDebugPort`.
  - [x] 1.6.4 The five `~/.m2`-touching `dev-it` classes share one shard (`it-linux-*` profile). Whether they could be split was not tested.
  - [x] 1.6.5 Done: `-Ddev.it.classes=A,B` (a Maven property passed through the invoker; it feeds failsafe `<test>`). Not `it.test`, which the inner `mvn` processes would inherit. Add a way to run a subset of classes (for example failsafe `-Dit.test=` or several executions) so shards can be defined by class lists.
- [x] 1.7 `jenkins/check-no-hardcoded-ports.sh` plus `jenkins/hardcoded-ports-allowlist.txt` (ITs still to convert). Checked to fail when a literal is reintroduced. Not yet wired into the Jenkins pipeline, and it checks 9080/9443 only (not 7777, task 1.6.3).
- [x] 1.8 Trap runs done: `dev-it` (48 classes), the 29 converted ITs, the hand-case ITs, and the Windows (4) and Linux (6) group profiles at +100 ports with listeners on 9080/9443/7777: all passed. A single serial run of the whole suite was not done; the groups together cover every IT.
- [ ] 1.9 Run the full suite once with default ports on Linux and Windows. Needs Jenkins; the first push is that run, because Linux still uses the serial path with default ports.

### Phase 2: define the groups

- [x] 2.1 Groups are **Maven profiles** in `liberty-maven-plugin/pom.xml`: `it-windows-1..4` and `it-linux-1..6`. Each has `<pomIncludes>` (its ITs), `it.group` (output suffix, so clone dir `target/it-<profile suffix>`), `it.setup.include=none/pom.xml` (no setup run) and, for the `dev-it` shards, `dev.it.classes`. Nothing but Maven profiles and `-P`/`-D` arguments is needed to run a group; no Python, YAML or generated file is committed. Ports are not in the profile; the pipeline passes `-Dit.http.port` etc. Group n uses http 9080+100n, https 9443+100n, debug 7777+10n (step 10, because `dev-it` derives 7077, 8077 and 7778 from its debug port). Caveat: debug ports of groups 1-5 (7787-7827) are outside the range Q4 confirmed free.
  - Caveat: debug ports of groups 1-5 (7787-7827 and the derived 7087-7127) are outside the range confirmed free in Q4 (7877-8577). The Phase 0 pre-flight must check the ports it will use, and Q4 needs a follow-up answer.
- [x] 2.2 The group contents were produced once by longest-processing-time packing of median successful times in `it-durations.csv` (`dev-it` by class from `jenkins/dev-it-class-durations.csv`, scaled to the Linux `dev-it` median of 3,382 s; 4 Windows groups, 6 Linux groups with `dev-it` in 4 shards). Estimates: Windows about 4,480-4,510 s per group, Linux about 1,350-1,364 s. The packer was a throwaway script and is not kept. To re-balance (2.5), move `<pomInclude>` lines between profiles. Appendix A is superseded by the profiles.
- [x] 2.3 Constraints that hold (checked once, by hand and by a throwaway script):
  - [x] Share a group because of fixed `~/.m2` coordinates: `kernel-install-feature-test` + `verify-user-feature-it`, and two more pairs the validator found: `alt-outputdir-it` + `loose-config-it`, and `basic-runtime-properties-dependency-mgmt-it` + `basic-runtime-properties-pom-override-it` (same groupId, artifactId and version).
  - [x] `dev-it` is split into class-based shards; the five classes that run `mvn install` (`MultiModuleM2InstalledTest`, `MultiModuleRarPreInstalledTest`, `MultiModuleRarUpstreamTest`, `MultiModuleRunInstallEarTest`, `MultiModuleRunM2InstalledTest`) stay in one shard. `DevToolchainTest` alone is about a third of `dev-it`, so it fixes the shard length.
  - [x] `setup` is in no group; the pipeline runs it once beforehand and every group profile sets `it.setup.include=none/pom.xml`.
  - [x] ITs excluded for a platform or runtime stay excluded: the profiles only add `pomIncludes`, so the `pomExcludes` of the runtime, platform and JDK profiles still apply (a group may name an IT that is excluded for the current combination). Checked with `pomIncludes` plus `pomExcludes` in a probe run.
  - [x] Java 17+-only ITs are excluded by the new `it-before-java17` profile on JDKs older than 17 (checked with the effective POM on JDK 8 and 21) and are otherwise part of the groups.
- [x] 2.4 Replaced: the Python checker is not committed. Coverage was verified once (every IT in exactly one group per platform, none listed twice, the shared `~/.m2` pairs together). A new IT is run by no group until it is added to a profile; check this in review. Original idea: a script that fails when an IT is in no group.
- [ ] 2.5 Re-balance after the first parallel runs using the real per-group times: move `<pomInclude>` lines between the `it-<platform>-<n>` profiles. Needs Jenkins timings.

### Phase 3: pipeline execution

- [x] 3.1 (Windows only; Linux still runs the old serial stages) Split "Full Verification Tests" into: build and install with `-DskipITs`, the `setup` IT once, and the group runs.
- [x] 3.2 Not needed as a separate step: `Build Plugin` unpacks the Maven wrapper once and `Setup IT` downloads the Liberty runtime and installs the shared artifacts once, both before the groups start.
- [x] 3.3 `MAVEN_ARGS=-Daether.syncContext.named.factory=file-lock -Daether.syncContext.named.nameMapper=file-gav` is set for the group runs. **The factory alone fails** ("FileLockNamedLockFactory lock factory requires FS friendly NameMapper"), so both options are needed. Verified with the wrapper's Maven 3.9.9 (the pipeline's `Maven 3.9.6` tool is only used for ci.ant/ci.common).
- [~] 3.4 (Windows done) `buildPipeline.groovy` builds the group list from `itGroupCount(platform)` (Windows 4, Linux 1 = serial) and runs a Jenkins `parallel` map, one `invoker:run -P<profile>` each, `failFast: false`. Changing the number of groups means adding profiles and changing that function.
  - [x] 3.4.1 Windows: all groups in the same node (topology A).
  - [x] 3.4.2 Linux: serial by default again (decision after run 5, see runbook item 10). `IT_PARALLEL=true` on a job or folder runs the groups on the same node (topology C), `IT_CONCURRENCY` caps how many run at once. One node per group (topology B) is not implemented.
- [x] 3.5 Each group run gets: its own `-Dinvoker.test`, its own clone directory `target/it-<group>` (one level under `target/`), its own report and `build.log` location, and its own ports.
- [x] 3.6 `IT_CONCURRENCY` (a job or folder environment variable) caps how many groups run at once; workers take groups from a queue. Unset means all groups at once on Windows and 3 at a time on Linux.
- [x] 3.7 Per-group timeout 150 min; pipeline timeout unchanged (Windows 360, Linux 240). Revisit after the first runs.
- [x] 3.8 A failed group no longer stops the others: each group result is recorded, logged with its duration, and the build fails at the end naming the failed groups. `junit` and log archiving already run in the existing `finally` for every group (`**/target/it*/**`).
- [x] 3.9 Unchanged: one GitHub commit status per combination, from the existing `finally`.
- [x] 3.10 On Windows the Java 17+ ITs are scheduled inside the groups and filtered by Java version (`selectItGroups`); the separate Java 17+ stage runs only on Linux. Keep the Java 17+ selection working (see 0.12 for the de-duplication).
- [ ] 3.11 Revisit the Windows per-agent lock once a job uses many cores.

### Phase 4: tuning

- [ ] 4.1 Windows: start with 4 concurrent groups, then 6, then 8. Measure memory and CPU per count.
- [-] 4.2 Documented only: about 2 GB per active group. With 4 groups plus the external jobs on a 64 GB machine this needs a measurement (task 0.14).
- [-] 4.3 Cannot be raised from outside: 30 ITs fix `verifyTimeout` at 40 s in their own POMs and the plugin defaults are 30 s (`serverStartTimeout`) and 30 s (`verifyTimeout`). Decide after the first Windows run whether that needs a change in those POMs.
- [ ] 4.4 Add Windows Defender exclusions for the workspace and `.m2` if task 0.7 confirms they help.
- [ ] 4.5 Move the Windows workspace to a fast local disk or RAM disk if 0.7 shows file I/O is the cause.
- [ ] 4.6 Warm a per-agent Liberty kernel and feature cache to cut repeated kernel unzip and key download.
- [ ] 4.7 If `kernel-install-feature-test` stays the longest group, split it at sub-module level (needs its `~/.m2` coordinates to be unique per module).

### Phase 5: rollout

- [ ] 5.1 Run on `jenkins-pr-checks-windows` for Windows, at least 5 runs, then Linux.
- [ ] 5.2 Record per run: duration, per-group duration, flaky failures, trap results.
- [ ] 5.3 Compare against the baseline (table 1.1) and the success criteria below.
- [ ] 5.4 Decide the PR matrix: all four combinations on every PR, or a smoke set per PR and the full matrix nightly.
- [ ] 5.5 Restore the final Jenkins job filters for the target branches.
- [ ] 5.6 Open the PR to `main` with before/after numbers.

## 6. Expected result

These are best-case figures from perfect packing of the measured medians. They assume no slow-down from running groups together, which will not hold. If contention makes each IT 1.5x slower, multiply the group times by 1.5.

Windows agents are shared with up to 3 external jobs (3.2), so the 1.5x allowance may be too low. Start with K=4 on Windows.

| Platform | Serial IT work | K groups | Best-case longest group | With 1.5x contention |
|---|---|---|---|---|
| Windows (union incl. Java 17+ ITs) | 4.97 h | 4 | 75 min | about 112 min |
| Windows | | 6 | 50 min | about 75 min |
| Windows | | 8 | 38 min | about 56 min |
| Linux (java25-wlp, incl. `dev-it` in K shards) | 2.26 h | 4 | 34 min | about 51 min |
| Linux | | 6 | 23 min | about 34 min |
| Linux | | 8 | 17 min | about 26 min |

Add about 5-10 minutes per job for checkout, build, warm-up and reporting.

Without sharding `dev-it`, Linux cannot go below about 56 minutes whatever K is.

## 7. Success criteria

- Windows PR job under 90 minutes with no timeout aborts.
- Linux PR job under 45 minutes.
- No new flaky failures over 5 consecutive runs per platform, and no test touching 9080/9443/7777 in the trap run.
- Every IT is in exactly one group or explicitly excluded, enforced by the validation script.
- Running any single IT with no extra properties still passes on 9080/9443/7777.

## 8. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Phase 1 touches about 100 files in `src/it` | Defaults stay unchanged, commits are split per IT family, and the guard script prevents regressions |
| Dev-mode tests collide on the default debug port 7777 even when HTTP ports differ | Make the debug port a per-shard property (task 1.6.3) |
| Per-shard ports do not reach the `mvn liberty:dev` subprocess | Spike 1.6.1 before converting `dev-it` |
| Two groups share fixed `~/.m2` coordinates | Keep `kernel-install-feature-test` and `verify-user-feature-it` together; fall back to a per-group local repo |
| CPU contention breaks the 30-second server-start wait | Raise the start timeout, cap concurrency, measure start times per group |
| Windows per-IT slowness is not CPU but I/O or antivirus | Task 0.7 profiles it before hardware is sized |
| `dev-it` shard times are assumed equal | Collect per-class times (0.3), then re-balance (2.5) |
| Windows data is incomplete (no java25-ol, two aborted runs) | Collect the missing log (Q1) and treat Windows estimates as provisional |
| Concurrent Maven processes collide in the shared local repo | File-lock sync context, warm caches, per-group clone directories |
| Linux pods are 2 CPU / 4 GiB | Use one pod per group (topology B) or request a larger template (C) |
| Heavy ITs still dominate on Windows | Group them separately now, split at sub-module level later (4.7) |

## 9. Files this plan will add or change

| File | Change |
|---|---|
| `jenkins/PARALLEL_IT_PLAN.md` | This plan |
| `jenkins/it-durations.csv` | Added: per-IT timings from the 7 logs |
| `liberty-maven-plugin/pom.xml` | Per-group profiles `it-<platform>-<n>` (pomIncludes), `it-before-java17` (replaces the Java 17+ entries in every profile's pomExcludes), invoker properties for per-group output, ports and setup |
| `jenkins/it-port-inventory.csv` | New: verified port usage per IT |
| `jenkins/check-no-hardcoded-ports.sh` | New: guard against literal ports |
| `jenkins/buildPipeline.groovy` | Pre-flight, split stages, parallel groups, de-duplication, safer reporting |
| `liberty-maven-plugin/pom.xml` | Invoker properties for per-group runs, port pass-through |
| `liberty-maven-plugin/src/it/**` | Port parameterization (Phase 1) and `dev-it` sharding |

## Appendix A: draft groups from measured timings

Longest-processing-time packing of median measured seconds. These are drafts; the packing script regenerates them in Phase 2. `kernel-install-feature-test` and `verify-user-feature-it` are packed together as one unit.

### A.1 Windows, K=6

Java 17+ ITs are included here for sizing; they only run when Java is 17 or newer. About 5 Windows timings are estimated (see 1.6).

- **W1**: 2,991 s (50 min), 15 units: `deploy-loose-config-it`, `deploy-loose-config-apps-it`, `package-type-config-new-posix-it`, `package-type-config-it`, `dev-skip-install-feature-it`, `appsdirectory-set-appz-configured-it`, `install-apps-project-it`, `appsdirectory-apps-configured-variables-include-it`, `appsdirectory-apps-dependency-notconfigured-it`, `appsdirectory-apps-notconfigured-dependency-configured-it`, `appsdirectory-apps-notconfigured-it`, `appsdirectory-apps-configured-variables-it`, `server-param-configdir-not-override-it`, `springboot-4-appsdirectory-apps-fail-it`, `springboot-4-appsdirectory-apps-fail-runtimeurl-it`
- **W2**: 2,988 s (50 min), 15 units: `springboot-tests`, `deploy-loose-config-apps-with-toolchain-it`, `merge-server-env-ltpa-it`, `assembly-archive-update-it`, `basic-it`, `toolchain-java-warning-server-env-merge-it`, `toolchain-invalid-jdk-it`, `compile-jsp-source-17-jakarta-it`, `include-from-bootstrap-it`, `basic-runtime-properties-pom-override-it`, `appsdirectory-apps-configured-bootstraps-default-recursive-it`, `basic-runtime-properties-dependency-mgmt-it`, `start-missing-server-dir-it`, `loose-war-ejb-type-it`, `kernel-install-versionless-feature-fail-bad-platform-it`
- **W3**: 2,976 s (50 min), 13 units: `arquillian-tests`, `deploy-loose-config-exploded-it`, `config-packagefile-all-it`, `appsdirectory-notset-notconfigured-it`, `toolchain-java-warning-env-property-it`, `toolchain-start-status-it`, `assembly-artifact-no-version-it`, `config-packagefile-multi-module-runnable-it`, `toolchain-java-warning-jvmoption-custom-file-it`, `appsdirectory-apps-configured-bootstraps-default-it`, `install-features-it-with-parenthesis(1)`, `merge-server-env-verbatim-it`, `springboot-3-appsdirectory-apps-fail-include-it`
- **W4**: 2,975 s (50 min), 12 units: `ear-project-it`, `assembly-with-code-it`, `alt-outputdir-it`, `appsdirectory-apps-configured-it`, `appsdirectory-dropins-notconfigured-it`, `compile-jsp-source-17-it`, `server-param-default-it`, `toolchain-java-warning-jvmoption-file-it`, `appsdirectory-apps-configured-bootstraps-it`, `merge-server-env-it`, `server-param-pom-override-it`, `springboot-3-appsdirectory-apps-fail-it`
- **W5**: 2,975 s (50 min), 14 units: `springboot-4-tests`, `assembly-it`, `springboot-3-tests`, `config-packagefile-runnable-it`, `server-config-props-it`, `toolchain-java-warning-server-env-custom-file-it`, `loose-config-it`, `config-directory-it`, `basic-runtime-properties-override-it`, `toolchain-java-warning-jvmoption-property-it`, `appsdirectory-include-configured-it`, `appsdirectory-set-appz-notconfigured-it`, `skip-start-server-it`, `kernel-install-versionless-feature-fail-no-platform-it`
- **W6**: 2,974 s (50 min), 9 units: `kernel-install-feature-test` + `verify-user-feature-it`, `appsdirectory-apps-configured-variables-include-looseapp-it`, `compile-jsp-it`, `assembly-artifact-it`, `appsdirectory-configdropins-it`, `appsdirectory-notset-configured-it`, `merge-server-env-none-it`, `loose-war-ejb-it`, `preserve-usr-dir-it`

### A.2 Linux, K=6

`dev-it` is split into 6 equal shards (`dev-it#0` to `dev-it#5`). Equal shards are an assumption until task 0.3 provides per-class times.

- **L1**: 1,360 s (23 min), 17 units: `dev-it#5`, `springboot-4-tests`, `springboot-3-tests`, `server-config-props-it`, `deploy-loose-config-exploded-it`, `toolchain-java-warning-jvmoption-file-it`, `config-packagefile-all-it`, `merge-server-env-ltpa-it`, `appsdirectory-set-appz-configured-it`, `toolchain-start-status-it`, `toolchain-invalid-jdk-it`, `server-param-default-it`, `appsdirectory-include-configured-it`, `appsdirectory-set-appz-notconfigured-it`, `appsdirectory-apps-configured-bootstraps-default-recursive-it`, `install-features-it-with-parenthesis(1)`, `kernel-install-versionless-feature-fail-no-platform-it`
- **L2**: 1,360 s (23 min), 12 units: `dev-it#0`, `toolchain-run-it`, `config-packagefile-runnable-it`, `toolchain-java-warning-jvmoption-custom-file-it`, `toolchain-java-warning-server-env-custom-file-it`, `merge-server-env-it`, `appsdirectory-dropins-notconfigured-it`, `appsdirectory-configdropins-it`, `start-missing-server-dir-it`, `appsdirectory-apps-notconfigured-dependency-configured-it`, `loose-war-ejb-type-it`, `server-param-pom-override-it`
- **L3**: 1,359 s (23 min), 14 units: `dev-it#1`, `kernel-install-feature-test` + `verify-user-feature-it`, `compile-jsp-source-17-it`, `assembly-archive-update-it`, `config-packagefile-multi-module-runnable-it`, `appsdirectory-apps-configured-it`, `toolchain-java-warning-env-property-it`, `loose-config-it`, `appsdirectory-apps-configured-variables-include-looseapp-it`, `appsdirectory-apps-notconfigured-it`, `assembly-artifact-it`, `appsdirectory-notset-configured-it`, `server-param-configdir-not-override-it`, `kernel-install-versionless-feature-fail-bad-platform-it`
- **L4**: 1,350 s (23 min), 14 units: `dev-it#2`, `ear-project-it`, `deploy-loose-config-apps-it`, `compile-jsp-source-17-jakarta-it`, `compile-jsp-it`, `alt-outputdir-it`, `merge-server-env-none-it`, `install-apps-project-it`, `appsdirectory-apps-configured-variables-include-it`, `basic-runtime-properties-override-it`, `config-directory-it`, `springboot-3-appsdirectory-apps-fail-include-it`, `appsdirectory-apps-configured-bootstraps-it`, `appsdirectory-apps-configured-variables-it`
- **L5**: 1,350 s (23 min), 15 units: `dev-it#4`, `generate-features-it`, `assembly-it`, `deploy-loose-config-apps-with-toolchain-it`, `assembly-with-code-it`, `basic-it`, `dev-skip-install-feature-it`, `toolchain-java-warning-jvmoption-property-it`, `toolchain-java-warning-server-env-merge-it`, `assembly-artifact-no-version-it`, `toolchain-autodiscovery-it`, `appsdirectory-apps-dependency-notconfigured-it`, `springboot-4-appsdirectory-apps-fail-it`, `springboot-3-appsdirectory-apps-fail-it`, `loose-war-ejb-it`
- **L6**: 1,350 s (22 min), 15 units: `dev-it#3`, `arquillian-tests`, `deploy-loose-config-it`, `springboot-tests`, `include-from-bootstrap-it`, `package-type-config-it`, `package-type-config-new-posix-it`, `basic-runtime-properties-dependency-mgmt-it`, `appsdirectory-notset-notconfigured-it`, `merge-server-env-verbatim-it`, `basic-runtime-properties-pom-override-it`, `skip-start-server-it`, `appsdirectory-apps-configured-bootstraps-default-it`, `springboot-4-appsdirectory-apps-fail-runtimeurl-it`, `preserve-usr-dir-it`

Note: these Linux lists combine all Linux runs and runtimes. The `ol` runtime skips 7 ITs (section 1.2), and Java 8 skips the Java 17+-only ITs, so the group generator filters per combination.


## Phase 3 trial notes (macOS, local)

- A group is `./mvnw -Ponline-its,it-windows-N -Druntime=.. -DruntimeVersion=.. -pl liberty-maven-plugin invoker:run -Dit.http.port=.. -Dit.https.port=.. -Dit.debug.port=..`. `setup` runs once before the groups (`-Dinvoker.test=setup -Dit.group=-setup`).
- Trial with the committed profiles: Windows groups 1-4 side by side (wlp 25.0.0.12, JDK 21), ports shifted by +100 (9180/9543/7877 and up) while dummy listeners held 9080, 9443 and 7777: setup 14 s, **79 of 79 ITs passed**, groups finished in 399-417 s, 417 s in total. `file-lock` needs `-Daether.syncContext.named.nameMapper=file-gav` as well, or Maven fails with "requires FS friendly NameMapper".
- `it-before-java17` (activates on a JDK older than 17) excludes the Java 17+ ITs. Checked with the effective POM: JDK 8 excludes them, JDK 21 does not. This replaces the separate Java 17+ stage, so `setup` now runs once on every combination.
- **Not covered:** Windows itself, `dev-it`/Linux groups, the Jenkins `bat` quoting. `buildPipeline.groovy` parses but has not run on Jenkins.


## Runbook: what is left and cannot be done without Jenkins or a decision

Everything that can be built and tested on one machine is done (Phases 0-3). The rest needs the real agents.

1. **First push (task 1.9, 5.1).** Windows runs 4 groups, Linux runs the serial path with default ports. Read in the console: `IT group results`, per-group minutes, `Pre-flight` output, `Build Plugin` and `Setup IT` times.
2. **Windows checks on the first run.**
   - The `bat` quoting of the `-P` and `-D` arguments (expected to work: nothing contains `${...}` any more).
   - Whether `Pre-flight` passes for 12 ports (9080-9380, 9443-9743, 7777-7807) and whether the debug ports 7787-7807 are free (Q4 only confirmed 7877 and up).
   - Whether `finally` still reports after the 360-minute pipeline timeout (task 0.10).
3. **Measure (0.14, 4.1, 4.2).** During one build run, on the agent: `Get-Counter '\Processor(_Total)\% Processor Time','\Memory\Available MBytes' -SampleInterval 30 -MaxSamples 600`. Compare 2 and 4 concurrent groups with `IT_CONCURRENCY` (job environment variable). Raise the group count only if CPU stays below about 80 percent and memory has 20 GB or more free.
4. **Slowness and 404s (0.7, 0.8).** On an agent, time `mvnw -v`, `mvnw clean` on one IT and a copy of `target/it` with and without Defender exclusions on the workspace and `.m2`. For the 404s, keep `messages.log` of a failed IT (archived by the `finally` block) and look for another process on the port in the `Pre-flight` output.
5. **Re-balance (2.5).** Add up the `SUCCESS (n s)` lines per group from the console log and move `<pomInclude>` lines between profiles until the groups are within about 10 percent. To change the number of groups, add or remove `it-<platform>-<n>` profiles and change `itGroupCount` in `buildPipeline.groovy`.
6. **Linux (0.6b, 3.4.2).** Linux runs the one serial invoker run, as before the split (see item 10). `IT_PARALLEL=true` (a job or folder variable) switches it to the 6 groups in the one pod, 3 at a time; `IT_CONCURRENCY` overrides the 3. A larger pod template is needed before that is worth trying.
7. **Decisions for the PR (5.4-5.6).** All four combinations on every PR or a smoke set per PR; remove the revert-related Jenkinsfile filters on the target branch; the PR description with the before and after table.
8. **First Windows group runs (`7627e65b`, 2026-12-21).** Wall-clock time fell to 47 min (java25-wlp) and 81 min (java8-ol). Two problems showed up in the logs:
   - **Lock errors (java25).** 17 ITs failed in about 10 s with `Could not open file channel for '...\.m2\repository\.locks\...' after 5 attempts`, which kills Maven before it builds anything. The file-lock factory defaults (5 attempts, 50 ms) are too short on Windows. `MAVEN_ARGS` now also sets `aether.named.file-lock.attempts=100`, `sleepMillis=200` and `deleteLockFiles=false`. Not yet run on Windows. Check that the 10-second failures are gone.
   - **Tests that hit 9080 in groups 2-4 (cause found in run 3, `5dcddabd`).** The `DIAG env` message showed the test JVM does get `default_http_port=9280`, so the variable arrived. The tests read it with `System.getenv().getOrDefault("default_http_port", "9080")`, a lookup in the environment *map*, which is case-sensitive on Windows, where the variable is stored upper-cased (`DEFAULT_HTTP_PORT`), so the map lookup missed and used 9080. `System.getenv("name")` is case-insensitive on Windows. All 49 test classes now use `ofNullable(System.getenv("default_http_port")).orElse("9080")` (static import of `java.util.Optional.ofNullable`), and the DIAG message is removed. `jenkins/check-no-hardcoded-ports.sh` allows the new form. Not run on Windows yet.
   - **Java 17+ ITs in their own group.** The seven ITs that `it-before-java17` excludes (`compile-jsp-source-17-it`, `compile-jsp-source-17-jakarta-it`, `springboot-3-tests`, `springboot-4-tests`, `toolchain-java-warning-jvmoption-{custom-file,file,property}-it`) moved out of the numbered groups into `it-windows-java17` and `it-linux-java17`. `buildPipeline.groovy` adds that group, on the next port block, only when the Java version is 17 or newer; on Java 8 the profile has nothing to run, so no group is added. Run alone on JDK 17 on macOS: 7 of 7 passed (about 30 s the slowest).
   - **Still open from run 3.** `kernel-install-feature-test` failed in both Java 8 runs (`CWWKF1299E: ... helloWorld1`) and passed on Java 25 and Linux. On Linux, `dev-it`, `generate-features-it` and `arquillian-tests` failed (`dev-it` in `waitForCompilation`, `arquillian-tests` with `Unable to retrieve connector address for localConnector`); not yet analysed. `ear-project-it`, `assembly-it` and `basic-it` are slow and failed in some Windows runs.
   - Spring Boot is not missed on Windows java25: `springboot-3-tests`, `springboot-4-tests` and `springboot-tests` are in `it-windows-4`. The old separate `Java 17+ Integration Tests` stage no longer exists, so a job that still shows it is running an older commit.
9. **Run 4 (`9a17f8ce`) findings and fixes.**
   - **"Could not find application X in server.xml locations" is not an error.** It is an `[INFO]` line from ITs that pass. Ignore it when classifying failures.
   - **Windows path length.** `springboot-4-tests` failed in both Java 25 runs with `The filename or extension is too long` followed by `CWWKE0054E` and `CWWKM2009E`. The path to `console.log` was 247 characters, and `server.bat` was 213 (the limit for `cmd` is about 260). The cause is the group directory name (`target/it-windows-java17`). The groups now use `-w1`..`-w4` and `-j` (`target/it-w1`, `target/it-j`), which saves 12 to 16 characters. Linux names are unchanged. If a Windows workspace name grows (`...@3` suffix, long job names), this can come back.
   - **`server.bat start` returns RC 22 (2 per run, in different ITs each time).** It also happened once in the old serial Windows run, so it is not only caused by the groups. The console output does not say why. Archiving `logs/messages.log` and `console.log` as artifacts did not work (the files are overwritten or removed before Jenkins copies them), so that was removed again. Instead `liberty-maven-plugin/src/test/resources/cleanTest.bsh` (the post-build hook of every IT) prints the last 60 lines of each server `console.log` and `messages.log` into the IT's `build.log` when the IT failed, before it runs `mvnw clean`. The invoker streams a failed `build.log` to the console, so the lines show up in the Jenkins log under `*** last N lines of ...`.
   - **`arquillian-tests`:** `serverStartTimeout` is now 120 s (default 30 s) in `pom.xml` and `arquillian.xml`.
   - **Linux timeouts under load.** `BaseGenerateFeaturesTest.runProcess` waits up to 120 s for `mvn` (was 20 s + 20 s). `BaseDevTest` multiplies the timeout of `verifyLogMessageExists` and `waitForCompilation` by 3, so about 60 `verifyLogMessageExists` calls with fixed timeouts get longer limits at once. The wait ends when the message appears, so a passing test costs nothing. A check that a message must **not** appear (`assertFalse(verifyLogMessageExists(...))`) waits 3 times longer. Concurrency stays at 3 on Linux.
10. **Run 5 (`29174a9a`).** Windows: 2 to 3 groups fail per run, wall-clock time 78 to 92 min (it was 4.5 to 6 h). Linux java8-ol was still running after 92 min with `dev-it` failing in 2 of its groups (2536 s and 4219 s), so **Linux is serial again by default** (`useItGroups` is true on Linux only when `IT_PARALLEL=true`). The 3x timeouts in item 9 stay; they help the serial run too.
   - **`arquillian-tests` (all 4 Windows runs).** The server now starts (the 120 s timeout works), but the `skip-with-xml-managed` profile calls `localhost:9080` while the server listens on 9280. Its `arquillian.xml` used `${env.default_http_port:9080}`, the same case-sensitive environment lookup that broke the tests in run 3. Both `arquillian.xml` files now read `${arquillian.http.port:9080}`, and the failsafe plugin passes `testServerHttpPort` as that system property.
   - **Still open.** `kernel-install-feature-test` (Java 8, `helloWorld1` cannot be obtained, fails after 17 s in `install-feature`; it passed in every serial run and 4 of 6 earlier group runs). `SampleEAR-classifier-app` in `ear-project-it` (server "ready", then `localhost:9080` refused, in group 1; its port comes from the same `default_http_port` variable, cause not found). `server.bat start` RC 22 (`appsdirectory-notset-notconfigured-it` this time). The `toolchain-java-warning-jvmoption-*` ITs returned HTTP 500 for a JSP in one java25 run and passed in the other. The new `messages.log` and `console.log` archives should explain the RC 22 and the refused connection on the next failure.
11. **Run 6 (`1a3c0a97`, Windows only; the Linux jobs stopped at the port guard).** Windows takes 41 to 45 min per group and about 80 to 85 min in total, with 1 to 8 failing ITs per run. `arquillian-tests`, `springboot-3-tests` and `springboot-4-tests` pass on all runs, so the port-property and path-length fixes work.
   - **Port guard.** Commit `1a3c0a97` changed `arquillian.xml` to `${arquillian.http.port:9080}` without updating `check-no-hardcoded-ports.sh`, so the Linux jobs failed in `Check IT ports`. The guard now accepts that form. The guard stage runs on Linux only, so the Windows jobs were not affected.
   - **404 right after the server is ready.** `loose-config-it` (3 of 4 runs), `deploy-loose-config-it`, `assembly-with-code-it`, `toolchain-start-status-it`, `toolchain-java-warning-server-env-merge-it`, `deploy-loose-config-apps-with-toolchain-it` and `SampleEAR` fail with 404 (or `FileNotFoundException`) on the correct port, 1 to 5 s after `CWWKF0011I`. None of these set `<applications>`, so `liberty:start` does not wait for the app. Likely cause: the app finishes starting after the server reports ready, and load makes that gap longer. Not yet confirmed from `messages.log`. Fix: the 13 copies of `HttpUtils.getHttpConnection` retry for up to 60 s (was 5 s), and the 8 `HttpGet`-based `EndpointTest` / `EndpointIT` classes retry the GET for up to 60 s until they get 200 (connection errors are retried too). Passing tests are not slower, because the first answer ends the loop. The `dev-it/resources` copies are unchanged.
   - **Still open.** `server.bat start` RC 22 (5 times in 4 runs: `compile-jsp-it`, `compile-jsp-source-17-it`, `SampleEAR_NonLooseApp`, `toolchain-java-warning-server-env-merge-it`, `assembly-it-artifact`); needs the server log tail that `cleanTest.bsh` now prints. `kernel-install-feature-test` failed in all 4 runs (`prepare-multiple-features-it`, `helloWorld1` cannot be obtained, after 10 to 17 s); it passed in every serial run. It is not a timeout: it fails after 10 to 17 s with no timeout message. Likely cause (not seen directly): `prepare-multiple-features-it` and `verify-user-feature-it` both write `~/.m2/repository/test/user/test/osgi/features-bom/1.0/features-bom-1.0.pom`, and the two files differ (only the first has the `hello-esa-plugin` dependency that `helloWorld1` needs). `copy-resources` does not overwrite a destination that is newer than the source (checked locally with maven-resources-plugin 3.3.1: `overwrite=false` keeps the old file, `true` replaces it), so a file left by `verify-user-feature-it`, or by an earlier build on the shared agent, wins. Fix: `<overwrite>true</overwrite>` on the 10 copy executions that write to `~/.m2/repository/test/user/test` in `prepare-multiple-features-it`, `prepare-feature-it`, `install-usr-feature-ext-it`, `install-usr-feature-old-version` and `verify-user-feature-it`.
12. **Run 7 (`94dd8683`).** Windows java8-ol and java8-wlp passed (4 groups each, 94 to 96 min). Linux java8-ol passed serially in 1 h 57. Windows java25-wlp failed 3 groups (RC 22 twice, `loose-config-it` connection refused on 9080) and java25-ol failed in `Setup IT` (RC 22 in `test-war`).
13. **Run 8 (`3b50029d`).** All four Linux jobs passed serially: java8-ol 70 ITs in 1 h 51, java8-wlp 77 in 1 h 50, java25-ol 77 in 2 h 14, java25-wlp 84 in 2 h 27. The counts equal the effective invoker IT set computed from `help:effective-pom` (`ol` runs 7 fewer ITs than `wlp`; JDK 25 adds the 7 Java 17+ ITs to what `main` ran). Windows java8-wlp and java25-wlp passed (45 to 69 min per group). Windows java8-ol failed group 4 (`toolchain-java-warning-env-property-it`, RC 22) and java25-ol failed groups 1, 3 and 4: RC 22 in `appsdirectory-dropins-notconfigured-it`, `arquillian-tests` server stop timeout (30 s) in `@AfterSuite`, and five ITs of group 1 (`config-packagefile-multi-module-runnable-it`, `deploy-loose-config-apps-with-toolchain-it`, `ear-project-it`, `loose-config-it`, `toolchain-java-warning-server-env-merge-it`) with 404 or `FileNotFound` on **9080**, the default port, for the full 60 s retry.
   - **The server-log tails did not appear on Windows.** The Windows logs have no `run post-build script cleanTest.bsh` lines, so the invoker does not seem to run the hook there (Linux does). The pipeline therefore reads the failed ITs from the group's invoker reports (`BUILD-*.xml`, `result` other than `success` or `skipped`) and echoes the last 60 lines of their `console.log` and `messages.log` itself.
   - **No group uses 9080, 9443 or 7777 any more.** Group n (from 1) uses 9080+100n, 9443+100n and 7777+10n. If the group 1 404s were a listener on the default ports, they should stop; if they continue, the cause is elsewhere.
   - **Tried an automatic retry of the failed ITs of a group, then removed it** (see item 15).
14. **Run 9 (`4937c271`).** All four Linux jobs passed serially again, including `springboot-tests`, `springboot-3-tests` and `springboot-4-tests` on JDK 25 (the last two do not run on JDK 8) and the four `springboot-*-appsdirectory-apps-fail-*` ITs on every job. Windows java8-ol (147 min for group 1, close to the 150 min group timeout) and java25-wlp passed; java8-wlp and java25-ol failed **group 1 only**, on the shifted ports 9180/9543/7787: RC 22 in `config-packagefile-multi-module-runnable-it/deploy-app`, `toolchain-java-warning-server-env-merge-it` and `ear-project-it/SampleEAR-classifier-app`, and 404 in `ear-project-it` and `loose-config-it`. The default ports were therefore not the cause.
   - **The server-log printing did not start.** The invoker reports of a Windows group name the IT as `<it>\pom.xml` (backslash), and the parser looked for `/pom.xml`, so no failed IT was found. Fixed to accept both separators.
   - Group timeout raised from 150 to 180 min. Measured IT time per group is balanced (about 75, 76, 74 and 59 min of summed IT durations), so the spread between runs (group 1: 43 to 147 min) is machine load, not group content, and rebalancing would not help.

15. **Automatic retry removed.** The retry (`-Dinvoker.test=<failed ITs>` in the same group) failed in Jenkins with "Could not clean the cloneProjectsTo directory ... workarea\.sLock unable to be deleted": a server of the failed IT is still running on Windows and holds its files, so the invoker cannot re-clone the group directory. The pipeline now only prints the server-log tails of the failed ITs and fails the group; rerun the job to retry.16. **Run 10 (`0a302e2c`, retry still in).** Linux java8-ol and Windows java25-ol passed; Windows java8-ol, java8-wlp and java25-wlp each failed group 3 only. The server logs now print and show the cascade: in `deploy-loose-config-it` `server.bat start` returns RC 22, the server nevertheless comes up seconds later (`CWWKF0011I`, listening on 9380) and is never stopped, so the next IT of the group, `toolchain-start-status-it`, fails with `CWWKO0221E` (bind of 9380 failed). The same orphaned-server cascade probably explains the group 1 404s of run 9. The cause of the RC 22 itself is still unknown (Windows slow under load).
   - **`deploy-loose-config-it/cleanTest.bsh`** (new, untested on Windows): when the IT's `build.log` has `RC= 22`, it runs `server stop test` until it succeeds (up to 90 s; it gives up at once if the server has no `messages.log`, so it never launched). Off Windows it then runs the shared hook as before. Tested only with a fake server script and BeanShell on macOS. Whether the invoker picks a hook in the IT directory on Windows is also unverified; if the next Windows log has no "server start returned RC 22: stopping server test" line after a group 3 failure, it did not run.
