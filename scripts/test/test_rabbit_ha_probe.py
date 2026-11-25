"""Focused tests for the W14 probe's static/claim helpers (no Docker, no broker)."""
from __future__ import annotations

import importlib.util
import json
import pathlib
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("w14_probe", ROOT / "scripts/test/rabbit-ha-probe.py")
assert SPEC and SPEC.loader
probe = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(probe)


class W14ProbeTests(unittest.TestCase):
    def test_static_profile_is_three_nodes_and_loopback_only(self):
        if probe.yaml is None:
            self.skipTest("PyYAML is required for the static profile check")
        result = probe.static_checks(ROOT)
        self.assertTrue(result["ok"], result)
        checks = {item["check"]: item for item in result["checks"]}
        self.assertEqual(
            sum(1 for item in result["checks"] if item["check"].endswith("port is loopback-only")), 6
        )
        self.assertTrue(checks["exactly three broker nodes"]["ok"])
        self.assertTrue(checks["no node auto-restarts after kill"]["ok"])

    def test_claim_boundary_never_claims_whole_system_ha(self):
        boundary = probe.claim_boundary()
        self.assertIn("The entire system is highly available.", boundary["forbidden"])
        self.assertTrue(any("RabbitMQ 4.3 quorum" in value for value in boundary["allowed"]))
        self.assertTrue(any("PostgreSQL" in value for value in boundary["notProvenByThisProbe"]))

    def test_consumer_ids_reads_only_bounded_message_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "deliveries.jsonl"
            path.write_text(
                json.dumps({"messageId": "11111111-1111-4111-8111-111111111111"}) + "\n"
                + json.dumps({"messageId": "22222222-2222-4222-8222-222222222222"}) + "\n",
                encoding="utf-8",
            )
            self.assertEqual(
                probe.consumer_ids({"delivery": path}),
                {
                    "11111111-1111-4111-8111-111111111111",
                    "22222222-2222-4222-8222-222222222222",
                },
            )

    def test_run_id_policy_is_bounded(self):
        self.assertIsNotNone(probe.re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", "ci-12345"))
        self.assertIsNone(probe.re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", "../escape"))

    def test_wait_for_queue_predicate_can_observe_a_view(self):
        original = probe.queue_view
        try:
            probe.queue_view = lambda *_args, **_kwargs: {"type": "quorum", "members": ["a", "b", "c"]}
            view = probe.wait_for_queue(1, "user", "password", lambda state: state["type"] == "quorum", timeout=1)
            self.assertEqual("quorum", view["type"])
        finally:
            probe.queue_view = original


if __name__ == "__main__":
    unittest.main()
