"""Production DriverHome permission lifecycle proof on an isolated API 36 emulator.

Real taps through the production runtime-permission launcher and OS dialog provide
first denial and permanent denial. The final grant uses `pm grant` after a real
Settings round-trip; that seeding scope is recorded instead of a human grant tap.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "dev.ridehailing.mobile"
PROBE = PACKAGE + "/.debug.DriverRecoveryProbeActivity"
LOG_TAG = "DriverNavigationProof:I"
PERMISSIONS = ("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")
FGS = PACKAGE + "/.service.LocationForegroundService"


def require(condition, reason):
    if not condition:
        raise AssertionError(reason)


class Adb:
    def __init__(self, executable, serial, directory):
        self.executable, self.serial, self.directory = executable, serial, directory
        self.calls = []

    def call(self, *args, allowed=(0,), binary=False):
        try:
            result = subprocess.run([self.executable, "-s", self.serial, *args], capture_output=True, timeout=30)
        except subprocess.TimeoutExpired as error:
            raise AssertionError("ADB_COMMAND_TIMEOUT") from error
        self.calls.append({"args": args, "exit": result.returncode, "stderr": result.stderr.decode(errors="replace")})
        require(result.returncode in allowed, "ADB_OBSERVATION_FAILED: " + repr(self.calls[-1]))
        return result if binary else result.stdout.decode(errors="replace").strip()

    def dump(self, name):
        last = ""
        for _ in range(6):
            last = self.call("shell", "uiautomator", "dump", "/sdcard/" + name + ".xml", allowed=(0,))
            if last and "dumped" in last:
                data = self.call("exec-out", "cat", "/sdcard/" + name + ".xml")
                (self.directory / (name + ".xml")).write_text(data, encoding="utf-8")
                return ET.fromstring(data)
            time.sleep(1)
        raise AssertionError("UI_DUMP_FAILED: " + repr(last))

    def texts(self, root):
        return [n.get("text", "") for n in root.iter("node") if n.get("text")]

    def tap(self, root, needle):
        for node in root.iter("node"):
            if needle in node.get("text", ""):
                x0, y0, x1, y1 = map(int, re.findall(r"\d+", node.get("bounds")))
                self.call("shell", "input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))
                return True
        return False

    def top_activity(self):
        output = self.call("shell", "dumpsys", "activity", "activities")
        return next((line.strip() for line in output.splitlines() if "topResumedActivity" in line), "")

    def permission_flags(self):
        output = self.call("shell", "dumpsys", "package", PACKAGE)
        matches = re.findall(r"android\.permission\.ACCESS_(?:FINE|COARSE)_LOCATION: granted=(\w+), flags=\[([^\]]*)\]", output)
        require(len(matches) == 2, "PERMISSION_FLAGS_UNAVAILABLE")
        return {
            "fine": {"granted": matches[0][0], "flags": re.sub(r"\s+", " ", matches[0][1]).strip()},
            "coarse": {"granted": matches[1][0], "flags": re.sub(r"\s+", " ", matches[1][1]).strip()},
        }

    def fgs(self):
        output = self.call("shell", "dumpsys", "activity", "services", PACKAGE)
        (self.directory / "fgs.txt").write_text(output, encoding="utf-8")
        if "ServiceRecord{" not in output:
            return {"present": False}
        require("isForeground=true" in output, "FGS_NOT_FOREGROUND")
        return {
            "present": True,
            "identity": re.search(r"ServiceRecord\{([^\s}]+)", output).group(1),
            "lastStartId": int(re.search(r"lastStartId=(\d+)", output).group(1)),
            "foreground": True,
        }

    def probe_events(self):
        log = self.call("logcat", "-d", "-s", LOG_TAG, "*:S")
        events = []
        for line in log.splitlines():
            start = line.find('{"kind"')
            if start >= 0:
                events.append(json.loads(line[start:]))
        return events

    def mutations(self):
        events = self.probe_events()
        kinds = ("start", "complete", "unable", "online", "offline")
        return {kind: sum(e["kind"] == "mutation" and e.get("operation") == kind for e in events) for kind in kinds}


def require_state(adb, expected_text, forbidden=(), label="STATE"):
    root = adb.dump(label.lower().replace(" ", "-"))
    texts = adb.texts(root)
    require(any(expected_text in text for text in texts), label + "_MISSING: " + expected_text + " in " + repr(texts))
    for text in forbidden:
        require(not any(text in value for value in texts), label + "_UNEXPECTED: " + text)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    args = parser.parse_args()
    args.evidence.mkdir(parents=True, exist_ok=False)
    adb = Adb(args.adb, args.serial, args.evidence)
    proof = {"fixtureAuthority": True, "authenticatedBackend": False,
             "trueHumanGrant": False, "grantScope": "ADB_SEEDED_AFTER_SETTINGS_ROUND_TRIP"}
    try:
        require(adb.call("get-state") == "device", "ADB_OBSERVATION_FAILED")
        require(adb.call("shell", "getprop", "ro.build.version.sdk") == "36", "WRONG_API")

        # A. Fresh install state: no grants, no FGS, production shows Not Requested.
        adb.call("shell", "pm", "clear", PACKAGE)
        adb.call("shell", "am", "force-stop", PACKAGE)
        adb.call("logcat", "-c")
        adb.call("shell", "am", "start", "-n", PROBE, "--ez", "seed", "true", "--es", "scenario", "ACCEPTED")
        time.sleep(2)
        require_state(adb, "Not Requested", forbidden=("Permission Denied", "Permanently Denied"), label="INITIAL")
        proof["initial"] = {"permissions": adb.permission_flags(), "fgs": adb.fgs(), "top": adb.top_activity()}
        require(proof["initial"]["permissions"]["fine"]["granted"] == "false", "INITIAL_GRANTED_UNEXPECTED")
        require(not proof["initial"]["fgs"]["present"], "ILLEGAL_FGS_BEFORE_PERMISSION")

        # B. First real denial: OS dialog -> Denied (rationale still available).
        root = adb.dump("initial-action")
        require(adb.tap(root, "Grant Location Access"), "GRANT_ACTION_MISSING")
        time.sleep(2)
        dialog = adb.dump("dialog-1")
        proof["dialog1"] = adb.texts(dialog)
        require("access this device" in " ".join(proof["dialog1"]), "OS_PERMISSION_DIALOG_MISSING")
        require(adb.tap(dialog, "allow"), "DIALOG_DENY_MISSING")
        time.sleep(2)
        require_state(adb, "Permission Denied", forbidden=("Permanently Denied",), label="FIRST_DENIAL")
        proof["firstDenial"] = {"permissions": adb.permission_flags(), "fgs": adb.fgs(), "mutations": adb.mutations()}
        require(proof["firstDenial"]["permissions"]["fine"]["granted"] == "false", "FIRST_DENIAL_GRANTED")
        require("USER_SET" in proof["firstDenial"]["permissions"]["fine"]["flags"], "USER_SET_MISSING")
        require(not proof["firstDenial"]["fgs"]["present"], "ILLEGAL_FGS_AFTER_FIRST_DENIAL")
        require(all(value == 0 for value in proof["firstDenial"]["mutations"].values()), "BUSINESS_MUTATION_WHILE_DENIED")

        # C. Second real denial: OS dialog -> PermanentlyDenied with USER_FIXED.
        root = adb.dump("denied-action")
        require(adb.tap(root, "Grant Location Access"), "GRANT_ACTION_MISSING")
        time.sleep(2)
        dialog = adb.dump("dialog-2")
        proof["dialog2"] = adb.texts(dialog)
        require(adb.tap(dialog, "allow"), "DIALOG_DENY_MISSING")
        time.sleep(2)
        require_state(adb, "Permanently Denied", forbidden=("Permission Denied",), label="SECOND_DENIAL")
        require_state(adb, "Open App Settings", label="SECOND_DENIAL")
        proof["secondDenial"] = {"permissions": adb.permission_flags(), "fgs": adb.fgs(), "mutations": adb.mutations()}
        require("USER_FIXED" in proof["secondDenial"]["permissions"]["fine"]["flags"], "USER_FIXED_MISSING")
        require(not proof["secondDenial"]["fgs"]["present"], "ILLEGAL_FGS_AFTER_SECOND_DENIAL")
        require(all(value == 0 for value in proof["secondDenial"]["mutations"].values()), "BUSINESS_MUTATION_WHILE_DENIED")

        # D. Real Settings action and return through the production destination.
        root = adb.dump("permanent-action")
        require(adb.tap(root, "Open App Settings"), "SETTINGS_ACTION_MISSING")
        time.sleep(3)
        settings_top = adb.top_activity()
        proof["settingsTop"] = settings_top
        require("com.android.settings" in settings_top, "SETTINGS_NOT_OPENED")
        adb.call("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(3)
        proof["returnTop"] = adb.top_activity()
        require(PACKAGE in proof["returnTop"], "APP_NOT_RESUMED_FROM_SETTINGS")
        require_state(adb, "Permanently Denied", label="AFTER_SETTINGS_RETURN")
        require(not adb.fgs()["present"], "ILLEGAL_FGS_AFTER_SETTINGS_RETURN")

        # E. Legitimate OS grant (ADB-seeded scope), real app resume, single tracking start.
        for permission in PERMISSIONS:
            adb.call("shell", "pm", "grant", PACKAGE, permission)
        adb.call("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(2)
        adb.call("shell", "am", "start", "-n", PROBE)
        time.sleep(3)
        # Tracking start legitimately asks for notification permission on API 33+;
        # denying it never stops the foreground service.
        root = adb.dump("post-grant")
        if "GrantPermissionsActivity" in adb.top_activity():
            require(adb.tap(root, "allow"), "NOTIFICATION_DIALOG_UNHANDLED")
            time.sleep(2)
            root = adb.dump("post-grant")
        require_state(adb, "Precise Location Granted", forbidden=("Permanently Denied",), label="GRANT_RECOVERY")
        granted_fgs = adb.fgs()
        proof["grantRecovery"] = {"permissions": adb.permission_flags(), "fgs": granted_fgs,
                                  "mutations": adb.mutations(), "top": adb.top_activity()}
        require(proof["grantRecovery"]["permissions"]["fine"]["granted"] == "true", "GRANT_NOT_OBSERVED")
        require(granted_fgs["present"], "LEGAL_FGS_NOT_STARTED")
        require(granted_fgs["lastStartId"] == 1, "DUPLICATE_TRACKING_START")
        require(all(value == 0 for value in proof["grantRecovery"]["mutations"].values()), "DUPLICATE_BUSINESS_MUTATION")
        proof["result"] = "PASS"
    except Exception as error:
        proof["result"] = "FAIL"
        proof["reason"] = str(error)
        raise
    finally:
        try:
            subprocess.run([adb.executable, "-s", adb.serial, "shell", "am", "force-stop", PACKAGE],
                           capture_output=True, timeout=30)
            subprocess.run([adb.executable, "-s", adb.serial, "shell", "pm", "clear", PACKAGE],
                           capture_output=True, timeout=30)
        finally:
            proof["cleanup"] = "APP_DATA_CLEARED_AND_FORCE_STOPPED"
            proof["adbCalls"] = adb.calls
            (args.evidence / "proof.json").write_text(json.dumps(proof, indent=2), encoding="utf-8")
            print(json.dumps({k: v for k, v in proof.items() if k not in ("adbCalls", "dialog1", "dialog2")}, indent=2))


if __name__ == "__main__":
    main()
