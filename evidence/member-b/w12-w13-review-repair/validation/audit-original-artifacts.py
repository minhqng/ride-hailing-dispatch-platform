#!/usr/bin/env python3
"""Read-only original manifest, protected identity and ancestry audit."""
import hashlib
import json
import pathlib
import subprocess
import zipfile

ROOT = pathlib.Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
OUT = pathlib.Path(__file__).resolve().parent
W12 = "f6372c4757a6a4e239e07e2cf6bc2f0f6d033337"
W13 = "1bf85164c19ea93419a030ab119572786069d217"
MAIN = "f32aa6b14c441650242d603b039bf1f096861bd8"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()


result = {"originals": [], "errors": []}
lineage = []
archive_root = OUT.parent / "lineage"
archive_root.mkdir(exist_ok=True)
for directory, expected in (("w12-observability-resilience", 15), ("w13-performance", 245)):
    base = ROOT / "evidence/member-b" / directory
    path = base / "evidence-manifest.json"
    retained = subprocess.check_output(["git", "show", W13 + ":" + path.relative_to(ROOT).as_posix()], cwd=ROOT)
    if path.read_bytes() != retained:
        result["errors"].append(f"Original manifest changed: {directory}")
    manifest = json.loads(retained)
    entries = manifest["artifacts"]
    if len(entries) != expected:
        result["errors"].append(f"Original manifest entry count changed: {directory}")
    week = "w12" if expected == 15 else "w13"
    authored_root = pathlib.Path("D:/ride-hailing-b-w12-observability" if week == "w12" else "D:/ride-hailing-b-w13-performance") / "evidence/member-b" / directory
    archive_path = archive_root / f"original-{week}-evidence.zip"
    if not archive_path.exists():
        if not authored_root.exists():
            raise SystemExit(f"Original byte source unavailable: {authored_root}")
        with zipfile.ZipFile(archive_path, "x", compression=zipfile.ZIP_DEFLATED) as archive:
            for entry in entries:
                canonical_path = pathlib.PureWindowsPath(entry["path"]).as_posix()
                source = authored_root / canonical_path
                if not source.resolve().is_relative_to(authored_root.resolve()):
                    raise SystemExit("Original manifest path escapes its evidence root")
                content = source.read_bytes()
                if len(content) != entry["bytes"] or hashlib.sha256(content).hexdigest() != entry["sha256"]:
                    raise SystemExit(f"Original authored bytes do not match manifest: {source}")
                archive.writestr(canonical_path, content)
            archive.writestr("evidence-manifest.json", (authored_root / "evidence-manifest.json").read_bytes())
    normalized = 0
    with zipfile.ZipFile(archive_path) as archive:
        if json.loads(archive.read("evidence-manifest.json")) != manifest:
            result["errors"].append(f"Archived original manifest record drift: {directory}")
        for entry in entries:
            canonical_path = pathlib.PureWindowsPath(entry["path"]).as_posix()
            content = archive.read(canonical_path)
            git_path = (base / canonical_path).relative_to(ROOT).as_posix()
            committed = subprocess.check_output(["git", "show", W13 + ":" + git_path], cwd=ROOT)
            current = subprocess.check_output(["git", "show", "HEAD:" + git_path], cwd=ROOT)
            matches = len(content) == entry["bytes"] and hashlib.sha256(content).hexdigest() == entry["sha256"]
            if not matches or current != committed:
                result["errors"].append(f"Original byte/blob drift: {directory}/{entry['path']}")
            eol_only = content != committed and content.replace(b"\r\n", b"\n") == committed
            if content != committed and not eol_only:
                result["errors"].append(f"Unexplained original authored/Git difference: {git_path}")
            normalized += int(eol_only)
            lineage.append({"path": git_path, "authoredBytes": len(content),
                            "authoredSha256": hashlib.sha256(content).hexdigest(),
                            "gitBlobBytes": len(committed), "gitBlobSha256": hashlib.sha256(committed).hexdigest(),
                            "difference": "PRE_EXISTING_CRLF_TO_LF_CHECKIN" if eol_only else "IDENTICAL",
                            "manifestMatchesArchivedBytes": matches})
    result["originals"].append({"directory": directory, "entries": len(entries),
                                "bytes": sum(e["bytes"] for e in entries),
                                "manifestSha256": hashlib.sha256(retained).hexdigest(),
                                "byteExactArchive": archive_path.relative_to(ROOT).as_posix(),
                                "preExistingEolNormalizedFiles": normalized})
for ref, expected, tree in (("feature/B-W12-observability-resilience", W12, "05bc03b4ef7990633f12a2ee69f5781c47f804d0"),
                            ("feature/B-W13-performance-progressive", W13, "bde2e7d714632ce9eee808e8eb83e97ce60b5c71"),
                            ("origin/main", MAIN, "9f22c1a44f93c88e1dfc4bd755be74ee2a53188d"),
                            ("main", "c4cd1275f010a267891947d10bdca5190a95e491", "fb6aaa64e88f22b2b909954b38d372da954a3e41")):
    if git("rev-parse", ref) != expected or git("rev-parse", ref + "^{tree}") != tree:
        result["errors"].append(f"Protected ref/tree changed: {ref}")
result["originalCommits"] = git("rev-list", "--reverse", MAIN + ".." + W13).splitlines()
if len(result["originalCommits"]) != 12 or git("merge-base", W12, W13) != W12 or git("merge-base", W13, "HEAD") != W13:
    result["errors"].append("Original twelve-commit ancestry drift")
if git("rev-list", "--merges", W13 + "..HEAD"):
    result["errors"].append("Unexpected repair merge commit")
result["status"] = "FAIL" if result["errors"] else "PASS"
(archive_root / "original-eol-ledger.json").write_text(json.dumps(lineage, indent=2) + "\n", encoding="utf8")
(OUT / "original-artifact-audit.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf8")
print(json.dumps(result))
raise SystemExit(0 if not result["errors"] else 1)
