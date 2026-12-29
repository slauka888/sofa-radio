#!/usr/bin/env python3
"""Local-only smoke tests for the Sofa Radio desktop diagnostics receiver."""

import io
import json
import socket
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
        receiver_module.DISCOVERY_PORT = 0
        self.receiver = receiver_module.ReceiverState()
        self.saved = []
        self.receiver.on_saved = self.saved.append
        self.receiver.start()
        self.port = self.receiver.server.server_address[1]
        self.discovery_port = self.receiver.discovery_socket.getsockname()[1]

    def tearDown(self):
        self.receiver.stop()
        self.temp_dir.cleanup()

    def make_archive(self):
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("diagnostics.json", json.dumps({"app": "Sofa Radio TV"}))
            archive.writestr("events.jsonl", '{"level":"INFO","event":"test"}\\n')
        return payload.getvalue()

    def test_discovery_returns_computer_name_and_temporary_pairing_details(self):
        nonce = "12345678-test-nonce"
        request = {
            "service": receiver_module.DISCOVERY_SERVICE,
            "action": "discover",
            "version": 1,
            "nonce": nonce,
        }
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
            client.settimeout(2)
            client.sendto(
                json.dumps(request).encode("utf-8"),
                ("127.0.0.1", self.discovery_port),
            )
            payload, sender = client.recvfrom(2048)

        result = json.loads(payload.decode("utf-8"))
        self.assertEqual(sender[1], self.discovery_port)
        self.assertEqual(result["service"], receiver_module.DISCOVERY_SERVICE)
        self.assertEqual(result["action"], "found")
        self.assertEqual(result["nonce"], nonce)
        self.assertEqual(result["port"], self.port)
        self.assertEqual(result["pin"], self.receiver.pin)
        self.assertTrue(result["name"])

    def test_unrecognized_discovery_message_is_ignored(self):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
            client.settimeout(0.3)
            client.sendto(b'{"service":"other","action":"discover"}', ("127.0.0.1", self.discovery_port))
            with self.assertRaises(socket.timeout):
                client.recvfrom(2048)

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
