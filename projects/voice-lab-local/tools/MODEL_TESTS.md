> **Archived development evidence:** Results and environment descriptions in this document belong to the recovered source package. They were not rerun or independently confirmed during this repository import. Reproduction instructions may require dependencies and model files that are not included.

# Downloader checks

`ModelFilesChecks.java` exercises the same original downloader class used by the app. Use JDK17+:

```sh
mkdir -p build/model-host-tests
javac --release 17 -encoding UTF-8 -d build/model-host-tests \
  app/src/main/java/kr/happycall/voicelab/ModelFiles.java tools/ModelFilesChecks.java
java -cp build/model-host-tests kr.happycall.voicelab.ModelFilesChecks
```

The offline checks cover the fixed catalog total, HTTPS/domain constraints, HTTP range validation, SHA-256 correctness, cancellation, cold same-size tamper detection, and atomic installation. The optional `--network` argument also performs a tiny official `codec_identity.json` resume and verifies its contents. It never downloads the full model.

The development run passed 27 checks including the live resumed request. Networking used the environment's legitimate HTTPS proxy and trusted CA, without disabling TLS verification. Android device network behavior still requires a device check.
