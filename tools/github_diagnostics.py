#!/usr/bin/env python3
"""Explicit, private GitHub upload for Sofa Radio diagnostics.

Authentication is delegated to the official GitHub CLI. No GitHub token is
written to this application's configuration or included in the Android APK.
"""

from __future__ import annotations

import base64
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
import zipfile
from pathlib import Path
from typing import Any, Callable

GITHUB_HOST = "github.com"
GITHUB_API = "https://api.github.com"
DIAGNOSTICS_REPOSITORY = "sofa-radio-diagnostics"
MAX_GITHUB_UPLOAD = 15 * 1024 * 1024
DEVICE_AUTH_URL_RE = re.compile(r"https://github\.com/login/device(?:\?[^\s]*)?")


def find_device_authorization_url(output_line: str) -> str | None:
    """Extract the official GitHub device URL emitted by gh auth login."""
    match = DEVICE_AUTH_URL_RE.search(output_line)
    return match.group(0).rstrip(".,)") if match else None


class GitHubSyncError(RuntimeError):
    """A safe-to-display GitHub connection or upload error."""


class GitHubApiError(GitHubSyncError):
    def __init__(self, status: int, message: str) -> None:
        super().__init__(f"GitHub API returned HTTP {status}: {message}")
        self.status = status


def find_gh_cli() -> str | None:
    """Find a bundled GitHub CLI or one installed by the user."""
    executable = "gh.exe" if os.name == "nt" else "gh"
    candidates: list[Path] = []
    bundle_dir = getattr(sys, "_MEIPASS", None)
    if bundle_dir:
        candidates.append(Path(bundle_dir) / executable)
    candidates.append(Path(__file__).resolve().parent / executable)
    candidates.append(Path(__file__).resolve().parent.parent / executable)
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    return shutil.which("gh")


def validate_private_repository(repository: dict[str, Any]) -> str:
    """Reject any destination that is not explicitly marked private."""
    if not isinstance(repository, dict) or repository.get("private") is not True:
        raise GitHubSyncError(
            "Репозиторий не подтверждён как приватный. ZIP не был отправлен."
        )
    full_name = repository.get("full_name")
    if not isinstance(full_name, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", full_name):
        raise GitHubSyncError("GitHub вернул некорректное имя репозитория.")
    return full_name


def build_contents_payload(data: bytes, filename: str, branch: str) -> dict[str, str]:
    """Create a GitHub Contents API payload without persisting credentials."""
    if not data:
        raise GitHubSyncError("Диагностический ZIP пуст.")
    if len(data) > MAX_GITHUB_UPLOAD:
        raise GitHubSyncError(
            "Этот ZIP больше 15 МБ. Для GitHub-загрузки предел сейчас 15 МБ; "
            "локальная копия сохранена на компьютере."
        )
    safe_name = Path(filename).name
    if safe_name != filename:
        raise GitHubSyncError("Некорректный путь диагностического файла.")
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,180}", safe_name):
        raise GitHubSyncError("Некорректное имя диагностического файла.")
    if not branch or len(branch) > 120:
        raise GitHubSyncError("GitHub не вернул ветку для загрузки.")
    return {
        "message": f"Upload Sofa Radio diagnostics: {safe_name}",
        "content": base64.b64encode(data).decode("ascii"),
        "branch": branch,
    }


def read_diagnostics_archive(archive_path: Path) -> tuple[dict[str, bytes], dict[str, Any]]:
    """Extract only the known text files from a validated diagnostics ZIP."""
    try:
        with zipfile.ZipFile(archive_path, "r") as archive:
            names = set(archive.namelist())
            if "diagnostics.json" not in names or "events.jsonl" not in names:
                raise GitHubSyncError("В ZIP отсутствуют обязательные файлы диагностики.")
            if archive.testzip() is not None:
                raise GitHubSyncError("Диагностический ZIP повреждён.")
            summary_data = archive.read("diagnostics.json")
            summary = json.loads(summary_data.decode("utf-8"))
            if not isinstance(summary, dict):
                raise GitHubSyncError("diagnostics.json имеет неверный формат.")
            files: dict[str, bytes] = {"diagnostics.json": summary_data}
            for name in ("events.jsonl", "events.previous.jsonl"):
                if name in names:
                    raw = archive.read(name)
                    raw.decode("utf-8")
                    files[name] = raw
            return files, summary
    except GitHubSyncError:
        raise
    except (OSError, zipfile.BadZipFile, KeyError, UnicodeDecodeError, json.JSONDecodeError) as error:
        raise GitHubSyncError(f"Не удалось безопасно прочитать диагностический ZIP: {error}") from error


class GitHubDiagnosticsSync:
    def __init__(
        self,
        gh_path: str | None = None,
        config_path: Path | None = None,
        opener: Any = urllib.request.urlopen,
    ) -> None:
        self.gh_path = gh_path or find_gh_cli()
        self.config_path = config_path or (Path.home() / ".sofa_radio_debug_github.json")
        self.opener = opener
        self.on_auth_status: Callable[[str], None] = lambda message: None
        self.repo_full_name: str | None = None
        self.auto_upload = False
        self._load_config()

    def _load_config(self) -> None:
        try:
            data = json.loads(self.config_path.read_text(encoding="utf-8"))
            repo = data.get("repo_full_name", "")
            if isinstance(repo, str) and re.fullmatch(
                r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo
            ):
                self.repo_full_name = repo
            self.auto_upload = bool(data.get("auto_upload", False))
        except (OSError, ValueError, AttributeError):
            self.repo_full_name = None
            self.auto_upload = False

    def _save_config(self) -> None:
        self.config_path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "repo_full_name": self.repo_full_name,
            "auto_upload": self.auto_upload,
        }
        self.config_path.write_text(
            json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
        )
        try:
            self.config_path.chmod(0o600)
        except OSError:
            pass

    def set_auto_upload(self, enabled: bool) -> None:
        self.auto_upload = bool(enabled)
        self._save_config()

    def _require_cli(self) -> str:
        if not self.gh_path or not Path(self.gh_path).is_file():
            raise GitHubSyncError(
                "Не найден GitHub CLI. В сборку приёмника он должен входить отдельно; "
                "для запуска из исходников установи https://cli.github.com/."
            )
        return self.gh_path

    def _run_gh(self, args: list[str], timeout: int = 60, check: bool = True) -> subprocess.CompletedProcess[str]:
        command = [self._require_cli(), *args]
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        environment = os.environ.copy()
        environment.update({
            "GH_PAGER": "cat",
            "NO_COLOR": "1",
            "GH_TELEMETRY": "false",
            "DO_NOT_TRACK": "true",
        })
        try:
            result = subprocess.run(
                command,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout,
                check=False,
                env=environment,
                creationflags=creationflags,
            )
        except subprocess.TimeoutExpired as error:
            raise GitHubSyncError("Время ожидания GitHub CLI истекло.") from error
        except OSError as error:
            raise GitHubSyncError(f"Не удалось запустить GitHub CLI: {error}") from error
        if check and result.returncode != 0:
            detail = (result.stderr or result.stdout or "Неизвестная ошибка").strip()
            # Never include tokens in user-facing errors or status text.
            raise GitHubSyncError(detail[-1200:])
        return result

    def _run_gh_device_login(
        self,
        args: list[str],
        timeout: int = 900,
    ) -> subprocess.CompletedProcess[str]:
        """Run a non-interactive device flow while opening its URL in the desktop browser."""
        command = [self._require_cli(), *args]
        environment = os.environ.copy()
        environment.update({
            "GH_PAGER": "cat",
            "NO_COLOR": "1",
            "GH_TELEMETRY": "false",
            "DO_NOT_TRACK": "true",
        })
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        try:
            process = subprocess.Popen(
                command,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                stdin=subprocess.DEVNULL,
                text=True,
                encoding="utf-8",
                errors="replace",
                env=environment,
                creationflags=creationflags,
            )
        except OSError as error:
            raise GitHubSyncError(f"Не удалось запустить GitHub CLI: {error}") from error

        output: list[str] = []

        def read_output() -> None:
            if process.stdout is None:
                return
            for line in process.stdout:
                output.append(line.rstrip())
                if len(output) > 80:
                    del output[:20]
                url = find_device_authorization_url(line)
                if url:
                    self.on_auth_status(
                        "Открываю GitHub в браузере. Одноразовый код уже скопирован; "
                        "вставь его на странице GitHub и подтверди доступ."
                    )
                    try:
                        opened = webbrowser.open_new_tab(url)
                    except Exception:
                        opened = False
                    if not opened:
                        self.on_auth_status(
                            "Не удалось автоматически открыть браузер. Открой ссылку: " + url
                        )
                elif "copied to clipboard" in line.lower():
                    self.on_auth_status(
                        "Код входа скопирован. В браузере вставь его и подтверди доступ к GitHub CLI."
                    )

        reader = threading.Thread(
            target=read_output, name="SofaRadioGitHubAuthOutput", daemon=True
        )
        reader.start()
        try:
            return_code = process.wait(timeout=timeout)
        except subprocess.TimeoutExpired as error:
            process.kill()
            process.wait(timeout=10)
            reader.join(timeout=2)
            raise GitHubSyncError(
                "Время ожидания входа GitHub истекло. Нажми «Подключить GitHub» ещё раз."
            ) from error
        reader.join(timeout=2)
        if process.stdout is not None:
            try:
                process.stdout.close()
            except OSError:
                pass
        result = subprocess.CompletedProcess(
            command, return_code, "\\n".join(output), ""
        )
        if return_code != 0:
            detail = result.stdout.strip() or "Авторизация GitHub не завершилась."
            raise GitHubSyncError(detail[-1200:])
        return result

    def _get_token(self) -> str:
        result = self._run_gh(["auth", "token", "--hostname", GITHUB_HOST], timeout=120)
        token = result.stdout.strip()
        if not token or "\n" in token or "\r" in token:
            raise GitHubSyncError("GitHub CLI не вернул действующий токен.")
        return token

    def _api_request(
        self,
        token: str,
        method: str,
        path: str,
        payload: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        data = None if payload is None else json.dumps(payload).encode("utf-8")
        request = urllib.request.Request(
            GITHUB_API + path,
            data=data,
            method=method,
            headers={
                "Authorization": f"Bearer {token}",
                "Accept": "application/vnd.github+json",
                "X-GitHub-Api-Version": "2022-11-28",
                "User-Agent": "SofaRadio-Diagnostics-Receiver",
                **({"Content-Type": "application/json"} if data is not None else {}),
            },
        )
        try:
            with self.opener(request, timeout=60) as response:
                raw = response.read(2 * 1024 * 1024)
                return json.loads(raw.decode("utf-8")) if raw else {}
        except urllib.error.HTTPError as error:
            try:
                detail = json.loads(error.read().decode("utf-8")).get("message", "GitHub API error")
            except Exception:
                detail = "GitHub API error"
            raise GitHubApiError(error.code, str(detail)) from error
        except (urllib.error.URLError, TimeoutError, OSError) as error:
            raise GitHubSyncError(f"Не удалось связаться с GitHub: {error}") from error
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise GitHubSyncError("GitHub вернул некорректный ответ.") from error

    def _ensure_private_repo(self, token: str) -> str:
        user = self._api_request(token, "GET", "/user")
        owner = user.get("login")
        if not isinstance(owner, str) or not re.fullmatch(r"[A-Za-z0-9-]+", owner):
            raise GitHubSyncError("Не удалось определить аккаунт GitHub.")
        repo_path = f"/repos/{owner}/{DIAGNOSTICS_REPOSITORY}"
        try:
            repository = self._api_request(token, "GET", repo_path)
        except GitHubApiError as error:
            if error.status != 404:
                raise
            repository = self._api_request(
                token,
                "POST",
                "/user/repos",
                {
                    "name": DIAGNOSTICS_REPOSITORY,
                    "description": "Private technical diagnostics for Sofa Radio devices",
                    "private": True,
                    "auto_init": True,
                    "has_issues": False,
                    "has_wiki": False,
                },
            )
        full_name = validate_private_repository(repository)
        if full_name.lower() != f"{owner}/{DIAGNOSTICS_REPOSITORY}".lower():
            raise GitHubSyncError("GitHub вернул неожиданный репозиторий.")
        self.repo_full_name = full_name
        self._save_config()
        return full_name

    def connect_and_prepare(self) -> str:
        """Open GitHub's browser/device sign-in once, then ensure a private repo exists."""
        cli = self._require_cli()
        status = self._run_gh(
            ["auth", "status", "--hostname", GITHUB_HOST], check=False
        )
        if status.returncode != 0:
            self._run_gh_device_login(
                [
                    "auth", "login",
                    "--hostname", GITHUB_HOST,
                    "--git-protocol", "https",
                    "--web", "--clipboard", "--skip-ssh-key",
                ],
                timeout=900,
            )
        token = self._get_token()
        try:
            return self._ensure_private_repo(token)
        except GitHubApiError as error:
            if error.status != 403:
                raise
        # An older existing gh login may lack private-repository scope. Ask GitHub
        # to extend it in the browser instead of prompting for a personal token.
        self._run_gh_device_login(
            ["auth", "refresh", "--hostname", GITHUB_HOST, "--clipboard", "--scopes", "repo"],
            timeout=900,
        )
        return self._ensure_private_repo(self._get_token())

    def _put_repository_file(
        self,
        token: str,
        branch: str,
        path: str,
        data: bytes,
        message: str,
    ) -> dict[str, Any]:
        encoded_path = urllib.parse.quote(path, safe="/")
        api_path = f"/repos/{self.repo_full_name}/contents/{encoded_path}"
        existing_sha: str | None = None
        try:
            existing = self._api_request(
                token, "GET", api_path + "?ref=" + urllib.parse.quote(branch, safe="")
            )
            candidate = existing.get("sha")
            if isinstance(candidate, str):
                existing_sha = candidate
        except GitHubApiError as error:
            if error.status != 404:
                raise

        payload = build_contents_payload(data, Path(path).name, branch)
        payload["message"] = message
        if existing_sha:
            payload["sha"] = existing_sha
        return self._api_request(token, "PUT", api_path, payload)

    def upload_zip(self, archive_path: Path) -> str:
        if not self.repo_full_name:
            raise GitHubSyncError("Сначала подключи GitHub и создай приватный репозиторий.")
        if not archive_path.is_file():
            raise GitHubSyncError("Диагностический ZIP больше не найден на компьютере.")
        if archive_path.stat().st_size > MAX_GITHUB_UPLOAD:
            raise GitHubSyncError(
                "Этот ZIP больше 15 МБ. Для GitHub-загрузки предел сейчас 15 МБ; "
                "локальная копия сохранена на компьютере."
            )

        readable_files, summary = read_diagnostics_archive(archive_path)
        archive_data = archive_path.read_bytes()
        token = self._get_token()
        repository = self._api_request(
            token, "GET", f"/repos/{self.repo_full_name}"
        )
        full_name = validate_private_repository(repository)
        if full_name.lower() != self.repo_full_name.lower():
            raise GitHubSyncError("Назначение загрузки изменилось; файл не отправлен.")
        branch = repository.get("default_branch") or "main"
        repository_readme = (
            "# Sofa Radio diagnostics\n\n"
            "Private technical diagnostics exported from Sofa Radio TV and Android phone.\n\n"
            "The newest readable report is in [latest.md](latest.md).\n\n"
            "Each upload stores diagnostics.json and event logs as readable text under "
            "`diagnostics/`, plus the original ZIP under `archives/`.\n\n"
            "Do not change this repository to public.\n"
        )
        self._put_repository_file(
            token,
            branch,
            "README.md",
            repository_readme.encode("utf-8"),
            "Document private Sofa Radio diagnostics repository",
        )

        batch_id = archive_path.stem
        prefix = "sofa-radio-diagnostics-"
        if batch_id.startswith(prefix):
            batch_id = batch_id[len(prefix):]
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,100}", batch_id):
            raise GitHubSyncError("Не удалось сформировать имя папки для диагностики.")

        for name, data in readable_files.items():
            self._put_repository_file(
                token,
                branch,
                f"diagnostics/{batch_id}/{name}",
                data,
                f"Store readable Sofa Radio diagnostics: {name}",
            )

        self._put_repository_file(
            token,
            branch,
            f"archives/{archive_path.name}",
            archive_data,
            f"Archive Sofa Radio diagnostics: {archive_path.name}",
        )

        text_paths = [
            f"diagnostics/{batch_id}/diagnostics.json",
            f"diagnostics/{batch_id}/events.jsonl",
        ]
        if "events.previous.jsonl" in readable_files:
            text_paths.append(f"diagnostics/{batch_id}/events.previous.jsonl")
        device = str(summary.get("device_model", "unknown")).replace("\n", " ")[:120]
        version = str(summary.get("app_version", "unknown")).replace("\n", " ")[:40]
        latest_lines = [
            "# Latest Sofa Radio diagnostics",
            "",
            f"- Device: {device}",
            f"- App version: {version}",
            f"- Archive: [download ZIP](archives/{archive_path.name})",
            "",
            "## Readable diagnostic files",
            "",
        ]
        latest_lines.extend(f"- [{Path(item).name}]({item})" for item in text_paths)
        latest_lines.extend([
            "",
            "The archive and text exports contain technical app/device diagnostics only.",
            "This file is updated after each successful diagnostic upload.",
            "",
        ])
        latest_path = "latest.md"
        self._put_repository_file(
            token,
            branch,
            latest_path,
            "\n".join(latest_lines).encode("utf-8"),
            "Update latest Sofa Radio diagnostics index",
        )
        return f"https://github.com/{self.repo_full_name}/blob/{branch}/latest.md"
