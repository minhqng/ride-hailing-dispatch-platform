"""Run only against the disposable CI/local Compose project; kills Payment."""
import json, subprocess, time, urllib.request, urllib.error, uuid
BASE = "http://127.0.0.1:8085/dev/payment/operations/"
def request(path, body=None):
    req = urllib.request.Request(BASE + path, data=None if body is None else json.dumps(body).encode(),
        headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=15) as response: return response.status, json.load(response)
    except urllib.error.HTTPError as error: return error.code, json.load(error)
for operation in ("Authorize", "Capture", "Void"):
    trip, key = str(uuid.uuid4()), str(uuid.uuid4())
    body = dict(tripId=trip, operationType=operation, amountMinor=1000, currency="USD", mode="TIMEOUT_AFTER_EFFECT")
    if operation != "Authorize":
        auth = key + "-auth"
        assert request(auth, dict(body, operationType="Authorize", mode="SUCCESS"))[0] == 200
        body["authorizationOperationKey"] = auth
    status, first = request(key, body)
    assert status == 504 and first["providerEffectOccurred"]
    subprocess.run(["docker", "compose", "kill", "-s", "SIGKILL", "payment"], check=True)
    subprocess.run(["docker", "compose", "up", "-d", "--wait", "--wait-timeout", "120", "payment"], check=True)
    status, replay = request(key, dict(body, mode="SUCCESS"))
    assert status == 200 and replay["operationId"] == first["operationId"]
    assert replay["providerEffectId"] == first["providerEffectId"]
    assert request(key, dict(body, amountMinor=999))[0] == 409
    assert request(key + "/reconcile")[1]["outcome"] in ("AUTHORIZED", "CAPTURED", "VOIDED")
key = str(uuid.uuid4())
body = dict(tripId=str(uuid.uuid4()), operationType="Authorize", amountMinor=1000, currency="USD", mode="TIMEOUT_BEFORE_EFFECT")
assert request(key, body)[0] == 504
assert request(key, dict(body, mode="SUCCESS"))[0] == 504
assert request(key + "/reconcile")[1]["outcome"] == "PENDING"
assert request(key + "/retry", {"mode": "SUCCESS"})[1]["providerEffectOccurred"]
print("PASS: real process crash/restart, stable replay, conflict and explicit same-key recovery")
