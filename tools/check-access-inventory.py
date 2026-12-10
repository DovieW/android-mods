#!/usr/bin/env python3
"""Check the access inventory against registered mods and Android permissions."""

import argparse
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"
INVENTORY = ROOT / "docs/access-inventory.md"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, help="Also check merged permissions in this APK")
    parser.add_argument("--aapt2", default="aapt2", help="Android SDK aapt2 executable")
    args = parser.parse_args()

    rows = set(re.findall(r"^\| `([^`]+)` \|", INVENTORY.read_text(), re.MULTILINE))
    config = (ROOT / "core/src/main/kotlin/com/doview/androidmods/core/Config.kt").read_text()
    mods = config.split("enum class ModId(", 1)[1].split("\n}", 1)[0]
    mod_ids = set(re.findall(r'^\s+[A-Z][A-Z0-9_]*\("([\w-]+)",', mods, re.MULTILINE))

    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml")
    permissions = {
        node.attrib[ANDROID + "name"] for node in manifest.iter()
        if node.tag.startswith("uses-permission") or node.tag == "permission"
    }
    permissions.update(
        value for node in manifest.iter() for attribute, value in node.attrib.items()
        if attribute in {ANDROID + "permission", ANDROID + "readPermission", ANDROID + "writePermission"}
    )
    if args.apk:
        badging = subprocess.check_output([args.aapt2, "dump", "permissions", args.apk], text=True)
        package = re.search(r"^package: (\S+)$", badging, re.MULTILINE)
        merged = re.findall(r"^uses-permission: name='([^']+)'", badging, re.MULTILINE)
        if not package or not merged:
            parser.exit(1, "Could not read package permissions from the APK\n")
        prefix = package[1] + "."
        for name in merged:
            if name.startswith(prefix):
                name = "${applicationId}." + name[len(prefix):]
            permissions.add(name)

    missing = sorted((mod_ids | permissions) - rows)
    if missing:
        parser.exit(1, "Missing access inventory rows:\n" + "\n".join(f"- {name}" for name in missing) + "\n")
    print(f"Access inventory covers {len(mod_ids)} mods and {len(permissions)} permissions")


if __name__ == "__main__":
    main()
