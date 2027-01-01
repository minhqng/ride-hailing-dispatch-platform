#!/usr/bin/env python3
"""Lay the TỚI demo out on one niri screen, without scrolling the strip.

    TOI_Rider | the terminal running the demo (flow log) | TOI_Driver

Each emulator column is exactly as wide as the device at full height and the
terminal takes the rest. niri places new windows as columns of a strip wider
than the screen, so without this the devices open off-screen. Other windows
on the workspace move to the right of the three, out of view.

The emulator's side toolbar is a separate X11 window. xwayland-satellite
cannot keep it docked to its device: one toolbar floats over the screen centre
and the other can be drawn on top of the other device's display. Both are
unmapped; gestures on the device replace their Back/Home buttons.

    arrange-windows.py arrange --state FILE [--xdotool PATH]
    arrange-windows.py restore --state FILE

`arrange` prints a one-line summary; `restore` gives the middle window back
the width it had before the first `arrange`. Errors go to stderr, exit 1.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time

EMULATOR_TITLE = re.compile(r"^Android Emulator - (TOI_\w+):\d+$")
# toi-demo.sh sets this terminal title, so its window is found among several
# windows of a single-instance terminal (they share one pid).
TERMINAL_TITLE = "TỚI Demo"
MIDDLE_START_WIDTH = "400"  # narrow enough that all three columns are on screen
X_RESOURCE_MASK = 0x1FFFFF  # windows of one X client share the bits above it


class LayoutError(Exception):
    pass


def niri(*args: str) -> str:
    result = subprocess.run(["niri", "msg", *args], capture_output=True, text=True, timeout=10)
    if result.returncode != 0:
        raise LayoutError(f"niri msg {' '.join(args)}: {result.stderr.strip() or result.returncode}")
    return result.stdout


def action(*args: str) -> None:
    niri("action", *args)


def windows() -> dict[int, dict]:
    return {w["id"]: w for w in json.loads(niri("-j", "windows"))}


def focus(window: dict) -> None:
    action("focus-window", "--id", str(window["id"]))


def recency(window: dict) -> tuple[int, int]:
    stamp = window.get("focus_timestamp") or {}
    return stamp.get("secs", 0), stamp.get("nanos", 0)


def column(window: dict) -> int | None:
    pos = window["layout"].get("pos_in_scrolling_layout")
    return pos[0] if pos else None


def ancestor_pids() -> set[int]:
    pids, pid = set(), os.getpid()
    while pid > 1 and pid not in pids:
        pids.add(pid)
        try:
            with open(f"/proc/{pid}/stat", encoding="utf-8") as stat:
                pid = int(stat.read().rsplit(")", 1)[1].split()[1])
        except (OSError, ValueError, IndexError):
            break
    return pids


def pick_terminal(all_windows: dict[int, dict], skip: set[int]) -> dict | None:
    """The demo's terminal: the window titled by `toi-demo.sh start`, else the
    window this script runs in (a terminal, or an editor's terminal)."""
    own = ancestor_pids()

    def titled(w: dict) -> bool:
        return (w["title"] or "").startswith(TERMINAL_TITLE)

    candidates = [w for w in all_windows.values()
                  if w["id"] not in skip and (titled(w) or w["pid"] in own)]
    return max(candidates, key=lambda w: (titled(w), w["pid"] in own, recency(w)), default=None)


def make_alone(window_id: int) -> None:
    """Take the window out of a column it shares, so moving it moves only it."""
    current = windows()
    window = current[window_id]
    if window["is_floating"]:
        return
    shared = sum(not w["is_floating"] and w["workspace_id"] == window["workspace_id"]
                 and column(w) == column(window) for w in current.values())
    if shared > 1:
        action("consume-or-expel-window-left", "--id", str(window_id))


def hide_toolbars(xdotool: str | None) -> str:
    if not xdotool or not os.access(xdotool, os.X_OK):
        return "no xdotool, emulator toolbars left as they are"
    if not os.environ.get("DISPLAY"):
        return "no DISPLAY, emulator toolbars left as they are"

    def x(*args: str) -> str:
        return subprocess.run([xdotool, *args], capture_output=True, text=True, timeout=10).stdout

    names = {int(xid): x("getwindowname", xid).strip()
             for xid in x("search", "--onlyvisible", "--class", "^Emulator$").split()}
    demo_clients = {xid & ~X_RESOURCE_MASK for xid, name in names.items() if EMULATOR_TITLE.match(name)}
    toolbars = [xid for xid, name in names.items()
                if name == "Emulator" and xid & ~X_RESOURCE_MASK in demo_clients]
    for xid in toolbars:
        x("windowunmap", str(xid))
    return f"hid {len(toolbars)} emulator toolbar(s)" if toolbars else "emulator toolbars already hidden"


def device_aspect(avd: str) -> float:
    """Width / height of the AVD's screen, from its config.ini."""
    home = os.environ.get("ANDROID_AVD_HOME") or os.path.expanduser("~/.android/avd")
    lcd = {}
    with open(os.path.join(home, f"{avd}.avd", "config.ini"), encoding="utf-8") as config:
        for line in config:
            key, _, value = line.partition("=")
            if key.strip() in ("hw.lcd.width", "hw.lcd.height"):
                lcd[key.strip()] = int(value)
    return lcd["hw.lcd.width"] / lcd["hw.lcd.height"]


def workspace_reference(workspace_id: int) -> str:
    for ws in json.loads(niri("-j", "workspaces")):
        if ws["id"] == workspace_id:
            return ws.get("name") or str(ws["idx"])
    raise LayoutError(f"workspace {workspace_id} not found")


def load_state(state_path: str) -> dict:
    try:
        with open(state_path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def give_back_width(saved: dict) -> str:
    window = windows().get(saved.get("window_id"))
    if window is None or window["is_floating"]:
        return ""
    width = int(saved["width"])
    # A column that filled the screen goes back to a proportion, so it still
    # fills the screen if the output changes.
    change = "100%" if width >= 0.95 * int(saved["output_width"]) else str(width)
    action("set-window-width", "--id", str(window["id"]), change)
    return f"{window['app_id']} back to {change}"


def remember_width(state_path: str, window: dict, output_width: int) -> None:
    """Keep the width from before the first arrange; re-runs must not overwrite it.

    A different window that an earlier arrange shrank gets its width back first."""
    saved = load_state(state_path)
    if saved.get("window_id") == window["id"]:
        return
    if saved:
        give_back_width(saved)
    with open(state_path, "w", encoding="utf-8") as f:
        json.dump({"window_id": window["id"], "width": window["layout"]["window_size"][0],
                   "output_width": output_width}, f)


def arrange(args: argparse.Namespace) -> str:
    all_windows = windows()
    emulators = {}
    for w in all_windows.values():
        match = EMULATOR_TITLE.match(w["title"] or "")
        if match:
            emulators[match.group(1)] = w
    missing = [name for name in ("TOI_Rider", "TOI_Driver") if name not in emulators]
    if missing:
        raise LayoutError(f"no emulator window for {', '.join(missing)} (run toi-demo.sh start)")
    rider, driver = emulators["TOI_Rider"], emulators["TOI_Driver"]
    middle = pick_terminal(all_windows, {rider["id"], driver["id"]})
    toolbars = hide_toolbars(args.xdotool)

    output_width = json.loads(niri("-j", "focused-output"))["logical"]["width"]
    target = (middle or rider)["workspace_id"]
    reference = workspace_reference(target)
    for w in (rider, driver, middle):
        if w is None:
            continue
        if w["is_floating"]:
            action("move-window-to-tiling", "--id", str(w["id"]))
        if w["workspace_id"] != target:
            action("move-window-to-workspace", "--window-id", str(w["id"]), "--focus", "false", reference)
        make_alone(w["id"])
    if middle:
        remember_width(args.state, windows()[middle["id"]], output_width)

    # A window alone in its column is offered the full height, and right after
    # a width change niri reports the size it offered. Any change will do; an
    # unchanged width reports the emulator's current size instead, which right
    # after boot is its small natural size. The emulator answers about a second
    # later with the device fitted to its aspect ratio, so the column width is
    # computed from the offered height and the device's screen.
    widths = {}
    for name, w in (("TOI_Rider", rider), ("TOI_Driver", driver)):
        action("set-window-width", "--id", str(w["id"]), "+1")
        height = windows()[w["id"]]["layout"]["window_size"][1]
        widths[w["id"]] = int(height * device_aspect(name))
        action("set-window-width", "--id", str(w["id"]), str(widths[w["id"]]))

    focus(rider)
    action("move-column-to-index", "1")
    if middle is None:
        focus(driver)
        action("move-column-to-index", "2")
        return f"Rider {widths[rider['id']]} px · Driver {widths[driver['id']]} px; {toolbars}"
    focus(middle)
    action("move-column-to-index", "2")
    focus(driver)
    action("move-column-to-index", "3")

    # Shrink the middle column so all three are on screen, then let niri
    # stretch it over exactly the width left between the two devices.
    action("set-window-width", "--id", str(middle["id"]), MIDDLE_START_WIDTH)
    for w in (rider, driver, middle):
        focus(w)
    action("expand-column-to-available-width")

    # The stretch is applied on niri's next layout pass, not by the time the
    # action returns.
    middle_width, deadline = int(MIDDLE_START_WIDTH), time.monotonic() + 3
    while time.monotonic() < deadline:
        time.sleep(0.2)
        width = windows()[middle["id"]]["layout"]["window_size"][0]
        if width == middle_width and width > int(MIDDLE_START_WIDTH):
            break
        middle_width = width
    used = widths[rider["id"]] + middle_width + widths[driver["id"]]
    if used > output_width:
        raise LayoutError(f"the three columns need {used} px, the screen has only {output_width} px")
    return (f"Rider {widths[rider['id']]} px · {middle['app_id']} {middle_width} px"
            f" · Driver {widths[driver['id']]} px; {toolbars}")


def restore(args: argparse.Namespace) -> str:
    saved = load_state(args.state)
    if not saved:
        return ""
    os.remove(args.state)
    return give_back_width(saved)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=("arrange", "restore"))
    parser.add_argument("--state", required=True, help="where the pre-arrange width is kept")
    parser.add_argument("--xdotool", help="xdotool binary used to hide the emulator toolbars")
    args = parser.parse_args()
    try:
        print(arrange(args) if args.command == "arrange" else restore(args))
    except (LayoutError, OSError, subprocess.TimeoutExpired, KeyError, ValueError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
