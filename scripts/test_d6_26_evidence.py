"""Small failure fixtures for D6-26. No fixture is candidate evidence."""
from pathlib import Path
import runpy
import unittest

checks = runpy.run_path(str(Path(__file__).with_name("verify-d6-26-evidence.py")))


class EvidenceTest(unittest.TestCase):
    def test_method_names_are_exact(self):
        matrix = [{"ac_id": "sample", "test_ids": "FlowTest#submit"}]
        for results in ({}, {"x.FlowTest#submitLater": "passed"}, {"x.FlowTest#submit": "failure"},
                        {"x.FlowTest#submit": "skipped"}):
            with self.subTest(results=results), self.assertRaises(ValueError):
                checks["match_tests"](matrix, {}, results)
        checks["match_tests"](matrix, {}, {"x.FlowTest#submit": "passed"})

    def test_scenario_codes_cannot_substitute_for_tests(self):
        with self.assertRaises(ValueError):
            checks["match_tests"]([{"ac_id": "sample", "test_ids": "A-01-01"}], {}, {"x.Y#z": "passed"})

    def test_scrap_requires_both_native_pages(self):
        matrix = [{"ac_id": "sample", "test_ids": "apps/miniprogram/test/runtime-scrap-http.mjs"}]
        method = "x.ScrapSubmitHttpRuntimeCase#nativePageUsesOpaqueSessionsAndReplaysCommittedExecution(String)"
        results = {method + "[1]": "passed"}
        with self.assertRaises(ValueError):
            checks["match_tests"](matrix, {}, results)
        results[method + "[2]"] = "passed"
        checks["match_tests"](matrix, {}, results)

    def test_broken_reference_is_rejected(self):
        for ref in ("missing-test-proof.log", "docs/development/D6-26-coverage.md#missing-heading"):
            with self.subTest(reference=ref), self.assertRaises(ValueError):
                checks["verify_references"]([{"evidence": ref}])


if __name__ == "__main__":
    unittest.main()
