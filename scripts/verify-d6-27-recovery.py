#!/usr/bin/env python3
"""Back up an isolated FAMS development stack and restore to a new offline MySQL instance."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import secrets
import shutil
import subprocess
import tempfile
import time
import uuid

IMAGE = runpy.run_path(str(Path(__file__).with_name("run-arch-ui-stack.py")))["IMAGE"]
DUMP = ["mysqldump", "-uroot", "--single-transaction", "--quick", "--hex-blob",
        "--no-tablespaces", "--set-gtid-purged=OFF", "--skip-comments", "--order-by-primary",
        "--skip-extended-insert", "--routines", "--events", "--triggers"]


def docker(*args, **options):
    return subprocess.run(["rtk", "proxy", "docker", *args], check=True, timeout=600,
                          stderr=subprocess.PIPE, **options)


def mysql(container, *args, **options):
    return docker("exec", "-i", container, "sh", "-ec",
                  'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec "$@"', "sh", *args, **options)


def query(container, database, sql):
    result = mysql(container, "mysql", "-BN", "-uroot", database, input=sql.encode(), stdout=subprocess.PIPE)
    return result.stdout.decode().splitlines()


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


def attachment_index(container, database):
    rows = query(container, database,
                 "SELECT object_id,size_bytes,content_sha256 FROM fams_attachment ORDER BY object_id")
    result = {}
    for row in rows:
        key, size, checksum = row.split("\t")
        if str(uuid.UUID(key)) != key:
            raise ValueError("Unexpected attachment identifier")
        result[key] = [int(size), checksum.lower()]
    return result


def copy_objects(source, destination, index):
    destination.mkdir(mode=0o700)
    if source.is_symlink() or not source.is_dir():
        raise ValueError("Missing or linked attachment directory")
    for key, expected in index.items():
        original = source / key
        target = destination / key
        if original.is_symlink() or not original.is_file():
            raise ValueError("Missing or linked attachment")
        shutil.copyfile(original, target)
        if [target.stat().st_size, digest(target)] != expected:
            raise ValueError("Attachment length or SHA-256 mismatch")


def backup(info_path, directory):
    info = json.loads(info_path.read_text())
    container, database = info["container"], info["database"]
    match = re.fullmatch(r"fams-arch-ui-mysql-([a-f0-9]{12})", container)
    if not match or database != "fams_arch_ui_" + match[1]:
        raise ValueError("Only a run-arch-ui-stack development fixture is supported")
    directory.mkdir(mode=0o700, exist_ok=False)
    dump = directory / "database.sql"
    with dump.open("xb") as target:
        mysql(container, *DUMP, database, stdout=target)
    index = attachment_index(container, database)
    copy_objects(Path("/tmp") / ("fams-arch-ui-" + match[1]) / "attachments",
                 directory / "attachments", index)
    metadata = {"database": database, "image": IMAGE, "sql_sha256": digest(dump), "objects": index}
    (directory / "manifest.json").write_text(json.dumps(metadata, sort_keys=True))


def restore(directory):
    manifest = json.loads((directory / "manifest.json").read_text())
    database = manifest["database"]
    dump = directory / "database.sql"
    if manifest["image"] != IMAGE or not re.fullmatch(r"fams_arch_ui_[a-f0-9]{12}", database):
        raise ValueError("Unexpected backup identity")
    if dump.is_symlink() or digest(dump) != manifest["sql_sha256"]:
        raise ValueError("Backup checksum mismatch")
    container = "fams-restore-" + secrets.token_hex(8)
    env = dict(os.environ, MYSQL_ROOT_PASSWORD=secrets.token_hex(32), MYSQL_PASSWORD=secrets.token_hex(32))
    started = time.monotonic()
    docker("run", "-d", "--network", "none", "--name", container,
           "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_USER=arch_ui", "-e", "MYSQL_PASSWORD",
           "-e", "MYSQL_DATABASE=" + database, IMAGE, "--event-scheduler=OFF",
           env=env, stdout=subprocess.DEVNULL)
    try:
        for _ in range(120):
            try:
                # The entrypoint's bootstrap daemon has no TCP listener.
                mysql(container, "mysql", "-h127.0.0.1", "-uroot", database, "-e", "SELECT 1",
                      stdout=subprocess.DEVNULL)
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else:
            raise TimeoutError("Restore instance did not start")
        with dump.open("rb") as source:
            mysql(container, "mysql", "-uroot", database, stdin=source, stdout=subprocess.DEVNULL)
        with tempfile.TemporaryDirectory() as scratch:
            restored = Path(scratch) / "restored.sql"
            with restored.open("wb") as target:
                mysql(container, *DUMP, database, stdout=target)
            if digest(restored) != manifest["sql_sha256"]:
                raise ValueError("Restored schema or data differs from backup")
            index = attachment_index(container, database)
            if index != manifest["objects"]:
                raise ValueError("Restored attachment index differs")
            copy_objects(directory / "attachments", Path(scratch) / "attachments", index)
        counts = {}
        for table in ["fams_system_account", "fams_account_role", "fams_account_authorization",
                      "fams_account_field_permission", "fams_asset", "fams_asset_inventory_source_v1"]:
            counts[table] = int(query(container, database, f"SELECT COUNT(*) FROM {table}")[0])
        return {"mysql": IMAGE, "schema_and_data_equal": True, "objects_verified": len(index),
                "tables_and_views": int(query(container, database,
                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=database()")[0]),
                "rows": counts, "restore_seconds": round(time.monotonic() - started, 2)}
    finally:
        docker("rm", "-f", "-v", container, stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--info", type=Path, help="Create a fresh backup before the restore rehearsal")
    parser.add_argument("--directory", type=Path, required=True, help="Private directory outside the repository")
    args = parser.parse_args()
    os.umask(0o077)
    if args.directory.resolve().is_relative_to(Path(__file__).resolve().parents[1]):
        parser.error("Do not write development backups into Git")
    if args.info:
        backup(args.info, args.directory)
    print(json.dumps(restore(args.directory), indent=2))


if __name__ == "__main__":
    main()
