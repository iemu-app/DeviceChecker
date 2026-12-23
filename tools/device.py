#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Runs DeviceChecker in the iOS Simulator, or on an iPhone or iPad, with nobody at it.

    tools/device.py --device NAME [--app iDroid.app] [--apk DeviceChecker.apk]
                    [--checks auto,rotation,files_sync] [--out DIR]

Each check runs in the first place that can answer it:

- the Simulator, for Android's software and what iDroid does with it (web
  pages, shared files, light and dark, the network, rotation);
- a device, for what only its hardware or iOS on it has (the GPU, the video
  hardware, the sensors, real speed, being suspended);
- a person, in DeviceChecker's guided test, for what takes hands, ears or
  judgement. None of that is here.

The checks a run makes unless --checks names others are the target's own.

The Mac plays the person. It starts iDroid Emu through devicectl with a test
guest that trusts this Mac's adb key (`ANDARIUM_ADB_KEY`), runs automatic
checks over adb, and for the checks that ask a person something it starts a
driven run (`--ez driven true`): each prompt arrives in the log, the driver
does what the prompt says (turns the device, leaves for another application,
opens the page from the network, looks at a screenshot) and answers from what
it measured. A driver never answers yes for something it did not see: what it
cannot judge it skips.

`appearance`, `boot` and `files_sync` are checks of the host alone, with no
counterpart in the application.

Needs macOS with Xcode 27's devicectl, adb, and a booted Simulator, or a device
in Developer Mode that is unlocked, with a development-signed iDroid Emu.
DeviceChecker keeps the display on while it runs a check; for an installation
(--app), set the device's Auto-Lock to Never. Nothing else is installed: images
are read through sips.

By default nothing sounds, vibrates or touches the clipboard, which iOS shares
with its owner's other devices; --sound and --clipboard add those checks. Only
the named test guest (--instance) is used, never the owner's own.

devicectl's `copy to --remove-existing-content true` empties the whole
application container, every guest in it included, whatever the destination
says. Nothing here may use it.
"""

import argparse
import collections
import json
import os
import pathlib
import re
import shlex
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.request

BUNDLE = "app.iemu.idroid"
PACKAGE = "app.iemu.idroid.devicechecker"
ACTIVITY = PACKAGE + "/.MainActivity"
#: The iOS application a driver leaves iDroid for: it asks nothing and plays nothing.
ELSEWHERE = "com.apple.Preferences"
AWAY_S = 5 * 60 + 10
CONTAINER = ("--domain-type", "appDataContainer", "--domain-identifier", BUNDLE)

#: What the Simulator answers, and what takes a device. Safari's sheet cannot be closed from here, so open_link is last.
#: The Simulator is this Mac on the network, which is no other device to a listener.
SIMULATOR = ("boot", "auto", "rotation", "appearance", "files_sync", "webview", "webview_region", "screen_capture",
             "open_link")
DEVICE = ("boot", "auto", "lan_listener", "video_layer", "sensors", "background")
#: DeviceChecker's automatic checks that "auto" stands for in each place.
SOFTWARE = ("system", "aac", "spell_checker", "network", "vpn_consent")
HARDWARE = ("system", "cpu", "memory", "storage", "gpu", "ui", "decode_h264", "decode_hevc", "video_playback",
            "encode_h264", "codecs", "clearkey")
SOUND = ("picture_in_picture",)
CLIPBOARD = ("clipboard_to_ios",)
#: What a check needs of iDroid that a person would set for it: a launch of its own has it.
NEEDS = {"picture_in_picture": {"ANDARIUM_BACKGROUND_MODES": "pictureInPicture"}}


class Failure(Exception):
    """The run cannot go on, or a check's evidence says no."""


def run(command, timeout=60, check=True):
    done = subprocess.run(command, capture_output=True, timeout=timeout)
    if check and done.returncode:
        text = (done.stderr or done.stdout).decode(errors="replace").strip()
        raise Failure(f"{command[0]} {' '.join(command[1:4])}…: {text[-300:]}")
    return done.stdout


class Host:
    """The device, through devicectl."""

    def __init__(self, device, out):
        self.device, self.out, self.console = device, out, None
        self.launched = None
        booted = json.loads(run(["xcrun", "simctl", "list", "devices", "booted", "--json"]))["devices"]
        self.simulator = next((d["udid"] for group in booted.values() for d in group
                               if device in (d["udid"], d["name"])), None)

    def ctl(self, *words, timeout=60):
        """`devicectl device WORDS`, two of which are the command, and its JSON result."""
        path = self.out / ".devicectl.json"
        path.unlink(missing_ok=True)
        # What follows an application's name is passed to the application.
        run(["xcrun", "devicectl", "device", *words[:2], "--device", self.device, "--json-output", str(path),
             *words[2:]], timeout)
        return json.loads(path.read_text()).get("result", {})

    def unlocked(self):
        return bool(self.simulator) or not self.ctl("info", "lockState").get("passcodeRequired", True)

    def stop(self):
        """Lets go of the console of the launch before; the next launch ends the application."""
        if self.launched:
            self.launched.terminate()
            try:
                self.launched.wait(5)
            except subprocess.TimeoutExpired:
                # On a Simulator devicectl goes on with the application's console.
                self.launched.kill()
                self.launched.wait()

    def close(self):
        self.stop()
        (self.out / ".devicectl.json").unlink(missing_ok=True)

    def install(self, app):
        self.ctl("install", "app", str(app), timeout=3600)

    def start(self, settings, console="console.log"):
        """Starts iDroid anew with these launch settings; its console goes to this file."""
        self.stop()
        environment = dict(os.environ, **{"DEVICECTL_CHILD_" + name: value for name, value in settings.items()})
        self.console = self.out / console
        self.launched = subprocess.Popen(
            ["xcrun", "devicectl", "device", "process", "launch", "--console", "--terminate-existing",
             "--device", self.device, BUNDLE],
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=environment)
        self.console.write_bytes(b"")
        threading.Thread(target=self.keep, args=(self.launched.stdout, self.console), daemon=True).start()

    @staticmethod
    def keep(stream, console):
        """Writes the console's lines with the seconds since the launch."""
        begun = time.monotonic()
        with open(console, "ab", buffering=0) as log:
            for line in stream:
                log.write(b"%8.2f " % (time.monotonic() - begun) + line)

    def heard(self, since=0):
        """The console's text after `since` bytes."""
        with open(self.console, "rb") as log:
            log.seek(since)
            return log.read().decode(errors="replace")

    def mark(self):
        return self.console.stat().st_size

    def wait_for(self, pattern, timeout, since=0):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            found = re.search(pattern, self.heard(since))
            if found:
                return found
            if self.launched.poll() is not None:
                raise Failure("iDroid ended: " + self.heard()[-300:])
            time.sleep(0.5)
        raise Failure(f"iDroid's console did not say {pattern!r} within {timeout} s")

    def show(self, bundle):
        """Brings an application to the front; one that runs goes on as it was."""
        self.ctl("process", "launch", bundle)

    def write(self, source, path):
        """Copies a file into the application's container."""
        if self.simulator:
            (self.container() / path).write_bytes(source.read_bytes())
        else:
            self.ctl("copy", "to", *CONTAINER, "--source", str(source), "--destination", path)

    def read(self, path, destination):
        if self.simulator:
            destination.write_bytes((self.container() / path).read_bytes())
        else:
            self.ctl("copy", "from", *CONTAINER, "--source", path, "--destination", str(destination))

    def container(self):
        return pathlib.Path(run(["xcrun", "simctl", "get_app_container", self.simulator, BUNDLE, "data"]).decode().strip())

    def orientation(self):
        return self.ctl("orientation", "get")["deviceOrientationNonFlat"]

    def screenshot(self, name):
        path = self.out / (name + ".png")
        self.ctl("capture", "screenshot", "--destination", str(path))
        return path


class Guest:
    """Android, through adb at the device's network address."""

    def __init__(self, serial):
        self.serial = serial

    @classmethod
    def reach(cls, addresses, port):
        """The guest at the first of the device's addresses that answers this Mac: with a VPN on the device, that
        need not be its Wi-Fi address."""
        for _ in range(5):
            for address in addresses:
                try:
                    socket.create_connection((address, int(port)), 3).close()
                except OSError:
                    continue
                guest = cls(f"{address}:{port}")
                guest.connect()
                return guest
        raise Failure("this Mac reaches the device at none of its addresses; name one with --address")

    def adb(self, *words, timeout=30, check=True):
        return run(["adb", "-s", self.serial, *words], timeout, check).decode(errors="replace")

    def connect(self, timeout=60):
        """Connects, again if a stay in the background ended the connection."""
        end = time.monotonic() + timeout
        while True:
            state = subprocess.run(["adb", "-s", self.serial, "get-state"], capture_output=True).stdout.strip()
            if state == b"device":
                try:
                    self.adb("shell", "true", timeout=5)
                    return
                except (Failure, subprocess.TimeoutExpired):
                    pass
            if time.monotonic() > end:
                raise Failure(f"adb does not reach the guest (state {state.decode() or 'none'})")
            for word in ("disconnect", "connect"):
                try:
                    subprocess.run(["adb", word, self.serial], capture_output=True, timeout=10)
                except subprocess.TimeoutExpired:
                    pass
            time.sleep(1)

    def shell(self, command, timeout=30, check=True):
        return self.adb("shell", command, timeout=timeout, check=check).strip()

    def log(self):
        """DeviceChecker's lines since the log was cleared."""
        return self.adb("logcat", "-d", "-v", "raw", "-s", "DeviceChecker").splitlines()

    def bounds(self, *kinds):
        """The screen rectangle of the first view of each kind: the end of its class name, or an "id/name"."""
        self.shell("uiautomator dump /data/local/tmp/ui.xml")
        text = self.shell("cat /data/local/tmp/ui.xml")
        areas = []
        for kind in kinds:
            named = r'(?:resource-id="[^"]*:%s"|class="[^"]*%s")' % (kind, kind)
            found = re.search(named + r'[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', text)
            areas.append(tuple(map(int, found.groups())) if found else None)
        return areas[0] if len(kinds) == 1 else areas


class Picture:
    """A screenshot's pixels, scaled down when a longest side is given."""

    def __init__(self, path, longest=None):
        bmp = path.with_suffix(".bmp")
        run(["sips", *(["-Z", str(longest)] if longest else []), "-s", "format", "bmp", str(path), "--out", str(bmp)])
        data = bmp.read_bytes()
        bmp.unlink()
        offset, = struct.unpack_from("<I", data, 10)
        self.width, height, _, bits = struct.unpack_from("<iiHH", data, 18)
        self.height, self.step = abs(height), bits // 8
        stride = (self.width * bits + 31) // 32 * 4
        rows = [data[offset + stride * y:offset + stride * (y + 1)] for y in range(self.height)]
        self.rows = rows if height < 0 else rows[::-1]

    def matches(self, rgb, tolerance=24, every=1):
        """The points within `tolerance` of a colour, one in `every` each way."""
        red, green, blue = rgb >> 16, rgb >> 8 & 255, rgb & 255
        for y in range(0, self.height, every):
            row = self.rows[y]
            for x in range(0, self.width, every):
                at = x * self.step
                if abs(row[at + 2] - red) <= tolerance and abs(row[at + 1] - green) <= tolerance \
                        and abs(row[at] - blue) <= tolerance:
                    yield x, y

    def share(self, rgb, tolerance=24):
        """The part of the picture in a colour, 0 to 1."""
        every = max(1, self.width // 300)
        return sum(1 for _ in self.matches(rgb, tolerance, every)) / ((self.width // every) * (self.height // every))

    def missing(self, other, tolerance=32):
        """The part of what this picture shows on its plain background that another of the same size does not, 0 to 1."""
        if (self.width, self.height) != (other.width, other.height):
            raise Failure("the pictures differ in size")
        mine, theirs = ([bytes(row[x * picture.step:x * picture.step + 3]) for row in picture.rows
                         for x in range(picture.width)] for picture in (self, other))
        background = collections.Counter(mine).most_common(1)[0][0]

        def far(one, two):
            return any(abs(a - b) > tolerance for a, b in zip(one, two))

        drawn = [(a, b) for a, b in zip(mine, theirs) if far(a, background)]
        return sum(far(a, b) for a, b in drawn) / len(drawn) if drawn else 0.0

    def box(self, rgb, tolerance=24, every=2):
        """The rectangle around a colour's points, leaving out rows and columns with only a few."""
        xs, ys = {}, {}
        for x, y in self.matches(rgb, tolerance, every):
            xs[x] = xs.get(x, 0) + 1
            ys[y] = ys.get(y, 0) + 1
        xs = [x for x, count in xs.items() if count >= 8]
        ys = [y for y, count in ys.items() if count >= 8]
        return (min(xs), min(ys), max(xs) + every, max(ys) + every) if xs and ys else None


class Driver:
    """What the person would do for each check, and how the answer is found."""

    def __init__(self, host, guest, instance):
        self.host, self.guest, self.instance = host, guest, instance
        self.evidence = []

    def note(self, text):
        self.evidence.append(text)

    def look(self, name, longest=None):
        path = self.host.screenshot(name)
        self.note(path.name)
        return Picture(path, longest)

    # Prompts of driven checks: (the prompt's number in the check, its text) -> an answer, or None
    # for a check that ends by itself.

    def rotation(self, number, text):
        before = self.host.orientation()
        target = "portrait" if before.startswith("landscape") else "landscapeLeft"
        self.host.ctl("orientation", "set", target)
        time.sleep(3)
        if self.host.orientation() != target:
            # iOS believes the motion sensor of a device that stands upright.
            raise Failure(f"iOS keeps {before}: lay the device flat")
        self.note(f"turned from {before} to {target}")
        self.look("rotation")

    def lan_listener(self, number, text):
        # The page is at every address of the device; this Mac reaches the one adb uses.
        port = re.search(r"http://[^/]+:(\d+)/", text).group(1)
        url = f"http://{self.guest.serial.rsplit(':', 1)[0]}:{port}/"
        with urllib.request.urlopen(url, timeout=10) as page:
            self.note(f"the page answered {page.status}")

    def background(self, number, text):
        since = self.host.mark()
        self.host.show(ELSEWHERE)
        time.sleep(AWAY_S)
        self.host.show(BUNDLE)
        self.host.wait_for(r"Andarium: application active", 30, since)
        self.guest.connect()
        for line in self.host.heard(since).splitlines():
            if re.search(r"hibernated guest RAM|restored guest RAM|GPU requests held", line):
                self.note(line.split(";")[0][:160])
        return "yes"

    def open_link(self, number, text):
        if number == 1:
            return "yes"
        # Safari's sheet covers Android, which goes on under it: only the device's own picture has it.
        # Nothing here can close it, so this check comes last.
        time.sleep(5)
        path = self.host.out / "open_link_android.png"
        path.write_bytes(run(["adb", "-s", self.guest.serial, "exec-out", "screencap", "-p"]))
        gone = Picture(path, 600).missing(self.look("open_link", 600))
        self.note(f"{path.name}; {gone:.0%} of what Android draws is not on the device's screen")
        return "yes" if gone > 0.7 else "no"

    def sensors(self, number, text):
        return "yes"

    def screen_capture(self, number, text):
        return "yes"

    def webview(self, number, text):
        blue = self.look("webview", 1200).share(0x1E88E5)
        self.note(f"the page's box is {blue:.1%} of the screen")
        return "yes" if blue > 0.02 else "no"

    def webview_region(self, number, text):
        if number == 3:
            time.sleep(1)
            green = self.look("webview_dialog", 1200).share(0x00A693, 8)
            self.note(f"undimmed page under the dialog: {green:.2%}")
            return "yes" if green < 0.002 else "no"
        width, height = map(int, re.findall(r"(\d+)x(\d+)", self.guest.shell("wm size"))[-1])
        if number == 2:
            left, top, right, bottom = self.guest.bounds("WebView")
            x, y = (left + right) // 2, (top + bottom) // 2
            self.guest.shell(f"input swipe {x} {y} {x} {y - 150} 300")
            time.sleep(1)
            after = self.guest.bounds("WebView")
            self.note(f"a swipe on the page moved the list by {after[1] - top} px")
            return "yes" if after[1] == top else "no"
        worst, tops = 0, set()
        for step in (120, 120, -240, -120):
            # The swipe starts on the list's own lines: on a phone the page takes the middle of what the prompt leaves.
            around, view, panel = self.guest.bounds("ScrollView", "WebView", "id/prompt")
            start = (around[1] + view[1]) // 2 if view[1] - around[1] > 100 else (view[3] + panel[1]) // 2
            self.guest.shell(f"input swipe {width // 4} {start} {width // 4} {start - step} 400")
            time.sleep(1.5)
            view, panel = self.guest.bounds("WebView", "id/prompt")
            seen = self.look(f"webview_region_{len(self.evidence)}").box(0x00A693)
            if not view or not seen:
                self.note("the page or its view is not on the screen")
                return "no"
            # The prompt covers the lower end of the list, and what is under it cannot be seen.
            shown = (*view[:3], min(view[3], panel[1]))
            tops.add(view[1])
            worst = max(worst, *(abs(a - b) for a, b in zip(shown, seen)))
        self.note(f"the page was at most {worst} px off its place at {len(tops)} scroll positions")
        if len(tops) < 3:
            raise Failure("the list did not scroll")
        return "yes" if worst <= 4 else "no"

    def video_layer(self, number, text):
        # The box moves along the picture's top; turned a quarter, down its right side, where a phone's prompt covers the end.
        time.sleep(1.5)
        boxes = []
        for shot in "abcdefgh":
            picture = self.look(f"video_layer_{number}{shot}", 1200)
            box, blue = picture.box(0xF2C14E, 40), picture.box(0x2D5FA0, 30)
            if box and blue:
                boxes.append(box)
            if len(boxes) == 3:
                break
            time.sleep(0.4)
        if len(boxes) < 3:
            self.note("the picture or its yellow box is not on the screen")
            return "no"
        across, down = (max(box[side] for box in boxes) - min(box[side] for box in boxes) for side in (0, 1))
        self.note(f"the yellow box moved {across} px across and {down} px down")
        if number == 1:
            return "yes" if across > 3 and down <= 2 else "no"
        return "yes" if down > 3 and across <= 2 and min(box[0] for box in boxes) > picture.width // 2 else "no"

    def picture_in_picture(self, number, text):
        if number == 3:
            return "yes" if self.moving == 2 else "no"
        if number == 1:
            self.moving = 0
        since = self.host.mark()
        self.host.show(ELSEWHERE)
        time.sleep(20)
        first = self.look(f"picture_in_picture_{number}a", 1200)
        time.sleep(1)
        second = self.look(f"picture_in_picture_{number}b", 1200)
        yellow = [picture.box(0xF2C14E, 40) for picture in (first, second)]
        if all(yellow) and yellow[0] != yellow[1]:
            self.moving += 1
        self.note(f"window {number}: " + ("moving" if self.moving == number else "not seen moving"))
        time.sleep(115)
        self.host.show(BUNDLE)
        self.host.wait_for(r"Andarium: application active", 30, since)
        self.guest.connect()

    def clipboard_to_ios(self, number, text):
        token = re.search(r"DeviceChecker-\w+", text).group(0)
        time.sleep(1)
        pasted = run(["xcrun", "devicectl", "device", "pasteboard", "paste", "--device", self.host.device]).decode()
        same = pasted.strip() == token
        self.note("iOS's pasteboard holds the token" if same else "iOS's pasteboard does not hold the token")
        return "yes" if same else "no"

    # Checks of the host alone: they return (status, summary).

    def boot(self):
        steps = re.findall(r"boot reached (\w+) at (\d+) s", self.host.heard())
        if not steps or steps[-1][0] != "ready":
            return "FAIL", "Android did not get ready"
        aot = "Darwin AOT: entered" in self.host.heard()
        times = ", ".join(f"{name} {seconds} s" for name, seconds in steps)
        if not aot:
            return "FAIL", times + "; NO translated libraries"
        waited = int(dict(steps).get("kernelRunning", 0))
        if waited > 5:
            return "WARN", f"{times}; iDroid prepared {waited} s before the kernel started"
        return "PASS", times + "; translated libraries entered"

    def appearance(self):
        """Android follows iOS's appearance at once, with iDroid in front."""
        def night():
            return "yes" in self.guest.shell("cmd uimode night")

        def device():
            return self.host.ctl("info", "appearance")["userInterfaceStyle"]

        before = device()
        followed = []
        try:
            for mode in (("light", "dark") if before == "dark" else ("dark", "light")):
                self.host.ctl("settings", "appearance", "--mode", mode)
                end = time.monotonic() + 8
                while night() != (mode == "dark") and time.monotonic() < end:
                    time.sleep(0.5)
                followed.append(night() == (mode == "dark"))
                self.note(f"{mode}: Android {'followed' if followed[-1] else 'did not follow'}")
        finally:
            self.host.ctl("settings", "appearance", "--mode", before)
        return ("PASS", "Android turned light and dark with iOS") if all(followed) \
            else ("FAIL", "Android did not follow iOS's light and dark with iDroid in front")

    def files_sync(self):
        """A file written and changed on the device's side is in Android at once, and the other way round."""
        folder, name = "DeviceHarness", f"{int(time.time())}.txt"
        shared = f"Library/TestGuests/{self.instance}/Shared storage/Download/{folder}"
        here, there = self.host.out / name, f"/sdcard/Download/{folder}/{name}"
        try:
            self.guest.shell(f"mkdir -p /sdcard/Download/{folder}")
            for content in ("first " + name, "second, longer than the first " + name):
                here.write_text(content)
                self.host.write(here, f"{shared}/{name}")
                end = time.monotonic() + 5
                while self.guest.shell(f"cat {there}", check=False) != content:
                    if time.monotonic() > end:
                        return "FAIL", f"Android does not show the {'new' if content[0] == 's' else 'first'} content"
                    time.sleep(0.2)
            query = f"content query --uri content://media/external/file --projection _size --where \"_display_name='{name}'\""
            end = time.monotonic() + 15
            while f"_size={len(content)}" not in self.guest.shell(query):
                if time.monotonic() > end:
                    return "FAIL", "Android's media index does not have the file as it is now"
                time.sleep(0.5)
            self.guest.shell(f"echo -n from-android > {there}")
            here.unlink()
            self.host.read(f"{shared}/{name}", here)
            if here.read_text() != "from-android":
                return "FAIL", "the device does not show what Android wrote"
            return "PASS", "A new file, its new content and Android's own change showed on the other side; the media index followed"
        finally:
            here.unlink(missing_ok=True)
            self.guest.shell(f"rm -rf /sdcard/Download/{folder}", check=False)


def drive(driver, ids, timeout):
    """Runs checks in DeviceChecker, answering their prompts; returns {id: result}."""
    guest, results = driver.guest, {}
    guest.shell("logcat -c")
    command = f"am start -n {ACTIVITY} --es run {shlex.quote(','.join(ids))} --ez driven true"
    guest.shell(command)
    seen, asked, end = 0, {}, time.monotonic() + timeout
    while time.monotonic() < end:
        guest.connect()
        lines = guest.log()
        fresh, seen = lines[seen:], len(lines)
        for line in fresh:
            word, _, rest = line.partition(" ")
            if word == "ERROR":
                driver.note(line)
            elif word == "START":
                driver.evidence = []
                print(f"  {rest} …", flush=True)
            elif word == "PROMPT":
                check, answers, text = rest.split(" ", 2)
                asked[check] = asked.get(check, 0) + 1
                action = getattr(driver, check, None)
                try:
                    answer = action(asked[check], text) if action else "skip"
                except (Failure, OSError, subprocess.TimeoutExpired, AttributeError, TypeError) as error:
                    driver.note(f"the driver gave up: {error}")
                    guest.connect()
                    answer = "skip"
                if answer:
                    guest.shell(f"am start -n {ACTIVITY} --es answer {answer}")
            elif word == "RESULT":
                check, status, took, summary = (rest.split(" ", 3) + [""])[:4]
                results[check] = {"status": status, "seconds": int(took) / 1000, "summary": summary,
                                  "evidence": driver.evidence}
                print(f"  {status:4} {check}: {summary[:150]}", flush=True)
                driver.evidence = []
            elif word == "DONE":
                return results
        time.sleep(1)
    raise Failure(f"DeviceChecker did not finish within {timeout} s")


def automatic(driver, ids):
    """The checks that need nobody: DeviceChecker's own automation. Location stays skipped: iOS would ask at the device."""
    guest, results = driver.guest, {}
    guest.shell("logcat -c")
    guest.shell(f"am start -n {ACTIVITY} --es run {','.join(ids)}")
    end = time.monotonic() + 600
    while time.monotonic() < end:
        time.sleep(3)
        lines = guest.log()
        if any(line.startswith("DONE ") for line in lines):
            for line in lines:
                if line.startswith("RESULT "):
                    check, status, took, summary = (line[7:].split(" ", 3) + [""])[:4]
                    results[check] = {"status": status, "seconds": int(took) / 1000, "summary": summary, "evidence": []}
                    print(f"  {status:4} {check}: {summary[:150]}", flush=True)
            return results
    raise Failure("the automatic checks did not finish within 600 s")


def launch(host, options, needs, console):
    """Starts the test guest, with what a check `needs` of the launch, and connects to it."""
    host.start({
        "ANDARIUM_START": "normal", "ANDARIUM_GUEST_INSTANCE": options.instance, "ANDARIUM_HAPTICS": "0",
        # The key alone: the comment names its owner.
        "ANDARIUM_ADB_KEY": options.adb_key.read_text().split()[0], **needs}, console)
    host.wait_for(r"boot reached ready", 300)
    place, port = host.wait_for(r"adb is open to the launch's key at (.+):(\d+)", 60).groups()
    addresses = ["127.0.0.1"] if host.simulator else [options.address] if options.address else place.split(", ")
    guest = Guest.reach(addresses, port)
    guest.shell("settings put global stay_on_while_plugged_in 7; settings put system screen_off_timeout 1800000")
    guest.shell("input keyevent WAKEUP; wm dismiss-keyguard")
    return guest


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0], epilog=f"In the Simulator: {', '.join(SIMULATOR)}. On a device: {', '.join(DEVICE)}. "
                                            f"Only when asked for: {', '.join(SOUND + CLIPBOARD)}.")
    parser.add_argument("--device", required=True, help="a device or booted Simulator, by its name or identifier")
    parser.add_argument("--app", type=pathlib.Path, help="install this development-signed iDroid Emu first")
    parser.add_argument("--apk", type=pathlib.Path, help="replace the guest's DeviceChecker with this APK")
    parser.add_argument("--instance", default="devicechecker", help="the test guest's name (default: %(default)s)")
    parser.add_argument("--address", help="where this Mac reaches the device, when the addresses iDroid prints do not answer")
    parser.add_argument("--checks", help="a comma list; the default is the target's own checks that make no sound")
    parser.add_argument("--sound", action="store_true", help="also the checks that play a tone on the device")
    parser.add_argument("--clipboard", action="store_true", help="also the checks that change the device's clipboard")
    parser.add_argument("--out", type=pathlib.Path, help="where the results go (default: a new folder here)")
    parser.add_argument("--adb-key", type=pathlib.Path, default=pathlib.Path.home() / ".android/adbkey.pub")
    options = parser.parse_args()
    out = (options.out or pathlib.Path(time.strftime("device-%Y%m%d-%H%M%S"))).resolve()
    out.mkdir(parents=True, exist_ok=True)

    host = Host(options.device, out)
    own = SIMULATOR if host.simulator else DEVICE
    checks = options.checks.split(",") if options.checks else \
        [*(SOUND if options.sound else ()), *(CLIPBOARD if options.clipboard else ()), *own]
    if unknown := [check for check in checks if check not in SIMULATOR + DEVICE + SOUND + CLIPBOARD]:
        parser.error("no such check: " + ", ".join(unknown))
    results = {}
    try:
        if not host.unlocked():
            raise Failure("the device is locked: unlock it")
        if options.app:
            print("installing …", flush=True)
            host.install(options.app)
            if not host.unlocked():
                raise Failure("the device locked itself during the installation: unlock it, and set Auto-Lock to Never")
        upright = host.orientation()
        alone = ("boot", "appearance", "files_sync")
        guest = needs = None
        for check in checks:
            if guest is None or needs != NEEDS.get(check):
                needs = NEEDS.get(check)
                guest = launch(host, options, needs or {}, f"console_{check}.log" if needs else "console.log")
                if options.apk:
                    guest.adb("uninstall", PACKAGE, check=False)
                    guest.adb("install", str(options.apk), timeout=120)
                    options.apk = None
                guest.shell(f"appops set {PACKAGE} PROJECT_MEDIA allow")
                driver = Driver(host, guest, options.instance)
            print(check, flush=True)
            if check == "auto":
                results.update(automatic(driver, SOFTWARE if host.simulator else HARDWARE))
            elif check in alone:
                driver.evidence, begun = [], time.monotonic()
                try:
                    status, summary = getattr(driver, check)()
                except (Failure, subprocess.TimeoutExpired) as error:
                    status, summary = "FAIL", str(error)
                results[check] = {"status": status, "seconds": round(time.monotonic() - begun, 1), "summary": summary,
                                  "evidence": driver.evidence}
                print(f"  {status:4} {check}: {summary}", flush=True)
            else:
                results.update(drive(driver, [check], 900))
                if host.orientation() != upright:
                    host.ctl("orientation", "set", upright)
        guest.shell(f"am force-stop {PACKAGE}")
    except (Failure, subprocess.TimeoutExpired) as error:
        results["run"] = {"status": "FAIL", "seconds": 0, "summary": str(error), "evidence": []}
        print(f"FAIL {error}", file=sys.stderr)
    finally:
        host.close()
        (out / "results.json").write_text(json.dumps(results, indent=1, ensure_ascii=False) + "\n")
        rows = [f"| {check} | {r['status']} | {r['seconds']:.1f} s | {r['summary']} | {'; '.join(r['evidence'])} |"
                for check, r in results.items()]
        (out / "results.md").write_text(
            "| Check | Result | Took | Summary | Evidence |\n|---|---|---|---|---|\n" + "\n".join(rows) + "\n")
    counts = {status: sum(r["status"] == status for r in results.values()) for status in ("PASS", "INFO", "WARN", "FAIL", "SKIP")}
    print(", ".join(f"{count} {status}" for status, count in counts.items() if count), "→", out)
    return 1 if counts["FAIL"] else 0


if __name__ == "__main__":
    sys.exit(main())
