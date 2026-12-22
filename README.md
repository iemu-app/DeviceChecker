# DeviceChecker

A factory-test style Android app for iDroid: Android 17 (LineageOS 24) running
as a guest inside the iOS app iDroid Emu. It checks what only a real iPhone or
iPad can show (camera, sensors, haptics, the GPU, hardware video, location,
everything iDroid hands to iOS) and ends in a report for the developer.

The person runs every check in order (**Run all**) or taps one to run it alone.
Checks that need the person show a prompt at the bottom of the screen (Yes, No,
Skip, or an action such as Start or Done). Back or **Stop** ends a running
check. Every result is kept across launches. **Report** writes Markdown and JSON
with the same data to `Download/DeviceChecker/report-YYYYMMDD-HHMMSS.{md,json}`
(visible in the iOS Files app under iDroid Emu → Download) and can share it,
copy it, or open a new issue. The screen is English or Traditional Chinese;
the report is always English.

It is an ordinary app: Java against the public SDK only, no AndroidX, no JNI,
no third-party code. Each runtime permission is requested when the check that
needs it starts, and a denied permission skips that check.

## Guided test

**Guided test** runs what a device test still needs a person for
(`guide/Guide.java`), one step after another, and goes on from the first step
without a result since the guided test began: hearing a tone under Control
Center, the media controls there, the swipe up to iOS over Android's cards,
haptics, cellular data and a while of everyday use. Everything a computer can
do and judge is not a step: `tools/device.py` does it in the Simulator or on a
device ([below](#with-nobody-at-it)).

**Copy results** copies one line per step, with the person's notes, as English
text. `Guide.ROUND` names the build the plan tests.

## With nobody at it

```sh
tools/device.py --device NAME [--app iDroidEmu.app] [--apk DeviceChecker.apk] [--checks boot,rotation]
```

runs DeviceChecker from a Mac with Xcode 27, in a booted Simulator or, over
Wi-Fi or USB, on an iPhone or iPad in Developer Mode. Each check has one home:

| Where | What |
|---|---|
| Simulator | Android's software and what iDroid does with it: web pages, shared files, light and dark, links, rotation, screen capture |
| Device | what only its hardware or iOS on it has: GPU, video hardware, sensors, real speed, five minutes suspended, a listener another computer reaches |
| Guided test | what takes a person's hands, ears or judgement, or hardware the test device lacks |

A new check goes to the first of these that can answer it. The tool runs the
checks of the place it is pointed at. It starts a test guest of its own through
`devicectl`, reaches Android over adb, runs the automatic checks, and does what
the interactive ones ask of the person: it turns the device, stays away in
another application, opens the page the app serves, scrolls the web page, looks
at the video and compares screenshots with where Android put things. `boot`,
`appearance` and `files_sync` are its own. Results, screenshots and iDroid's
console go to a folder; the exit status is 1 when anything failed. The checks
that sound (`--sound`) or change the clipboard, which iOS shares with the
owner's other devices (`--clipboard`), run only when asked for. iDroid Emu must
be new enough to know `ANDARIUM_ADB_KEY`, and development-signed for a device.

## Automation

For regression tests, adb starts a run and logcat reports it:

```sh
adb shell am start -n app.iemu.idroid.devicechecker/.MainActivity --es run auto [--ez clear true]
adb logcat -s DeviceChecker
```

`run` is a comma list of check ids (run in that order), `auto` or `all`;
`clear true` first resets every stored result. Prompts are answered Skip at
once, so a check that needs a person ends as SKIP ("Needs a person: skipped by
automation"), and permissions are never requested: a check whose permissions
are all missing is skipped. Grant them beforehand if needed, for example
`adb shell pm grant app.iemu.idroid.devicechecker android.permission.ACCESS_FINE_LOCATION`
(and `ACCESS_COARSE_LOCATION`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`).
`screen_capture` asks no one when the projection app op is allowed first,
`adb shell appops set app.iemu.idroid.devicechecker PROJECT_MEDIA allow`:
Android's consent screen then grants the capture without showing itself
(`adb shell appops reset app.iemu.idroid.devicechecker` undoes it).

With `--ez driven true` a computer plays the person instead: each prompt is
shown and logged as `PROMPT <id> <answers> <text>`, with the answers it takes
(`yes`, `no`, `again`, `skip`), and waits for

```sh
adb shell am start -n app.iemu.idroid.devicechecker/.MainActivity --es answer yes
```

or for the check to see what it waits for. `tools/device.py` does this.

`auto` runs the automatic checks, which need no person at all:
`system`, `cpu`, `memory`, `storage`, `gpu`, `ui`, `decode_h264`, `decode_hevc`,
`video_playback`, `encode_h264`, `codecs`, `aac`, `clearkey`, `location`,
`spell_checker`, `network`, `vpn_consent`. `ui` and `video_playback` need
DeviceChecker on screen; `location` needs a location permission; `network`
answers its optional "Run again" with Done; `vpn_consent` skips in tproxy mode; `spell_checker` fails while iDroid
Emu's host services do not answer. A check's kind is `Kind` in its constructor.
The check `now_playing_timeline` runs only when named: it is the player of
Andarium's `NowPlayingGuestTests` (a media session active with no playback
state for 2 s, buffering for 1 s, then playing, which takes pause, play, seek,
next and stop from the host and logs them as `CONTROL <name>`), and neither
`auto` nor `all` starts it. The interactive Now Playing check starts its
session the same way.
`all` also runs the interactive and manual checks up to their first prompt, so
it may vibrate, post a notification or set the clipboard before they end as
SKIP.

Log lines (tag `DeviceChecker`), also written for runs started on screen:

```text
START <id>
PROMPT <id> <yes,no,again,skip> <text>          (driven runs)
RESULT <id> <PASS|WARN|FAIL|SKIP|INFO> <duration_ms> <summary>
DONE pass=N warn=N fail=N skip=N report=/storage/emulated/0/Download/DeviceChecker/report-….md
```

An exception in a check is logged with its stack trace (`ERROR <id> threw`).
DONE comes only from adb runs, after the report is written as usual; it
counts that run's checks, INFO as pass. A stopped run logs `STOPPED` first.

## Building

In the platform build, `Android.bp` defines the module `DeviceChecker` (not
privileged, default certificate, installed on no partition). The iDroid
lineage build copies this repository in at its pinned commit and builds the
module as one of the release's seeds: the host places the APK, signed with
the release key, in `/data/app` before Android's first boot, where it is an
ordinary user app that can be uninstalled.

Outside Soong, `build-standalone.sh` builds the same APK from an Android source
tree's prebuilts and signs it with the tree's AOSP test key:

```sh
./build-standalone.sh ANDROID_ROOT OUTPUT_DIR    # writes OUTPUT_DIR/DeviceChecker.apk
```

It needs the tree's `prebuilts/sdk`, `prebuilts/jdk/jdk21`, `prebuilts/r8` and
`build/make/target/product/security`, writes nothing outside `OUTPUT_DIR`, and
targets the newest numbered SDK in `prebuilts/sdk` unless `TARGET_SDK` is set.
The code is Java 8 source so it can be compiled against `android.jar` alone.

## Adding a check

1. Write a subclass of `core.Check` in `src/app/iemu/idroid/devicechecker/checks/`:
   an id, a section, a title and a one-line description (string resources in
   `res/values` and `res/values-b+zh+Hant`), its `Kind` (automatic,
   interactive or manual), and `run()`, which returns a
   `core.Result` (status, summary, key metric, metrics, details). Everything in
   a result is English.
2. Add it to the list in `Checks.all()`, next to the other checks of its
   section.

`run()` runs on a worker thread. The `Reporter` it gets asks the person
(`ask`, `show`), shows a view over the list (`showStage`), runs code with the
activity (`onScreen`), requests permissions and starts activities. Blocking
calls throw `InterruptedException` when the person stops the run.

## Video samples

`assets/h264.mp4` and `assets/hevc.mp4` are 1280x720, 30 fps, 3 s: a flat
background (`#2D5FA0`) with a box (`#F2C14E`) moving along the top, so every
frame's center is the background, which decodes to Y=92 U=162 V=103. They were
made with ffmpeg 8.1:

```sh
SRC='color=c=0x2D5FA0:s=1280x720:r=30:d=3[bg];color=c=0xF2C14E:s=200x120:r=30:d=3[box];[bg][box]overlay=x=40+t*320:y=40:shortest=1,format=yuv420p'
ffmpeg -filter_complex "$SRC" -c:v libx264 -profile:v high -preset slow -crf 20 -g 30 -bf 2 \
  -color_primaries bt709 -color_trc bt709 -colorspace bt709 -color_range tv -movflags +faststart -an h264.mp4
ffmpeg -filter_complex "$SRC" -c:v libx265 -profile:v main -tag:v hvc1 -preset slow -crf 22 \
  -x265-params "keyint=30:log-level=error" \
  -color_primaries bt709 -color_trc bt709 -colorspace bt709 -color_range tv -movflags +faststart -an hevc.mp4
```

`assets/ck.mp4` is 60 frames of H.264 encrypted with CENC for ClearKey; its
key ID and key are in `ClearKeyCheck`, and its first frame's center is
Y=81 U=90 V=240.

## Not covered

- Background audio and Now Playing: not implemented; iOS suspends the guest
  while iDroid Emu is in the background (the background check reports how long).
- Camera2: the image has no camera HAL, so the camera checks use the capture
  intents; Camera2 is only listed.
- Vulkan beyond its feature flags: a Vulkan check would need JNI.
- OAuth sign-in through `ASWebAuthenticationSession`, push notifications,
  printing, text to speech, speech recognition, biometrics, Bluetooth,
  telephony and NFC: not part of the product, or not testable by an ordinary
  app without a server. A VPN is not part of it either: `vpn_consent` checks
  that Android's VPN consent is declined in host and null network mode. In
  tproxy mode (`ro.boot.kernarium.net_mode`) the consent screen asks, so the
  check prompts the person to tap Allow; under automation that prompt is
  answered with Skip and the check ends as "Needs a person" without opening
  the screen.
- Boot time from tapping Start to the home screen: only the host sees it; the
  report has the boot properties an app can read.
- Widevine: excluded from iDroid.
