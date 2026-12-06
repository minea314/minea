# Official Shizuku SDK dependencies

This directory contains the original, unmodified **Shizuku API 13.1.5** artifacts
published by Rikka and their AndroidX annotation dependency. The direct APK
builder uses these files without downloading dependencies during a build.

| Artifact | Official publisher source | License |
|---|---|---|
| `api`, `provider`, `aidl`, `shared` 13.1.5 AARs | Maven Central, group `dev.rikka.shizuku` | MIT |
| `api-13.1.5-sources.jar` | Maven Central, the matching API source release | MIT |
| `annotation-1.3.0.jar` | Google Maven, group `androidx.annotation` | Apache 2.0 |

Exact HTTPS download URLs, sizes, publisher SHA-1 checksum matches, and locally
recorded SHA-256 hashes are in `artifacts.json`. Each direct build rechecks the
SHA-256 hashes before extracting the original `classes.jar` files and running D8.
The POM files record the published dependency relationships. No Shizuku or
AndroidX implementation classes have been reconstructed or rewritten.

The official provider AAR contributes the `moe.shizuku.manager.permission.API_V23`
permission and `moe.shizuku.client.V3_SUPPORT` metadata. Both are also explicit in
the app manifest so the direct builder and Gradle manifest merger agree. The
provider itself is explicitly declared and protected with
`android.permission.INTERACT_ACROSS_USERS_FULL`, as the official guide requires.
This is an incoming provider-access guard; the app does not request that Android
permission. App-level `READ_LOGS` is not requested in version 1.3.0.

Full notices are kept in `SHIZUKU-LICENSE.txt` and `ANNOTATION-LICENSE.txt` and
included in the APK as `assets/open_source_licenses.txt`.

Sources:

- SDK and integration guide: https://github.com/RikkaApps/Shizuku-API
- API release: https://central.sonatype.com/artifact/dev.rikka.shizuku/api/13.1.5
- Shizuku artifact repository: https://repo.maven.apache.org/maven2/dev/rikka/shizuku/
- AndroidX annotation: https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/
- SDK license: https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE
- Annotation license: https://www.apache.org/licenses/LICENSE-2.0.txt
