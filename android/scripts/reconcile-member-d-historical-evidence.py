#!/usr/bin/env python3
"""Recompute the Member D Phase 2 historical restoration ledger from Git objects.

Inputs (all retained, none regenerated):
- historical revision  bb34a69dac1b6c037c531ddf3fd718b52df28aaa
- pre-restoration revision fcef9766863177b87c5ec80211598990f8f88b81
- evidence/member-d/w12-w13-acceptance-closure/evidence-manifest.json (unchanged)
- evidence/member-d/phase2-review-repair/historical-phase2-original-bytes.zip

The ledger itemises every one of the 373 original worktree files. It never rewrites the
historical manifest and never invents a missing artifact.
"""
import argparse
import hashlib
import json
import subprocess
import zipfile
from pathlib import Path

HISTORICAL = "bb34a69dac1b6c037c531ddf3fd718b52df28aaa"
PRE_RESTORATION = "fcef9766863177b87c5ec80211598990f8f88b81"
EVIDENCE = "evidence/member-d/w12-w13-acceptance-closure"
ARCHIVE = "evidence/member-d/phase2-review-repair/historical-phase2-original-bytes.zip"
ADDENDUM = "evidence/member-d/phase2-regression-repair/historical-correction-addendum.md"
DEFAULT_OUTPUT = "evidence/member-d/phase2-regression-repair/historical-restoration-ledger.json"

RESTORED_DOCUMENTS = {
    "final-report.md": [4, 5, 6, 7],
    "navigation-stabilization.md": [6],
    "phase2-task-matrix.md": [6, 8],
    "platform/api36-platform-matrix.md": [8],
    "platform/driver-regression.md": [8],
    "platform/pin-ime-stabilization.md": [8],
    "platform/r8-runtime-status.md": [4, 5],
    "w12/verification-state-proof.md": [8],
    "w13/driver-accepted-process-proof.md": [1, 2, 3],
    "w13/driver-in-progress-process-proof.md": [1, 2],
}

EXPECTED = {
    "manifestEntries": 372,
    "originalWorktreeFilesIncludingManifest": 373,
    "trackedFilesIncludingManifest": 320,
    "ignoredReceipts": 53,
    "lineEndingOnlyMismatches": 231,
    "contentEditedDocuments": 10,
    "preRestorationDifferences": 241,
}


def git(root, *args, binary=False):
    result = subprocess.run(["git", *args], cwd=root, capture_output=True, check=True)
    return result.stdout if binary else result.stdout.decode("utf-8").strip()


def blob(root, revision, path):
    result = subprocess.run(
        ["git", "cat-file", "blob", f"{revision}:{path}"],
        cwd=root, capture_output=True,
    )
    return result.stdout if result.returncode == 0 else None


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--output", type=Path, default=None)
    args = parser.parse_args()
    root = args.root.resolve()
    output = (args.output or root / DEFAULT_OUTPUT).resolve()

    manifest_path = root / EVIDENCE / "evidence-manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest_hashes = {entry["path"]: entry["sha256"] for entry in manifest["files"]}

    archive = zipfile.ZipFile(root / ARCHIVE)
    archive_names = sorted(archive.namelist())
    tracked = {
        line[len(EVIDENCE) + 1:]
        for line in git(root, "ls-tree", "-r", "--name-only", HISTORICAL, "--", EVIDENCE).splitlines()
    }

    records = []
    counts = {
        "identical": 0,
        "lineEndingOnlyMismatches": 0,
        "contentEditedDocuments": 0,
        "untrackedIgnoredReceipts": 0,
        "manifestSelf": 0,
    }
    crlf_candidates = []
    restored_verified = []
    untracked_not_log = []
    pre_restoration_differences = 0
    archive_manifest_mismatches = []

    for name in archive_names:
        original = archive.read(name)
        original_sha = sha256(original)
        is_manifest = name == "evidence-manifest.json"
        manifest_sha = manifest_hashes.get(name)
        if is_manifest:
            counts["manifestSelf"] += 1
        elif manifest_sha != original_sha:
            archive_manifest_mismatches.append(name)

        historical_bytes = blob(root, HISTORICAL, f"{EVIDENCE}/{name}")
        pre_bytes = blob(root, PRE_RESTORATION, f"{EVIDENCE}/{name}")
        working_path = root / EVIDENCE / name
        working_sha = (
            git(root, "hash-object", f"--path={EVIDENCE}/{name}", str(working_path))
            if working_path.is_file() else None
        )

        if name not in tracked:
            classification = "untracked-ignored-receipt"
            counts["untrackedIgnoredReceipts"] += 1
            if not name.endswith(".log"):
                untracked_not_log.append(name)
        elif pre_bytes != historical_bytes:
            classification = "content-edited-by-correction-restored"
            counts["contentEditedDocuments"] += 1
            if working_path.read_bytes() != historical_bytes:
                raise SystemExit(f"Restored bytes do not match historical blob: {name}")
            restored_verified.append(name)
        elif original != historical_bytes and original.replace(b"\r\n", b"\n") == historical_bytes:
            classification = "line-ending-only"
            if not is_manifest:
                counts["lineEndingOnlyMismatches"] += 1
            crlf_candidates.append(name)
        else:
            classification = "identical"
            counts["identical"] += 1

        if manifest_sha is not None and pre_bytes is not None and manifest_sha != sha256(pre_bytes):
            pre_restoration_differences += 1

        records.append({
            "path": name,
            "manifestSha256": manifest_sha if not is_manifest else "SELF (manifest is not listed)",
            "originalWorktreeSha256": original_sha,
            "originalGitBlobSha256": sha256(historical_bytes) if historical_bytes is not None else "UNTRACKED",
            "preRestorationGitBlobSha256": sha256(pre_bytes) if pre_bytes is not None else "UNTRACKED",
            "restoredGitBlobSha256": working_sha if working_sha is not None else "UNTRACKED",
            "tracked": name in tracked,
            "classification": classification,
            "correctionAddendumReference": (
                ADDENDUM + " (corrections " + ", ".join(str(n) for n in RESTORED_DOCUMENTS[name]) + ")"
                if name in RESTORED_DOCUMENTS else None
            ),
        })

    line_ending_transform_verified = all(
        archive.read(name).replace(b"\r\n", b"\n") == blob(root, HISTORICAL, f"{EVIDENCE}/{name}")
        for name in crlf_candidates
    )
    actual = {
        "manifestEntries": len(manifest["files"]),
        "originalWorktreeFilesIncludingManifest": len(archive_names),
        "trackedFilesIncludingManifest": len(tracked),
        "ignoredReceipts": counts["untrackedIgnoredReceipts"],
        "lineEndingOnlyMismatches": counts["lineEndingOnlyMismatches"],
        "contentEditedDocuments": counts["contentEditedDocuments"],
        "preRestorationDifferences": pre_restoration_differences,
    }
    ledger = {
        "historicalRevision": HISTORICAL,
        "preRestorationRevision": PRE_RESTORATION,
        "evidenceDirectory": EVIDENCE,
        "archive": {"path": ARCHIVE, "sha256": sha256((root / ARCHIVE).read_bytes()), "files": len(archive_names)},
        "definitions": {
            "preRestorationDifferences": "tracked manifest entries whose original manifest/worktree SHA-256 differs from the pre-restoration Git blob SHA-256 (line-ending-only + content-edited)",
            "lineEndingOnly": "original worktree bytes differ from the historical Git blob only by CRLF; verified by original.replace(CRLF, LF) == blob",
        },
        "counts": actual,
        "expected": EXPECTED,
        "countsMatchExpected": actual == EXPECTED,
        "manifestPreserved": (
            git(root, "hash-object", f"--path={EVIDENCE}/evidence-manifest.json", str(manifest_path))
                == git(root, "rev-parse", f"{PRE_RESTORATION}:{EVIDENCE}/evidence-manifest.json")
                == git(root, "rev-parse", f"{HISTORICAL}:{EVIDENCE}/evidence-manifest.json")
            and archive.read("evidence-manifest.json").replace(b"\r\n", b"\n")
                == blob(root, HISTORICAL, f"{EVIDENCE}/evidence-manifest.json")
        ),
        "archiveHashesMatchHistoricalManifest": not archive_manifest_mismatches,
        "archiveManifestMismatches": archive_manifest_mismatches,
        "lineEndingTransformVerified": line_ending_transform_verified,
        "lineEndingOnlyEntries": len(crlf_candidates),
        "manifestSelfLineEndingOnly": next(
            (r["classification"] == "line-ending-only" for r in records if r["path"] == "evidence-manifest.json"),
            False,
        ),
        "restoredDocuments": sorted(restored_verified),
        "restoredDocumentCount": len(restored_verified),
        "untrackedNotLogReceipts": untracked_not_log,
        "addendum": ADDENDUM,
        "files": records,
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(ledger, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({
        "counts": actual,
        "countsMatchExpected": ledger["countsMatchExpected"],
        "manifestPreserved": ledger["manifestPreserved"],
        "archiveHashesMatchHistoricalManifest": ledger["archiveHashesMatchHistoricalManifest"],
        "lineEndingTransformVerified": ledger["lineEndingTransformVerified"],
        "manifestSelfLineEndingOnly": ledger["manifestSelfLineEndingOnly"],
        "restoredDocumentCount": ledger["restoredDocumentCount"],
        "untrackedNotLogReceipts": ledger["untrackedNotLogReceipts"],
        "output": str(output),
    }, indent=2))
    raise SystemExit(0 if ledger["countsMatchExpected"] and ledger["lineEndingTransformVerified"] else 1)


if __name__ == "__main__":
    main()
