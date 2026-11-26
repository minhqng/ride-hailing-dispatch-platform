"""Process-death proof using production navigation with explicitly labelled canonical fixtures."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "dev.ridehailing.mobile"
SCENARIOS = {
    "DRIVER_OFFER": "OFFER", "DRIVER_OFFER_UNAVAILABLE": "OFFER_UNAVAILABLE",
    "DRIVER_ACCEPTED": "ACCEPTED", "DRIVER_READY_TO_START": "READY_TO_START",
    "DRIVER_IN_PROGRESS": "IN_PROGRESS", "DRIVER_MISSING_MARKER": "MISSING_MARKER",
    "DRIVER_MARKERLESS_ASSIGNMENT": "MARKERLESS_ASSIGNMENT", "DRIVER_SUPERSEDED": "SUPERSEDED",
    "DRIVER_UNKNOWN_READ": "UNKNOWN_READ", "DRIVER_WRONG_ROLE": "WRONG_ROLE",
    "DRIVER_CHANGED_IDENTITY": "CHANGED_IDENTITY", "DRIVER_REFETCH_SKIPPED": "REFETCH_SKIPPED",
    "DRIVER_TERMINAL": "TERMINAL", "DRIVER_CANONICAL_CHANGE": "CANONICAL_CHANGE",
}


def require(condition, reason):
    if not condition:
        raise AssertionError(reason)


def validate_observations(before, after, scenario):
    """Expected continuity comes from an independently captured pre-kill observation."""
    for observation in (before, after):
        require(observation.get("complete") is True, "INCOMPLETE_PROOF")
        require(observation.get("adb") == "device", "ADB_OBSERVATION_FAILED")
        require(observation.get("fgs") == "ABSENT_VERIFIED", "FGS_OBSERVATION_FAILED")
        require(observation.get("pid", 0) > 0, "PID_OBSERVATION_FAILED")
        home = observation["home"]
        require(not any(text in home["texts"] for text in ("Driver Accepted", "Start Ride", "Complete Ride", "Unable to Pick Up")), "STALE_TRIP_UI")
        require(observation.get("acceptDispatches") == 0, "ACCEPT_REPLAY")
        require(all(observation.get("mutations", {}).get(k) == 0 for k in ("start", "complete", "unable", "online", "offline")), "BUSINESS_MUTATION_REPLAY")
        expected_role = "RIDER" if scenario == "DRIVER_WRONG_ROLE" else "DRIVER"
        require(observation["startup"].get("role") == expected_role, "WRONG_ROLE")
        require(observation["startup"].get("sessionId"), "MISSING_SESSION")
        if expected_role == "DRIVER":
            require(observation["startup"].get("driverReads", 0) >= 1, "CANONICAL_REFETCH_SKIPPED")
            require(home["route"] == "DriverHome", "WRONG_ACTUAL_ROUTE")
        else:
            require("RiderHome" in home["route"], "WRONG_ACTUAL_ROUTE")
            require(not observation.get("driver"), "WRONG_ROLE_DRIVER_READ")
        driver = observation.get("driver")
        if driver:
            require(driver.get("role") == expected_role, "WRONG_ROLE")
            require(driver.get("sessionId") == observation["startup"]["sessionId"], "WRONG_SESSION")
            require(driver.get("driverId") and driver.get("epoch", 0) > 0, "MISSING_DRIVER_IDENTITY")
        action = observation.get("action")
        if action == "View Trip Details":
            require(home.get("activeTrip") is True and driver and driver.get("tripId"), "MISSING_CURRENT_ASSIGNMENT")
            route, trip = observation["afterAction"], observation.get("trip")
            require(route["route"] == "DriverTrip", "WRONG_ACTUAL_ROUTE")
            require(trip is not None, "MISSING_TRIP_REFETCH")
            require(route.get("tripArgument") == driver["tripId"] == trip.get("requestedTripId") == trip.get("tripId"), "WRONG_TRIP_IDENTITY")
            require(driver.get("reservationId") == trip.get("reservationId"), "WRONG_RESERVATION")
            require(driver["driverId"] == trip.get("driverId"), "WRONG_DRIVER_IDENTITY")
            require(isinstance(trip.get("round"), int) and trip["round"] >= 0, "MISSING_MATCHING_ROUND")
            expected_text = {"DRIVER_ACCEPTED": "Driver Accepted", "READY_TO_START": "Ready to Start", "IN_PROGRESS": "Ride In Progress"}.get(trip.get("state"))
            require(expected_text and expected_text in route["texts"], "WRONG_TRIP_UI")
            require(not any(n["enabled"] for n in route["buttons"] if n["text"].startswith("Start Ride")), "UNVERIFIED_START_ENABLED")
        elif action == "Contract fixture: open offer":
            require(observation["afterAction"]["route"] == "DriverOffer", "WRONG_ACTUAL_ROUTE")
            require(observation.get("offerReads", 0) > 0, "OFFER_REFETCH_SKIPPED")
            require("Accept offer" not in observation["afterAction"]["texts"], "INCOMPLETE_ACCEPT_CONTEXT_ACTIONABLE")
            require(observation.get("trip") is None, "OFFER_INVENTED_ASSIGNMENT")
        else:
            require(not home.get("activeTrip") and observation.get("trip") is None, "STALE_TRIP_UI")
    require(before["pid"] != after["pid"], "PROCESS_NOT_REPLACED")
    require(before["startup"]["sessionId"] == after["startup"]["sessionId"], "WRONG_SESSION")
    old, new = before.get("driver"), after.get("driver")
    if old and new:
        require(old["driverId"] == new["driverId"] and old["epoch"] == new["epoch"], "WRONG_DRIVER_IDENTITY")
        if scenario not in ("DRIVER_SUPERSEDED", "DRIVER_TERMINAL", "DRIVER_CANONICAL_CHANGE"):
            require(old.get("tripId") == new.get("tripId"), "WRONG_TRIP_IDENTITY")
            require(old.get("reservationId") == new.get("reservationId"), "WRONG_RESERVATION")
    if before.get("trip") and after.get("trip"):
        old, new = before["trip"], after["trip"]
        if scenario == "DRIVER_CANONICAL_CHANGE":
            require(new["round"] > old["round"] and new["tripId"] != old["tripId"], "CANONICAL_EVOLUTION_NOT_OBSERVED")
        else:
            require(old["round"] == new["round"], "UNEXPECTED_MATCHING_ROUND")
            require(new["version"] >= old["version"], "VERSION_REGRESSION")
    if scenario in ("DRIVER_SUPERSEDED", "DRIVER_TERMINAL", "DRIVER_UNKNOWN_READ"):
        require(after.get("action") is None and after.get("trip") is None, "STALE_TRIP_UI")
    if scenario == "DRIVER_MARKERLESS_ASSIGNMENT":
        require(after.get("action") == "View Trip Details", "CANONICAL_ASSIGNMENT_DENIED")
    return True


class Adb:
    def __init__(self, executable, serial, directory):
        self.executable, self.serial, self.directory = executable, serial, directory
        self.calls = []

    def call(self, *args, allowed=(0,), binary=False):
        try:
            result = subprocess.run([self.executable, "-s", self.serial, *args], capture_output=True, timeout=20)
        except subprocess.TimeoutExpired as error:
            raise AssertionError("ADB_COMMAND_TIMEOUT") from error
        self.calls.append({"args": args, "exit": result.returncode, "stderr": result.stderr.decode(errors="replace")})
        require(result.returncode in allowed, "ADB_OBSERVATION_FAILED: " + repr(self.calls[-1]))
        return result if binary else result.stdout.decode(errors="replace").strip()

    def events(self):
        log = self.call("logcat", "-d", "-s", "DriverNavigationProof:I", "*:S")
        events = []
        for line in log.splitlines():
            start = line.find('{"kind"')
            if start >= 0:
                events.append(json.loads(line[start:]))
        return events

    def ui(self, name):
        self.call("shell", "uiautomator", "dump", "/sdcard/d-phase2-proof.xml")
        data = self.call("exec-out", "cat", "/sdcard/d-phase2-proof.xml")
        (self.directory / (name + ".xml")).write_text(data, encoding="utf-8")
        root = ET.fromstring(data)
        return [{"text": n.get("text", ""), "enabled": n.get("enabled") == "true", "bounds": n.get("bounds", ""), "clickable": n.get("clickable") == "true"} for n in root.iter("node")]

    def capture(self, name):
        deadline = time.monotonic() + 35
        while time.monotonic() < deadline:
            events = self.events()
            if any(e["kind"] == "navigation" for e in events):
                break
            time.sleep(.3)
        nodes = self.ui(name)
        events = self.events()
        startup = next(e for e in events if e["kind"] == "startup")
        routes = [e for e in events if e["kind"] == "navigation"]
        route = routes[-1]
        route = {**route, "texts": [n["text"] for n in nodes], "buttons": [n for n in nodes if n["clickable"]]}
        return events, route, nodes, startup

    def observe(self, name):
        events, home, nodes, startup = self.capture(name + "-home")
        driver_reads = [e for e in events if e["kind"] == "driverRead" and e.get("driverId")]
        driver = driver_reads[-1] if driver_reads else None
        home["activeTrip"] = "Active Trip" in home["texts"]
        action = next((label for label in ("View Trip Details", "Contract fixture: open offer") if label in home["texts"]), None)
        after_action = None
        if action:
            target = next(n for n in nodes if n["text"] == action)
            bounds = list(map(int, re.findall(r"\d+", target["bounds"])))
            self.call("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))
            time.sleep(.5)
            events, after_action, _, _ = self.capture(name + "-action")
        trip_reads = [e for e in events if e["kind"] == "tripRead"]
        route_events = [e for e in events if e["kind"] == "navigation"]
        require(route_events, "INCOMPLETE_PROOF")
        fgs = self.call("shell", "dumpsys", "activity", "services", PACKAGE)
        (self.directory / (name + "-fgs.txt")).write_text(fgs, encoding="utf-8")
        require("ACTIVITY MANAGER SERVICES" in fgs and not re.search(r"ServiceRecord.*LocationForegroundService", fgs), "FGS_OBSERVATION_FAILED")
        return {"complete": True, "adb": self.call("get-state"), "pid": int(self.call("shell", "pidof", PACKAGE)),
                "startup": startup, "home": home, "driver": driver, "action": action, "afterAction": after_action,
                "trip": trip_reads[-1] if trip_reads else None, "offerReads": sum(e["kind"] == "offerRead" for e in events),
                "acceptDispatches": max((e["count"] for e in events if e["kind"] == "acceptDispatch"), default=None),
                "mutations": {key: sum(e["kind"] == "mutation" and e.get("operation") == key for e in events) for key in ("start", "complete", "unable", "online", "offline")},
                "fgs": "ABSENT_VERIFIED", "events": events}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--scenario", choices=SCENARIOS, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    # Negative controls must fail the oracle for the intended reason; any other failure stays FAIL.
    parser.add_argument("--expect-reject", default=None)
    args = parser.parse_args()
    args.evidence.mkdir(parents=True, exist_ok=False)
    adb = Adb(args.adb, args.serial, args.evidence)
    proof = {"scenario": args.scenario, "fixtureAuthority": True, "authenticatedBackend": False}
    try:
        require(adb.call("get-state") == "device", "ADB_OBSERVATION_FAILED")
        require(adb.call("shell", "getprop", "ro.build.version.sdk") == "36", "WRONG_API")
        adb.call("shell", "am", "force-stop", PACKAGE)
        adb.call("logcat", "-c")
        adb.call("shell", "am", "start", "-n", PACKAGE + "/.debug.DriverRecoveryProbeActivity", "--ez", "seed", "true", "--es", "scenario", SCENARIOS[args.scenario])
        proof["before"] = adb.observe("before")
        (args.evidence / "before.json").write_text(json.dumps(proof["before"], indent=2), encoding="utf-8")
        adb.call("shell", "am", "force-stop", PACKAGE)
        absence = adb.call("shell", "pidof", PACKAGE, allowed=(1,), binary=True)
        require(not absence.stdout.strip() and not absence.stderr.strip() and adb.call("get-state") == "device", "PROCESS_ABSENCE_NOT_VERIFIED")
        proof["absence"] = "TRANSPORT_CONFIRMED"
        adb.call("logcat", "-c")
        adb.call("shell", "am", "start", "-n", PACKAGE + "/.debug.DriverRecoveryProbeActivity")
        proof["after"] = adb.observe("after")
        validate_observations(proof["before"], proof["after"], args.scenario)
        proof["result"] = "PASS"
    except Exception as error:
        if args.expect_reject and str(error) == args.expect_reject:
            proof["result"] = "REJECTED_AS_EXPECTED"
            proof["reason"] = str(error)
        else:
            proof["result"] = "FAIL"
            proof["reason"] = str(error)
            raise
    finally:
        proof["adbCalls"] = adb.calls
        (args.evidence / "proof.json").write_text(json.dumps(proof, indent=2), encoding="utf-8")
        print(json.dumps({k: v for k, v in proof.items() if k not in ("before", "after", "adbCalls")}))


if __name__ == "__main__":
    main()
