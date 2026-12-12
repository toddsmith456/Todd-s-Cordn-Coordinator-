#!/usr/bin/env python3
"""Select and verify the public release's requested cross-platform assets."""
from pathlib import Path
import hashlib
import json
import os
import shutil

version = os.environ.get("RELEASE_VERSION", "")
if not version or any(ch not in "0123456789." for ch in version):
    raise SystemExit("RELEASE_VERSION must be a numeric dotted version, e.g. 0.5.19")
app_config = json.loads(Path("apps/cordn-coordinator/src-tauri/tauri.conf.json").read_text())
if app_config.get("version") != version:
    raise SystemExit(f"Requested version {version} does not match app version {app_config.get('version')}")
expected_certificate_line = "Signing-certificate SHA-256: `80f84f7d629664ebeca758e31b8a1e712c10d89f6efebec4dca2bb37ef0997d2`."
if expected_certificate_line not in Path("docs/android-release-notes.md").read_text():
    raise SystemExit("Android signing-certificate SHA-256 release-note line is missing or changed")

root = Path("artifacts")
out = Path("release-files")
out.mkdir(exist_ok=True)
for old in out.iterdir():
    if old.is_file():
        old.unlink()

files = [p for p in root.rglob("*") if p.is_file()]

def only_one(label, predicate):
    hits = [p for p in files if predicate(p)]
    if len(hits) != 1:
        raise SystemExit(f"Expected exactly one {label}; found {len(hits)}: {[p.name for p in hits]}")
    return hits[0]

selected = []
# Desktop GUI packages: exactly one DEB and one RPM for each requested architecture.
for arch, tokens in (("x86_64", ("amd64", "x86_64")), ("arm64", ("arm64", "aarch64"))):
    for ext in ("deb", "rpm"):
        selected.append(only_one(
            f"{arch} GUI .{ext}",
            lambda p, arch=arch, tokens=tokens, ext=ext: (
                p.name.lower().startswith("cordn-coordinator")
                and p.suffix.lower() == f".{ext}"
                and version in p.name
                and any(token in p.name.lower() for token in tokens)
            ),
        ))

# Native ARM64 server DEB.
selected.append(only_one(
    "ARM64 cordn-server .deb",
    lambda p: p.name.lower().startswith("cordn-server")
    and p.suffix.lower() == ".deb"
    and version in p.name
    and any(token in p.name.lower() for token in ("arm64", "aarch64")),
))

# Signed Android APKs, normalized by the Android matrix build.
for abi in ("arm64", "armv7"):
    name = f"cordn-coordinator-{version}-android-{abi}.apk"
    selected.append(only_one(name, lambda p, name=name: p.name == name))

for src in selected:
    dst = out / src.name
    shutil.copy2(src, dst)
    print(f"Included {dst} ({dst.stat().st_size} bytes)")

checksums = out / "SHA256SUMS.txt"
checksums.write_text("".join(
    f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n"
    for p in sorted(out.iterdir()) if p.is_file()
))
if len(list(out.glob("*.deb"))) != 3 or len(list(out.glob("*.rpm"))) != 2 or len(list(out.glob("*.apk"))) != 2:
    raise SystemExit("Final package matrix does not match: 3 DEBs, 2 RPMs, 2 Android APKs")
print(checksums.read_text(), end="")
