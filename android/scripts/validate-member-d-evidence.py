"""Bounded byte-integrity and local Markdown-link validation for a frozen evidence manifest."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from urllib.parse import unquote


def validate(manifest_path):
    manifest_path = Path(manifest_path).resolve()
    root = manifest_path.parent
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    files = manifest["files"]
    if len(files) > 10000:
        raise ValueError("Manifest exceeds bounded artifact count")
    failures, seen = [], set()
    for entry in files + manifest.get("external", []):
        external = entry in manifest.get("external", [])
        name = entry["path"]
        path = Path(name).resolve() if external else (root / name).resolve()
        if name in seen:
            failures.append("DUPLICATE_PATH: " + name)
        seen.add(name)
        if not external and not path.is_relative_to(root):
            failures.append("PATH_ESCAPE: " + name)
            continue
        if not path.is_file():
            failures.append("MISSING: " + name)
            continue
        data = path.read_bytes()
        if len(data) != entry["size"]:
            failures.append("SIZE: " + name)
        if hashlib.sha256(data).hexdigest() != entry["sha256"]:
            failures.append("SHA256: " + name)
        if path.suffix == ".md":
            for target in re.findall(r"\[[^\]]*\]\(([^)]+)\)", data.decode("utf-8")):
                target = unquote(target.strip("<> ").split("#")[0])
                if not target or re.match(r"[a-zA-Z][a-zA-Z0-9+.-]*://", target):
                    continue
                # Project file links use relative paths. Absolute workstation paths are explicit external references.
                if not (path.parent / target).exists():
                    failures.append("BROKEN_LINK: " + name + " -> " + target)
    if manifest.get("fileCount") != len(files):
        failures.append("WRONG_COUNT")
    expected = {e["path"].replace("\\", "/") for e in files}
    actual = {p.relative_to(root).as_posix() for p in root.rglob("*") if p.is_file() and p != manifest_path}
    if actual != expected:
        failures.append("UNLISTED_OR_MISSING_FILES: " + repr(sorted(actual ^ expected)))
    for reference in manifest.get("repositoryReferences", []):
        path = (root / reference).resolve()
        if not path.is_file():
            failures.append("MISSING_REPOSITORY_REFERENCE: " + reference)
    return {"fileCount": len(files), "externalCount": len(manifest.get("external", [])), "failures": failures,
            "result": "FAIL" if failures else "PASS"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest", type=Path)
    args = parser.parse_args()
    result = validate(args.manifest)
    print(json.dumps(result, indent=2))
    raise SystemExit(bool(result["failures"]))
