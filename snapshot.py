"""Export and restore the existing Iceberg/S3 Docker volume snapshot."""
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tarfile
import urllib.request

ROOT = Path("/snapshot")
S3 = ROOT / "s3"
CATALOG = ROOT / "catalog"
BACKUP = Path("/backup")
CACHE = Path("/cache")
MANIFEST = "snapshot-manifest.json"
PART_SIZE = 1900 * 1024 * 1024
CHUNK = 8 * 1024 * 1024
RELEASE = "https://github.com/Orlovia2005/shooter-lakehouse/releases/download/database-v1"
FORMAT = "shooter-lakehouse-volumes-v1"


def prepared():
    return (CATALOG / "iceberg.db").is_file() and (S3 / "warehouse").is_dir()


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def export():
    if not prepared():
        raise RuntimeError("Existing warehouse and Iceberg catalog are required.")
    BACKUP.mkdir(parents=True, exist_ok=True)
    if any(BACKUP.iterdir()):
        raise RuntimeError("Backup directory must be empty; preserve any previous backup.")
    # All database writers must be stopped before export. Both source volumes
    # are mounted read-only. Archive their contents, preserving numeric owners.
    process = subprocess.Popen(
        ["tar", "--numeric-owner", "--hard-dereference", "-czf", "-", "-C",
         str(ROOT), "s3", "catalog"],
        stdout=subprocess.PIPE,
    )
    parts = []
    try:
        eof = False
        while not eof:
            name = f"snapshot.part-{len(parts):03d}"
            path = BACKUP / name
            total = 0
            sha = hashlib.sha256()
            with path.open("wb") as f:
                while total < PART_SIZE:
                    block = process.stdout.read(min(CHUNK, PART_SIZE - total))
                    if not block:
                        eof = True
                        break
                    f.write(block)
                    sha.update(block)
                    total += len(block)
            if total:
                parts.append({"name": name, "size": total, "sha256": sha.hexdigest()})
                print(f"Exported {name}: {total:,} bytes", flush=True)
            else:
                path.unlink()
        if process.wait() != 0 or not parts:
            raise RuntimeError("Volume archive failed; no manifest was written.")
    finally:
        if process.poll() is None:
            process.kill()
            process.wait()
    manifest = {"format": FORMAT, "parts": parts}
    (BACKUP / MANIFEST).write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print("Snapshot complete. Existing data volumes were not changed.", flush=True)


def download(name, target):
    tmp = target.with_suffix(target.suffix + ".partial")
    try:
        request = urllib.request.Request(RELEASE + "/" + name,
                                         headers={"User-Agent": "shooter-lakehouse-snapshot"})
        with urllib.request.urlopen(request, timeout=120) as response, tmp.open("wb") as out:
            shutil.copyfileobj(response, out, CHUNK)
        tmp.replace(target)
    finally:
        tmp.unlink(missing_ok=True)


def valid(path, item):
    return path.is_file() and path.stat().st_size == item["size"] and digest(path) == item["sha256"]


class PartReader:
    def __init__(self, paths):
        self.paths = iter(paths)
        self.file = None

    def read(self, n):
        result = bytearray()
        while len(result) < n:
            if self.file is None:
                path = next(self.paths, None)
                if path is None:
                    break
                self.file = path.open("rb")
            chunk = self.file.read(n - len(result))
            if chunk:
                result.extend(chunk)
            else:
                self.file.close()
                self.file = None
        return bytes(result)

    def close(self):
        if self.file is not None:
            self.file.close()


def checked_members(archive):
    for member in archive:
        path = PurePosixPath(member.name)
        if (path.is_absolute() or ".." in path.parts or not path.parts
                or path.parts[0] not in {"s3", "catalog"}
                or not (member.isdir() or member.isfile())):
            raise RuntimeError(f"Unexpected archive member: {member.name}")
        yield member


def restore():
    CACHE.mkdir(parents=True, exist_ok=True)
    marker = CACHE / ".restoring"
    if marker.exists():
        raise RuntimeError("An earlier extraction was interrupted. Do not start the database "
                           "with incomplete volumes. See README for recovery.")
    if prepared():
        print("Existing warehouse and Iceberg catalog found. No restore or generation needed.", flush=True)
        return
    if any(S3.iterdir()) or any(CATALOG.iterdir()):
        raise RuntimeError("Nonempty or inconsistent database volumes; refusing to overwrite them.")

    local_manifest = BACKUP / MANIFEST
    cached_manifest = CACHE / MANIFEST
    if local_manifest.is_file():
        source = local_manifest
    else:
        print("Fetching ready database manifest from GitHub Releases...", flush=True)
        download(MANIFEST, cached_manifest)
        source = cached_manifest
    manifest = json.loads(source.read_text(encoding="utf-8"))
    parts = manifest.get("parts", [])
    if manifest.get("format") != FORMAT or not parts or len(parts) > 1000:
        raise RuntimeError("Invalid snapshot manifest.")
    paths = []
    for index, item in enumerate(parts):
        name = f"snapshot.part-{index:03d}"
        if (item.get("name") != name or not isinstance(item.get("size"), int)
                or not 0 < item["size"] <= PART_SIZE
                or not re.fullmatch(r"[0-9a-f]{64}", item.get("sha256", ""))):
            raise RuntimeError("Invalid snapshot part description.")
        local = BACKUP / name
        cached = CACHE / name
        if local.is_file():
            if not valid(local, item):
                raise RuntimeError(f"Local snapshot part is corrupt: {name}")
            paths.append(local)
        else:
            if not valid(cached, item):
                print(f"Downloading {name} ({item['size']:,} bytes)...", flush=True)
                download(name, cached)
                if not valid(cached, item):
                    cached.unlink(missing_ok=True)
                    raise RuntimeError(f"Checksum failed: {name}")
            paths.append(cached)
        print(f"Verified {name}", flush=True)

    marker.write_text("Extraction in progress", encoding="utf-8")
    reader = PartReader(paths)
    try:
        print("Restoring existing data and Iceberg metadata; no generator is used.", flush=True)
        with tarfile.open(fileobj=reader, mode="r|gz") as archive:
            archive.extractall(path=ROOT, members=checked_members(archive),
                               numeric_owner=True, filter="tar")
        if not prepared():
            raise RuntimeError("Restored snapshot is missing the warehouse or catalog.")
        marker.unlink()
    finally:
        reader.close()
    for item in parts:
        (CACHE / item["name"]).unlink(missing_ok=True)
    cached_manifest.unlink(missing_ok=True)
    print("Ready database restored successfully.", flush=True)


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in {"export", "restore"}:
        raise SystemExit("Usage: snapshot.py export|restore")
    if sys.argv[1] == "export":
        export()
    else:
        restore()
