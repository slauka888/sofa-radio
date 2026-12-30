#!/usr/bin/env python3
"""Seed and inspect the Android TV emulator for visual/queue regression tests.

This is invoked as one command per operation by android-emulator-runner. Keep it
free of heredocs and shell-specific syntax because that action runs each script
line in its own /usr/bin/sh process.
"""
from __future__ import annotations

import json
import math
import re
import struct
import subprocess
import sys
import wave
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = "com.sofaradio.tv"
TITLES = [
    "Khruangbin — Friday Morning",
    "Men I Trust — Show Me How",
    "Tycho — A Walk",
    "Bonobo — Kerala",
    "Nujabes — Feather",
]


def adb(*args: str, input_bytes: bytes | None = None) -> bytes:
    result = subprocess.run(
        ["adb", *args],
        input=input_bytes,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=False,
    )
    if result.returncode != 0:
        stderr = result.stderr.decode("utf-8", errors="replace")
        raise RuntimeError(f"adb {' '.join(args)} failed: {stderr[-1500:]}")
    return result.stdout


def queue_hierarchy() -> tuple[ET.Element, int, int]:
    adb("shell", "uiautomator", "dump", "/sdcard/sofa-window.xml")
    raw = adb("shell", "cat", "/sdcard/sofa-window.xml")
    root = ET.fromstring(raw.decode("utf-8", errors="replace"))
    size = adb("shell", "wm", "size").decode("utf-8", errors="replace")
    matches = re.findall(r"(\d+)x(\d+)", size)
    if not matches:
        raise AssertionError(f"Unable to parse emulator display size: {size}")
    # wm size may report both physical and override sizes; the last one is active.
    width, height = map(int, matches[-1])
    return root, width, height


def buttons(root: ET.Element) -> list[ET.Element]:
    return [
        node for node in root.iter("node")
        if node.attrib.get("class") == "android.widget.Button"
    ]


def bounds_for(node: ET.Element) -> tuple[int, int, int, int]:
    match = re.fullmatch(
        r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
        node.attrib.get("bounds", ""),
    )
    if not match:
        raise AssertionError(f"Button has invalid bounds: {node.attrib}")
    return tuple(map(int, match.groups()))


def find_text(root: ET.Element, fragment: str) -> ET.Element:
    node = next(
        (item for item in root.iter("node") if fragment in item.attrib.get("text", "")),
        None,
    )
    if node is None:
        visible = [item.attrib.get("text", "") for item in root.iter("node")]
        raise AssertionError(f"Text {fragment!r} not found in TV hierarchy: {visible[-50:]}")
    return node


def tap_text(fragment: str) -> None:
    root, _, _ = queue_hierarchy()
    node = find_text(root, fragment)
    left, top, right, bottom = bounds_for(node)
    x, y = (left + right) // 2, (top + bottom) // 2
    adb("shell", "input", "tap", str(x), str(y))
    print(f"Tapped TV control {fragment!r} at {x},{y}.")


def check_visualizer_settings() -> None:
    required = [
        "Фон комнаты",
        "Чистый полный экран",
        "СЦЕНА",
        "ЧУВСТВИТЕЛЬНОСТЬ К МУЗЫКЕ",
        "ЯРКОСТЬ ВИЗУАЛА",
        "ПРОЗРАЧНОСТЬ ПАНЕЛЕЙ",
        "Показывать название трека",
    ]
    seen: set[str] = set()
    root, _, _ = queue_hierarchy()

    def collect_visible(current: ET.Element) -> None:
        visible = [node.attrib.get("text", "") for node in current.iter("node")]
        for fragment in required:
            if any(fragment in text for text in visible):
                seen.add(fragment)

    def scroll_bounds(current: ET.Element) -> tuple[int, int, int, int]:
        node = next(
            (item for item in current.iter("node")
             if item.attrib.get("class") == "android.widget.ScrollView"),
            None,
        )
        if node is None:
            classes = [item.attrib.get("class", "") for item in current.iter("node")]
            raise AssertionError(
                f"Visualizer settings ScrollView not found in TV hierarchy: {classes[-30:]}"
            )
        bounds = bounds_for(node)
        left, top, right, bottom = bounds
        if right - left < 200 or bottom - top < 200:
            raise AssertionError(f"Visualizer settings ScrollView has invalid bounds: {bounds}")
        return bounds

    def swipe_scroll(current: ET.Element, down: bool) -> None:
        left, top, right, bottom = scroll_bounds(current)
        x = (left + right) // 2
        # Both touch points stay safely inside the actual ScrollView bounds.
        upper = top + int((bottom - top) * 0.25)
        lower = bottom - int((bottom - top) * 0.20)
        start_y, end_y = (lower, upper) if down else (upper, lower)
        adb("shell", "input", "swipe", str(x), str(start_y),
            str(x), str(end_y), "500")

    # Scroll inside the measured settings viewport. Screen-relative swipes can
    # start on the dialog's fixed action buttons and therefore never scroll it.
    for _ in range(8):
        collect_visible(root)
        missing = [fragment for fragment in required if fragment not in seen]
        if not missing:
            break
        swipe_scroll(root, down=True)
        root, _, _ = queue_hierarchy()

    missing = [fragment for fragment in required if fragment not in seen]
    if missing:
        visible = [node.attrib.get("text", "") for node in root.iter("node")]
        raise AssertionError(
            f"Visualizer settings are missing controls after scrolling: {missing}; "
            f"last visible labels: {visible[-35:]}"
        )

    # Preserve a screenshot of the bottom settings as visual evidence.
    screenshot_dir = Path("artifacts/android-tv")
    screenshot_dir.mkdir(parents=True, exist_ok=True)
    (screenshot_dir / "tv-visualizer-settings-bottom.png").write_bytes(
        adb("exec-out", "screencap", "-p")
    )

    # Return to the top so the following fullscreen-mode selection is visible.
    for _ in range(8):
        collect_visible(root)
        if any("Чистый полный экран" in node.attrib.get("text", "")
               for node in root.iter("node")):
            break
        swipe_scroll(root, down=False)
        root, _, _ = queue_hierarchy()
    find_text(root, "Чистый полный экран")
    print("Visualizer modes and all appearance controls are present across the scrollable settings.")


def seed() -> None:
    # A one-second valid PCM WAV lets MediaPlayer prepare on the emulator even
    # though the emulator runner is started with -noaudio.
    import io

    wav_buffer = io.BytesIO()
    with wave.open(wav_buffer, "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(22050)
        frames = bytearray()
        for sample in range(22050):
            value = int(5000 * math.sin(2 * math.pi * 440 * sample / 22050))
            frames.extend(struct.pack("<h", value))
        audio.writeframes(bytes(frames))
    wav_bytes = wav_buffer.getvalue()

    adb("shell", "run-as", PACKAGE, "mkdir", "-p", "files/music")
    queue = {"currentIndex": 0, "queue": []}
    for index, title in enumerate(TITLES, 1):
        filename = f"preview-tone-{index}.wav"
        adb(
            "shell",
            f"run-as {PACKAGE} sh -c 'cat > files/music/{filename}'",
            input_bytes=wav_bytes,
        )
        queue["queue"].append({
            "id": f"ci-preview-{index}",
            "title": title,
            "path": f"/data/user/0/{PACKAGE}/files/music/{filename}",
        })
    adb(
        "shell",
        f"run-as {PACKAGE} sh -c 'cat > files/room-queue.json'",
        input_bytes=json.dumps(queue, ensure_ascii=False).encode("utf-8"),
    )
    print(f"Seeded {len(TITLES)} selectable tracks into {PACKAGE}.")


def check_bounds(expected_width: int | None = None) -> None:
    root, width, height = queue_hierarchy()
    if expected_width is not None and width != expected_width:
        raise AssertionError(f"Expected width {expected_width}, got {width}x{height}")
    outside = []
    for node in buttons(root):
        left, top, right, bottom = bounds_for(node)
        if left < 0 or right > width:
            outside.append((node.attrib.get("text", ""), (left, top, right, bottom)))
    if outside:
        raise AssertionError(f"TV buttons extend beyond {width}x{height}: {outside}")
    print(f"All {len(buttons(root))} TV buttons stay within the {width}px screen width ({height}px high).")


def check_primary_controls_visible() -> None:
    root, width, height = queue_hierarchy()
    controls = {
        "Добавить музыку": "music action",
        "Открыть полноэкранный музыкальный визуализатор": "visualizer action",
    }
    nodes = list(root.iter("node"))
    for description, label in controls.items():
        node = next(
            (item for item in nodes if item.attrib.get("content-desc") == description),
            None,
        )
        if node is None:
            raise AssertionError(f"TV {label} is missing from the visible UI hierarchy")
        left, top, right, bottom = bounds_for(node)
        if top < 0 or bottom > height:
            raise AssertionError(
                f"TV {label} is below the first {width}x{height} screen: "
                f"{(left, top, right, bottom)}"
            )
    print(f"Music and visualizer actions are both visible inside the first {width}x{height} screen.")


def find_queue_item(title_fragment: str) -> tuple[int, int, str]:
    root, width, height = queue_hierarchy()
    candidates = buttons(root)
    node = next(
        (item for item in candidates if title_fragment in item.attrib.get("text", "")),
        None,
    )
    if node is None:
        visible = [item.attrib.get("text", "") for item in candidates]
        raise AssertionError(
            f"Selectable queue item {title_fragment!r} not found among TV buttons: {visible}"
        )
    left, top, right, bottom = bounds_for(node)
    if left < 0 or right > width or top < 0 or bottom > height:
        raise AssertionError(f"Queue item is outside the visible TV screen: {node.attrib}")
    x, y = (left + right) // 2, (top + bottom) // 2
    print(f"Found selectable queue item at {x},{y}: {node.attrib.get('text')}")
    return x, y, node.attrib.get("text", "")


def select_queue_item(title_fragment: str) -> None:
    x, y, _ = find_queue_item(title_fragment)
    adb("shell", "input", "tap", str(x), str(y))


def check_selection() -> None:
    adb(
        "shell", "run-as", PACKAGE, "grep", "-F", "-q",
        "playback.queue_item_selected",
        "files/diagnostics/events.jsonl",
    )
    print("TV room service confirmed playback.queue_item_selected.")


def main() -> None:
    if len(sys.argv) < 2:
        raise SystemExit("Usage: android_tv_emulator_qa.py seed|check-bounds [width]|check-primary-visible|select-queue [title]|check-selection")
    command = sys.argv[1]
    if command == "seed":
        seed()
    elif command == "check-bounds":
        width = int(sys.argv[2]) if len(sys.argv) > 2 else None
        check_bounds(width)
    elif command == "check-primary-visible":
        check_primary_controls_visible()
    elif command == "select-queue":
        select_queue_item(sys.argv[2] if len(sys.argv) > 2 else "Khruangbin")
    elif command == "check-visualizer-settings":
        check_visualizer_settings()
    elif command == "select-visualizer-mode":
        if len(sys.argv) < 3:
            raise SystemExit("select-visualizer-mode requires a text fragment")
        tap_text(sys.argv[2])
    elif command == "check-selection":
        check_selection()
    else:
        raise SystemExit(f"Unknown command: {command}")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"Android TV emulator QA failed: {error}", file=sys.stderr)
        raise
