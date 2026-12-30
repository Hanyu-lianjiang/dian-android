"""Stage, verify and promote a signed release using GitHub CLI. Never replace a release."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import time

from android_release import PACKAGE, ROOT, digest, require, verify_assets

REPO = "Hanyu-lianjiang/dian-android"


def api(path, *, method="GET", body=None, download=False):
    cmd = ["gh", "api", "--method", method, f"repos/{REPO}/{path}"]
    if download:
        cmd.extend(["-H", "Accept: application/octet-stream"])
    if body is not None:
        cmd.extend(["--input", "-"])
    result = subprocess.check_output(cmd, input=None if body is None else json.dumps(body).encode())
    return json.loads(result)


def check_target(sha, tag, code):
    require(api("commits/main")["sha"] == sha, "main has moved. Rebuild its current commit")
    refs = api(f"git/matching-refs/tags/{tag}")
    require(not any(r["ref"] == f"refs/tags/{tag}" for r in refs), f"Tag {tag} already exists")
    latest = api("releases/latest")
    manifests = [a for a in latest["assets"] if a["name"] == "update.json" and a["state"] == "uploaded"]
    require(len(manifests) == 1, "Cannot determine the current public release")
    previous = api(f"releases/assets/{manifests[0]['id']}", download=True)
    require(previous["packageName"] == PACKAGE and type(previous["versionCode"]) is int
            and previous["versionCode"] < code, "Release must increase the installed versionCode")


def find_draft(tag):
    matches = []
    page = 1
    while True:
        releases = api(f"releases?per_page=100&page={page}")
        matches.extend(r for r in releases if r["tag_name"] == tag)
        if len(releases) < 100:
            break
        page += 1
    require(not matches or (len(matches) == 1 and matches[0]["draft"] and not matches[0]["prerelease"]),
            "Expected at most one unpublished stable draft")
    return matches[0] if matches else None


def check_uploads(release, expected, *, complete=True):
    present = {}
    for asset in release["assets"]:
        name = asset["name"]
        require(asset["state"] == "uploaded" and name in expected and name not in present,
                "Unexpected, duplicate or incomplete asset. Check the draft")
        require(asset.get("digest") == expected[name], f"Remote digest mismatch for {name}")
        present[name] = asset["digest"]
    require(not complete or present == expected, "The release is missing assets")
    return set(expected) - set(present)


def publish(directory, sha):
    require(re.fullmatch(r"[0-9a-f]{40}", sha), "A full commit SHA is required")
    update = verify_assets(directory)
    version, code = update["versionName"], update["versionCode"]
    tag = f"v{version}.{code}"
    expected = {p.name: "sha256:" + digest(p) for p in directory.iterdir()}
    check_target(sha, tag, code)
    draft = find_draft(tag)
    if not draft:
        notes = ROOT / "release-assets" / tag / "release-notes.md"
        body = notes.read_text(encoding="utf-8").strip() if notes.is_file() else ""
        draft = api("releases", method="POST", body={
            "tag_name": tag, "target_commitish": sha, "draft": True, "prerelease": False,
            "name": f"電 {version}（构建 {code}）", "body": body,
            "generate_release_notes": not body,
        })
    path = f"releases/{draft['id']}"
    require(draft["draft"] and draft["tag_name"] == tag, "Unexpected draft response")
    missing = check_uploads(draft, expected, complete=False)
    if missing:
        # No --clobber. A failed upload can be resumed only with the same signed bytes.
        subprocess.run(["gh", "release", "upload", tag, "--repo", REPO,
                        *(str(directory / name) for name in sorted(missing))], check=True)
    check_target(sha, tag, code)
    ready = api(path)
    require(ready["draft"] and not ready["prerelease"] and ready["tag_name"] == tag,
            "Release changed during upload")
    check_uploads(ready, expected)
    live = api(path, method="PATCH", body={
        "target_commitish": sha, "draft": False, "prerelease": False, "make_latest": "true",
    })
    require(not live["draft"] and not live["prerelease"] and live["tag_name"] == tag,
            "Release was not promoted")
    check_uploads(live, expected)
    print("Published:", live["html_url"], flush=True)
    for attempt in range(6):
        latest = api("releases/latest")
        if latest["id"] == live["id"]:
            check_uploads(latest, expected)
            require(api(f"git/ref/tags/{tag}")["object"]["sha"] == sha, "Published tag differs from main")
            return
        if attempt < 5:
            time.sleep(3)
    raise RuntimeError("Published release is not yet visible at releases/latest. Verify on GitHub")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--sha", required=True)
    args = parser.parse_args()
    publish(args.directory, args.sha)
