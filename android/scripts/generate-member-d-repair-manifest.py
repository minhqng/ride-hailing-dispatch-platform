"""Generate the bounded evidence manifest for the D Phase 2 repair directory."""
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "evidence" / "member-d" / "phase2-review-repair"
MANIFEST = ROOT / "evidence-manifest.json"


def entry(path):
    data = path.read_bytes()
    return {"path": path.name if path.parent == ROOT else path.relative_to(ROOT).as_posix(),
            "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def main():
    files = [entry(p) for p in sorted(ROOT.rglob("*")) if p.is_file() and p != MANIFEST]
    external_paths = [Path("D:/d-w12-w13-session-raw/emulator-5556-platform.log")]
    external = [{"path": p.as_posix(), "size": p.stat().st_size,
                 "sha256": hashlib.sha256(p.read_bytes()).hexdigest()} for p in external_paths]
    manifest = {
        "note": "Repair evidence only. The historical Phase 2 manifest is preserved unchanged.",
        "files": files,
        "fileCount": len(files),
        "external": external,
        "repositoryReferences": [
            "../../../plans/20261125-d-phase2-review-repair/plan.md",
            "../../../android/scripts/driver-recovery-navigation-proof.py",
            "../../../android/scripts/permission-permanent-denial-proof.py",
            "../../../android/scripts/pickup-pin-persistence-proof.py",
            "../../../android/scripts/validate-member-d-evidence.py",
            "../../../android/scripts/test/test-driver-recovery-oracle.py",
            "../../../android/scripts/test/test-member-d-evidence-validator.py",
            "../w12-w13-acceptance-closure/evidence-manifest.json",
            "../w12-w13-acceptance-closure/validation/validation-summary.json",
        ],
    }
    MANIFEST.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(json.dumps({"files": len(files), "external": len(external), "manifest": str(MANIFEST)}, indent=2))


if __name__ == "__main__":
    main()
