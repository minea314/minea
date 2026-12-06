# HappyCall Local — on-device follow-up conversation prototype

**Android prototype · recovered source version 0.2.2 · Kotlin · Android 12+ / ARM64**

HappyCall Local is a phone-based practice environment for repair follow-up conversations. A local language model proposes a short reply and a dialogue action; app-side policy checks control the conversation and an operator handoff simulation.

**한국어:** 수리 후 사용 상태를 확인하는 대화를 휴대폰 안에서 연습하는 Android 앱입니다. 로컬 AI 답변, 기기 내 음성 인식·TTS, 최대 두 번의 추가 확인, 고객 발언 요약과 모의 이어받기를 구현했습니다. 실제 전화 발신이나 SIM 통화 음성 연결 앱은 아닙니다.

## What is implemented

- Import an external LiteRT-LM model file, check its SHA-256, and load it on the device. The source targets Gemma 4 E2B through LiteRT-LM Android 0.19.1. Model weights are not committed.
- Choose GPU or CPU execution. A GPU loading error is surfaced; changing to CPU is an explicit setting.
- Use typed input or Android's explicit on-device speech recognizer. Read replies using an installed offline Korean TTS voice, when the device supplies these services.
- Generate constrained JSON containing a reply and an action: `ask_status`, `clarify`, `handoff`, or `end`. App-side validation checks the result and stage transitions.
- Limit additional clarification to two questions. After the second answer, or an earlier handoff request, pause automatic replies and display the customer's original statements with an optional model-generated summary.
- Keep operator summaries separate from spoken customer replies. If summarization fails or is rejected, preserve the original statements as the fallback.
- Support cancellation, dialogue reset, raw-model diagnostics, and an explicit user-initiated export of the current conversation/diagnostic record.

## Scope and limitations

The operator handoff changes the prototype's internal state. It does not transfer a telephone call. This version does not dial numbers, read contacts, capture or inject SIM call audio, continuously detect speech interruptions, or clone a voice. Voice Lab Local is a separate experiment and is not integrated here.

The manifest requests microphone access but no Internet, calling, or contacts permission. A user can open the model page in an external browser and import the downloaded file. Device speech-service availability and behavior still require verification on the target phone. Current conversation state is held in memory and is not restored after process death.

JSON validity does not guarantee correct interpretation of a customer's meaning. Korean conversation quality, negation handling, model summaries, latency, memory, heat, and battery use remain areas for real-device evaluation.

## My contribution and AI assistance

I translated a practical follow-up workflow into app requirements, designed the conversation and operator controls, tested prototypes, and supplied feedback that guided iterations. Coding and debugging were AI-assisted. The language model, LiteRT-LM runtime, and Android speech services are external components, not models or runtimes I trained or authored.

Earlier user feedback and simulation logs document prototype iteration. They do not establish production readiness or verify actual telephone integration, which is absent from this version.

## Build

Use Android SDK platform 36, Build Tools 36.0.0, and JDK 21 as in the archived development setup. The project pins Gradle 8.13, Android Gradle Plugin 8.13.2, Kotlin 2.4.0, and D8/R8 9.5.33. The Java/Kotlin bytecode target is 17.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Output: `app/build/outputs/apk/debug/app-debug.apk`. Set `ANDROID_HOME` or an untracked `local.properties` with `sdk.dir`. The first build requires access to the configured dependency repositories.

The original custom development signing configuration and its key have been removed. Debug builds use the normal Android-generated local debug identity; release builds need your own signing setup. A newly signed APK may not install over the original test APK. Removing the old app also removes its imported model and settings.

To run the prototype, obtain the model linked by the app, import it, load the AI, check available offline Korean speech services, and begin a practice conversation. The source's [model page](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) and pinned identity are documented in `ModelStore.kt`; availability and usage terms are external prerequisites.

## Evidence and verification status

The original `RELEASE.json` and [archived Korean README](docs/original-README.md) record an earlier APK build and 53 unit tests. Those records are explicitly labeled **historical**, including the original APK/signing hashes. They are not a fresh test result for this repository import. The original notes also state that the 0.2.2 handoff popup and model summary were not tested on a physical device.

This import reviewed source/build configuration and packaged file types, parsed JSON/XML, and removed custom signing dependencies. **No Android build, unit test suite, model inference, or device test was rerun:** this environment has no Android SDK, Java compiler, or Kotlin compiler.

Existing unit tests cover dialogue policy, conversation history, question limits, and summary validation using synthetic inputs. They are under `app/src/test/java/kr/happycall/local/` and can be run with the Gradle command above once the development environment is available.

## Source map

| File | Responsibility |
|---|---|
| `MainActivity.kt` | Native UI, model preparation, session controls, handoff UI, and diagnostics |
| `LocalBrain.kt` | Serialized LiteRT-LM inference, constrained output, cancellation, and resource lifecycle |
| `DialoguePolicy.kt` | Dialogue instructions, action/stage validation, and control requests |
| `ConversationSession.kt` | Displayed conversation versus completed model history |
| `HandoffTracker.kt` / `HandoffSummary.kt` | Question limit, customer statements, and operator summary checks |
| `OfflineVoice.kt` | On-device recognition, offline Korean TTS, and audio focus |
| `ModelStore.kt` | Model import, free-space checks, integrity verification, and replacement |

No model weights, customer conversation exports, personal recordings, API credentials, or signing keys are included. Phone-like values in unit tests are synthetic metadata used to test parser behavior.

References: [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM), [Android SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer), [Android TTS Voice](https://developer.android.com/reference/android/speech/tts/Voice).
