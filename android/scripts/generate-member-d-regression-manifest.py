"""Generate the bounded evidence manifest for the D Phase 2 regression repair directory.

Only committed evidence belongs here: Git-ignored receipts (*.log) stay outside the
repository in the run-specific directories and are referenced from the closure report.
"""
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "evidence" / "member-d" / "phase2-regression-repair"
MANIFEST = ROOT / "evidence-manifest.json"


def entry(path):
    data = path.read_bytes()
    return {
        "path": path.name if path.parent == ROOT else path.relative_to(ROOT).as_posix(),
        "size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
    }


def main():
    files = [entry(p) for p in sorted(ROOT.rglob("*")) if p.is_file() and p != MANIFEST]
    manifest = {
        "note": (
            "Regression-repair evidence only. The historical Phase 2 manifest and the "
            "previous repair manifest are preserved unchanged and keep their own scope."
        ),
        "files": files,
        "fileCount": len(files),
        "external": [],
        "repositoryReferences": [
            "../../../android/scripts/reconcile-member-d-historical-evidence.py",
            "../../../android/scripts/validate-member-d-evidence.py",
            "../../../android/scripts/test/test-member-d-evidence-validator.py",
            "../../../android/scripts/driver-recovery-navigation-proof.py",
            "../../../android/scripts/test/test-driver-recovery-oracle.py",
            "../../../android/scripts/w09-process-kill-proof.ps1",
            "../w12-w13-acceptance-closure/evidence-manifest.json",
            "../w12-w13-acceptance-closure/validation/validation-summary.json",
            "../phase2-review-repair/historical-phase2-original-bytes.zip",
            "../phase2-review-repair/evidence-manifest.json",
        ],
    }
    MANIFEST.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(json.dumps({"files": len(files), "manifest": str(MANIFEST)}, indent=2))


if __name__ == "__main__":
    main()
