#!/usr/bin/env python3
"""Local-only smoke tests for the Sofa Radio desktop diagnostics receiver."""

import io
import json
import tempfile
import unittest
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

import sofa_debug_receiver as receiver_module


class ReceiverSmokeTest(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        receiver_module.SAVE_DIR = Path(self.temp_dir.name)
        receiver_module.PORT = 0
        self.receiver = receiver_module.ReceiverState()
        self.saved = []
        self.receiver.on_saved = self.saved.append
        self.receiver.start()
        self.port = self.receiver.server.server_address[1]

    def tearDown(self):
        self.receiver.stop()
        self.temp_dir.cleanup()

    def make_archive(self):
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("diagnostics.json", json.dumps({"app": "Sofa Radio TV"}))
            archive.writestr("events.jsonl", '{"level":"INFO","event":"test"}\n')
        return payload.getvalue()

    def test_valid_local_zip_is_saved(self):
        request = urllib.request.Request(
            f"http://127.0.0.1:{self.port}/upload",
            data=self.make_archive(),
            headers={"Content-Type": "application/zip", "X-Sofa-Pin": self.receiver.pin},
            method="POST",
        )
        with urllib.request.urlopen(request, timeout=5) as response:
            result = json.loads(response.read().decode("utf-8"))
            self.assertEqual(response.status, 200)
            self.assertTrue(result["ok"])
        self.assertEqual(len(self.saved), 1)
        self.assertTrue(self.saved[0].is_file())
        self.assertEqual(zipfile.ZipFile(self.saved[0]).testzip(), None)

    def test_wrong_pairing_code_is_rejected(self):
        request = urllib.request.Request(
            f"http://127.0.0.1:{self.port}/upload",
            data=self.make_archive(),
            headers={"Content-Type": "application/zip", "X-Sofa-Pin": "00000000"},
            method="POST",
        )
        with self.assertRaises(urllib.error.HTTPError) as raised:
            urllib.request.urlopen(request, timeout=5)
        self.assertEqual(raised.exception.code, 403)
        self.assertEqual(len(self.saved), 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
