#!/usr/bin/env python3
"""Unit tests for private GitHub diagnostics upload safety."""

import base64
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from github_diagnostics import (
    GitHubDiagnosticsSync,
    GitHubSyncError,
    build_contents_payload,
    validate_private_repository,
    read_diagnostics_archive,
    find_device_authorization_url,
)


class GitHubDiagnosticsSafetyTest(unittest.TestCase):
    def test_official_device_auth_url_is_extracted(self):
        self.assertEqual(
            find_device_authorization_url(
                "Open this URL to continue in your web browser: https://github.com/login/device"
            ),
            "https://github.com/login/device",
        )
        self.assertIsNone(
            find_device_authorization_url("ordinary diagnostic output")
        )

    def test_private_repository_is_accepted(self):
        self.assertEqual(
            validate_private_repository({
                "private": True,
                "full_name": "test-owner/sofa-radio-diagnostics",
            }),
            "test-owner/sofa-radio-diagnostics",
        )

    def test_public_repository_is_rejected(self):
        with self.assertRaises(GitHubSyncError):
            validate_private_repository({
                "private": False,
                "full_name": "test-owner/sofa-radio-diagnostics",
            })

    def test_missing_private_flag_is_rejected(self):
        with self.assertRaises(GitHubSyncError):
            validate_private_repository({
                "full_name": "test-owner/sofa-radio-diagnostics",
            })

    def test_upload_payload_encodes_zip_and_targets_branch(self):
        data = b"fake zip bytes"
        payload = build_contents_payload(data, "sofa-radio-diagnostics-20261229.zip", "main")
        self.assertEqual(base64.b64decode(payload["content"]), data)
        self.assertEqual(payload["branch"], "main")
        self.assertIn("20261229.zip", payload["message"])

    def test_upload_payload_rejects_path_traversal(self):
        with self.assertRaises(GitHubSyncError):
            build_contents_payload(b"data", "../private.zip", "main")

    def test_upload_payload_rejects_large_file(self):
        with self.assertRaises(GitHubSyncError):
            build_contents_payload(b"x" * (15 * 1024 * 1024 + 1), "diagnostics.zip", "main")

    def test_archive_exports_readable_text_files_only(self):
        with tempfile.TemporaryDirectory() as folder:
            archive_path = Path(folder) / "diagnostics.zip"
            with zipfile.ZipFile(archive_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr("diagnostics.json", json.dumps({
                    "app_version": "0.5.0",
                    "device_model": "Android TV",
                }))
                archive.writestr("events.jsonl", '{"level":"INFO","event":"test"}\\n')
                archive.writestr("events.previous.jsonl", '{"level":"WARN","event":"old"}\\n')
                archive.writestr("untrusted/extra.txt", "do not upload this")
            files, summary = read_diagnostics_archive(archive_path)
            self.assertEqual(summary["app_version"], "0.5.0")
            self.assertEqual(set(files), {
                "diagnostics.json", "events.jsonl", "events.previous.jsonl"
            })
            self.assertNotIn("untrusted/extra.txt", files)

    def test_local_config_never_contains_access_token(self):
        with tempfile.TemporaryDirectory() as folder:
            config = Path(folder) / "github.json"
            sync = GitHubDiagnosticsSync(
                gh_path="not-used",
                config_path=config,
            )
            sync.repo_full_name = "test-owner/sofa-radio-diagnostics"
            sync.set_auto_upload(True)
            saved = json.loads(config.read_text(encoding="utf-8"))
            self.assertEqual(saved["repo_full_name"], "test-owner/sofa-radio-diagnostics")
            self.assertTrue(saved["auto_upload"])
            self.assertNotIn("token", json.dumps(saved).lower())
            self.assertNotIn("gho_", json.dumps(saved))


if __name__ == "__main__":
    unittest.main(verbosity=2)
