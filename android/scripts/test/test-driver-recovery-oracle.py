"""Discriminating contract tests for the new decision logic, separate from the 45 wrapper contracts."""
from copy import deepcopy
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("oracle", Path(__file__).parents[1] / "driver-recovery-navigation-proof.py")
oracle = importlib.util.module_from_spec(spec)
spec.loader.exec_module(oracle)


def observed(pid):
    return {"complete": True, "adb": "device", "fgs": "ABSENT_VERIFIED", "pid": pid,
        "startup": {"role": "DRIVER", "sessionId": "session-a", "driverReads": 1},
        "home": {"route": "DriverHome", "texts": ["Driver Dashboard", "Active Trip"], "activeTrip": True},
        "driver": {"role": "DRIVER", "sessionId": "session-a", "driverId": "driver-a", "epoch": 2, "tripId": "trip-a", "reservationId": "reservation-a"},
        "action": "View Trip Details", "afterAction": {"route": "DriverTrip", "tripArgument": "trip-a", "texts": ["Driver Accepted"], "buttons": [{"text": "Start Ride", "enabled": False}]},
        "trip": {"tripId": "trip-a", "requestedTripId": "trip-a", "driverId": "driver-a", "reservationId": "reservation-a", "round": 3, "version": 12, "state": "DRIVER_ACCEPTED"},
        "acceptDispatches": 0, "mutations": dict.fromkeys(("start", "complete", "unable", "online", "offline"), 0)}


class RecoveryOracleTest(unittest.TestCase):
    def setUp(self):
        self.before, self.after = observed(100), observed(200)

    def check(self, reason):
        with self.assertRaisesRegex(AssertionError, reason):
            oracle.validate_observations(self.before, self.after, "DRIVER_ACCEPTED")

    def test_continuity(self):
        self.assertTrue(oracle.validate_observations(self.before, self.after, "DRIVER_ACCEPTED"))

    def test_refetch_skipped(self):
        self.after["startup"]["driverReads"] = 0
        self.check("CANONICAL_REFETCH_SKIPPED")

    def test_wrong_actual_route(self):
        self.after["home"]["route"] = "DriverTrip"
        self.check("WRONG_ACTUAL_ROUTE")

    def test_wrong_trip(self):
        self.after["trip"]["tripId"] = "obsolete-trip"
        self.check("WRONG_TRIP_IDENTITY")

    def test_wrong_reservation(self):
        self.after["trip"]["reservationId"] = "obsolete-reservation"
        self.check("WRONG_RESERVATION")

    def test_wrong_round(self):
        self.after["trip"]["round"] = 4
        self.check("UNEXPECTED_MATCHING_ROUND")

    def test_wrong_session(self):
        self.after["startup"]["sessionId"] = "session-b"
        self.check("WRONG_SESSION")

    def test_wrong_role(self):
        self.after["startup"]["role"] = "RIDER"
        self.check("WRONG_ROLE")

    def test_missing_required_state(self):
        self.after["driver"]["tripId"] = None
        self.check("MISSING_CURRENT_ASSIGNMENT")

    def test_original_defective_missing_assignment_accepted_screen(self):
        self.after["home"]["activeTrip"] = False
        self.after["home"]["texts"] = ["Driver Accepted", "Unable to Pick Up"]
        self.after["driver"]["tripId"] = None
        self.check("STALE_TRIP_UI")

    def test_duplicate_measured_accept(self):
        self.after["acceptDispatches"] = 2
        self.check("ACCEPT_REPLAY")

    def test_duplicate_start_and_complete(self):
        for operation in ("start", "complete"):
            self.after = observed(200)
            self.after["mutations"][operation] = 2
            self.check("BUSINESS_MUTATION_REPLAY")

    def test_incomplete_proof(self):
        self.after["complete"] = False
        self.check("INCOMPLETE_PROOF")

    def test_adb_failure(self):
        self.after["adb"] = "offline"
        self.check("ADB_OBSERVATION_FAILED")

    def test_counter_not_instrumented_is_not_zero(self):
        self.after["acceptDispatches"] = None
        self.check("ACCEPT_REPLAY")

    def test_unknown_outcome_is_not_success(self):
        self.after["trip"]["state"] = "UNKNOWN"
        self.check("WRONG_TRIP_UI")

    def test_legitimate_resource_change_follows_fresh_canonical_identity(self):
        for k in ("tripId", "reservationId"):
            self.after["driver"][k] += "-new"
            self.after["trip"][k] += "-new"
        self.after["trip"]["requestedTripId"] = self.after["trip"]["tripId"]
        self.after["afterAction"]["tripArgument"] = self.after["trip"]["tripId"]
        self.after["trip"]["round"] = 4
        self.assertTrue(oracle.validate_observations(self.before, self.after, "DRIVER_CANONICAL_CHANGE"))

    def test_superseded_or_terminal_assignment_cannot_keep_trip_actions(self):
        for scenario in ("DRIVER_SUPERSEDED", "DRIVER_TERMINAL"):
            self.after = observed(200)
            self.after["action"] = None
            self.after["home"]["activeTrip"] = False
            self.after["driver"]["tripId"] = self.after["driver"]["reservationId"] = None
            self.after["trip"] = None
            self.assertTrue(oracle.validate_observations(self.before, self.after, scenario))

    def test_unavailable_read_cannot_keep_stale_trip(self):
        self.after["action"] = None
        self.after["home"]["activeTrip"] = False
        self.after["driver"] = self.after["trip"] = None
        self.assertTrue(oracle.validate_observations(self.before, self.after, "DRIVER_UNKNOWN_READ"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
