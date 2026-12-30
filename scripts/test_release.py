"""Unit tests with no credentials or network. Run with python3 -m unittest discover -s scripts."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import android_release as apk
import publish_release as gh

VERSION = ("1.0.1", 19)
SHA = "a" * 40
TAG = "v1.0.1.19"
UPDATE = dict(packageName=apk.PACKAGE, versionName=VERSION[0], versionCode=VERSION[1],
              apkName="dian-1.0.1.apk", sha256="b" * 64)


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.signed = self.root / UPDATE["apkName"]
        self.zip(self.signed, {"classes.dex": "dian"})
        self.update = {**UPDATE, "sha256": apk.digest(self.signed)}
        for name, data in apk.metadata(self.update).items():
            (self.root / name).write_bytes(data)

    @staticmethod
    def zip(target, contents):
        with zipfile.ZipFile(target, "w") as out:
            for path, data in contents.items():
                out.writestr(path, data)

    def test_signature_must_be_the_single_production_signer(self):
        report = ("Verified using v2 scheme (APK Signature Scheme v2): true\nNumber of signers: 1\n"
                  f"V2 Signer: certificate SHA-256 digest: {apk.CERTIFICATE}\n")
        manifest = f"package: name='{apk.PACKAGE}' versionCode='19' versionName='1.0.1'"
        with patch.object(apk, "sdk", side_effect=[report, "", manifest]):
            self.assertEqual(apk.inspect_apk(self.signed, VERSION, signed=True), self.update)
        for invalid in [report.replace("true", "false"), report.replace(apk.CERTIFICATE, "0" * 64),
                        report.replace("signers: 1", "signers: 2"), report + "certificate SHA-256 digest: " + "1" * 64]:
            with self.subTest(invalid=invalid), patch.object(apk, "sdk", return_value=invalid):
                with self.assertRaises(ValueError):
                    apk.inspect_apk(self.signed, VERSION, signed=True)

    def test_wrong_build_package_and_debug_are_rejected(self):
        info = f"package: name='{apk.PACKAGE}' versionCode='19' versionName='1.0.1'"
        for invalid in [info.replace("19", "18"), info.replace(apk.PACKAGE, "other"),
                        info + "\napplication-debuggable"]:
            with patch.object(apk, "sdk", side_effect=["", invalid]), self.assertRaises(ValueError):
                apk.inspect_apk(self.signed, VERSION, signed=False)

    def test_only_signature_entries_may_be_added(self):
        before = self.root / "unsigned.apk"
        self.zip(before, {"classes.dex": "dian"})
        self.zip(self.signed, {"classes.dex": "dian", "META-INF/SIGNER.RSA": "signature"})
        apk.check_payload(before, self.signed)
        for bad in [{}, {"classes.dex": "DIAN"}, {"classes.dex": "dian", "extra": "x"}]:
            self.zip(self.signed, bad)
            with self.assertRaises(ValueError):
                apk.check_payload(before, self.signed)

    def test_manifest_tampering_and_stray_files_stop_publication(self):
        with patch.object(apk, "project_version", return_value=VERSION), \
             patch.object(apk, "inspect_apk", return_value=self.update):
            self.assertEqual(apk.verify_assets(self.root), self.update)
            for name in ["backup.jks", "SHA256SUMS.txt", "update.json"]:
                path = self.root / name
                original = path.read_bytes() if path.is_file() else None
                path.write_text("changed")
                with self.assertRaises(ValueError):
                    apk.verify_assets(self.root)
                if original is None:
                    path.unlink()
                else:
                    path.write_bytes(original)

    def test_wrong_branch_head_existing_tag_or_non_increasing_code(self):
        for responses in [
            [{"sha": "new"}],
            [{"sha": SHA}, [{"ref": f"refs/tags/{TAG}"}]],
            [{"sha": SHA}, [], {"assets": []}],
            [{"sha": SHA}, [], {"assets": [dict(name="update.json", state="uploaded", id=9)]}, UPDATE],
        ]:
            with patch.object(gh, "api", side_effect=responses), self.assertRaises(ValueError):
                gh.check_target(SHA, TAG, 19)

    def test_no_promotion_if_remote_file_changed(self):
        remote = dict(name="update.json", state="uploaded", digest="sha256:wrong")
        with self.assertRaises(ValueError):
            gh.check_uploads({"assets": [remote]}, {"update.json": "sha256:ok"}, complete=False)
        with self.assertRaises(ValueError):
            gh.check_uploads({"assets": []}, {"update.json": "sha256:ok"})

    def test_draft_resumes_without_clobber_and_verifies_public_result(self):
        assets = [dict(name=p.name, state="uploaded", digest="sha256:" + apk.digest(p))
                  for p in self.root.iterdir()]
        ready = dict(id=5, draft=True, prerelease=False, tag_name=TAG, assets=assets)
        live = dict(ready, draft=False, html_url="https://example.invalid")
        partial = dict(ready, assets=[assets[0]])
        responses = [[partial], ready, live, live, {"object": {"sha": SHA}}]
        with patch.object(gh, "verify_assets", return_value=self.update), \
             patch.object(gh, "check_target") as guard, patch.object(gh, "api", side_effect=responses) as call, \
             patch.object(gh.subprocess, "run") as upload, patch("builtins.print"):
            gh.publish(self.root, SHA)
        self.assertEqual(guard.call_count, 2)
        paths = upload.call_args.args[0]
        self.assertNotIn("--clobber", paths)
        self.assertNotIn(str(self.root / assets[0]["name"]), paths)
        self.assertIn(str(self.root / assets[1]["name"]), paths)
        self.assertEqual(call.call_args_list[2].kwargs["body"],
                         dict(target_commitish=SHA, draft=False, prerelease=False, make_latest="true"))

    def test_draft_never_published_if_transfer_is_incomplete(self):
        draft = dict(id=7, draft=True, prerelease=False, tag_name=TAG, assets=[])
        with patch.object(gh, "verify_assets", return_value=self.update), patch.object(gh, "check_target"), \
             patch.object(gh, "api", side_effect=[[], draft, draft]) as call, \
             patch.object(gh.subprocess, "run"), self.assertRaises(ValueError):
            gh.publish(self.root, SHA)
        self.assertTrue(call.call_args_list[1].kwargs["body"]["draft"])
        self.assertNotIn("PATCH", [c.kwargs.get("method") for c in call.call_args_list])


if __name__ == "__main__":
    unittest.main()
