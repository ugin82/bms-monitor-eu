"""Package the local EU source without build caches, private credentials or signing keys."""

import hashlib
import json
from pathlib import Path
import zipfile

root = Path(__file__).resolve().parent
dist = root / "dist"
dist.mkdir(exist_ok=True)
excluded_dirs = {".git", ".gradle", ".signing", ".idea", "build", "dist", "__pycache__", "Plans"}
excluded_names = {"local.properties", "README.txt"}
entries = []
for path in sorted(root.rglob("*")):
    relative = path.relative_to(root)
    if not path.is_file() or any(part in excluded_dirs for part in relative.parts):
        continue
    if path.name in excluded_names or path.suffix.lower() in {".apk", ".p12", ".jks", ".keystore"}:
        continue
    entries.append((path, relative))

archive = dist / "BMS-Monitor-EU-1.6-sources.zip"
with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as output:
    for path, relative in entries:
        output.write(path, f"BmsMonitorEU/{relative.as_posix()}")

metadata = {
    "upstream": "https://github.com/nexron171/VoyahTune",
    "revision": "245a0fb6b1d6c9e8db4bb6c0fce314a93c8efafc",
    "subproject": "Software/BmsMonitor",
    "archive": archive.name,
    "sha256": hashlib.sha256(archive.read_bytes()).hexdigest(),
    "files": {
        relative.as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
        for path, relative in entries
    },
}
(dist / "source-manifest.json").write_text(
    json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
)
with zipfile.ZipFile(archive) as check:
    assert check.testzip() is None
    assert len(check.namelist()) == len(entries)
print(f"Packaged {len(entries)} source files; SHA-256 {metadata['sha256']}")
