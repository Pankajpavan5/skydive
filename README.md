# Skydive - Freefall on Android

An Android client for **Freefall**, the open-source voice-and-screen computer-use agent.
It speaks the same brain protocol (`v1`) as the macOS, Windows and Linux clients, and connects
to a Freefall brain over a WebSocket.

This is an early build: it can see the screen through Android's accessibility API, talk to a
brain, answer AX lookups and handle commands in dry-run mode. It cannot post input yet.

## What works today

- Connect to a brain at `ws://127.0.0.1:8765/v1/session` (editable), e.g. one started from the
  OpenCode environment on this device.
- `session.create` with this client's display and capabilities, `client.state`.
- Screen frames: `AccessibilityService.takeScreenshot` -> JPEG (long edge capped at 1280) ->
  binary media frame + `media.frame.meta`, about once a second.
- `ax.query` answered from the active window's UI tree (role, name, value, bounds), password
  fields and their subtrees never read.
- `computer.commands` acknowledged with planned events (dry-run: nothing is posted).
- `confirm.request` is always denied: there is no confirmation UI yet, so the safe default holds.
- Event log in the app: session info, task updates, labels, errors.

## What it is made of

```
app/src/main/java/ai/freefall/android/
  MainActivity.kt                       the command box: connect, ask, log
  net/WebSocket.kt                      small RFC 6455 client (ws://, text + binary)
  proto/Protocol.kt                     envelope, binary media frame, session clock
  session/Session.kt                    the v1 session: create, frames, commands, ax
  ax/FreefallAccessibilityService.kt     UI tree reading, screenshots
```

The wire contract is the brain's: JSON envelopes `{type, id?, session?, ts?, data}` over
WebSocket text frames, media as binary frames with a 13-byte header
`[kind][float64 ts][uint32 seq]` (big-endian).

## Requirements

- Android 11+ (`minSdk 31`), built and targeted for Android 15 (API 35).
- To build: JDK 21, `kotlinc`, `aapt2`, `d8`, `apksigner`, `zip` - all available in the Termux
  repository as `openjdk-21`, `kotlin`, `aapt2`, `d8`, `apksigner`.

## Build

```sh
tools/fetch-sdk.sh   # downloads android.jar (API 35) into .tools/ (no system install)
./build.sh           # -> build/freefall.apk (debug-signed, installable)
```

## Install

```sh
adb install -r build/freefall.apk
```

or copy the APK to the device and open it (allow installing from this source when asked).

Then open **Freefall** once:

1. **Accessibility settings** -> Freefall -> on. Without it the app cannot see the screen.
2. Enter the brain URL and press **Connect**.
3. Type a request and press **Send**.

If the brain runs on a computer instead, forward the port:

```sh
adb reverse tcp:8765 tcp:8765   # then the default ws://127.0.0.1:8765 works
```

## Run the WebSocket client without a phone

The same `net/WebSocket.kt` the app uses is plain JVM Kotlin, so it also runs
inside OpenCode (or any terminal with a JDK and `kotlinc`):

```sh
python3 tools/ws-echo-server.py 8790 &      # stdlib-only RFC 6455 echo server
./tools/run-ws-cli.sh ws://127.0.0.1:8790   # first run compiles, then caches the jar
# at the prompt:  text hello | bin 00ff10 | close   (bin takes hex)
```

`tools/run-ws-cli.sh` compiles `app/src/main/java/ai/freefall/android/net/WebSocket.kt`
together with `tools/WsCli.kt`, so the CLI exercises exactly the client the APK ships.

## Privacy

- No telemetry, no analytics, no crash reporting.
- Screen frames go only to the brain you connect to, which sends them to the model provider
  you chose there (the brain's own disclosure covers that).
- Password fields and everything under them are never read.

## Roadmap

- Acting: presses, text, scrolls, gestures (accessibility first).
- Shizuku as an optional power path (raw key input, shell capture).
- MediaProjection capture for a faster frame source; Private mode bound to one app.
- Overlay companion, confirmation pill, kill switch surfaces.
- Voice in and out.
- The brain running on the device itself.

## License

MIT.
