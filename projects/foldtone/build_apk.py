#!/usr/bin/env python3
"""Build FoldTone from local Android SDK tools, with no dependency downloads.

App sources and pinned official Shizuku/AndroidX dependencies are packaged. The signing
key lives OUTSIDE the project by default. Keep it safe for compatible updates.

For a portable build, pass --tools, --android-jar and --ecj explicitly, or set
ANDROID_BUILD_TOOLS, ANDROID_JAR and ECJ_JAR. ANDROID_SDK_ROOT is also supported.
The final APK has no native libraries and supports all Android CPU ABIs.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path(__file__).resolve().parent
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
SHIZUKU_VERSION = "13.1.5"


def pick_path(environment: str, candidates: list[Path]) -> Path:
    if os.environ.get(environment):
        return Path(os.environ[environment]).expanduser()
    for candidate in candidates:
        if candidate.exists():
            return candidate
    return candidates[0]


def run(argv: list[object], *, quiet: bool = False) -> str:
    """No shell expansion, no credentials on the process command line."""
    result = subprocess.run(
        [str(value) for value in argv], cwd=ROOT, text=True,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False,
    )
    if result.returncode:
        print(result.stdout, end="" if result.stdout.endswith("\n") else "\n", file=sys.stderr)
        raise SystemExit(f"Build step failed: {Path(str(argv[0])).name} ({result.returncode})")
    if not quiet and result.stdout.strip():
        print(result.stdout.strip())
    return result.stdout


def prepare_signing(directory: Path, key_alias: str) -> tuple[Path, Path, Path]:
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    directory.chmod(0o700)
    key_store = directory / "foldtone-release.jks"
    password = directory / "keystore-password.txt"
    if key_store.exists() != password.exists():
        raise SystemExit("Signing directory has an incomplete key/password pair. Restore both before building.")
    if not key_store.exists():
        password.write_text(secrets.token_urlsafe(40) + "\n", encoding="utf-8")
        password.chmod(0o600)
        try:
            run([
                "keytool", "-genkeypair", "-keystore", key_store, "-storetype", "JKS",
                "-storepass:file", password, "-keypass:file", password, "-alias", key_alias,
                "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000",
                "-dname", "CN=FoldTone, OU=Personal Instruments, O=MineLab, C=KR",
            ], quiet=True)
        except BaseException:
            if not key_store.exists():
                password.unlink(missing_ok=True)
            raise
        key_store.chmod(0o600)
    # apksigner consumes successive lines when the same password filename is
    # supplied twice, so its key password must use a separate one-line file.
    key_password = directory / "key-password.txt"
    key_password.write_bytes(password.read_bytes())
    key_password.chmod(0o600)
    return key_store, password, key_password


@dataclass
class Dependencies:
    jars: list[Path]
    records: list[dict[str, object]]
    resource_dirs: list[Path]
    asset_dirs: list[Path]
    resource_packages: list[str]


def prepare_dependencies(build: Path) -> Dependencies:
    """Check original pinned archives and unpack their unmodified build inputs.

    Optional OEM Window Extensions/Sidecar implementations come from the device,
    never from bundled fake implementations. AndroidX manifest contributions are
    explicit in the app manifest. AAR resources and library R classes are linked
    below; Java resource/service files are added to the APK after Dex conversion.
    """
    dependencies = Dependencies([], [], [], [], [])
    selected = []
    for family in ("shizuku", "window"):
        directory = ROOT / "third_party" / family
        lock = json.loads((directory / "artifacts.json").read_text(encoding="utf-8"))
        records = {item["file"]: item for item in lock["artifacts"]}
        if family == "shizuku":
            # The Window closure resolves annotation-jvm 1.9.1, so including the
            # older Shizuku annotation 1.3.0 too would duplicate classes.
            names = [f"{module}-{SHIZUKU_VERSION}.aar" for module in ("api", "provider", "aidl", "shared")]
        else:
            names = [item["file"] for item in lock["artifacts"] if item.get("role") == "runtime"]
        for name in names:
            record = records.get(name)
            artifact = directory / name
            if record is None or not artifact.is_file():
                raise SystemExit(f"Missing pinned dependency: {artifact}")
            if hashlib.sha256(artifact.read_bytes()).hexdigest() != record["sha256"]:
                raise SystemExit(f"Dependency SHA-256 mismatch: {name}")
            selected.append((family, artifact, record))
    for family, artifact, record in selected:
        dependencies.records.append(record)
        if artifact.suffix == ".jar":
            dependencies.jars.append(artifact)
            continue
        destination = build / "deps" / family / artifact.stem
        if destination.exists():
            shutil.rmtree(destination)
        destination.mkdir(parents=True)
        with zipfile.ZipFile(artifact) as archive:
            if any(member.startswith("jni/") for member in archive.namelist()):
                raise SystemExit(f"Unexpected native dependency in {artifact.name}; review ABI packaging.")
            for member in archive.namelist():
                relative = Path(member)
                if relative.is_absolute() or ".." in relative.parts:
                    raise SystemExit(f"Unsafe dependency archive path: {artifact.name}:{member}")
                if not member.endswith("/") and (
                    member == "classes.jar" or member.startswith(("res/", "assets/", "libs/"))
                ):
                    path = destination / member
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(archive.read(member))
            dependencies.jars.append(destination / "classes.jar")
            dependencies.jars.extend(sorted((destination / "libs").glob("*.jar")))
            if (destination / "res").is_dir():
                dependencies.resource_dirs.append(destination / "res")
            if (destination / "assets").is_dir():
                dependencies.asset_dirs.append(destination / "assets")
            if archive.read("R.txt").strip():
                namespace = ET.fromstring(archive.read("AndroidManifest.xml")).get("package")
                if not namespace:
                    raise SystemExit(f"Resource dependency has no namespace: {artifact.name}")
                dependencies.resource_packages.append(namespace)
    seen = {}
    for jar in dependencies.jars:
        with zipfile.ZipFile(jar) as archive:
            for name in archive.namelist():
                if not name.endswith(".class") or name.endswith("module-info.class") or name.startswith("META-INF/versions/"):
                    continue
                if name in seen:
                    raise SystemExit(f"Duplicate dependency class {name}: {seen[name]} and {jar}")
                seen[name] = jar
    return dependencies


def java_resources(jars: list[Path]) -> dict[str, bytes]:
    """Preserve runtime resources, including Kotlin/coroutine service providers."""
    resources = {}
    for jar in jars:
        with zipfile.ZipFile(jar) as archive:
            for name in archive.namelist():
                upper = name.upper()
                if name.endswith(("/", ".class")) or upper == "META-INF/MANIFEST.MF" or (
                    upper.startswith("META-INF/") and upper.endswith((".SF", ".RSA", ".DSA"))
                ):
                    continue
                data = archive.read(name)
                if name in resources and resources[name] != data:
                    if name.startswith("META-INF/services/"):
                        lines = resources[name].decode("utf-8").splitlines() + data.decode("utf-8").splitlines()
                        data = ("\n".join(dict.fromkeys(lines)) + "\n").encode("utf-8")
                    elif name.startswith(("META-INF/proguard/", "META-INF/com.android.tools/proguard/")):
                        data = resources[name] + b"\n" + data
                    elif upper.startswith("META-INF/") and any(s in upper for s in ("LICENSE", "NOTICE")):
                        # Keep all differing upstream notices without changing
                        # executable resource names or silently dropping text.
                        identity = jar.parent.name if jar.stem == "classes" else jar.stem
                        name = "assets/dependency-notices/" + identity + "/" + name
                    else:
                        raise SystemExit(f"Conflicting dependency resource: {name}")
                resources[name] = data
    return resources


def main() -> None:
    sdk = Path(os.environ.get("ANDROID_SDK_ROOT", os.environ.get("ANDROID_HOME", str(ROOT / "toolchain"))))
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--tools", type=Path, default=pick_path("ANDROID_BUILD_TOOLS", [
        sdk / "build-tools/35.0.0",
    ]))
    parser.add_argument("--android-jar", type=Path, default=pick_path("ANDROID_JAR", [
        sdk / "platforms/android-35/android.jar",
    ]))
    parser.add_argument("--ecj", type=Path, default=pick_path("ECJ_JAR", [
        ROOT / "toolchain/ecj.jar",
    ]))
    parser.add_argument("--signing-dir", type=Path, default=Path(os.environ.get(
        "FOLDTONE_SIGNING_DIR", str(Path.home() / ".local/share/foldtone/signing"))))
    parser.add_argument("--key-alias", default="foldtone-release")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--compile-only", action="store_true")
    args = parser.parse_args()
    for item in [args.android_jar, args.ecj, args.tools / "aapt2", args.tools / "zipalign",
                 args.tools / "aapt", args.tools / "lib/d8.jar", args.tools / "lib/apksigner.jar"]:
        if not item.is_file():
            raise SystemExit(f"Missing tool: {item}. Pass --tools, --android-jar, --ecj for your local SDK.")

    source = ROOT / "app/src/main"
    manifest = source / "AndroidManifest.xml"
    if not manifest.is_file():
        raise SystemExit(f"Missing app manifest: {manifest}")
    manifest_root = ET.parse(manifest).getroot()
    # Gradle owns namespace/applicationId; aapt2's direct linker needs package
    # on a generated copy. Keep the source manifest valid for both workflows.
    manifest_root.set("package", manifest_root.get("package", "com.minelab.foldtone"))
    for element in manifest_root.iter():
        for key, value in list(element.attrib.items()):
            element.set(key, value.replace("${applicationId}", manifest_root.get("package")))
    sdk_node = manifest_root.find("uses-sdk")
    min_sdk = int(sdk_node.get(ANDROID_NS + "minSdkVersion", "30")) if sdk_node is not None else 30
    target_sdk = int(sdk_node.get(ANDROID_NS + "targetSdkVersion", "35")) if sdk_node is not None else 35
    version = manifest_root.get(ANDROID_NS + "versionName", "1.0.0")
    output = (args.output or ROOT / "build" / f"FoldTone-{version}.apk").resolve()
    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    dependencies = prepare_dependencies(build)
    dependency_jars = dependencies.jars
    for name in ("gen", "classes", "dex"):
        work = build / name
        if work.exists():
            shutil.rmtree(work)
        work.mkdir()
    resources = build / "resources.zip"
    resources.unlink(missing_ok=True)
    link_manifest = build / "direct-build-manifest.xml"
    ET.register_namespace("android", ANDROID_NS[1:-1])
    ET.ElementTree(manifest_root).write(link_manifest, encoding="utf-8", xml_declaration=True)
    run([args.tools / "aapt2", "compile", "--dir", source / "res", "-o", resources])
    link_args = [
        args.tools / "aapt2", "link", "--manifest", link_manifest, "-I", args.android_jar,
        "--auto-add-overlay", "--java", build / "gen", "--min-sdk-version", min_sdk,
        "--target-sdk-version", target_sdk, "-o", build / "resources.apk",
    ]
    for directory in dependencies.resource_dirs:
        compiled = directory.parent / "compiled-resources.zip"
        run([args.tools / "aapt2", "compile", "--dir", directory, "-o", compiled])
        link_args.extend(["-R", compiled])
    link_args.extend(["-R", resources])
    if dependencies.resource_packages:
        # AndroidX class files reference their own R namespaces. Generate aliases
        # from the final merged table so every namespace has the correct IDs and
        # styleable arrays, rather than retaining zero IDs from the source AAR.
        link_args.extend(["--extra-packages", ":".join(sorted(set(dependencies.resource_packages)))])
    for directory in dependencies.asset_dirs + [source / "assets"]:
        if directory.is_dir():
            link_args.extend(["-A", directory])
    run(link_args)
    java_files = sorted((source / "java").rglob("*.java")) + sorted((build / "gen").rglob("*.java"))
    if not java_files:
        raise SystemExit("No app Java files found.")
    bootclasspath = str(args.android_jar)
    lambda_stubs = args.tools / "core-lambda-stubs.jar"
    if lambda_stubs.is_file():
        bootclasspath += os.pathsep + str(lambda_stubs)
    run([
        "java", "-jar", args.ecj, "-source", "1.8", "-target", "1.8", "-encoding", "UTF-8",
        "-bootclasspath", bootclasspath, "-classpath", os.pathsep.join(str(p) for p in dependency_jars),
        "-d", build / "classes", *java_files,
    ])
    print(f"Java compilation succeeded ({len(java_files)} sources, Android SDK {target_sdk}).")
    if args.compile_only:
        return
    class_jar = build / "classes.jar"
    with zipfile.ZipFile(class_jar, "w", zipfile.ZIP_DEFLATED) as archive:
        for path in sorted((build / "classes").rglob("*.class")):
            archive.write(path, path.relative_to(build / "classes"))
    run([
        "java", "-cp", args.tools / "lib/d8.jar", "com.android.tools.r8.D8",
        "--release", "--min-api", min_sdk, "--lib", args.android_jar,
        "--output", build / "dex", class_jar, *dependency_jars,
    ])
    unsigned = build / "unsigned.apk"
    shutil.copyfile(build / "resources.apk", unsigned)
    bundled_resources = java_resources(dependency_jars)
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as archive:
        existing = set(archive.namelist())
        for name, data in sorted(bundled_resources.items()):
            if name in existing:
                raise SystemExit(f"Dependency Java resource conflicts with Android resource: {name}")
            archive.writestr(name, data)
        for path in sorted((build / "dex").glob("*.dex")):
            archive.write(path, path.name)
    aligned = build / "aligned.apk"
    run([args.tools / "zipalign", "-f", "-P", "16", "4", unsigned, aligned])
    key_store, password, key_password = prepare_signing(args.signing_dir.resolve(), args.key_alias)
    output.parent.mkdir(parents=True, exist_ok=True)
    run([
        "java", "-jar", args.tools / "lib/apksigner.jar", "sign",
        "--ks", key_store, "--ks-key-alias", args.key_alias,
        "--ks-pass", "file:" + str(password), "--key-pass", "file:" + str(key_password),
        "--min-sdk-version", min_sdk, "--v1-signing-enabled", "false",
        "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
        "--v4-signing-enabled", "false", "--out", output, aligned,
    ], quiet=True)
    # Explicitly include API 24 in the signature-check range so apksigner
    # verifies the v2 block too; the app's installation minimum remains API 30.
    verification = run([
        "java", "-jar", args.tools / "lib/apksigner.jar", "verify", "--verbose", "--print-certs",
        "--min-sdk-version", "24", output,
    ], quiet=True)
    run([args.tools / "zipalign", "-c", "-P", "16", "4", output], quiet=True)
    badging = run([args.tools / "aapt", "dump", "badging", output], quiet=True)
    permissions = run([args.tools / "aapt", "dump", "permissions", output], quiet=True)
    metadata = {
        "apk": str(output), "sha256": hashlib.sha256(output.read_bytes()).hexdigest(),
        "bytes": output.stat().st_size, "package": manifest_root.get("package"),
        "version": version, "versionCode": manifest_root.get(ANDROID_NS + "versionCode"),
        "minSdk": min_sdk, "targetSdk": target_sdk,
        "abis": "all (Java-only APK)", "permissions": permissions.strip(),
        "signatureVerification": verification.strip(), "zipAlignmentVerified": True,
        "badging": badging.strip(), "testedOnPhysicalDevice": False,
        "testedOnEmulator": False,
        "dependencies": dependencies.records,
        "dependencyResourcePackages": dependencies.resource_packages,
        "bundledJavaResourceCount": len(bundled_resources),
        "bundledServiceProviders": sorted(name for name in bundled_resources if name.startswith("META-INF/services/")),
    }
    (build / "build-verification.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: metadata[key] for key in (
        "apk", "sha256", "bytes", "package", "version", "minSdk", "targetSdk", "zipAlignmentVerified",
    )}, ensure_ascii=False, indent=2))
    print("APK signing verification succeeded (v2/v3).")


if __name__ == "__main__":
    main()
