> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Crash diagnostics verification

`CrashDiagnostics` stores only internal operation labels, memory snapshots, exception class/stack locations and Android's own exit metadata in an app-private, atomically replaced journal (maximum 64 KiB). It never reads a recording or transcript. Exceptions are recorded without messages to avoid copying entered text or paths. The Java uncaught handler delegates to Android's previous handler; it cannot catch native signals or low-memory kills.

Call `initialize()`, `begin(...)`, `stage(...)`, `handled(...)`, and `finish(...)` on the serial worker. A `stage(...)` checkpoint is persisted synchronously before it returns so it can be called immediately before native session construction or inference. Both report getters only return cached strings. Recording methods are best effort and suppress diagnostic failures so they do not replace the original handled error with another crash.

`initialize()` reads the app's `ActivityManager.getHistoricalProcessExitReasons(...)` records, including records from version 0.1.0 that had no journal. It reports exact reason/status/signal, timestamp, description, last sampled PSS/RSS and low-memory reporting support. SIGKILL alone is not interpreted as proven low-memory termination. Update/user-requested exits are displayed in the detailed history but are not relabeled as native crashes. Android may retain no record, and sampled PSS/RSS are not peak values. This code uses API30+ history and API31+ SoC fields; the app minimum is API31.

## Host interpretation and privacy checks

Requires JDK17+ and SDK36's android.jar. The framework JAR supplies signatures; the checks only execute platform-independent classifier and string routines.

```sh
mkdir -p build/diagnostics-host-tests
javac --release 17 -encoding UTF-8 \
  -cp "$VOICELAB_ANDROID_JAR" -d build/diagnostics-host-tests \
  app/src/main/java/kr/happycall/voicelab/CrashDiagnostics.java \
  tests/CrashDiagnosticsChecks.java
java -cp "build/diagnostics-host-tests:$VOICELAB_ANDROID_JAR" \
  kr.happycall.voicelab.CrashDiagnosticsChecks
```

Expected result: `PASS 16 diagnostic interpretation/privacy checks`. Checks cover explicit LMK versus SIGKILL/native SIGILL distinction, ignoring update/user-requested records as crash warnings, preserving unknown future reason codes, excluding direct/nested exception messages while retaining stack locations, and keeping the optional Android process-state summary within 128 valid UTF-8 bytes.

Actual Android exit-history retrieval, private-file journaling on device and reboot/relaunch behavior require handset testing. No actual user device logs were available when the fix was built; this feature does not itself confirm the cause of the reported S26 termination.

## Primary documentation

- https://developer.android.com/reference/android/app/ApplicationExitInfo
- https://developer.android.com/reference/android/app/ActivityManager#getHistoricalProcessExitReasons(java.lang.String,int,int)
- https://developer.android.com/reference/android/app/ActivityManager#setProcessStateSummary(byte[])
