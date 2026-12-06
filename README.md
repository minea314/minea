# Minea314 — Android Builder Portfolio

Three Android prototypes built around practical ideas: playing music with a foldable phone, exploring reference-voice speech synthesis, and practicing service follow-up conversations with on-device AI.

I define the use cases, interaction requirements and product behavior, test prototypes on my devices, and use that feedback to guide improvements. Coding and debugging are **AI-assisted**. The projects use existing platform APIs and third-party models and libraries; those components are credited in each project.

**GitHub profile:** [minea314](https://github.com/minea314)

**한국어:** 폴더블 악기, 본인 목소리 기반 음성 합성, 로컬 AI 대화 실험 앱을 모은 포트폴리오입니다. 아이디어·요구사항·조작 방식을 구체화하고 실제 기기 피드백으로 개선했으며, 코드 구현과 디버깅에는 AI의 도움을 사용했습니다. 각 프로젝트의 원본 소스와 기능·제약·기존 검증 범위를 함께 정리했습니다.

## Projects

| Project | Source version | Main idea | Implementation |
| --- | --- | --- | --- |
| [FoldTone](projects/foldtone/) | 1.5.1 | Use a phone's fold angle as a musical input | Native Java, hinge sensors, Shizuku, audio synthesis and Canvas animation |
| [Voice Lab Local](projects/voice-lab-local/) | 0.1.4 | Generate speech from a short reference recording | Native Java, M5-TTS ONNX inference and waveform controls |
| [HappyCall Local](projects/happycall-local/) | 0.2.2 | Practice follow-up dialogue with local AI and an operator handoff simulation | Kotlin, LiteRT-LM, app-side dialogue policy and Android offline speech services |

### FoldTone — a foldable-phone instrument

Folding selects notes, sideways tilt bends pitch, and an animated character opens its mouth with the hinge angle. The source supports chromatic and continuous pitch, configurable note glide, a manual touch mode, portrait orientation control and capability-dependent secondary-display output.

The owner previously confirmed working Shizuku angle input and playback in earlier 1.3/1.4 versions. The newer cover-display and orientation paths are implemented, with their real-device verification limits stated in the project guide. Sensor detail and simultaneous display support depend on the phone and firmware.

[Source and setup](projects/foldtone/README.md) · [Korean development guide](projects/foldtone/README_KO.md) · [Existing host checks](projects/foldtone/tests/)

### Voice Lab Local — reference-voice speech synthesis

This experiment registers a short recording and transcript, then synthesizes new Korean speech on the phone after downloading external model files. It includes voice profiles, audio export, speed and pitch controls, and experimental end-of-utterance adjustment. Named mood presets combine waveform-control settings.

Earlier device feedback confirmed successful synthesis. Registration extracts reference audio codes; it does not retrain the model. The prototype generates an utterance before playback, and latency, similarity and memory use depend on the target device. The model weights and the user's recordings are separate from the source tree.

[Source and setup](projects/voice-lab-local/README.md) · [Existing host checks](projects/voice-lab-local/tests/) · [Third-party notices](projects/voice-lab-local/app/src/main/assets/licenses/)

### HappyCall Local — on-device conversation practice

HappyCall Local explores repair follow-up dialogue using an imported language model. App-side rules validate response actions, limit clarification questions and prepare an operator-facing summary with the original statements as a fallback. Typed input and supported on-device Korean speech services provide the interaction.

The operator handoff is a simulation inside the app. This version has no telephone dialing or call-audio integration, and Voice Lab is a separate project. Model behavior, Korean dialogue quality and speech-service compatibility require evaluation on the intended device. The recovered source includes policy and conversation tests using synthetic inputs.

[Source and setup](projects/happycall-local/README.md) · [Existing unit tests](projects/happycall-local/app/src/test/java/kr/happycall/local/)

## Reviewing and building

Each project is independent and has its own build configuration, setup requirements and detailed README. Open the relevant project directory in a compatible Android development environment and follow that project's instructions. Model downloads, hardware capabilities and speech-service availability are documented prerequisites where applicable.

These are recovered source snapshots. Historical build reports and test results are labeled as records from earlier development; organizing this portfolio does not constitute a new APK build, inference run or physical-device test. Feature descriptions distinguish implemented source from previously reported device behavior.

Original private signing material, model weights and personal recordings are excluded. Third-party dependencies, attribution and license notices remain with the relevant projects. No new license for the original project code was selected during this import.
