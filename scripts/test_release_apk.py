import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import release_apk as apk


class ReleaseApkTest(unittest.TestCase):
    def test_production_identity_extraction(self):
        cert = f"Number of signers: 1\nSigner #1 certificate SHA-256 digest: {apk.SIGNER}\n"
        badging = "package: name='app.komori.reader' versionCode='153' versionName='0.8.28'\n"
        with patch.dict("os.environ", ANDROID_HOME="/sdk"):
            with patch.object(apk, "command", side_effect=[cert, badging]):
                self.assertEqual(("0.8.28", 153), apk.apk_identity(Path("public.apk")))
            with patch.object(apk, "command", side_effect=[cert, badging.replace("reader", "reader.debug")]):
                with self.assertRaisesRegex(ValueError, "not a production"):
                    apk.apk_identity(Path("debug.apk"))
            with patch.object(apk, "command", return_value=cert.replace(apk.SIGNER, "0" * 64)):
                with self.assertRaisesRegex(ValueError, "pinned production signer"):
                    apk.apk_identity(Path("wrong-key.apk"))
            with patch.object(apk, "command", return_value=cert + cert.splitlines()[1].replace("#1", "#2")):
                with self.assertRaisesRegex(ValueError, "exactly the pinned"):
                    apk.apk_identity(Path("multi-signer.apk"))

    def test_pair_requires_tag_version_exact_code_and_no_downgrade(self):
        for version, code, identity in (("0.8.29", 154, ("0.8.29", 154)),
                                        ("0.8.29", 154, ("0.8.29", 155)),
                                        ("0.8.29", 154, ("0.8.30", 154)),
                                        ("0.8.29", 153, ("0.8.29", 153))):
            with self.subTest(identity=identity):
                with patch.object(apk, "apk_identity", side_effect=[("0.8.28", 153), identity]):
                    if identity == ("0.8.29", 154):
                        apk.validate_pair(Path("stable.apk"), Path("candidate.apk"), version, code)
                    else:
                        with self.assertRaises(ValueError):
                            apk.validate_pair(Path("stable.apk"), Path("candidate.apk"), version, code)

    def test_latest_requires_stable_and_single_canonical_digest(self):
        asset = dict(id=1, name="komori-0.8.28.apk", digest=f"sha256:{'a' * 64}", state="uploaded")
        release = dict(id=2, tag_name="v0.8.28", draft=False, prerelease=False, assets=[asset])
        self.assertEqual("a" * 64, apk.stable_asset(release)["sha256"])
        for overrides in (dict(draft=True), dict(prerelease=True), dict(assets=[asset, {**asset, "name": "other.apk"}]),
                          dict(assets=[{**asset, "digest": None}]), dict(tag_name="v0.8.29")):
            with self.subTest(overrides=overrides):
                with self.assertRaises(ValueError):
                    apk.stable_asset({**release, **overrides})

    def test_rejects_bytes_changed_between_signing_and_publication(self):
        with tempfile.TemporaryDirectory() as folder:
            dist = Path(folder)
            signed = dist / "komori-0.8.29.apk"
            for item in (signed, dist / "SHA256SUMS.txt", dist / "update.json"):
                item.write_text(f"Original {item.name}")
            digests = apk.artifact_digests(dist, "0.8.29")
            apk.require_hash(signed, digests[signed.name])
            signed.write_text("different bytes")
            self.assertNotEqual(digests, apk.artifact_digests(dist, "0.8.29"))
            with self.assertRaisesRegex(ValueError, "Unexpected SHA-256"):
                apk.require_hash(signed, digests[signed.name])

    @unittest.skipUnless(os.environ.get("KOMORI_PUBLIC_APK"), "Provide a verified v0.8.28 APK for this SDK integration test")
    def test_real_apk_resigned_with_a_wrong_key_is_rejected(self):
        public = Path(os.environ["KOMORI_PUBLIC_APK"]).resolve()
        apk.require_hash(public, "068382bef90b7abe928d210bf23a33278cc2e0919316e16a700853ddca48d11c")
        self.assertEqual(("0.8.28", 153), apk.apk_identity(public))
        with tempfile.TemporaryDirectory() as folder:
            directory = Path(folder)
            store, wrong = directory / "wrong.p12", directory / "wrong.apk"
            keytool = shutil.which("keytool")
            signer = str(Path(os.environ["ANDROID_HOME"]) / "build-tools" / "35.0.0" / "apksigner")
            subprocess.run([keytool, "-genkeypair", "-noprompt", "-keystore", str(store), "-alias", "wrong",
                            "-keyalg", "RSA", "-storepass", "test-only", "-dname", "CN=Wrong-key fixture"],
                           check=True, capture_output=True)
            subprocess.run([signer, "sign", "--ks", str(store), "--ks-pass", "pass:test-only",
                            "--out", str(wrong), str(public)], check=True, capture_output=True)
            subprocess.run([signer, "verify", str(wrong)], check=True, capture_output=True)
            with self.assertRaisesRegex(ValueError, "pinned production signer"):
                apk.apk_identity(wrong)
