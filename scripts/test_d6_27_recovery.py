"""Negative checks for development recovery. Never starts a database."""
import hashlib
import json
from pathlib import Path
import runpy
import tempfile
import unittest
import uuid


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        self.recovery = runpy.run_path(str(Path(__file__).with_name("verify-d6-27-recovery.py")))
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.path = Path(root.name)
        self.source = self.path / "source"
        self.source.mkdir()
        self.key = str(uuid.uuid4())
        self.index = {self.key: [3, hashlib.sha256(b"abc").hexdigest()]}

    def copy(self):
        self.recovery["copy_objects"](self.source, self.path / "destination", self.index)

    def test_verified_file(self):
        (self.source / self.key).write_bytes(b"abc")
        self.copy()
        self.assertEqual((self.path / "destination" / self.key).read_bytes(), b"abc")

    def test_same_size_change(self):
        (self.source / self.key).write_bytes(b"xyz")
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            self.copy()

    def test_missing_file(self):
        with self.assertRaisesRegex(ValueError, "Missing"):
            self.copy()

    def test_link_to_external_file(self):
        original = self.path / "elsewhere"
        original.write_bytes(b"abc")
        (self.source / self.key).symlink_to(original)
        with self.assertRaisesRegex(ValueError, "linked"):
            self.copy()

    def test_tampered_dump_rejected_before_start(self):
        (self.path / "manifest.json").write_text(json.dumps({
            "database": "fams_arch_ui_123456789abc", "image": self.recovery["IMAGE"],
            "sql_sha256": hashlib.sha256(b"good").hexdigest()}))
        (self.path / "database.sql").write_bytes(b"bad")
        with self.assertRaisesRegex(ValueError, "checksum"):
            self.recovery["restore"](self.path)


if __name__ == "__main__":
    unittest.main()
