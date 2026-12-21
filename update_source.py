#!/usr/bin/env python3
"""Adds a build to the AltStore/SideStore source (source.json).

Run by .github/workflows/yamtrack-follow.yml on the yamtrack branch after each
release. Newest version first; keeps the latest 15 builds.
"""
import argparse
import json
import pathlib

KEEP = 15

parser = argparse.ArgumentParser()
parser.add_argument("source")
parser.add_argument("--version", required=True)
parser.add_argument("--build", required=True)
parser.add_argument("--date", required=True)
parser.add_argument("--url", required=True)
parser.add_argument("--size", required=True, type=int)
parser.add_argument("--notes", required=True)
args = parser.parse_args()

path = pathlib.Path(args.source)
source = json.loads(path.read_text())
app = source["apps"][0]
entry = {
    "version": args.version,
    "buildVersion": args.build,
    "date": args.date,
    "localizedDescription": args.notes,
    "downloadURL": args.url,
    "size": args.size,
    "minOSVersion": "16.1",
}
versions = [v for v in app.get("versions", []) if v.get("downloadURL") != args.url]
app["versions"] = [entry, *versions][:KEEP]
# Legacy top-level fields for older AltStore versions.
app.update(
    version=entry["version"],
    versionDate=entry["date"],
    versionDescription=entry["localizedDescription"],
    downloadURL=entry["downloadURL"],
    size=entry["size"],
)
path.write_text(json.dumps(source, indent=2, ensure_ascii=False) + "\n")
print(f"source.json now offers {args.version} ({args.build})")
