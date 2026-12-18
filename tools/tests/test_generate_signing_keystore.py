import base64
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from generate_signing_keystore import REPOSITORY_ROOT, generate_pkcs12_keystore, main


class GenerateSigningKeystoreTest(unittest.TestCase):
    def test_generates_valid_single_line_base64_pkcs12_and_sha256_fingerprint(self):
        result = generate_pkcs12_keystore()
        self.assertEqual("release", result.alias)
        self.assertEqual("android", result.store_password)
        self.assertRegex(result.certificate_sha256, r"^[0-9a-f]{64}$")
        self.assertNotRegex(result.keystore_base64, r"\s")

        decoded = base64.b64decode(result.keystore_base64, validate=True)
        self.assertEqual(result.keystore_bytes, decoded)
        self.assertGreater(len(decoded), 1000)

        with tempfile.TemporaryDirectory() as tmp:
            p12_file = Path(tmp) / "verify.p12"
            p12_file.write_bytes(decoded)
            inspect = subprocess.run(
                [
                    "openssl",
                    "pkcs12",
                    "-in",
                    str(p12_file),
                    "-passin",
                    "pass:android",
                    "-nokeys",
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            self.assertIn("BEGIN CERTIFICATE", inspect.stdout)
            self.assertIn("friendlyName: release", inspect.stdout)

    def test_rejects_short_password_or_whitespace_alias(self):
        with self.assertRaises(ValueError):
            generate_pkcs12_keystore(alias="bad alias")
        with self.assertRaises(ValueError):
            generate_pkcs12_keystore(store_password="123")

    def test_cli_refuses_writing_keystore_inside_repository_by_default(self):
        inside_repo = REPOSITORY_ROOT / "accidental-release.p12"
        rc = main(["--output-p12", str(inside_repo)])
        self.assertEqual(2, rc)
        self.assertFalse(inside_repo.exists())


if __name__ == "__main__":
    unittest.main()
