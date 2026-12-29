#!/usr/bin/env python3
"""Sofa Radio local diagnostics receiver. Standard library only; no internet calls."""

from __future__ import annotations

import io
import ipaddress
import json
import secrets
import socket
import threading
import zipfile
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import tkinter as tk
from tkinter import messagebox, ttk

PORT = 8790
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

        self.server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, name="SofaRadioReceiver", daemon=True)
        self.thread.start()

    def stop(self) -> None:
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
        self.receiver.on_saved = lambda path: self.root.after(0, self.saved, path)
        self.receiver.on_error = lambda text: self.root.after(0, self.set_status, text)
        self.root.title("Sofa Radio — локальный приёмник диагностики")
        self.root.geometry("620x460")
        self.root.minsize(540, 420)
        self.root.protocol("WM_DELETE_WINDOW", self.close)

        wrap = ttk.Frame(root, padding=22)
        wrap.pack(fill="both", expand=True)
        ttk.Label(wrap, text="SOFA RADIO", font=("Segoe UI", 19, "bold")).pack(anchor="w")
        ttk.Label(wrap, text="Локальный приёмник диагностических ZIP-файлов", font=("Segoe UI", 11)).pack(anchor="w", pady=(2, 18))
        ttk.Label(wrap, text="1. Нажми «Запустить приёмник». Разреши доступ только для частной сети Wi-Fi в Windows Firewall.").pack(anchor="w", pady=3)
        ttk.Label(wrap, text="2. На телевизоре выбери «Отправить диагностику на ПК» и введи адрес и код ниже.").pack(anchor="w", pady=3)
        self.addresses = ttk.Label(wrap, text="Адреса локальной сети: " + (", ".join(local_ipv4_addresses()) or "не найдены"), wraplength=560)
        self.addresses.pack(anchor="w", pady=(12, 6))
        self.pin_label = ttk.Label(wrap, text="Код сопряжения: " + self.receiver.pin, font=("Segoe UI", 17, "bold"))
        self.pin_label.pack(anchor="w", pady=5)
        self.port_label = ttk.Label(wrap, text=f"Порт: {PORT}  ·  Получение только из локальной сети  ·  Без интернета")
        self.port_label.pack(anchor="w", pady=5)
        buttons = ttk.Frame(wrap)
        buttons.pack(anchor="w", pady=12)
        self.start_button = ttk.Button(buttons, text="Запустить приёмник", command=self.start)
        self.start_button.pack(side="left", padx=(0, 8))
        ttk.Button(buttons, text="Открыть папку", command=self.open_folder).pack(side="left")
        ttk.Label(wrap, text=f"Папка сохранения: {SAVE_DIR}", wraplength=560).pack(anchor="w", pady=5)
        self.status = ttk.Label(wrap, text="Приёмник остановлен.")
        self.status.pack(anchor="w", pady=(16, 4))
        ttk.Label(wrap, text="Затем прикрепи полученный ZIP в разговоре с ChatGPT. В архиве нет аудиофайлов, названий треков, IP-адресов или кода комнаты.", wraplength=560).pack(anchor="w", pady=(12, 0))
        self.root.after(1000, self.refresh_addresses)

    def refresh_addresses(self) -> None:
        if not self.receiver.server:
            addresses = local_ipv4_addresses()
            self.addresses.config(text="Адреса локальной сети: " + (", ".join(addresses) or "не найдены"))
        self.root.after(5000, self.refresh_addresses)

    def start(self) -> None:
        try:
            self.receiver.start()
            self.start_button.config(text="Приёмник запущен", state="disabled")
            self.set_status("Ожидаю ZIP от Sofa Radio TV по локальному Wi-Fi…")
        except OSError as exc:
            messagebox.showerror("Не удалось запустить приёмник", str(exc))

    def set_status(self, value: str) -> None:
        self.status.config(text=value)

    def saved(self, path: Path) -> None:
        self.set_status(f"Файл получен: {path.name}")
        messagebox.showinfo("Диагностика получена", f"Сохранено:\n{path}")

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

    def close(self) -> None:
        self.receiver.stop()
        self.root.destroy()


def main() -> None:
    root = tk.Tk()
    App(root)
    root.mainloop()


if __name__ == "__main__":
    main()
