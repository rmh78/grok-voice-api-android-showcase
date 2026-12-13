# Grok Voice Agent API — Android Showcase

A small Android app that talks to the **[Grok Voice Agent API](https://docs.x.ai/docs/guides/voice/agent)**
over a plain WebSocket. No speech-to-text or text-to-speech library is involved: the app sends
base64 PCM16 audio and plays back the PCM audio the server streams.

The client uses model `grok-voice-3.0` and voice `liora`. The realtime socket is
`wss://api.x.ai/v1/realtime?model=grok-voice-3.0`.

## Key features

- **Hands-free Auto-Turn.** The session sets `turn_detection` to `server_vad`, so the server decides
  when the user starts and stops speaking. There is no push-to-talk: the microphone opens as soon as
  the session is updated and stays open.
- **Barge-in.** On `input_audio_buffer.speech_started` the app flushes the queued playback, so Grok
  stops talking the moment the user speaks.
- **Capture effects.** `AcousticEchoCanceler`, `NoiseSuppressor` and `AutomaticGainControl` are
  attached to the `AudioRecord` session when the device supports them. Missing or failing effects are
  logged and skipped; capture keeps running.
- **Live transcript.** Both sides are shown in the Voice Inspector: what Grok heard the user say
  (input transcription with `grok-transcribe`) and Grok's reply transcript.
- **One-time greeting.** After `session.updated`, the client asks for a single short German greeting
  that mentions screen switching and screen analysis. It is sent once per connection.
- **Session lifecycle.** `onStop` disconnects the session, except during a configuration change, where
  the `ViewModel` keeps the socket alive. The app answers server `ping` events with `pong`, holds and
  releases audio focus around capture and playback, pauses capture on a transient focus loss and
  resumes it on `AUDIOFOCUS_GAIN`, and stops audio for good when focus is lost permanently.
- **Mic watchdog.** A capture that stops delivering data is actively recovered instead of only logged:
  a blocked `read` is unblocked after 750 ms and a stream of digital zeros raises a clear hint after
  2 s, so a notification, a call, or an emulator without a host mic is visible and recoverable.
- **Dark Studio Split UI.** An adaptive layout in the current Studio dark theme: a vertical split
  (app stage on top, Voice Inspector below) for compact portrait windows under 600 dp wide, a
  side-by-side split everywhere else, including landscape phones and tablets. The Voice Inspector keeps
  its controls pinned above the transcript scroll and shows an 18-bar input level meter, the session
  status with a short session badge, a live microphone chip (`Mic: Active`, `Muted`, `Silent`,
  `Silenced`, `Suspended`, `Focus lost`, `Error`, and a subtle `Off` when disconnected) with a short
  hint for the states where the user can act, and the last tool Grok called. The four demo screens
  (Home, Favorites, Settings, Music) are restyled for this layout.

## Use cases

The session declares custom tools, so the model can act on the UI instead of only talking:

| Tool | What it does |
| --- | --- |
| `navigate_to_screen` | Navigates to `home`, `favorites`, `settings` or `music`. |
| `goto_item` | Scrolls the Favorites list to an item and expands it (index 1–20). |
| `analyze_ui_with_ui_tree` | Dumps the accessibility tree of the app stage and returns it as JSON. |
| `web_search` | Built-in server tool. |

Try:

```
Navigate to the "home" screen.
```

```
Navigate to the "favorites" screen.
```

```
Goto item 5.
```

```
Analyze the screen.
```

Screen analysis runs through `UiTreeDumpService` (accessibility service) and `UiTreeDumpJob`: the app
dumps the tree rooted at the `nav_host` content description and answers the tool call with a JSON list
of labelled, interactive elements and their screen bounds. `MainActivity.handleToolCall` also has a
branch for a `analyze_ui_with_screenshot` call that captures the current view and sends it to
`VisionApiClient`, but the session does not advertise that tool, so the model only sees
`analyze_ui_with_ui_tree`.

## Demo Video

https://github.com/user-attachments/assets/2b04e8b2-741a-4d42-92be-8fd016355cdc

https://github.com/user-attachments/assets/0b63de3d-aa86-498b-8cd5-dd6bca516b18

## App Screenshots

Both portraits show the compact vertical split: the app stage on top, the Voice Inspector below.

| Analyze Screen Command                   | Navigation Command                       |
|------------------------------------------|------------------------------------------|
| <img src="screenshot1.png" width="300"/> | <img src="screenshot2.png" width="300"/> |

**Adaptive tablet / wide-screen split.** At 600 dp and wider the same screen lays the stage and the
Voice Inspector out side by side, so the stage keeps its full height and the inspector stays readable
without scrolling the stage.

<img src="screenshot3.png" width="640" alt="Adaptive tablet split: Home stage beside the Voice Inspector"/>

## Platform

| Setting | Value | Source |
| --- | --- | --- |
| `minSdk` | 24 | `app/build.gradle.kts` |
| `targetSdk` | 36 | `app/build.gradle.kts` |
| `compileSdk` | 37 (minor API level 1) | `app/build.gradle.kts` |
| Android Gradle Plugin | 9.5.3 | `gradle/libs.versions.toml` |
| Kotlin | 2.5.0 | `gradle/libs.versions.toml` |
| Gradle | 9.9.3 | `gradle/wrapper/gradle-wrapper.properties` |
| Java / JVM target | 11 | `app/build.gradle.kts` |

The activity calls `enableEdgeToEdge()`, and the screen applies safe-drawing, display-cutout and
system-bar insets, so it draws correctly behind the system bars on Android 15 and later.

The app contains no native code. The only ELF binaries in the APK are the `.so` files shipped by the
AndroidX libraries, and they are 16 KB page-size aligned, so the app runs on 16 KB page-size devices
and emulator images.

## Installation & Usage

1. Add your API key as `XAI_API_KEY` in `local.properties`. See [Credentials](#credentials).
2. Open the project in Android Studio and run the app on a device or emulator. Grant the microphone
   permission when asked.
3. When the dialog appears, enable the `UiTreeDumpService` accessibility service. Screen analysis
   needs it; the rest of the app works without it.
4. Tap **Connect** in the Voice Inspector. The session configures itself and Grok greets you once.
5. Speak. The microphone is already open, and the server decides when your turn ends. The level meter
   and both transcript cards update live.
6. Tap **Mute** to stop sending audio and **Unmute** to resume. Tap **Disconnect** to end the session.

### Android emulator microphone tips

The emulator microphone is flaky; see [issue #1](https://github.com/rmh78/grok-voice-api-android-showcase/issues/1).

- Route the host microphone into the emulator with the emulator console:

  ```
  adb emu avd hostmicon
  ```

  Use `adb emu avd hostmicoff` to send silence instead.
- If the input level drops to zero right after you start, wait for the emulated audio service to
  finish tearing down the previous stream before connecting again:

  ```
  adb logcat | grep android.hardware.audio.service
  ```

  Start when you see `threadLoop: entering standby`.

The Voice Inspector mic chip and the `mic.*` NDJSON lines show *why* the microphone is quiet:
`Mic: Silent` with `mic.silent` means the host mic delivers digital zeros (`adb emu avd hostmicoff`),
`Mic: Silenced` with `mic.silenced` means the OS muted our capture session, and a `mic.stall` or
`mic.read_error` line means `AudioRecord.read` stopped returning data. A `mic.read_error` no longer
ends capture on its own: the app replaces the `AudioRecord` behind `mic.restart` lines (backoff
`150`/`400`/`1000` ms) and only gives up — `Mic: Error`, mic button back to **Unmute** — once those
three attempts are exhausted.

A `read` that never returns is recovered too: after 750 ms without progress the stall watchdog stops the
wedged `AudioRecord` itself (TinyALSA and the emulator's `virtio-snd` block indefinitely), which unblocks
the read and reuses the same `mic.restart` ladder with `reason:stall`. Digital zeros are surfaced rather
than hidden: once a capture has delivered strictly zero PCM for 2 s the chip turns `Mic: Silent` and shows
*check the host/emulator mic*, and the first non-zero frame clears it again. Quiet but non-zero room audio
never counts as silence.

Audio focus is recovered as well. `AUDIOFOCUS_LOSS_TRANSIENT` pauses capture, keeps the focus request and
shows `Mic: Suspended`; `AUDIOFOCUS_GAIN` reopens the microphone automatically. Muting or disconnecting
during the pause cancels that resume, so a later gain never switches the mic back on by itself. A permanent
`AUDIOFOCUS_LOSS` stops capture and playback, abandons the request and leaves the mic button on **Unmute**.
`AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` arrives as `effect:none` because the app does not duck its own audio.

A microphone that never starts is reported for what it is: `Microphone permission is missing` only
when `RECORD_AUDIO` was denied (`SecurityException`), `Microphone could not be initialized` when
`getMinBufferSize` returns an error code, the format is unsupported, or the record stays
uninitialised, and `Microphone failed to start` when a built record refuses to enter
`RECORDSTATE_RECORDING`. Those failures are logged as `mic.open` with `started:false` and the
`AudioRecord` is released, so a retry starts from a clean state.

## Debug session logging

Debug builds write a per-session NDJSON log through `DebugVoiceSessionLogger`; release builds get
`NoOpVoiceSessionLogger`, so nothing is written unless `BuildConfig.DEBUG` is true.

- **Location:** `filesDir/voice-logs/<sessionId>.ndjson`, that is
  `/data/data/com.example.voiceapitest/files/voice-logs/`.
- **Session id:** eight lowercase hex characters, for example `a3f9c2d1`. The same id is appended to
  the status line and error message in the Voice Inspector (`· session a3f9c2d1`).
- **Format:** one JSON object per line with `t` (milliseconds since session start), `ts` (epoch
  milliseconds) and `kind`.
- **Kinds:** `start`, `ws.connecting`, `ws.open`, `token.ok`, `client`, `server`, `audio.in`,
  `audio.out.first`, `audio.out`, `play.stop`, `ws.close`, `stop` and `error`.
- **Microphone diagnostics:** `mic.open` (sample rate, channel/encoding, buffer sizes, audio source,
  audio session id, `AudioRecord` state/recording state, capture-effect availability and attachment),
  `mic.close` (reason, chunks, bytes, duration), `mic.read_error` (return code and consecutive count),
  `mic.restart` (attempt, max_attempts, delay_ms, `reason` `read_error`/`stall`, code, outcome),
  `mic.stall` (no chunk for more than 750 ms, repeated at most every 2 s; `recovery:stop_source` marks
  the tick that actually stopped the wedged record), `mic.silent` (digital-zero PCM for 2 s, plus the
  `silent:false` line when audio resumes) and `mic.silenced` (API 29+
  `AudioRecordingCallback.isClientSilenced` transitions for our session).
- **Capture restarts:** a `read <= 0` while capture is expected open emits `mic.read_error` and then
  one `mic.restart` line per attempt with `outcome` `scheduled`, followed by `succeeded`, `failed`,
  `exhausted` or `aborted`. The backoff is `150`, `400`, then `1000` ms for at most three
  consecutive attempts; a healthy chunk resets the counter, and a successful attempt logs a fresh
  `mic.open` line with `reopened:true` and the new audio session id. `aborted` means a
  `stopCapture()`/`disconnect()` won the race during the backoff, and `exhausted` ends capture with
  `mic.close` (`reason:read_error`), a `Mic: Error` chip and the mic button back on **Unmute**. A
  stalled `read` that the watchdog had to unblock takes the same ladder with `reason:stall`.
- **Audio focus:** `focus.change` logs every request result (`granted`/`denied`), every
  `OnAudioFocusChangeListener` callback (`AUDIOFOCUS_LOSS`, `AUDIOFOCUS_LOSS_TRANSIENT`,
  `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`, `AUDIOFOCUS_GAIN`) with the `effect` it caused
  (`stop_audio`, `suspend` or `none`) and abandonment. A transient loss keeps the focus request so the
  following gain can resume capture; only a permanent loss abandons it.
- **Audio summaries:** `audio.in` aggregates 2-second windows (chunks, bytes, `rms_max`, `rms_avg`,
  `zero_chunks`, `non_zero_chunks`, `max_read_gap_ms`, `silenced`).
  `audio.out` summarises each reply (deltas, bytes, `audio_ms`, `wall_ms`, `max_gap_ms`, `underruns`).
- **Redaction:** bearer tokens, `xai-` keys and raw base64 audio never reach the file; secret-looking
  keys are replaced with `[redacted]`.
- **Flushing:** lines are buffered and flushed every 1 second or every 200 lines, and on session end.
  A single line longer than 16,000 characters is dropped.

Pull a session after the run:

```
adb shell run-as com.example.voiceapitest ls files/voice-logs
adb exec-out run-as com.example.voiceapitest cat files/voice-logs/<sessionId>.ndjson > session.ndjson
```

## Build and test

Build the debug APK, run the unit tests, and run lint.

```
./gradlew assembleDebug testDebugUnitTest lint
```

Run the Compose UI tests on a connected device or emulator. The tests stay on the device and do not
read `XAI_API_KEY`.

```
./gradlew connectedDebugAndroidTest
```

That run also includes `MicHealthTest`, which drives the real `AudioStreamManager`, `AudioRecord` and
`AudioTrack` with no API key and no network: 20 rapid stop/start capture cycles, then full-duplex
capture while PCM playback bursts run. On macOS prefer an **Android API 37.2 arm64-v8a** AVD
(`system-images;android-37.2;google_apis_ps16k;arm64-v8a`) for emulator audio stability. The older
API 36 images on this Mac hit the `virtio-snd` capture bugs (Google issues 355605688 and 397895866),
so run the audio tests on 37.2.

```
sdkmanager "system-images;android-37.2;google_apis_ps16k;arm64-v8a"
avdmanager create avd -n voice37 -k "system-images;android-37.2;google_apis_ps16k;arm64-v8a" -d pixel_6
emulator -avd voice37 &
adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 1; done'
./gradlew connectedDebugAndroidTest
```

The test grants `RECORD_AUDIO` through `GrantPermissionRule`, so a fresh AVD needs no manual setup.

## Credentials

A debug build reads `XAI_API_KEY` from `local.properties`. If that property is missing or blank, the
build falls back to the `XAI_API_KEY` environment variable. If both are unset, the field is empty: the
app shows a status message and never opens the socket. Create a key in the
[xAI console](https://console.x.ai/).

A release build always leaves `XAI_API_KEY` empty. Mint a short-lived token on your backend and pass
it to `BearerTokenProvider`. The backend calls `POST https://api.x.ai/v1/realtime/client_secrets`
with the long-lived key as `Authorization: Bearer` and sets `expires_after.seconds` in the body. The
voice socket then sends the `value` field of that response as `Authorization: Bearer`.

`VisionApiClient` calls `/v1/chat/completions` with model `grok-4` and the debug `XAI_API_KEY`. A
Realtime ephemeral token does not work there, so a release app should proxy vision calls through its
backend.

The accessibility service `UiTreeDumpService` can also be enabled from adb:

```
adb shell settings put secure enabled_accessibility_services com.example.voiceapitest/.UiTreeDumpService
adb shell settings put secure accessibility_enabled 1
```

## License

This project is licensed under the [MIT License](LICENSE).
