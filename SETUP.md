# Setup for PIT on Crosstune in a Claude cloud sandbox

Measured on 2026-11-30 in a Claude cloud sandbox: Ubuntu 24.04 x86-64, root, 4 cores, a 15.7 GB memory limit (one cgroup for every process of the session), full network through the sandbox proxy. Branch `mutants/logic`, made from `origin/t3/fix-missed-mutants` at 2f5b9ae.

## Short version

1. Install JDK 25 and the Android SDK (about 30 s in all).
2. Source the environment file.
3. Run one unit test class to fill the Gradle caches (about 6 min the first time).
4. Run PIT with `-PmutateTests=` set to the test classes that cover your file. A run without `-PmutateTests` ran out of memory here (see problem 1).

## Commands

1. JDK 25 (Temurin, the same major version as CI's `setup-java` with temurin 25). Time: 6 s.

   ```bash
   mkdir -p /opt/jdk /opt/android-sdk/cmdline-tools
   curl -sSfL -o /tmp/jdk.tar.gz "https://api.adoptium.net/v3/binary/latest/25/ga/linux/x64/jdk/hotspot/normal/eclipse"
   tar xzf /tmp/jdk.tar.gz -C /opt/jdk
   ls /opt/jdk    # jdk-25.0.5.1+2 on 2026-11-30
   ```

2. Android command-line tools. Time: 8 s. The build number in the file name comes from `https://dl.google.com/android/repository/repository2-3.xml` (`grep -o 'commandlinetools-linux-[0-9]*_latest.zip'`).

   ```bash
   curl -sSfL -o /tmp/clt.zip https://dl.google.com/android/repository/commandlinetools-linux-16111833_latest.zip
   unzip -q /tmp/clt.zip -d /opt/android-sdk/cmdline-tools
   mv /opt/android-sdk/cmdline-tools/cmdline-tools /opt/android-sdk/cmdline-tools/latest
   ```

3. SDK packages. Time: 11 s. AGP installs build-tools 36.0.0 by itself during the first build (a few seconds).

   ```bash
   export JAVA_HOME=/opt/jdk/jdk-25.0.5.1+2 PATH=/opt/jdk/jdk-25.0.5.1+2/bin:$PATH
   yes | /opt/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=/opt/android-sdk --licenses >/dev/null
   /opt/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=/opt/android-sdk "platforms;android-37.2" "build-tools;37.0.0" "platform-tools"
   ```

4. Environment file. Source it in every shell that runs Gradle.

   ```bash
   cat > env.sh <<'EOF'
   export JAVA_HOME=/opt/jdk/jdk-25.0.5.1+2
   export PATH=$JAVA_HOME/bin:$PATH
   export ANDROID_HOME=/opt/android-sdk
   export CROSSTUNE_MAVEN_MIRROR=true
   EOF
   . ./env.sh
   ```

5. First build and one test class. Time: 6 min (Gradle 9.9.2 download, about 2.7 GB of dependencies into `~/.gradle`, compile). Result: BUILD SUCCESSFUL, `app/build/test-results/testDebugUnitTest/TEST-com.astrovm.crosstune.BorrowedTimingsTest.xml`.

   ```bash
   ./gradlew :app:testDebugUnitTest --tests '*BorrowedTimingsTest*'
   ```

6. PIT on a file's lines, with the CI task and options. The lines file holds one `com/astrovm/crosstune/NAME.kt:LINE` per line. Use an absolute path.

   ```bash
   ./gradlew --stop    # free the 4 GB the test build left in the daemon
   ./gradlew --build-cache --configuration-cache :app:pitestDebug \
     -PmutateLines=/abs/path/lines.txt \
     -PmutateTests=com.astrovm.crosstune.BorrowedTimingsTest,com.astrovm.crosstune.ParserPropertiesTest,com.astrovm.crosstune.LyricsFinderTest
   ```

   Result in `app/build/reports/pitest/debug/mutations.xml`. Measured for 60 lines of `BorrowedTimings.kt` and 3 test classes: 92 s in all (PIT itself 61 s), 102 mutants, peak memory used in the sandbox about 2.5 GB.

## Problems and fixes

1. PIT without `-PmutateTests` was killed for lack of memory.
   1. Symptom: after 16 min 51 s, `Task :app:pitestDebug FAILED`, `Process 'command '/opt/jdk/.../bin/java'' finished with non-zero exit value 1`, a stack in `DefaultCoverageGenerator.gatherCoverageData`. `dmesg` shows `Memory cgroup out of memory: Killed process ... (java) ... anon-rss:6484360kB`.
   2. Cause: the coverage phase runs all 4738 test classes in one minion. Its heap is `-Xmx3g`, but its resident memory grew to 6.4 GB (Robolectric runtimes, code cache, classes). The Gradle daemon held 4 GB from the earlier test build, and the PIT main process held 3 GB. Together they passed the 15.7 GB limit at 14.4 GB used plus the rest of the sandbox.
   3. Fix: give `-PmutateTests=` the test classes that reach your file (find them with `grep -rl NAME app/src/test/java`). Also run `./gradlew --stop` before PIT. With fewer tests, a mutant can only survive more, never be killed more. So a narrowed run that kills a mutant is valid proof. A mutant that survives or has no coverage in a narrowed run needs a check with more test classes before you call it a gap.
2. `/usr/bin/time` is not installed. Time steps with `start=$(date +%s)` and `$(( $(date +%s) - start ))`, or with bash's `time`.
3. A foreground `sleep 60` is blocked by the sandbox harness. Wait with `timeout 580 bash -c "until grep -q PATTERN LOG; do sleep 10; done"`, or run Gradle as a background task.
4. `sdkmanager --list | grep "platforms;android-37"` prints nothing: the list puts packages as `platforms/android-37.2`. Use `grep -E "^  (platforms|build-tools)/"`.
5. Nothing more was needed for the network. `JAVA_TOOL_OPTIONS` in the sandbox already sets the proxy and the trust store for every JVM. The build says `third_party/projectm is missing` without the submodule. That is fine for unit tests and PIT. No NDK is needed.

## Notes

1. Do not edit the tree while a Gradle build runs: PIT reads the classes and sources during the run. Draft edits in a separate `git worktree` and copy them in between runs.
2. Run one PIT at a time. The task uses 2 threads, each with its own minion of 3 GB heap.
