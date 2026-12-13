#!/usr/bin/env python3
"""Controlled 8:2 read/write rehearsal against the disposable run-arch-ui-stack fixture."""

import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
import json
import math
import os
from pathlib import Path
import platform
import re
import runpy
import statistics
import subprocess
import threading
import time
import urllib.parse
from zoneinfo import ZoneInfo

Session = runpy.run_path(str(Path(__file__).with_name("seed-arch-ui-docs.py")))["Session"]


def run(info, users, cycles, duration):
    if not re.fullmatch(r"fams-arch-ui-mysql-[0-9a-f]{12}", info["container"]):
        raise ValueError("Expected a development stack")
    container = info["container"]
    database = "fams_arch_ui_" + container[-12:]
    if database != info["database"] or not 0 < int(info["backendPort"]) <= 65535:
        raise ValueError("Wrong stack identity")
    Session.call.__globals__["BASE"] = f"http://127.0.0.1:{int(info['backendPort'])}/api/v1"

    def database_stats():
        sql = """SELECT @@version,@@innodb_buffer_pool_size,@@max_connections,
            (SELECT COUNT(*) FROM fams_asset),(SELECT COUNT(*) FROM fams_requisition)"""
        result = subprocess.check_output(["rtk", "proxy", "docker", "exec", container, "sh", "-ec",
            'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot -BN "$@"', "sh", database, "-e", sql],
            text=True, timeout=15)
        return result.strip().split("\t")

    version, pool, connections, assets, initial = database_stats()
    barrier = threading.Barrier(len(users), timeout=120)
    expected = (datetime.now(ZoneInfo("Asia/Shanghai")).date() + timedelta(days=7)).isoformat()
    draft = {"requestType": "REQUISITION", "expectedReturnDate": None, "demands": [{
        "category": {"id": "1", "version": 0}, "specification": "Standard desk, 1400mm",
        "purpose": "Development workload", "quantity": 1, "expectedDate": expected, "custodyType": "PERSONAL",
        "organization": {"id": "2", "version": 0}, "employee": {"id": "3", "version": 0},
        "location": {"id": "2", "version": 0}}]}

    def exercise(index):
        user = users[index]
        try:
            client = Session(user["username"], user.get("password", info["password"]))
        except Exception:
            barrier.abort()
            raise RuntimeError("Development user login failed") from None
        asset_id = int(user.get("assetId", 14))
        code = user.get("assetCode", "FA-USED")
        lookup = ("lookup", "/asset-lookup?" + urllib.parse.urlencode({"assetCode": code}), None)
        if index % 2 == 0:
            operations = [("list", "/assets?page=1&pageSize=20", None),
                          ("detail", f"/assets/{asset_id}", None), lookup,
                          ("list", "/assets?page=2&pageSize=20", None), ("detail", f"/assets/{asset_id}", None)]
        else:
            write = ("draft", "/requisitions", user.get("draft", draft))
            requests = ("requests", "/requisitions?page=1&pageSize=20", None)
            operations = [requests, write, lookup, write, requests]
        samples = []
        barrier.wait()
        start = time.monotonic()
        iteration = 0
        while duration or iteration < cycles:
            for name, url, payload in operations:
                before = time.monotonic()
                try:
                    status, raw = client.call("GET" if payload is None else "POST", url, payload)
                    body = json.loads(raw)
                    success = status == (201 if payload else 200) and (
                        bool(body.get("id")) if name == "draft" else
                        isinstance(body.get("items"), list) if name in {"list", "requests"} else
                        body.get("assetCode") == code if name == "detail" else
                        body["asset"]["assetCode"] == code)
                except (OSError, ValueError, KeyError, TypeError, AttributeError):
                    status, success = 0, False
                samples.append((name, status, success, (time.monotonic() - before) * 1000))
            iteration += 1
            if duration:
                # Each admin/employee pair must finish the same number of cycles.
                barrier.wait()
                if index == 0 and time.monotonic() - start >= duration:
                    stop.set()
                barrier.wait()
                if stop.is_set():
                    break
        return samples, time.monotonic() - start

    stop = threading.Event()
    with ThreadPoolExecutor(max_workers=len(users)) as executor:
        results = list(executor.map(exercise, range(len(users))))
    samples = [row for batch, _ in results for row in batch]
    grouped = defaultdict(list)
    for name, status, success, elapsed in samples:
        grouped[name].append(elapsed)
    written = int(database_stats()[-1]) - int(initial)
    errors = Counter(f"{name}:{status}" for name, status, success, _ in samples if not success)
    timings = {k: {"n": len(v), "median_ms": round(statistics.median(v), 2),
                   "p95_ms": round(sorted(v)[math.ceil(len(v) * .95) - 1], 2)} for k, v in grouped.items()}
    print(json.dumps({"mode": "development", "platform": platform.platform(), "logical_cpus": os.cpu_count(),
        "mysql": version, "buffer_pool_bytes": int(pool), "max_connections": int(connections),
        "assets": int(assets), "users": len(users), "wall_seconds": round(max(v for _, v in results), 3),
        "requests": len(samples), "writes_persisted": written, "errors": dict(errors), "timings": timings}, indent=2))
    return int(bool(errors) or written != len(grouped["draft"]) or written * 5 != len(samples))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--info", required=True, type=Path)
    parser.add_argument("--users", type=Path, help="JSON array alternating asset readers and draft applicants")
    parser.add_argument("--cycles", type=int, default=10)
    parser.add_argument("--seconds", type=int, default=0)
    args = parser.parse_args()
    accounts = json.loads(args.users.read_text()) if args.users else [{"username": "admin"}, {"username": "employee"}]
    if not 2 <= len(accounts) <= 50 or len(accounts) % 2 or len({a["username"] for a in accounts}) != len(accounts):
        parser.error("Supply an even number of distinct development accounts, 2 to 50")
    if not 1 <= args.cycles <= 1000 or not 0 <= args.seconds <= 1800:
        parser.error("Invalid workload duration or iteration count")
    raise SystemExit(run(json.loads(args.info.read_text()), accounts, args.cycles, args.seconds))
