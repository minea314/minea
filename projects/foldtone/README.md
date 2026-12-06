# FoldTone 1.5.1

A native Android instrument that turns a foldable phone's hinge angle into notes and sideways tilt into pitch bend. A character opens its mouth as the device unfolds. Sound is synthesized in Java rather than played from instrument recordings.

**한국어:** 폴더블 휴대폰을 접고 펼치며 연주하는 악기 앱입니다. 사용자가 아이디어·조작 방식·요구사항을 정하고 실제 기기 피드백으로 개선했으며, 구현과 디버깅에는 AI의 도움을 사용했습니다. 자세한 사용법과 개발 당시의 기록은 [한국어 안내](README_KO.md)에 있습니다.

## What the source implements

| Area | Implementation |
| --- | --- |
| Angle input | Standard Android hinge-angle sensor, a Shizuku UserService for supported Samsung angle-log formats, and a manual touch mode. |
| Music | Chromatic, other quantized scales and continuous pitch; configurable 0–150 ms note glide; independent tilt-based pitch bend. |
| Performance view | Native Canvas character animation driven by physical fold angle; double-tap or Back ends performance. |
| Secondary display | Runtime capability detection for Jetpack WindowManager `PRESENT`, with a public Android `Presentation` fallback; no guaranteed cover-screen compatibility. |
| Orientation | Requests upright or reverse portrait only, with a 250 ms stable-posture threshold and respect for the user's auto-rotate setting. |
| Startup | Optional prompt to unfold when a real sensor reports a nearly closed device. |

Core code: [ControlModel](app/src/main/java/com/minelab/foldtone/ControlModel.java), [SynthCore](app/src/main/java/com/minelab/foldtone/SynthCore.java), [ShizukuAngleReader](app/src/main/java/com/minelab/foldtone/ShizukuAngleReader.java), [CoverDisplayController](app/src/main/java/com/minelab/foldtone/CoverDisplayController.java), and [PortraitRotationPolicy](app/src/main/java/com/minelab/foldtone/PortraitRotationPolicy.java).

## Status and evidence

This is a personal prototype recovered from the original **1.5.1 source archive**. The owner previously reported working Shizuku angle input and playback in versions 1.3/1.4. That report does **not** establish that the newer simultaneous cover display, startup prompt, or 1.5.1 orientation behavior has been tested on a physical device.

The source includes pure-Java checks for control mapping, synthesis, pitch glide, angle parsing, character motion, input state, startup prompting and orientation policy. Historical results are retained in the Korean guide. The portfolio import preserves those results as historical records rather than claiming a new Android build or device test.

During this import, all four Python build/test scripts were parsed and all 58 bundled dependency hashes matched their recorded SHA-256 values. The Java check runner was invoked but stopped because `javac` was unavailable and no Eclipse compiler JAR was supplied. A new APK build was not performed.

## Try or build

Runtime: **Android 11 / API 30 or newer**. Fine-grained Shizuku angle input depends on the device/firmware exposing a supported log format. Install and start [Shizuku](https://shizuku.rikka.app/guide/setup/), grant FoldTone access, then connect in the app. Manual touch mode is available without a hinge sensor.

### Android Studio / Gradle

Open this directory in Android Studio with **JDK 17, Android SDK 35, Gradle 8.11.1 and AGP 8.9.2**. The archive contains Gradle project files but does not include a Gradle wrapper. With a compatible Gradle installation:

```bash
gradle :app:assembleDebug
```

This path downloads declared dependencies from Google Maven/Maven Central. The standard debug build uses a local Android debug key; no original signing key is included.

### Direct build with installed SDK tools

The alternative Python script uses the pinned dependency archives under `third_party/` and does not download dependencies. It requires Java, `keytool`, Python 3, Android build-tools 35.0.0, `android-35/android.jar` and an Eclipse compiler JAR:

```bash
python3 build_apk.py \
  --tools /absolute/path/android-sdk/build-tools/35.0.0 \
  --android-jar /absolute/path/android-sdk/platforms/android-35/android.jar \
  --ecj /absolute/path/ecj.jar
```

Output: `build/FoldTone-1.5.1.apk` and `build/build-verification.json`. By default, generated signing material is stored outside the repository at `~/.local/share/foldtone/signing`; override it with `--signing-dir` or `FOLDTONE_SIGNING_DIR`. A new key cannot install an update over an APK signed with the original private key.

Run the existing host checks with a JDK:

```bash
python3 tests/run_checks.py
# Or, when java is available but javac is not:
python3 tests/run_checks.py --ecj /absolute/path/ecj.jar
```

## Limits and data handling

Hinge precision, event frequency, physical audio latency and cover-screen availability vary by hardware and firmware. A visible secondary-screen preview is not evidence that the hardware supports simultaneous displays. Source checks do not replace Android lifecycle, Shizuku permission, or real-device audio testing.

The app manifest does not request Internet access or `READ_LOGS`. The user-approved Shizuku service reads fixed angle-related log formats and passes parsed values to the app. Settings stay in app storage; diagnostics are copied only through the app's explicit copy action.

The owner's contribution is the concept, interaction requirements, device testing and iteration feedback; coding and debugging were AI-assisted. The character image was created for this project with OpenAI image generation. This repository does not claim affiliation with a commercial instrument manufacturer.

Third-party dependencies and their notices are preserved under [third_party/shizuku](third_party/shizuku/) and [third_party/window](third_party/window/), with an [in-app license notice](app/src/main/assets/open_source_licenses.txt). Those upstream licenses apply to their respective components; this import does not add a new license for the original project code.
