import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("validator", Path(__file__).parents[1] / "validate-member-d-evidence.py")
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)


class EvidenceValidatorTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.artifact = self.root / "receipt.md"
        self.artifact.write_bytes(b"retained result\n")
        self.manifest = {"fileCount": 1, "files": [{"path": "receipt.md", "size": 16,
            "sha256": hashlib.sha256(self.artifact.read_bytes()).hexdigest()}]}
        self.path = self.root / "evidence-manifest.json"

    def tearDown(self):
        self.temp.cleanup()

    def check(self):
        self.path.write_text(json.dumps(self.manifest), encoding="utf-8")
        return validator.validate(self.path)

    def test_exact_bytes_pass(self):
        self.assertEqual("PASS", self.check()["result"])

    def test_missing_file_fails(self):
        self.artifact.unlink()
        self.assertTrue(any("MISSING:" in e for e in self.check()["failures"]))

    def test_altered_file_fails(self):
        self.artifact.write_bytes(b"altered result!\n")
        self.assertTrue(any("SHA256:" in e for e in self.check()["failures"]))

    def test_wrong_count_fails(self):
        self.manifest["fileCount"] = 2
        self.assertIn("WRONG_COUNT", self.check()["failures"])

    def test_unlisted_receipt_fails(self):
        (self.root / "unlisted.txt").write_text("extra")
        self.assertEqual("FAIL", self.check()["result"])

    def test_missing_external_is_not_skipped(self):
        self.manifest["external"] = [{"path": str(self.root / "external.txt"), "size": 1, "sha256": "0" * 64}]
        self.assertTrue(any("MISSING:" in e for e in self.check()["failures"]))

    def test_external_hash_drift_fails(self):
        external = self.root.parent / (self.root.name + "-external.txt")
        try:
            external.write_bytes(b"changed")
            self.manifest["external"] = [{"path": str(external), "size": 7, "sha256": "0" * 64}]
            self.assertTrue(any("SHA256:" in e for e in self.check()["failures"]))
        finally:
            external.unlink(missing_ok=True)

    def test_broken_local_link_fails(self):
        self.artifact.write_text("[missing](absent.xml)")
        self.manifest["files"][0].update(size=self.artifact.stat().st_size,
            sha256=hashlib.sha256(self.artifact.read_bytes()).hexdigest())
        self.assertTrue(any("BROKEN_LINK:" in e for e in self.check()["failures"]))

    def test_duplicate_manifest_path_fails(self):
        self.manifest["files"].append(dict(self.manifest["files"][0]))
        self.manifest["fileCount"] = 2
        result = self.check()
        self.assertEqual("FAIL", result["result"])
        self.assertIn("DUPLICATE_PATH: receipt.md", result["failures"])

    def test_missing_repository_reference_fails(self):
        self.manifest["repositoryReferences"] = ["../../../missing-source.kt"]
        result = self.check()
        self.assertEqual("FAIL", result["result"])
        self.assertIn("MISSING_REPOSITORY_REFERENCE: ../../../missing-source.kt", result["failures"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
