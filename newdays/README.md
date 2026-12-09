# Newdays build of RustDesk (Android)

This repository is a standalone (non-fork) copy of [rustdesk/rustdesk](https://github.com/rustdesk/rustdesk),
imported at the pinned release tag in `newdays/config/upstream.env`, plus a small set of changes for an
unattended Android build. It is **based on RustDesk**, licensed AGPL-3.0 (see `LICENCE`); source for every build is
this repository at the matching tag. It is not endorsed by or affiliated with the RustDesk project.

Spec: Phase 5 of the Newdays fleet project (kept outside this repo). Modifications are listed in
`newdays/MODIFICATIONS.md` and deviations from the spec in `newdays/DEVIATIONS.md`.

## How the build works

* Upstream's workflows are moved to `.github/workflows-upstream/` and never run. Ours is
  `.github/workflows/newdays-android.yml`.
* Branding and server settings are applied at build time by `newdays/apply-config.sh`, so upstream merges do not
  conflict on them. The script fails if any edit target is missing or any server value is empty.
* **The server is locked in every build** (no runtime toggle): ID/rendezvous server, relay and key are baked as the
  built-in defaults and also put in `OVERWRITE_SETTINGS`. The lock comes from read precedence (the client reads that
  map before any stored option), and saving those keys is refused. `api-server` is locked empty and
  `allow-remote-config-modification` to `N`. The "ID/Relay Server" settings entry, the QR-scan import and
  `rustdesk://config/` deep links are disabled via `BUILTIN_SETTINGS`. A peer ID like `ID@host?key=K` or `ID@public`
  is reduced to `ID` on our server (`src/client.rs`; defence in depth, as the device no longer connects out).
  Changing the server means a new build.
* **Android is one screen: the Share screen.** No tab bar and no Settings, Connect or Chat tab (owner decision,
  2026-12-06). `conn-type=incoming` in `HARD_SETTINGS` makes the device incoming-only: the Connect tab is not built
  and `src/client.rs` refuses every outgoing session (remote, file transfer, port forward; by ID, `ID@host`, direct IP
  or `host:port`) before it connects. Incoming sessions are unchanged. `home_page.dart` adds only the Share screen on
  Android and builds no tab bar for a single page; the chat button on a connected client's card (it opened the Chat
  tab) is hidden. A chat message from the operator still shows upstream's floating chat button, which opens a chat
  window. No option can be changed on the device (language and theme follow the system; start on boot, floating
  window, keep screen on and the rest stay at their defaults). The Share screen's menu (approve mode, passwords)
  stays, and the screen ends with the licence notice "Based on RustDesk (AGPL-3.0)" with a link to this repository,
  which the removed About section used to cover. The settings-page patches below (hidden server, proxy, Deploy and QR
  entries) stay as defence in depth. This is the **dev** flavor; the **pos** flavor (below) replaces the Share screen
  with the Newdays Support screen.
* **No login, no proxy.** `disable-account=Y` in `HARD_SETTINGS` hides every account/login entry (the Account
  section, the end-of-connection note switch, the session "Note" item, the Address book and Accessible devices tabs).
  `hide-proxy-settings=Y` in `BUILTIN_SETTINGS` hides "Socks5/Http(s) Proxy", and `set_socks` in `src/ui_interface.rs`
  always stores "no proxy", whatever it is passed. `proxy-url` is deliberately not locked: its presence in
  `OVERWRITE_SETTINGS`, even empty, would force every connection through a proxy. "Use WebSocket" stays.
* **No API, no update check.** `register-device=N` turns the API off (no heartbeat, sysinfo, strategy sync, login
  or deploy; the Deploy tile is hidden). `enable-check-update=N` stops the start-up check to `api.rustdesk.com`. The
  device still registers with the rendezvous server and gets an ID. The unit job checks all of this in the dry-run
  tree; `apply-config.sh` self-checks in every build.
* **Known residual gaps** (none lets the app change the server): NAT probing and WebRTC ICE contact public STUN
  servers (Cloudflare, Google and others, `libs/hbb_common/src/webrtc.rs`): automatic traffic, but not to
  `rustdesk.com` and carrying no settings. Closed by the single screen and incoming-only mode: `ID@otherhost`, direct
  IP and `host:port` entries (the device cannot connect out at all), and the browser links of outgoing sessions (the
  session message-box links and the Wayland keyboard prompt's `github.com/rustdesk` issue link). The `rustdesk.com`
  links ("powered by", About, privacy policy) were only on the Settings page, and the update banner needs the update
  check, which is off.
* **Server settings are not in the source.** They are GitHub Actions **secrets** (not variables: a variable is printed
  in the step header before any mask can apply, and the logs are public): `NEWDAYS_RENDEZVOUS_HOST`,
  `NEWDAYS_RELAY_HOST`, `NEWDAYS_RS_PUB_KEY`. Only the apply-config step receives them.
  `newdays/config/server.env.example` shows the shape with placeholders; for a local dry run copy it to
  `newdays/config/server.env` (git-ignored), `set -a; . newdays/config/server.env; set +a`, run
  `newdays/apply-config.sh`, then revert the generated edits (`git checkout -- <the touched files>` and
  `git -C libs/hbb_common checkout -- .`, delete `flutter/flutter_launcher_icons-newdays.yaml`; stage your own work
  first).
* Dev builds are signed in CI with the dev keystore from the secrets `DEV_KEYSTORE_B64`, `DEV_KEYSTORE_PASSWORD`,
  `DEV_KEY_ALIAS`, `DEV_KEY_PASSWORD`. Release signing keys never go to GitHub.
* **Downloads are encrypted.** Artifacts of a public repo are downloadable by any signed-in GitHub user and the APK
  contains the server address, so the workflow uploads only `*.apk.enc` (AES-256-CBC, PBKDF2) and a `SHA256SUMS` of
  the encrypted file, using the secret `ARTIFACT_PASSPHRASE`. Release assets follow the same rule (wave 5.6, "Releasing" below).
* Pull requests only run the `unit` job (tests and an `apply-config.sh` dry run with placeholder values); they use no
  secrets. The dev APKs are built on `workflow_dispatch`; the release build runs on tags `v*` ("Releasing" below).
* **Environment `dev-build`** (job `environment: dev-build`). The job works with repository-level secrets too;
  environment secrets override repository secrets with the same name. Referencing an environment that does not exist
  makes GitHub create it (without protection rules) on the first run. Owner click-path: repo Settings > Environments >
  New environment `dev-build` > Deployment branches and tags > Selected branches and tags > add branch `main` and tag
  pattern `v*` > add the 8 secrets above under Environment secrets, then delete the repository-level copies. Once the environment is restricted to `main` and `v*`, a `workflow_dispatch` from any other
  branch is rejected. `ARTIFACT_PASSPHRASE` must be at least 32 characters.

## Two flavors: dev and pos (wave 5.2)

One `librustdesk.so`, one package id (`ca.newdays.fleet.remote`), one dev key, two APKs per build:

* **dev** (`newdays-remote-DEV-...apk`): today's behaviour, the stock Share screen described above, plus (wave 5.9)
  a "Report an issue" link under the licence notice that opens the report screen (handed to the test harness). For
  the workbench.
* **pos** (`newdays-remote-POS-...apk`): **Newdays Support**, the app merchants see. Launcher icon "Newdays Support";
  one screen (logo, "Need help? Tell us what is wrong.", a "Report an issue" button (wave 5.9, below),
  and the AGPL line); no ID, password, start/stop or toggles. **Zero prompts**: no anti-scam warning, no folder picker,
  no notification-permission request, no MediaProjection consent, no accessibility or overlay settings screen, no
  accept dialog, no stop control, no boot toast. It starts by itself on boot, after an update and when the app opens,
  and shows one silent minimal notification ("Newdays Support", channel importance MIN). No floating window, no audio,
  no accessibility service, no mediaProjection/microphone service type (the pos manifest overlay
  `flutter/android/app/src/pos/AndroidManifest.xml` removes them). Options are locked at service start:
  `approve-mode=password`, `verification-method=use-permanent-password`, file transfer off, clipboard on, audio off,
  direct IP off, keyboard (remote input) on. **Fail closed**: the locks are read back before the server starts;
  if any does not hold, the server is not started and the service stops. Screen capture and input use the SUNMI
  grant (wave 5.5, below); without it they are `none`, and pos never falls back to the MediaProjection consent or the
  accessibility settings. The service is sticky (Android restarts it after a
  low-memory kill) and also restarts on boot, after an update and when the app opens.
* **Chat in pos**: upstream's chat window lives in the Flutter UI, which is not running while the merchant is in the
  POS app, so pos shows its own small chat window (`ca.newdays.remote.chat.ChatOverlay`, a system overlay in the
  Newdays colours) when the supporter sends a message. It needs the "display over other apps" permission, which the
  SUNMI profile grants (wave 5.4); without it the message is dropped silently, never a prompt. The window takes key
  focus only while the merchant types; after a send, X, BACK, hiding the keyboard, losing focus or 25 s without a
  keystroke or tap, keys and the barcode scanner go back to the POS.
* Every pos behaviour is reached through a `// NEWDAYS` hook in an upstream file, applied by `apply-config.sh`:
  mostly one inserted line, some upstream lines replaced in place by a guarded version (listed in
  `newdays/MODIFICATIONS.md`), and one marked block (the Gradle flavors). Kotlin hooks check
  `BuildConfig.NEWDAYS_POS`, Dart checks `isNewdaysPos` (true with `--flavor pos` or `--dart-define=NEWDAYS_POS=true`;
  CI passes both). The code itself lives in new files: `flutter/android/app/src/main/kotlin/ca/newdays/remote/`,
  `flutter/android/app/src/pos/`, `flutter/lib/newdays/`, `src/newdays.rs`. Prompt-by-prompt map (P1-P11):
  `newdays/MODIFICATIONS.md`.
* **The password in pos** (since wave 5.3): pos generates its own permanent password at the first service start and
  hands it only to the updater (or, on dev, the test harness) through the ControlProvider (below). There is still no
  password screen. **To test pos:** install dev, read the password with the harness, then install pos over it (same
  package and key: the stored password stays).
* Branding: `newdays/config/branding.env` (app name, colours; the Dart and Kotlin colours are checked against it).
  The logo (`flutter/assets/newdays_logo.svg`, the website footer logo with the wordmark outlined to paths, Plus
  Jakarta Sans, SIL OFL 1.1) and the launcher icon (`newdays/gen_icons.py`) are placeholders: replace the files, keep
  the names; keep the logo free of `<text>` (the test fails otherwise). `*svg` is git-ignored upstream: add a new
  logo with `git add -f`.
* Tests: `flutter/test/newdays/` (Support screen, logo asset, colours), `flutter/test/newdays_pos/` (run with the pos
  dart-define), `flutter/android/app/src/test/` (JUnit: chat state, pos policy incl. the fail-closed decision, event
  parsing, and since wave 5.5 the capture/input policy, the capture and input lifecycles, the frame check, the
  pointer and key mapping; since wave 5.3 the password generator, the rotation state machine, the sealed password
  store, the provider's argument and caller checks, plus `cargo test` of `newdays/auth`; since wave 5.9 the report text golden vectors, the pending-reports store, the hand-off
  bridge, the sender and the retry triggers; since wave 5.4 the mouse router, the overlay model, its session
  lifecycle and show-taps, and the overlay choice); since wave 5.9 also `flutter/test/newdays/report_screen_test.dart`. **On every PR** the unit job runs these, the dry run (twice: the second run must change
  nothing) and the
  merged manifests of both flavors (`newdays/check_manifest.py`: pos has LAUNCHER and no accessibility service,
  InputService, floating window, RECORD_AUDIO or mediaProjection type; dev keeps the stock declarations). **PRs build
  no APK** (that needs the secrets): the built APKs' manifests are checked again with aapt2 on `workflow_dispatch`
  and tags only.

## Capture and input with the SUNMI grant (wave 5.5)

Both flavors. The SUNMI DMP profile's Remote Control super permission grants our package `CAPTURE_VIDEO_OUTPUT` and
`INJECT_EVENTS` (declared in `flutter/android/app/src/pos/` and `src/dev/AndroidManifest.xml`; both are
signature|privileged, so on any other device they stay denied). `ca.newdays.remote.CapabilityPolicy` (pure, JUnit)
picks the path per session:

| | granted | not granted (or the mirror/injection failed) |
|---|---|---|
| capture, pos | `mirror` | `none` (never the MediaProjection consent) |
| capture, dev | `mirror` | `media_projection` (upstream, unchanged) |
| input, pos | `inject` | `none` (pos has no accessibility service) |
| input, dev | `inject` | `accessibility` when upstream's InputService is on, else `none` |

* **Capture** (`ca.newdays.remote.capture`): `MirrorCapture` creates a virtual display with
  `AUTO_MIRROR | PUBLIC` (one constant, `CapabilityPolicy.MIRROR_FLAGS`; **no** `VIRTUAL_DISPLAY_FLAG_SECURE`, so
  `FLAG_SECURE` windows such as a payment screen stay black: provisional until the owner answers spec open question 7)
  into an `ImageReader`, and hands every frame to `FFI.onVideoFrameUpdate`, the same call upstream's MediaProjection
  reader uses. No consent, no MediaProjection. It starts when the first session is authorized (upstream's
  `startCapture`), pauses when the last one ends (`stopCapture`, from Rust's `stop_capture`: the display loses its
  surface) and is freed 30 s later; a reconnect within 30 s resumes it and re-sends the newest frame, so a still
  screen shows at once. Rotation and half-scale changes restart it at the new size (upstream's
  `updateScreenInfo`). pos always captures at the real screen size (no half scale), so the supporter's
  coordinates are screen pixels. First-frame check: no non-black frame within 3 s makes dev fall back to MediaProjection; pos
  keeps the mirror (a dark or off screen is not a failure, and pos has nothing to fall back to).
* **Input** (`ca.newdays.remote.input`): `InjectInputSink` maps upstream's pointer and key events (same masks and
  behaviour as upstream's accessibility `InputService`: left click/drag = touch, right click = long press, back,
  middle click = HOME / held = RECENTS, wheel = short swipe, touch-controller pans (since wave 5.4 the right and
  middle buttons are the overlay tools instead and never reach the sink, below); keys and text through
  `KeyCharacterMap`) to real `MotionEvent`/`KeyEvent`s injected untargeted (hidden `InputManager.injectInputEvent`,
  through reflection; `Instrumentation` injects targeted at our own app since Android 13) on one background thread
  (queued in order; a run of drag moves collapses to the newest, so a fast drag does not lag). A
  self-test (a hover outside every window) runs first; a refusal (no permission, the injection method unreachable, or
  the self-test event not taken) switches the session to the fallback; a touch or key up the system does not take is
  tried once more (a touch is then cancelled), so nothing stays pressed.
  Keys go through an allowlist (typing, editing, navigation, BACK/HOME/recents, F1-F12, modifiers, volume): power,
  sleep, assistant, settings, telephony and every other key are never injected. A finger or key still down when a
  session ends (any session) is released. Differences from upstream: `newdays/DEVIATIONS.md`.
* Logcat shows the choice: `adb logcat -s NewdaysCapture NewdaysInput` prints `captureMode=...` and `inputMode=...`.
* Hooks (all in `MainService.kt`, applied by `apply-config.sh`, asserted by the unit job): a marked helper method
  `newdaysStartCapture()`, the first line of `startCapture(inVoiceCall)`, `stopCapture()` and after
  `super.onDestroy()`, a line in the `stop_capture` branch of `rustSetByName` (all sessions ended), a
  `newdays_remove_connection` branch in its `when` (one session ended), and the three `InputService.ctx?.on...`
  calls of `rustPointerInput`/`rustKeyEventInput`, which now run only when `NewdaysInput` did not inject.
* Upstream 1.5.4 syncs `enable-keyboard` with the accessibility `InputService` (`FFI.setInputServiceOpen` in
  `MainService.kt` after `FFI.startServer` and in `InputService.kt` `notifyInputState`), which switches the keyboard
  permission of every live session and, since 1.5.4, all Android input with it. pos skips both calls (replaced lines
  `pos-keep-keyboard`, `pos-keep-keyboard-input`, asserted by the unit job): it has no `InputService` and
  `enable-keyboard` is locked to `Y`. dev keeps upstream's behaviour (injected input there needs `enable-keyboard=Y`,
  i.e. the accessibility service on).

## Report an issue (wave 5.9)

Both flavors (spec PHASE5 s14.4; the contract is PHASE4 s6.5). pos: the Support screen's button; dev: a "Report an
issue" link under the licence notice on the Share screen. The screen has one text field (hint "What is wrong? A few
words are enough.", counter `n / 1000`), Send and Cancel. **Nothing else is collected**: no screenshot, no device
data shown, no prompt. After Send it shows "Sent" or "Saved, will send when online" (never an error code).

* The text rules are Kotlin only (`ca.newdays.remote.report.ReportText`, PHASE3 Appendix A, its golden vectors run
  verbatim in JUnit with the table's SHA-256 pinned); Dart asks it over the `ca.newdays.remote/report` channel for
  every edit (counter, refused edits past 1000 units or 50 lines, Send enabled).
* Send writes the report to `files/newdays_pending_reports.json` **first** (atomic write; a corrupt file is moved to
  `.bad`; at most 20, oldest dropped; `allowBackup=false`), then hands it to the issue provider: authority
  `ca.newdays.fleet.updater.issues` (pos) or the test harness `ca.newdays.fleet.remote.harness.issues` (dev), only if
  the provider's package is the expected one and it is signed with the pinned certificate
  (`BuildConfig.OWN_CERT_SHA256`, from `NEWDAYS_OWN_CERT_SHA256` at apply-config time; empty = every hand-off fails
  closed and reports stay saved). `queued`/`sent` removes it from the file and polls `getIssueStatus` for up to
  10 s ("Sent" when it turns `sent`); `rejected`/`bad_argument` drops it ("Saved", logged by reportId only);
  anything else (not installed, wrong package or signer, exception, `busy`, `outbox_full`, apiVersion < 1, or an
  answer outside the contract) keeps it. "Saved" is never shown for a report that is stored nowhere: if neither the
  file nor the in-memory copy holds it and it was not handed off, or the channel call fails, the form stays with the
  text and Send enabled. A file that cannot be read right now is left alone and read again next time (only a file
  that does not parse goes to `.bad`). Raw input over 100 000 UTF-16 units is refused as too long without cleaning.
* Pending reports are retried oldest first at service start, every 15 min while the service runs (a
  ScheduledExecutorService in the process), when the Support screen opens or comes back to the front, and when the
  report screen opens (dev); one retry at a time. A run stops when the updater is unreachable (bridge-level
  failure) and goes on past a report the updater answered outside the contract.
* Logs (`adb logcat -s NewdaysReport`) show reportId, outcome and exception class names, never the text.
* **Test harness** (`newdays/harness`, dev only): a small app with a fake issue provider. Modes: queued then sent
  after 3 s, sent, queued, rejected, bad_argument, busy, outbox_full, apiVersion 0, throw. Built and signed with the
  dev key by `workflow_dispatch` (`newdays-remote-HARNESS-...apk.enc` in the artifact); locally
  `flutter/android/gradlew -p newdays/harness :app:assembleDebug` after `flutter build apk --config-only`.
  It needs the same signing key as the app (signature permission `ca.newdays.fleet.permission.SUBMIT_ISSUE`).
* Hooks (applied by `apply-config.sh`, asserted by the unit job): `MainService` start and destroy (retry timer),
  `MainActivity.configureFlutterEngine` (channel), the flavors block (`ISSUE_AUTHORITY`, `ISSUE_PACKAGE`,
  `OWN_CERT_SHA256`), dev Share screen import and link.

## Device password and the updater interface (wave 5.3)

Both flavors (spec PHASE5 s4.3-s4.5; the updater's side is PHASE4 s6.1-s6.4).

* **Password**: 20 characters of `[A-Za-z0-9]` from `SecureRandom`, generated at the first service start
  (`ca.newdays.remote.control.PasswordGenerator`), stored in `files/newdays_control.json` with every password sealed by
  AES-256-GCM under a non-exportable Android Keystore key (`KeystoreSecretBox`; the associated data binds each value to
  its role and rotationId; atomic write; `allowBackup=false`), then set as RustDesk's permanent password through JNI
  (`NewdaysNative.setPermanentPassword` -> the same core call as the Share screen; RustDesk keeps only a salted hash).
  At every service start, and before `getPassword`/`getStatus` answer, the core is set again only if its hash differs (so on **dev** a password typed on the Share
  screen is replaced by ours at the next service start). If the Keystore key is lost (app data cleared) or the file is
  unusable, it is moved to `.bad` and a new password is generated at the next start; the updater reports it.
* **Rotation without lockout**: `prepareRotation` stores a pending password (not active); `commitRotation` makes it
  active and keeps the previous one accepted; `finishRotation` ends that, at the latest **24 h after the commit**.
  Rust keeps only the previous password's salted hash (h1, as RustDesk stores its own), checked with the stock
  `verify_h1`. The check at login: `src/server/connection.rs` `validate_password` (hook `rotation-grace`) asks
  `src/newdays.rs`, whose rule is `newdays/auth` (std only, `cargo test` in CI; `src/newdays.rs` includes the same file
  with `#[path]`, so the root `Cargo.toml`/`Cargo.lock` are unchanged). The app installs the previous password again
  at each service start (the Rust state is per process).
* **ControlProvider** (`ca.newdays.fleet.remote.control`, `ca.newdays.remote.control.ControlProvider`, exported behind
  the signature permission `ca.newdays.fleet.permission.REMOTE_CONTROL`, declared in both flavor manifests). Methods
  `getStatus`, `ensureRunning`, `getPassword`, `prepareRotation`, `commitRotation`, `finishRotation`, `abortRotation`;
  every reply has `apiVersion` 1 and `ok`, else `error`; answers within 5 s (`busy` otherwise). Every call checks
  the caller first: the permission, its package (`ca.newdays.fleet.updater`; dev also `ca.newdays.fleet.remote.harness`,
  `BuildConfig.CONTROL_ALLOW_HARNESS`), `checkSignatures` and the pinned certificate (`BuildConfig.OWN_CERT_SHA256`,
  empty = every caller refused); a refused caller gets a `SecurityException`. Error codes and edge cases:
  `newdays/DEVIATIONS.md` (wave 5.3).
* `getStatus`: `sessions` = authorized incoming connections (Rust `AUTHED_CONNS`); `serverRunning` = MainService runs
  and, in pos, the forced options held; `captureMode`/`inputMode` = the path in use during a session, otherwise the path
  the next session would take; `overlay` = the overlay window in use during a session, else the one the next session
  would get (wave 5.4, below).
* `ensureRunning` starts MainService like boot does (pos: no prompt) and waits up to 4 s; a refused background start is
  `start_not_allowed`.
* Logs (`adb logcat -s NewdaysControl`) show method, rotationId, outcome and exception class names, never a password.
* **Harness** (`newdays/harness`, dev only) now also has a control client: a rotationId field and one button per
  method; the reply is shown on its screen (including the password, so a tester can connect; nothing is logged).
* Hooks (applied by `apply-config.sh`, asserted by the unit job): `MainService` start (`control-service-start`, after
  the report hook) and destroy (`control-service-stop`), `connection.rs` `rotation-grace`, the flavors block
  (`CONTROL_ALLOW_HARNESS`).

## Supporter overlay: cursor, ping, ink, clear (wave 5.4)

Both flavors (spec PHASE5 s6; code `ca.newdays.remote.overlay`).

* **Mouse router** (`MouseRouter`, pure, JUnit for every row of the s6.1 table): every pointer event passes it in
  `NewdaysInput.mouse`/`touch` (MainService `rustPointerInput`) before either input path (injection or, in dev,
  upstream's accessibility service). Left click, drag, wheel, BACK and touch-controller events go on **unchanged**
  (the 2026-12-08 device-verified injection is untouched). The right and middle buttons become the overlay tools and
  never reach the POS: a quick right click = a **ping** at the cursor (replaces the stock long press; hold the left
  button for a long press), a right-drag farther than 12 dp = **ink** (a smaller jitter still pings), a middle click
  = **clear** all ink (replaces stock HOME/recents). A right-held move (or one with only the middle or back button
  held) updates only the position (mask 0), so the next left click lands where the cursor is. No ink while the left
  button is held; no ping before the first move of a session.
* **Overlay window** (`NewdaysOverlay`, one full-screen `OverlayView`): shown while at least one authorized screen
  session exists (upstream's `add_connection`), removed with its ink at the last session end (`newdays_remove_connection`,
  or `stop_capture` as a safety net) and with the service. Never touchable or focusable. Type
  (`CapabilityPolicy.overlay`): dev with upstream's accessibility service = `TYPE_ACCESSIBILITY_OVERLAY` (trusted);
  else, when "display over other apps" is granted (SUNMI Alert Window in pos; `adb shell appops set
  ca.newdays.fleet.remote SYSTEM_ALERT_WINDOW allow` for dev) = `TYPE_APPLICATION_OVERLAY` at alpha 0.8, so Android 12+
  lets the merchant's touches through; else `none` (the session works without it). Nothing is ever requested.
* Visuals (placeholders, s6.3): white arrow cursor with a dark outline, hidden after 3 s idle; coral ping ring
  (0 -> 48 dp over 800 ms, at most 3); 4 dp coral ink until a middle click or the session end, at most 200 strokes;
  redrawn at most once per frame. The overlay is captured like any window, so the supporter sees it too.
* **Show taps** (s6.4): at the first session `show_touches` is set to 1 and restored at the end. It is a hidden
  System setting, so Android is expected to refuse it (no prompt either way); logcat records `showTapsControl=false`
  and the fallback is staging (`adb shell settings put system show_touches 1`, Phase 7). dev declares
  `WRITE_SETTINGS` so the probe can find out on the ROM (`adb shell appops set ca.newdays.fleet.remote WRITE_SETTINGS
  allow`); pos does not.
* Logcat: `adb logcat -s NewdaysOverlay` shows `pointer kind=1 mask=17` on every mask change (checklist row 8: the
  stock clients' masks on the wire), `overlay=app_overlay|accessibility_overlay|none` and `showTapsControl=...`; never
  a position or ink. getStatus `overlay` reports the window in use during a session, else the one the next would get.
* Hooks (`MainService.kt`, applied by `apply-config.sh`, asserted by the unit job): after the pos events line of
  `rustSetByName` (`overlay-session-events`), after the `stop_capture` capture line (`overlay-sessions-ended`), after
  `control-service-stop` (`overlay-service-stop`). The router needs no hook of its own (inside `NewdaysInput`).

## Running a build

```
gh workflow run newdays-android.yml
gh run watch
gh run download <run-id> -n newdays-remote-DEV-build-<versionName>   # kept 7 days
sha256sum -c SHA256SUMS
# Git Bash; the passphrase lives in a file outside the repo:
openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -in X.apk.enc -out X.apk -pass file:/f/dev/keys/newdays-remote-artifact.pass
```

The artifact keeps its old name `newdays-remote-DEV-build-<versionName>` (dev-signed) but now holds **both**
encrypted APKs, `newdays-remote-DEV-...-arm64.apk.enc` (stock UI) and `newdays-remote-POS-...-arm64.apk.enc` (Newdays
Support), and since wave 5.9 the test harness `newdays-remote-HARNESS-....apk.enc`, with one `SHA256SUMS`.

Version: `versionCode = major*1_000_000 + minor*10_000 + patch*100 + VERSION_REV`, `versionName = <upstream>-nd.<rev>`.

## Releasing (wave 5.6)

A release is a tag `v<versionName>` (for example `v1.5.4-nd.0`: `v` + `<UPSTREAM_TAG>-nd.<VERSION_REV>` from
`newdays/config/upstream.env`; any other tag name is refused). Pushing the tag runs `newdays-android.yml` in **release
mode**: the dev build is not run, no dev key is touched, and the real key is never on GitHub.

1. `plan` job (a minute): **fails** unless the repository **variable** `NEWDAYS_RELEASE_CERT_SHA256` is 64 hex
   characters (the SHA-256 of the owner's release certificate, a public fingerprint; set by the owner in wave 5.8), and
   unless the tag is `v<versionName>`. Nothing is built when it fails.
2. `android-arm64` (release mode): `apply-config.sh` bakes that value as `BuildConfig.OWN_CERT_SHA256`; one **unsigned**
   `pos` APK is built (no `key.properties` exists, the hook `unsigned-release` lets Gradle produce an unsigned APK);
   checks: no signature, package, versionCode/versionName, label, the pin is in the dex, the pos manifest is intact.
3. `publish` job: creates the GitHub Release of the tag with exactly three assets and AGPL release notes (links to the
   tag's source tree and archive, to `MODIFICATIONS.md`, and the SHA-256 of the assets):

   | Asset | What |
   |---|---|
   | `newdays-remote-POS-<versionName>-arm64.apk.enc` | the unsigned APK, **encrypted** like every other download (the APK holds the server address and this repo is public; same `ARTIFACT_PASSPHRASE`) |
   | `OWN_CERT_SHA256.txt` | the pin baked into that APK (one line, 64 lowercase hex) |
   | `SHA256SUMS` | SHA-256 of the two files above (so the pin file is bound to the same release as the APK) |

**Owner path (about 5 minutes per release):** download the three assets into one folder, run `tools/sign-remote.ps1` from
the private repository (it checks both hashes, decrypts, refuses a key whose certificate is not both the baked pin and
`FLEET_RELEASE_CERT_SHA256`, aligns, signs with `apksigner`, verifies and re-checks the signer), then upload the signed
APK in the fleet admin web (**Upload release**, `ca.newdays.fleet.remote`, mode `silent_immediate`).

**Dry run (publishes nothing):** `gh workflow run newdays-android.yml --ref <branch> -f release_dry_run=true` runs the same
release mode from any branch. `-f dry_run_cert_sha256=<64 hex>` bakes another public fingerprint (for example the
certificate of a throw-away keystore, to test `sign-remote.ps1`); it is refused without `release_dry_run` and never read for
a tag. Without it the dry run uses the variable, so it **fails while the variable is empty**. A dry run uploads the three
assets as the artifact `newdays-remote-release-assets-<versionName>` (7 days) and exercises the upload with a **draft**
release that is never public, creates no tag and is deleted at the end of the job.

**Owner hardening before wave 5.8 (before the real pin variable is set).** Anyone with write access can push a tag, and a tag
run holds the server secrets and the artifact passphrase (never the signing key), so restrict who can start a release:

1. Settings > Rules > Rulesets: a **tag ruleset** for `v*` whose bypass list is the owner only (restrict creations, updates
   and deletions of matching tags).
2. Settings > Environments > `release`: **required reviewers** (the owner), and **deployment branches and tags**: selected
   tag pattern `v*` only. The build and `publish` jobs use this environment, so no release run starts without approval and
   a dry run from a branch also waits for approval (or is refused once the rule is set).

The `plan` job also refuses a tag whose commit is not an ancestor of `origin/main`. The release assets of a tag run are
kept 3 days as an artifact (the `publish` job takes them; a failed publish can be re-run within that time).

### AGPL source offer (spec section 3.5)

Every APK we ship comes from a tag; its release page links that tag's source and states the assets' hashes.
`newdays/SOURCE-OFFER.md` has the exact wording and URLs for the staff instructions and the fleet admin release note.

## Pinned toolchain

NDK, Rust, Flutter, cargo-ndk and vcpkg versions live in `newdays/config/upstream.env`, copied from upstream's own
workflows at the pinned tag. Bump them together with `UPSTREAM_TAG`.
