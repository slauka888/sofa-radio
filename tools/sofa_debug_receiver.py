#!/usr/bin/env python3
"""Sofa Radio local diagnostics receiver with optional, explicit private GitHub sync."""

from __future__ import annotations

import io
import ipaddress
import json
import os
import platform
import secrets
import socket
import threading
import zipfile
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import tkinter as tk
from tkinter import messagebox, ttk

from github_diagnostics import GitHubDiagnosticsSync, GitHubSyncError

PORT = 8790
DISCOVERY_PORT = 8791
DISCOVERY_SERVICE = "sofa-radio-diagnostics-v1"
MAX_UPLOAD = 20 * 1024 * 1024
SAVE_DIR = Path.home() / "SofaRadioDiagnostics"


def local_ipv4_addresses() -> list[str]:
    # UDP connect selects a local route/interface; it sends no UDP packet and performs no DNS lookup.
    values: set[str] = set()
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect(("192.0.2.1", 9))  # TEST-NET address; no datagram is sent.
            address = probe.getsockname()[0]
            ip = ipaddress.ip_address(address)
            if not ip.is_loopback and ip.is_private:
                values.add(address)
    except OSError:
        pass
    return sorted(values)


class ReceiverState:
    def __init__(self) -> None:
        pin_file = Path.home() / ".sofa_radio_debug_pin"
        try:
            self.pin = pin_file.read_text(encoding="ascii").strip().upper()
            if not self.pin or not all(ch in "0123456789ABCDEF" for ch in self.pin) or len(self.pin) != 8:
                raise ValueError("Invalid saved pairing code")
        except (OSError, ValueError):
            self.pin = secrets.token_hex(4).upper()
            try:
                pin_file.write_text(self.pin, encoding="ascii")
                pin_file.chmod(0o600)
            except OSError:
                pass
        self.server: ThreadingHTTPServer | None = None
        self.thread: threading.Thread | None = None
        self.discovery_socket: socket.socket | None = None
        self.discovery_thread: threading.Thread | None = None
        self.discovery_stop = threading.Event()
        self.on_saved = lambda path: None
        self.on_error = lambda text: None

    def start(self) -> None:
        if self.server:
            return
        state = self

        class Handler(BaseHTTPRequestHandler):
            server_version = "SofaRadioLocalReceiver/1"

            def log_message(self, fmt: str, *args: object) -> None:
                # No request logging: diagnostics contain no visitor history.
                return

            def send_json(self, status: int, body: dict[str, object]) -> None:
                payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(payload)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(payload)

            def do_GET(self) -> None:
                if self.path != "/":
                    self.send_json(404, {"ok": False, "error": "Not found"})
                    return
                self.send_json(200, {"ok": True, "app": "Sofa Radio local diagnostics receiver"})

            def do_POST(self) -> None:
                if self.path != "/upload":
                    self.send_json(404, {"ok": False, "error": "Not found"})
                    return
                remote = ipaddress.ip_address(self.client_address[0].split("%")[0])
                if not (remote.is_private or remote.is_loopback or remote.is_link_local):
                    self.send_json(403, {"ok": False, "error": "LAN clients only"})
                    return
                supplied = self.headers.get("X-Sofa-Pin", "")
                if not secrets.compare_digest(supplied.upper(), state.pin):
                    self.send_json(403, {"ok": False, "error": "Pairing code rejected"})
                    return
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                except ValueError:
                    self.send_json(400, {"ok": False, "error": "Invalid Content-Length"})
                    return
                if length <= 0 or length > MAX_UPLOAD:
                    self.send_json(413, {"ok": False, "error": "ZIP must be smaller than 20 MB"})
                    return
                data = self.rfile.read(length)
                if len(data) != length:
                    self.send_json(400, {"ok": False, "error": "Incomplete upload"})
                    return
                stream = io.BytesIO(data)
                if not zipfile.is_zipfile(stream):
                    self.send_json(400, {"ok": False, "error": "The uploaded file is not a ZIP"})
                    return
                stream.seek(0)
                try:
                    with zipfile.ZipFile(stream) as archive:
                        names = set(archive.namelist())
                        if "diagnostics.json" not in names or not any(name.startswith("events") and name.endswith(".jsonl") for name in names):
                            self.send_json(400, {"ok": False, "error": "Required diagnostics files are missing"})
                            return
                        summary = json.loads(archive.read("diagnostics.json").decode("utf-8"))
                        bad_member = archive.testzip()
                        if bad_member is not None:
                            self.send_json(400, {"ok": False, "error": "ZIP contains a corrupted member"})
                            return
                except Exception:
                    self.send_json(400, {"ok": False, "error": "ZIP validation failed"})
                    return

                SAVE_DIR.mkdir(parents=True, exist_ok=True)
                stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S-%f")
                target = SAVE_DIR / f"sofa-radio-diagnostics-{stamp}.zip"
                target.write_bytes(data)
                state.on_saved(target)
                self.send_json(200, {"ok": True, "saved": target.name, "device": summary.get("device_model", "Android TV")})

        discovery = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            discovery.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            discovery.bind(("", DISCOVERY_PORT))
            discovery.settimeout(0.5)
            server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
        except Exception:
            discovery.close()
            raise

        server.daemon_threads = True
        self.server = server
        self.thread = threading.Thread(target=server.serve_forever, name="SofaRadioReceiver", daemon=True)
        self.discovery_socket = discovery
        self.discovery_stop.clear()
        self.discovery_thread = threading.Thread(
            target=self._serve_discovery, name="SofaRadioDiscovery", daemon=True
        )
        self.thread.start()
        self.discovery_thread.start()

    def _serve_discovery(self) -> None:
        discovery = self.discovery_socket
        if discovery is None:
            return
        while not self.discovery_stop.is_set():
            try:
                packet, sender = discovery.recvfrom(2048)
            except socket.timeout:
                continue
            except OSError:
                break

            try:
                remote = ipaddress.ip_address(sender[0].split("%")[0])
                if not (remote.is_private or remote.is_loopback or remote.is_link_local):
                    continue
                request = json.loads(packet.decode("utf-8"))
                if (
                    request.get("service") != DISCOVERY_SERVICE
                    or request.get("action") != "discover"
                    or request.get("version") != 1
                ):
                    continue
                nonce = request.get("nonce")
                if not isinstance(nonce, str) or not (8 <= len(nonce) <= 64):
                    continue
                server_port = self.server.server_address[1] if self.server else PORT
                computer_name = os.environ.get("COMPUTERNAME") or socket.gethostname()
                response = {
                    "service": DISCOVERY_SERVICE,
                    "action": "found",
                    "version": 1,
                    "nonce": nonce,
                    "name": computer_name[:64] or "Компьютер",
                    "platform": platform.system()[:24],
                    "port": server_port,
                    "pin": self.pin,
                }
                discovery.sendto(
                    json.dumps(response, ensure_ascii=False).encode("utf-8"),
                    sender,
                )
            except (UnicodeDecodeError, json.JSONDecodeError, AttributeError, OSError, ValueError):
                continue

    def stop(self) -> None:
        self.discovery_stop.set()
        discovery, self.discovery_socket = self.discovery_socket, None
        if discovery:
            try:
                discovery.close()
            except OSError:
                pass
        if self.discovery_thread:
            self.discovery_thread.join(timeout=2)
        self.discovery_thread = None

        if self.server:
            server, self.server = self.server, None
            server.shutdown()
            server.server_close()
            if self.thread:
                self.thread.join(timeout=2)
        self.thread = None


class App:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        self.receiver = ReceiverState()
        self.github = GitHubDiagnosticsSync()
        self.github.on_auth_status = lambda text: self.root.after(0, self.set_github_status, text)
        self.latest_file: Path | None = None
        self.github_thread: threading.Thread | None = None
        self.enable_auto_after_connect = False
        self.auto_github_upload_var = tk.BooleanVar(value=self.github.auto_upload)
        self.receiver.on_saved = lambda path: self.root.after(0, self.saved, path)
        self.receiver.on_error = lambda text: self.root.after(0, self.set_status, text)
        self.root.title("Sofa Radio — локальный приёмник диагностики")
        self.root.geometry("700x560")
        self.root.minsize(620, 520)
        self.root.protocol("WM_DELETE_WINDOW", self.close)

        wrap = ttk.Frame(root, padding=22)
        wrap.pack(fill="both", expand=True)
        ttk.Label(wrap, text="SOFA RADIO", font=("Segoe UI", 19, "bold")).pack(anchor="w")
        ttk.Label(wrap, text="Приём диагностических файлов по домашней сети", font=("Segoe UI", 11)).pack(anchor="w", pady=(2, 22))

        ttk.Label(wrap, text="Как это работает", font=("Segoe UI", 12, "bold")).pack(anchor="w", pady=(0, 6))
        ttk.Label(
            wrap,
            text="1. Нажми «Запустить приёмник» на этом компьютере.\n"
                 "2. На телевизоре или телефоне нажми «Отправить диагностику на ПК».\n"
                 "3. Выбери найденный компьютер — адрес и код вводить не нужно.",
            justify="left",
            wraplength=560,
        ).pack(anchor="w", pady=3)

        ttk.Label(
            wrap,
            text="Разреши доступ для частной домашней сети, если Windows Firewall спросит. "
                 "Поиск и передача работают только внутри локальной сети.",
            wraplength=560,
        ).pack(anchor="w", pady=(14, 8))

        buttons = ttk.Frame(wrap)
        buttons.pack(anchor="w", pady=12)
        self.start_button = ttk.Button(buttons, text="Запустить приёмник", command=self.start)
        self.start_button.pack(side="left", padx=(0, 8))
        ttk.Button(buttons, text="Открыть папку", command=self.open_folder).pack(side="left")

        github_frame = ttk.LabelFrame(wrap, text="Приватный GitHub-репозиторий", padding=10)
        github_frame.pack(fill="x", pady=(6, 4))
        github_actions = ttk.Frame(github_frame)
        github_actions.pack(fill="x")
        self.github_button = ttk.Button(
            github_actions, text="Подключить GitHub", command=self.connect_github
        )
        self.github_button.pack(side="left", padx=(0, 8))
        self.github_upload_button = ttk.Button(
            github_actions, text="Отправить последний ZIP", command=self.upload_latest_to_github,
            state="disabled",
        )
        self.github_upload_button.pack(side="left")
        ttk.Checkbutton(
            github_frame,
            text="Автоматически отправлять каждый новый ZIP после получения",
            variable=self.auto_github_upload_var,
            command=self.on_auto_upload_toggle,
        ).pack(anchor="w", pady=(8, 2))
        self.github_status = ttk.Label(github_frame, text="")
        self.github_status.pack(anchor="w", pady=(4, 0))
        self.update_github_controls()

        ttk.Label(wrap, text=f"Папка сохранения: {SAVE_DIR}", wraplength=560).pack(anchor="w", pady=5)
        self.status = ttk.Label(wrap, text="Приёмник остановлен.")
        self.status.pack(anchor="w", pady=(16, 4))
        ttk.Label(
            wrap,
            text="ZIP содержит только технические события и сведения об устройстве. "
                 "В нём нет музыки, названий треков или кода музыкальной комнаты.",
            wraplength=560,
        ).pack(anchor="w", pady=(12, 0))

    def start(self) -> None:
        try:
            self.receiver.start()
            self.start_button.config(text="Приёмник запущен", state="disabled")
            self.set_status("Компьютер виден в домашней сети. Ожидаю запрос на отправку диагностики…")
        except OSError as exc:
            messagebox.showerror("Не удалось запустить приёмник", str(exc))

    def set_status(self, value: str) -> None:
        self.status.config(text=value)

    def saved(self, path: Path) -> None:
        self.latest_file = path
        self.set_status(f"Файл получен: {path.name}")
        self.update_github_controls()
        messagebox.showinfo("Диагностика получена", f"Сохранено локально:\n{path}")
        if self.github.auto_upload and self.github.repo_full_name:
            self._start_github_upload(path, confirmed=True)

    def open_folder(self) -> None:
        SAVE_DIR.mkdir(parents=True, exist_ok=True)
        import os
        import subprocess
        import sys
        if sys.platform == "win32":
            os.startfile(SAVE_DIR)  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", str(SAVE_DIR)])
        else:
            subprocess.Popen(["xdg-open", str(SAVE_DIR)])

    def update_github_controls(self) -> None:
        if self.github.repo_full_name:
            self.github_status.config(
                text=f"Подключён приватный репозиторий: {self.github.repo_full_name}"
            )
            self.github_button.config(text="Переподключить GitHub")
            has_file = self.latest_file is not None and self.latest_file.is_file()
            self.github_upload_button.config(state="normal" if has_file else "disabled")
        else:
            self.github_status.config(
                text="GitHub не подключён. Вход выполняется один раз через браузер."
            )
            self.github_button.config(text="Подключить GitHub")
            self.github_upload_button.config(state="disabled")

    def set_github_status(self, value: str) -> None:
        if self.root.winfo_exists():
            self.github_status.config(text=value)

    def connect_github(self) -> None:
        if self.github_thread is not None and self.github_thread.is_alive():
            return
        self.github_button.config(state="disabled")
        self.github_status.config(
            text="Открываю официальный GitHub. Код входа копируется автоматически — вставь его на странице и подтверди доступ."
        )

        def worker() -> None:
            try:
                repository = self.github.connect_and_prepare()
            except Exception as error:
                message = str(error)
                self.root.after(0, self.github_connection_failed, message)
                return
            self.root.after(0, self.github_connected, repository)

        self.github_thread = threading.Thread(
            target=worker, name="SofaRadioGitHubConnect", daemon=True
        )
        self.github_thread.start()

    def github_connected(self, repository: str) -> None:
        if self.enable_auto_after_connect:
            self.auto_github_upload_var.set(True)
            self.github.set_auto_upload(True)
            self.enable_auto_after_connect = False
        self.github_button.config(state="normal")
        self.update_github_controls()
        self.github_status.config(
            text=f"Готово. Приватный репозиторий: {repository}"
        )
        messagebox.showinfo(
            "GitHub подключён",
            f"Создан или проверен приватный репозиторий:\n{repository}\n\n"
            "Токен не сохраняется в Sofa Radio. Входом управляет официальный GitHub CLI.",
        )

    def github_connection_failed(self, message: str) -> None:
        self.enable_auto_after_connect = False
        self.github_button.config(state="normal")
        self.github_status.config(text="Не удалось подключить GitHub.")
        self.update_github_controls()
        messagebox.showerror(
            "Не удалось подключить GitHub",
            message + "\n\nЛокальные диагностические ZIP-файлы при этом остаются на компьютере.",
        )

    def on_auto_upload_toggle(self) -> None:
        enabled = bool(self.auto_github_upload_var.get())
        if enabled and not self.github.repo_full_name:
            self.auto_github_upload_var.set(False)
            self.enable_auto_after_connect = True
            self.connect_github()
            return
        self.github.set_auto_upload(enabled)
        state = "включена" if enabled else "выключена"
        self.github_status.config(text=f"Автоотправка в приватный GitHub {state}.")

    def upload_latest_to_github(self) -> None:
        if self.latest_file is None or not self.latest_file.is_file():
            candidates = sorted(
                SAVE_DIR.glob("sofa-radio-diagnostics-*.zip"),
                key=lambda item: item.stat().st_mtime,
                reverse=True,
            )
            self.latest_file = candidates[0] if candidates else None
        if self.latest_file is None:
            messagebox.showwarning("Нет ZIP", "Сначала получи диагностику с телевизора или телефона.")
            return
        if not self.github.repo_full_name:
            messagebox.showwarning("GitHub не подключён", "Сначала нажми «Подключить GitHub».")
            return
        confirmed = messagebox.askyesno(
            "Отправить диагностику в GitHub?",
            f"Отправить технический ZIP в приватный репозиторий "
            f"{self.github.repo_full_name}?\n\n{self.latest_file.name}\n\n"
            "Файл останется и в локальной папке.",
        )
        if confirmed:
            self._start_github_upload(self.latest_file, confirmed=True)

    def _start_github_upload(self, archive_path: Path, confirmed: bool) -> None:
        if not confirmed:
            return
        self.github_upload_button.config(state="disabled")
        self.github_status.config(text=f"Отправляю {archive_path.name} в приватный GitHub…")

        def worker() -> None:
            try:
                url = self.github.upload_zip(archive_path)
            except Exception as error:
                message = str(error)
                self.root.after(0, self.github_upload_failed, message)
                return
            self.root.after(0, self.github_upload_succeeded, url)

        threading.Thread(
            target=worker, name="SofaRadioGitHubUpload", daemon=True
        ).start()

    def github_upload_succeeded(self, url: str) -> None:
        self.update_github_controls()
        self.github_status.config(text="Диагностика отправлена в приватный GitHub.")
        messagebox.showinfo(
            "Диагностика отправлена",
            f"ZIP сохранён в приватном репозитории:\n{url}",
        )

    def github_upload_failed(self, message: str) -> None:
        self.update_github_controls()
        self.github_status.config(
            text="Загрузка в GitHub не удалась. Локальная копия не удалена."
        )
        messagebox.showerror(
            "Не удалось отправить диагностику",
            message + "\n\nЛокальная копия ZIP сохранена и доступна в папке SofaRadioDiagnostics.",
        )

    def close(self) -> None:
        self.receiver.stop()
        self.root.destroy()


def main() -> None:
    root = tk.Tk()
    App(root)
    root.mainloop()


if __name__ == "__main__":
    main()
