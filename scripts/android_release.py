"""Verify Android release APKs and generate the three files consumed by the updater."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "fr.kdns.weiyun.dormmonitor"
TOOLS_VERSION = "37.0.0"
# Public certificate of the installed build 18. Never derive this from the input APK.
CERTIFICATE = Path(__file__).with_name("production-cert.sha256").read_text(encoding="ascii").strip()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def sdk(tool, *args):
    binary = Path(os.environ["ANDROID_HOME"]) / "build-tools" / TOOLS_VERSION / tool
    return subprocess.check_output([binary, *args], text=True)


def project_version():
    gradle = (ROOT / "app/build.gradle").read_text(encoding="utf-8")
    names = re.findall(r"""(?m)^\s*versionName\s+['"]([0-9]+(?:\.[0-9]+){1,3})['"]\s*$""", gradle)
    codes = re.findall(r"(?m)^\s*versionCode\s+([0-9]+)\s*$", gradle)
    require(len(names) == len(codes) == 1, "Expected one release version in app/build.gradle")
    return names[0], int(codes[0])


def inspect_apk(apk, expected, *, signed):
    require(apk.is_file() and not apk.is_symlink(), "Expected one regular APK file")
    if signed:
        report = sdk("apksigner", "verify", "--verbose", "--print-certs", apk)
        certs = re.findall(r"(?i)certificate SHA-256 digest:\s*([0-9a-f]{64})\b", report)
        require("v2 scheme (APK Signature Scheme v2): true" in report, "APK v2 signature required")
        require(re.search(r"(?m)^Number of signers: 1\s*$", report), "Expected one signer")
        require({c.lower() for c in certs} == {CERTIFICATE}, "Certificate differs from build 18")
    sdk("zipalign", "-c", "-P", "16", "4", apk)
    info = sdk("aapt", "dump", "badging", apk)
    match = re.search(r"(?m)^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", info)
    require(match and match[1] == PACKAGE, "Unexpected application ID")
    require("application-debuggable" not in info, "Debug APK is not a release")
    require((match[3], int(match[2])) == expected, "APK version differs from app/build.gradle")
    name, code = expected
    require(0 < code <= 2_100_000_000, "Invalid Android version code")
    return dict(packageName=PACKAGE, versionName=name, versionCode=code,
                apkName=f"dian-{name}.apk", sha256=digest(apk))


def check_payload(unsigned, signed):
    """Signing may add v1 signature files and change ZIP alignment, never application bytes."""
    with zipfile.ZipFile(unsigned) as before, zipfile.ZipFile(signed) as after:
        original, current = set(before.namelist()), set(after.namelist())
        require(len(before.infolist()) == len(original) and len(after.infolist()) == len(current),
                "Duplicate APK entries")
        require(original <= current, "Missing files in signed APK")
        for path in current - original:
            require(re.fullmatch(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", path, re.I),
                    "Unexpected file added during signing")
        for path in original:
            require(before.getinfo(path).file_size == after.getinfo(path).file_size
                    and before.read(path) == after.read(path), "APK payload changed during signing")


def metadata(update):
    return {
        "update.json": (json.dumps(update, indent=2) + "\n").encode(),
        "SHA256SUMS.txt": f"{update['sha256']}  {update['apkName']}\n".encode(),
    }


def prepare(signed, unsigned, destination):
    expected = project_version()
    inspect_apk(unsigned, expected, signed=False)
    update = inspect_apk(signed, expected, signed=True)
    check_payload(unsigned, signed)
    destination.mkdir(parents=True, exist_ok=True)
    require(not any(destination.iterdir()), "Output directory must be empty")
    shutil.copyfile(signed, destination / update["apkName"])
    for name, data in metadata(update).items():
        (destination / name).write_bytes(data)
    return verify_assets(destination)


def verify_assets(directory):
    expected = project_version()
    update = inspect_apk(directory / f"dian-{expected[0]}.apk", expected, signed=True)
    files = metadata(update)
    require({p.name for p in directory.iterdir()} == {*files, update["apkName"]},
            "Unexpected or missing release files")
    for name, data in files.items():
        path = directory / name
        require(path.is_file() and not path.is_symlink() and path.read_bytes() == data,
                f"{name} does not match signed APK")
    return update


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("check").add_argument("unsigned", type=Path)
    stage = sub.add_parser("prepare")
    stage.add_argument("signed", type=Path)
    stage.add_argument("unsigned", type=Path)
    stage.add_argument("output", type=Path)
    sub.add_parser("verify").add_argument("output", type=Path)
    args = parser.parse_args()
    if args.command == "check":
        result = inspect_apk(args.unsigned, project_version(), signed=False)
    elif args.command == "prepare":
        result = prepare(args.signed, args.unsigned, args.output)
    else:
        result = verify_assets(args.output)
    print(json.dumps(result, indent=2))
