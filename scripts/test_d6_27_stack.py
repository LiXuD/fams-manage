"""Development fixture sessions must stay on their own loopback port."""
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

Session = runpy.run_path(str(Path(__file__).with_name("seed-arch-ui-docs.py")))["Session"]


class StackSessionTest(unittest.TestCase):
    @patch("urllib.request.urlopen")
    def test_invalid_stack_port_prevents_login(self, open_url):
        for port in (None, True, 0, -1, 65536, "8080", 1234.5):
            with self.subTest(port=port), self.assertRaises(ValueError):
                Session("fixture", "unused", port)
        open_url.assert_not_called()

    @patch("urllib.request.urlopen")
    def test_login_requests_and_multipart_use_each_sessions_port(self, open_url):
        reply = open_url.return_value.__enter__.return_value
        reply.status = 200
        reply.headers = {}
        reply.read.return_value = b'{"csrfToken":"fixture"}'
        first = Session("one", "unused", 18287)
        second = Session("two", "unused", 18288)
        first.call("GET", "/assets")
        second.upload("/photos", b"data", "photo.png", "image/png")
        first.upload("/proof", b"data", "proof.png", "image/png")
        self.assertEqual([call.args[0].full_url for call in open_url.call_args_list], [
            "http://127.0.0.1:18287/api/v1/auth/login",
            "http://127.0.0.1:18288/api/v1/auth/login",
            "http://127.0.0.1:18287/api/v1/assets",
            "http://127.0.0.1:18288/api/v1/photos",
            "http://127.0.0.1:18287/api/v1/proof",
        ])


if __name__ == "__main__":
    unittest.main()
