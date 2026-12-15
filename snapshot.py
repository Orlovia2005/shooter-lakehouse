"""Package and restore the already populated Docker data volumes."""
import gzip
import sys
import tarfile
import zipfile
from pathlib import Path, PurePosixPath

ROOT = Path("/snapshot")
S3 = ROOT / "s3"
CATALOG = ROOT / "catalog"
BACKUP = Path("/backup/database.tar.gz")
MARKER = Path("/cache/.restoring")
PROJECT = Path("/project")
OUTPUT = Path("/out/shooter-lakehouse-ready.zip")


def prepared():
    return (CATALOG / "iceberg.db").is_file() and (S3 / "warehouse").is_dir()


def pack():
    if not prepared():
        raise RuntimeError("Existing warehouse and Iceberg catalog are required.")
    if OUTPUT.exists():
        raise RuntimeError("Output ZIP already exists. Move it before exporting again.")
    temp = OUTPUT.with_suffix(".zip.partial")
    try:
        with zipfile.ZipFile(temp, "w", compression=zipfile.ZIP_DEFLATED,
                             compresslevel=1, allowZip64=True) as package:
            for path in sorted(PROJECT.rglob("*")):
                if path.is_file():
                    name = path.relative_to(PROJECT).as_posix()
                    package.write(path, "shooter-lakehouse/" + name)
            print("Packing the existing database volumes...", flush=True)
            entry = zipfile.ZipInfo("shooter-lakehouse/snapshot-backup/database.tar.gz")
            entry.compress_type = zipfile.ZIP_STORED
            with package.open(entry, "w", force_zip64=True) as output:
                with gzip.GzipFile(fileobj=output, mode="wb", compresslevel=1) as gz:
                    with tarfile.open(fileobj=gz, mode="w|", dereference=True) as archive:
                        for path in (S3, CATALOG):
                            print("Archiving", path.name, flush=True)
                            archive.add(path, arcname=path.name)
        temp.replace(OUTPUT)
        print("Created:", OUTPUT, flush=True)
    except BaseException:
        temp.unlink(missing_ok=True)
        raise


def checked_members(archive):
    for member in archive:
        path = PurePosixPath(member.name)
        if (path.is_absolute() or ".." in path.parts or not path.parts
                or path.parts[0] not in {"s3", "catalog"}
                or not (member.isdir() or member.isfile())):
            raise RuntimeError("Unexpected archive member: " + member.name)
        yield member


def restore():
    if MARKER.exists():
        raise RuntimeError("Previous restoration was interrupted. Refusing to use incomplete volumes.")
    if prepared():
        print("Existing database found. No generation or restoration needed.", flush=True)
        return
    if any(S3.iterdir()) or any(CATALOG.iterdir()):
        raise RuntimeError("Nonempty or inconsistent volumes; refusing to overwrite existing data.")
    if not BACKUP.is_file():
        raise RuntimeError("Ready database missing: use the delivery ZIP containing snapshot-backup/database.tar.gz.")
    MARKER.parent.mkdir(parents=True, exist_ok=True)
    MARKER.write_text("Restoration in progress", encoding="utf-8")
    print("Restoring ready database, without generation...", flush=True)
    with tarfile.open(BACKUP, "r|gz") as archive:
        archive.extractall(path=ROOT, members=checked_members(archive),
                           numeric_owner=True, filter="tar")
    if not prepared():
        raise RuntimeError("Restored database is incomplete.")
    MARKER.unlink()
    print("Ready database restored.", flush=True)


if __name__ == "__main__":
    if sys.argv[1:] == ["pack"]:
        pack()
    elif sys.argv[1:] == ["restore"]:
        restore()
    else:
        raise SystemExit("Usage: snapshot.py pack|restore")
