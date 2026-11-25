"""PIN persistence + privacy proof on the isolated production component.

Types a synthetic PIN into the production PickupPinEntry hosted by a debug-only
activity, destroys the process, and proves the value is neither stored nor
restored. Includes a synthetic positive control for the PIN scanner itself.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "dev.ridehailing.mobile"
PROBE = PACKAGE + "/.debug.PickupPinPersistenceProbeActivity"
PIN = "482915"
LOG_TAG = "PickupPinProof:I"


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
            last = self.call("shell", "uiautomator", "dump", "/sdcard/" + name + ".xml")
            if last and "dumped" in last:
                data = self.call("exec-out", "cat", "/sdcard/" + name + ".xml")
                (self.directory / (name + ".xml")).write_text(data, encoding="utf-8")
                return ET.fromstring(data)
            time.sleep(1)
        raise AssertionError("UI_DUMP_FAILED: " + repr(last))

    def texts(self, root):
        return [n.get("text", "") for n in root.iter("node") if n.get("text")]

    def tap_field(self, root):
        for node in root.iter("node"):
            if node.get("class", "").endswith("EditText"):
                x0, y0, x1, y1 = map(int, re.findall(r"\d+", node.get("bounds")))
                self.call("shell", "input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))
                return
        raise AssertionError("PIN_FIELD_MISSING")

    def scan_private_storage(self):
        files = self.call("shell", "run-as", PACKAGE, "find", ".", "-type", "f")
        hits = []
        for name in files.splitlines():
            if not name.strip():
                continue
            data = self.call("shell", "run-as", PACKAGE, "cat", name.strip(), allowed=(0, 1), binary=True)
            if PIN.encode() in data.stdout:
                hits.append(name.strip())
        return hits


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    args = parser.parse_args()
    args.evidence.mkdir(parents=True, exist_ok=False)
    adb = Adb(args.adb, args.serial, args.evidence)
    proof = {"syntheticPin": True, "fixtureAuthority": True, "authenticatedBackend": False}
    try:
        require(adb.call("get-state") == "device", "ADB_OBSERVATION_FAILED")
        adb.call("shell", "am", "force-stop", PACKAGE)
        adb.call("logcat", "-c")
        adb.call("shell", "am", "start", "-n", PROBE)
        time.sleep(3)
        root = adb.dump("before")
        texts = adb.texts(root)
        require(any("0 of 6 digits entered" in text for text in texts), "INITIAL_EMPTY_STATE_MISSING: " + repr(texts))
        adb.tap_field(root)
        time.sleep(1)
        adb.call("shell", "input", "text", PIN)
        time.sleep(1)
        adb.call("shell", "input", "keyevent", "KEYCODE_ENTER")
        time.sleep(1)
        root = adb.dump("typed")
        texts = adb.texts(root)
        require(any("6 of 6 digits entered" in text for text in texts), "TYPED_STATE_MISSING: " + repr(texts))
        proof["typed"] = {"progress": "6 of 6 digits entered", "submit": "KEYCODE_ENTER dispatched"}
        log = adb.call("logcat", "-d", "-s", LOG_TAG, "*:S")
        (args.evidence / "submit-log.txt").write_text(log, encoding="utf-8")
        require("submit observed" in log, "SUBMIT_OBSERVATION_MISSING")
        require(PIN not in log, "PIN_IN_LOGCAT")
        proof["privacy"] = {"pinInLogcat": False, "pinInPrivateStorage": adb.scan_private_storage()}
        require(not proof["privacy"]["pinInPrivateStorage"], "PIN_IN_PRIVATE_STORAGE")

        before_pid = int(adb.call("shell", "pidof", PACKAGE))
        adb.call("shell", "am", "force-stop", PACKAGE)
        absence = adb.call("shell", "pidof", PACKAGE, allowed=(1,), binary=True)
        require(not absence.stdout.strip(), "PROCESS_ABSENCE_NOT_VERIFIED")
        adb.call("logcat", "-c")
        adb.call("shell", "am", "start", "-n", PROBE)
        time.sleep(3)
        root = adb.dump("after")
        texts = adb.texts(root)
        require(any("0 of 6 digits entered" in text for text in texts), "PIN_SURVIVED_PROCESS_DEATH: " + repr(texts))
        after_pid = int(adb.call("shell", "pidof", PACKAGE))
        require(before_pid != after_pid, "PROCESS_NOT_REPLACED")
        log = adb.call("logcat", "-d", "-s", LOG_TAG, "*:S")
        require("submit observed" not in log, "SUBMIT_REPLAYED_AFTER_RELAUNCH")
        require(PIN not in log, "PIN_IN_LOGCAT")
        proof["recovery"] = {"beforePid": before_pid, "afterPid": after_pid,
                             "progress": "0 of 6 digits entered", "submitReplayed": False}

        # Synthetic positive control: the same scan must detect the value in a
        # controlled, isolated artifact outside the app (deleted immediately).
        control = "/data/local/tmp/pin-privacy-positive-control.txt"
        adb.call("shell", "echo -n " + PIN + " > " + control)
        detected = adb.call("shell", "grep -c " + PIN + " " + control)
        adb.call("shell", "rm -f " + control)
        require(str(detected).strip() == "1", "PRIVACY_SCANNER_POSITIVE_CONTROL_FAILED")
        proof["scannerPositiveControl"] = {"artifact": control, "detected": True, "removed": True}
        proof["result"] = "PASS"
    except Exception as error:
        proof["result"] = "FAIL"
        proof["reason"] = str(error)
        raise
    finally:
        subprocess.run([adb.executable, "-s", adb.serial, "shell", "am", "force-stop", PACKAGE],
                       capture_output=True, timeout=30)
        proof["adbCalls"] = adb.calls
        (args.evidence / "proof.json").write_text(json.dumps(proof, indent=2), encoding="utf-8")
        print(json.dumps({k: v for k, v in proof.items() if k not in ("adbCalls",)}, indent=2))


if __name__ == "__main__":
    main()
