"""Validate D6-26 evidence links and match recorded test cases. Does not grant QA status."""

import argparse
import csv
import json
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MATRIX = ROOT / "docs/development/traceability-matrix.csv"


def require(condition, detail):
    if not condition:
        raise ValueError(detail)


def rows(path):
    with path.open(encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream))


def verify_index(matrix, directory):
    coverage = rows(directory / "coverage.csv")
    expected = {f"{p}{i:02}" for p, n in (("P", 26), ("M", 14), ("F", 10)) for i in range(1, n + 1)}
    require(len(coverage) == 50 and {row["id"] for row in coverage} == expected, "invalid page/flow index")
    routes = {row["path"] for row in rows(directory / "routes.csv") if int(row["chars"]) > 0}
    suites = {row["suite"]: row for row in rows(directory / "suites.csv") if int(row["passed"]) > 0}
    for row in coverage:
        key = row["id"]
        column = "f_flow" if key.startswith("F") else "pm_pages"
        linked = [item["ac_id"] for item in matrix if key in item[column].split("/")]
        require(linked and row["ac"].split(";") == linked, f"{key} AC mismatch")
        if key.startswith("P"):
            require(set(row["route_samples"].split(";")) <= routes, f"{key} route missing")
        if not key.startswith("F") and not row["backend_suite"]:
            require(row["suites"], f"{key} missing suite")
        for suite in filter(None, row["suites"].split(";")):
            require(suite in suites, f"{key} unknown suite {suite}")
    return suites


def verify_references(matrix):
    files = subprocess.check_output(["rtk", "proxy", "git", "ls-files", "-z"], cwd=ROOT)
    tracked = set(files.decode().split("\0"))
    for item in matrix:
        for reference in item["evidence"].split(";"):
            file, _, anchor = reference.partition("#")
            path = ROOT / file
            require(file in tracked and path.is_file(), f"missing tracked evidence {reference}")
            if anchor:
                headings = re.findall(r"^#+ (.+)", path.read_text(encoding="utf-8"), re.M)
                slugs = {re.sub(r"[^\w -]", "", h).replace(" ", "-").lower() for h in headings}
                require(anchor.lower() in slugs, f"unknown heading {reference}")


def match_tests(matrix, suites, results):
    require(results and set(results.values()) == {"passed"}, "empty or non-passing case results")
    methods = [name.rsplit(".", 1)[-1].split("(")[0] for name in results]
    for item in matrix:
        ac = item["ac_id"]
        matched = 0
        for test in item["test_ids"].split(";"):
            if re.fullmatch(r"[ATL]-\d\d-\d\d", test):
                continue  # Scenario references, never counted as executed tests.
            if test == "apps/miniprogram/test/runtime-scrap-http.mjs":
                test = "ScrapSubmitHttpRuntimeCase#nativePageUsesOpaqueSessionsAndReplaysCommittedExecution"
                require(methods.count(test) == 2, f"{ac} expected both native scrap entries")
            if ".test." in test:
                matches = [s for s in suites.values() if Path(s["file"]).name == Path(test).name]
                require(len(matches) == 1, f"{ac} missing or ambiguous suite {test}")
                file = matches[0]["file"]
                path = file if "/" in file else "apps/miniprogram/test/" + file
                require(("/" not in test or test == path) and (ROOT / path).is_file(), f"{ac} invalid {test}")
            else:
                require(any(m == test or m.startswith(test + "#") for m in methods), f"{ac} missing {test}")
            matched += 1
        require(matched, f"{ac} has no executable test")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--index", type=Path, required=True, help="directory containing coverage, routes and suites CSV")
    parser.add_argument("--cases", type=Path, required=True, help="Surefire class#method to result JSON")
    args = parser.parse_args()
    matrix = rows(MATRIX)
    require([r["ac_id"] for r in matrix] == [f"AC-{i:02}" for i in range(1, 54)], "expected AC-01..53")
    verify_references(matrix)
    suites = verify_index(matrix, args.index)
    cases = json.loads(args.cases.read_text(encoding="utf-8"))
    match_tests(matrix, suites, cases)
    print(f"Matched references for 40 pages, 10 flows and 53 AC against {len(cases)} Java cases and {len(suites)} front-end suites.")
