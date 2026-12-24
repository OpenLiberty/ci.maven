# Integration tests: how they are split and how to run them

The integration tests (ITs) are Maven invoker projects in `liberty-maven-plugin/src/it`. Each directory is one IT: the
invoker clones it, runs the goals in its `invoker.properties` (default `install`), and the `cleanTest.bsh` hook runs
afterwards. A full run starts and stops a very large number of Liberty servers, so it takes hours.

This page describes how the Jenkins pipeline runs the ITs and how to run the same ITs, completely or in part, on your
own Windows, Linux or macOS machine.

## 1. Overview

| | Linux | Windows |
|---|---|---|
| How the ITs run in Jenkins | One serial run: `./mvnw verify -Ponline-its` | Four parallel groups, plus one more group for the Java 17+ ITs when the JDK is 17 or newer |
| Typical time | about 1 h 50 (JDK 8) to 2 h 30 (JDK 25) | about 1 h to 1 h 45; the slowest group sets the time |
| Why | The agent is a fresh pod, and parallel groups made `dev-it` and `generate-features-it` time out under load | The serial run took 5 to 6 hours and hit the pipeline timeout |

The Jenkinsfiles (`jenkins/Jenkinsfile.<linux|windows>.<java8|java25>.<ol|wlp>`) all call `jenkins/buildPipeline.groovy`,
which runs the stages below. The steps are in `jenkins/pipeline/`: `common.groovy` (GitHub status, Artifactory, Maven),
`toolchains.groovy`, `integrationTests.groovy` (groups, ports, running, failure logs) and `reporting.groovy`
(test reports, archive, final status). The pipeline stages are:

1. Install `ci.ant` and `ci.common`.
2. Windows only: run `jenkins/preflight-windows.ps1` (section 6).
3. Linux: `./mvnw -V verify -Ponline-its ...`, one run, and nothing else.
4. Windows: **Build Plugin** (`install -Dinvoker.skip=true`), **Setup IT** (once), then the **groups**, all at the same time.
   Every group is its own `invoker:run` with its own clone directory, reports and port block. A failed group does not
   stop the others; the build fails at the end and names the failed groups. For each failed IT the pipeline prints the
   last 60 lines of its `console.log` and `messages.log`.

A Linux job that has the environment variable `IT_PARALLEL=true` runs the Linux groups the same way as Windows;
`IT_CONCURRENCY=<n>` limits how many groups run at the same time (default: all on Windows, 3 on Linux).

### Which ITs run

The set of ITs is the same as before the split. It depends on the runtime and the JDK:

| JDK | `-Druntime=ol` | `-Druntime=wlp` |
|---|---|---|
| 8 or 11 | 70 | 77 |
| 17 or newer | 77 | 84 |

The seven ITs that need Java 17 or newer (`compile-jsp-source-17-it`, `compile-jsp-source-17-jakarta-it`,
`springboot-3-tests`, `springboot-4-tests` and the three `toolchain-java-warning-jvmoption-*-it`) are excluded by the
`it-before-java17` profile, which activates on a JDK below 17. The `ol-its` and `wlp-its` profiles (selected by
`-Druntime`) and, on Windows, `windows-ol-its` and `windows-wlp-its` exclude the ITs that do not apply.

## 2. The split

The groups are Maven profiles in `liberty-maven-plugin/pom.xml`. Each lists its ITs in `<pomIncludes>`, sets
`it.group` (the suffix of its output directories) and sets `it.setup.include=none`, so the setup IT does not run
again in every group. The profile names are only labels: `it-windows-*` and `it-linux-*` can be used on any OS.

| Profile | ITs | `it.group` | Used by |
|---|---|---|---|
| `it-windows-1` | 20 | `-w1` | Windows |
| `it-windows-2` | 18 | `-w2` | Windows |
| `it-windows-3` | 17 | `-w3` | Windows |
| `it-windows-4` | 17 | `-w4` | Windows |
| `it-windows-java17` | 7 | `-j` | Windows, JDK 17 or newer |
| `it-linux-1` .. `it-linux-6` | 10 to 15 each | `-linux-1` .. `-linux-6` | Linux with `IT_PARALLEL=true` |
| `it-linux-java17` | 7 | `-linux-java17` | the same, JDK 17 or newer |

The groups were balanced on the measured duration of each IT (about 75 minutes of IT time per Windows group, 59 for
group 4 and 32 for the Java 17 group). The longest ITs are `kernel-install-feature-test`, `ear-project-it`,
`arquillian-tests`, `deploy-loose-config-*`, `springboot-*-tests` and `dev-it`. When you add an IT, add it to one
group of each platform. The authoritative list is always the `<pomIncludes>` of the profiles.

Each group runs in `liberty-maven-plugin/target/it<it.group>` (for example `target/it-w1`). Keep that directory
exactly one level under `target/`: `test-parent/pom.xml` and `cleanTest.bsh` use `../../../..` relative paths. The names
are short on purpose, because Windows rejects paths longer than about 260 characters.

## 3. Ports

Groups run side by side, so each one has its own block of ports. Group k (counting from 1) uses:

| | http | https | debug |
|---|---|---|---|
| formula | 9080 + 100k | 9443 + 100k | 7777 + 10k |
| group 1 | 9180 | 9543 | 7787 |
| group 2 | 9280 | 9643 | 7797 |
| group 3 | 9380 | 9743 | 7807 |
| group 4 | 9480 | 9843 | 7817 |
| group 5 (Windows Java 17 group) | 9580 | 9943 | 7827 |
| group 7 (Linux Java 17 group) | 9780 | 10143 | 7847 |

No group uses 9080, 9443 or 7777, which remain the defaults for a standalone run of one IT. The values are passed with
`-Dit.http.port`, `-Dit.https.port` and `-Dit.debug.port` (defaults 9080, 9443, 7777) and reach the ITs as the
environment variables `default_http_port`, `default_https_port` and `default_debug_port`, plus the Maven properties
`http.port`, `https.port` and `testServerHttpPort`.

### Rules for writing an IT

Nothing checks these automatically, so a new IT that breaks them only fails when groups run in parallel.

- Never hard-code 9080, 9443 or 7777 in an IT (`server.xml`, `bootstrap.properties`, `pom.xml`, Java tests).
- In `server.xml`, use `${default.http.port}` and `${default.https.port}`; Liberty reads the environment variables
  `default_http_port` and `default_https_port` as those variables.
- In Java tests, read the port with
  `import static java.util.Optional.ofNullable;` and `ofNullable(System.getenv("default_http_port")).orElse("9080")`.
  Do not use `System.getenv().getOrDefault(...)`: on Windows the environment map is case-sensitive for that call and the
  value is not found.
- For Arquillian, use `${arquillian.http.port:9080}` in `arquillian.xml`; the failsafe plugin passes `testServerHttpPort`
  as that system property.
- When a test calls a page of a freshly started server, retry for up to a minute. On a loaded Windows machine the server
  can report ready before the application answers (a 404 for a while).
- If an IT shares files in `~/.m2` with another one (the `kernel-install-feature-test` ITs write
  `test/user/test/features-bom-1.0.pom`), configure `<overwrite>true</overwrite>` on `copy-resources`, or the second IT
  keeps the first one's file.

## 4. Running the ITs locally

### Prerequisites

- JDK 8 or newer; use JDK 17 or newer to include the Java 17+ ITs. `JAVA_HOME` must point to the JDK.
- Git, and a lot of disk space and time. Close other Liberty servers so the ports in section 3 are free.
- `ci.ant` and `ci.common` installed into your local Maven repository (the plugin depends on `ci.common`
  `2.0.0-SNAPSHOT`):

  ```
  git clone https://github.com/OpenLiberty/ci.ant.git
  git clone https://github.com/OpenLiberty/ci.common.git
  ./mvnw -f ci.ant install -DskipTests
  ./mvnw -f ci.common install -DskipTests
  ```

  (Use `.\mvnw.cmd` on Windows; the Maven wrapper is in the root of this repository.)
- On Windows, check out ci.maven into a **short path**, for example `C:\w\ci.maven`. The path of a deep IT file inside
  `target\it-w1\<it>\target\liberty\...` can otherwise pass the 260 character limit (error "filename or extension is too
  long"), unless long paths are enabled in Windows and Git.

In the commands below, `RT` is the runtime, `ol` or `wlp`, and `VER` is the runtime version (the pipeline uses the
`runtimeVersion` of `jenkins/ci-config.yaml`). Replace them, or define shell variables.

### 4.1 Everything, one after the other (what Linux Jenkins runs)

Linux and macOS:

```
./mvnw -V verify -Ponline-its -Dinvoker.streamLogsOnFailures=true -Druntime=RT -DruntimeVersion=VER
```

Windows:

```
.\mvnw.cmd -V verify -Ponline-its -Dinvoker.streamLogsOnFailures=true -Druntime=RT -DruntimeVersion=VER
```

This builds the plugin, runs the unit tests, runs the setup IT and then all ITs that apply to your JDK and runtime
(section 1). Expect two hours or more on Linux and many more on Windows. To use an existing Liberty install instead of
downloading one, use `-Poffline-its -DlibertyInstallDir=<dir>`.

### 4.2 Everything, split into groups (what Windows Jenkins runs)

Build and install once, then run the setup IT once, then run the groups. Windows (from a `cmd` prompt):

```
.\mvnw.cmd -V install -Ponline-its -Druntime=RT -DruntimeVersion=VER -Dinvoker.skip=true
.\mvnw.cmd -V invoker:run -pl liberty-maven-plugin -Ponline-its -Druntime=RT -DruntimeVersion=VER -Dinvoker.test=setup -Dit.group=-setup
.\mvnw.cmd -V invoker:run -pl liberty-maven-plugin -Ponline-its -Druntime=RT -DruntimeVersion=VER -Pit-windows-1 -Dit.http.port=9180 -Dit.https.port=9543 -Dit.debug.port=7787
```

Repeat the last command for `it-windows-2` (9280, 9643, 7797), `it-windows-3` (9380, 9743, 7807), `it-windows-4`
(9480, 9843, 7817) and, on JDK 17 or newer, `it-windows-java17` (9580, 9943, 7827). Use one terminal per group to run
them at the same time, or run them one after the other (the ports then do not matter, but keep them different from a
server you have running).

When groups run at the same time, give every Maven process the same file-lock settings for the shared `~/.m2`, as the
pipeline does (otherwise Windows fails with "Could not open file channel"). In `cmd`:

```
set MAVEN_ARGS=-Daether.syncContext.named.factory=file-lock -Daether.syncContext.named.nameMapper=file-gav -Daether.named.file-lock.attempts=100 -Daether.named.file-lock.sleepMillis=200 -Daether.named.file-lock.deleteLockFiles=false
```

Linux or macOS, all groups at the same time (the Linux groups; the pipeline's `IT_PARALLEL=true` mode). Do this on a
machine with plenty of CPU: three groups at once made `dev-it` and `generate-features-it` time out on the Linux CI pods:

```
export MAVEN_ARGS="-Daether.syncContext.named.factory=file-lock -Daether.syncContext.named.nameMapper=file-gav -Daether.named.file-lock.attempts=100 -Daether.named.file-lock.sleepMillis=200 -Daether.named.file-lock.deleteLockFiles=false"
COMMON="-Ponline-its -Dinvoker.streamLogsOnFailures=true -Druntime=RT -DruntimeVersion=VER"
./mvnw -V install $COMMON -Dinvoker.skip=true
./mvnw -V invoker:run -pl liberty-maven-plugin $COMMON -Dinvoker.test=setup -Dit.group=-setup
for k in 1 2 3 4 5 6; do
  ./mvnw -V invoker:run -pl liberty-maven-plugin $COMMON -Pit-linux-$k \
    -Dit.http.port=$((9080 + 100 * k)) -Dit.https.port=$((9443 + 100 * k)) -Dit.debug.port=$((7777 + 10 * k)) \
    > group-$k.log 2>&1 &
done
wait
```

Add `-Pit-linux-java17` with the ports of group 7 (9780, 10143, 7847) on JDK 17 or newer. To run one group at a time, remove
the trailing `&` and the `wait`.

### 4.3 Part of the ITs

| Goal | Command (add `-Ponline-its -Druntime=RT -DruntimeVersion=VER`) |
|---|---|
| One IT | `./mvnw -V verify -Dinvoker.test=loose-config-it` |
| Several ITs | `./mvnw -V verify -Dinvoker.test=loose-config-it,deploy-loose-config-it` |
| Only the Java 17+ ITs (JDK 17 or newer) | `./mvnw -V verify -Dinvoker.test="*setup*,*springboot-3-*,*springboot-4-*,*compile-jsp-source-17-*,*toolchain-java-warning-jvmoption*"` |
| Only some `dev-it` classes | `-Ddev.it.classes=<class names, comma separated>` |

`-Dinvoker.test` replaces the include list, so keep `*setup*` in it when the setup IT has not run yet on this machine
(it installs shared artifacts into `~/.m2` and downloads the runtime).

### 4.4 Where to look

- Per IT: `liberty-maven-plugin/target/it<group>/<it>/build.log` (a failed IT's log is also printed to the console with
  `-Dinvoker.streamLogsOnFailures=true`).
- Per group: `liberty-maven-plugin/target/invoker-reports<group>/BUILD-<it>.xml`; `result` is `success`, `skipped`, or a
  failure.
- Server logs: `liberty-maven-plugin/target/it<group>/<it>/**/servers/<server>/logs/messages.log` and `console.log`.

## 5. Troubleshooting

| Symptom | Likely cause |
|---|---|
| `server.bat start` fails with `RC= 22` | The launcher stopped waiting for the server, which can still come up a few seconds later. It then keeps its port, and the next IT of the group fails with `CWWKO0221E` (bind failed) or a 404 from the wrong server. `deploy-loose-config-it/cleanTest.bsh` stops such a server; other ITs do not. Stop the leftover Liberty processes (section 6) and run the group again. |
| 404 or `FileNotFoundException` on a port of the group | A server of an earlier IT is still running on that port; see the line above. |
| "filename or extension is too long", or paths over 260 characters | The checkout path is too long (section 4, Windows). |
| "Could not open file channel" in concurrent Maven runs | Set the `MAVEN_ARGS` file-lock options (section 4.2). |
| "Could not clean the cloneProjectsTo directory ... unable to be deleted" | A Liberty server of that group is still running. Stop it, then run the group again. |
| `dev-it` or `generate-features-it` time out | The machine is too loaded. Run fewer groups at the same time. |
| A group stays red on a retry | Read the server log tails; they are printed after a failed group. |

## 6. Stray servers and the Windows pre-flight

Jenkins Linux pods are new for every build, so their ports are free. The Windows agents are shared and long-lived: a
server that an earlier job left running holds a port and shows up later as a bind failure or a 404.
`jenkins/preflight-windows.ps1` runs first on Windows. It stops the Liberty servers whose command line points into a
`target\it*` directory (never the Jenkins agent or other jobs' Java processes) and fails the build if one of the group
ports is still in use. You can run it yourself before a local run:

```
powershell -NoProfile -ExecutionPolicy RemoteSigned -File jenkins\preflight-windows.ps1 -Ports "9180,9543,7787,9280,9643,7797"
```

The pipeline passes the ports of every group it is going to run; without `-Ports` it checks 9080, 9443 and 7777.

On Linux or macOS, find leftovers with `ps -ef | grep ws-server.jar` and `lsof -i :9180`.
