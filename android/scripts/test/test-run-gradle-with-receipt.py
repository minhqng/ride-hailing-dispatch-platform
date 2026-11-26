import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location(
    "receipt_runner", Path(__file__).parents[1] / "run-gradle-with-receipt.py")
receipt_runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(receipt_runner)


class GradleReceiptTest(unittest.TestCase):
    def test_missing_device_keeps_distinct_failed_receipts(self):
        with tempfile.TemporaryDirectory() as directory:
            offline = {"online": False, "serial": None, "available": []}
            with patch.object(receipt_runner, "select_device", return_value=offline), \
                 patch.object(receipt_runner, "xml_paths", return_value=[]):
                for _ in range(2):
                    self.assertEqual(2, receipt_runner.main([
                        "--task", ":presentation:connectedDebugAndroidTest",
                        "--output-root", directory]))
            receipts = sorted(Path(directory).iterdir())
            self.assertEqual(2, len(receipts))
            for receipt in receipts:
                metadata = json.loads((receipt / "receipt.json").read_text(encoding="utf-8"))
                self.assertEqual("FAIL", metadata["result"])
                self.assertEqual("MISSING", metadata["xmlStatus"])
                self.assertEqual(2, metadata["gradleExitCode"])
                self.assertIn("not started", (receipt / "gradle.txt").read_text(encoding="utf-8"))

    def test_xml_summary_records_case_identity_and_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            receipt = Path(directory)
            (receipt / "xml").mkdir()
            (receipt / "xml" / "TEST-case.xml").write_text(
                '<testsuite><testcase classname="ScreenTest" name="good" />'
                '<testcase classname="ScreenTest" name="bad"><failure /></testcase>'
                '<testcase classname="ScreenTest" name="later"><skipped /></testcase>'
                '</testsuite>', encoding="utf-8")
            result = receipt_runner.summarize_xml(receipt, [{"path": "xml/TEST-case.xml"}])
            self.assertEqual((3, 1, 1, 0, 1),
                             (result["started"], result["passed"], result["failures"],
                              result["errors"], result["skipped"]))
            self.assertEqual("ScreenTest#bad", result["identities"][1]["id"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
