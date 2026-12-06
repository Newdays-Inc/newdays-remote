# Modifications to RustDesk (AGPL-3.0 section 5(a))

Based on rustdesk/rustdesk, release 1.5.3 (commit 95cca3f661f635b3cc85c04935fe8d96d8f432ef).

| Date | Change |
|---|---|
| 2026-12-05 | Upstream workflows moved from `.github/workflows/` to `.github/workflows-upstream/` (disabled). |
| 2026-12-05 | Added `newdays/` (build configuration, `apply-config.sh`, placeholder icons), `.github/workflows/newdays-android.yml`, `.github/dependabot.yml`. |
| 2026-12-05 | Build-time edits applied by `newdays/apply-config.sh` (not committed): server, relay, public key in `libs/hbb_common/src/config.rs`; applicationId, app label and name in `flutter/android/app/...`. |
| 2026-12-05 | Notice block at the top of `README.md`. |
| 2026-12-06 | Server lock, build-time edits by `newdays/apply-config.sh` (not committed), every build: `libs/hbb_common/src/config.rs` `OVERWRITE_SETTINGS` initializer now locks `custom-rendezvous-server`, `relay-server`, `key` (baked values), `api-server` (empty) and `allow-remote-config-modification` (`N`), so stored or imported options cannot override them; `BUILTIN_SETTINGS` initializer sets `hide-server-settings=Y` and `allow-deep-link-server-settings=N`; `flutter/lib/mobile/pages/settings_page.dart` hides the QR-scan app-bar button (it opens the server dialog with its clipboard import) when `hide-server-settings` is `Y`. |
| 2026-12-06 | More build-time edits by `newdays/apply-config.sh` (not committed), every build: `libs/hbb_common/src/config.rs` `BUILTIN_SETTINGS` adds `register-device=N` (API off) and `OVERWRITE_LOCAL_SETTINGS` gets an initializer locking `enable-check-update=N` (no update check to api.rustdesk.com); `flutter/lib/mobile/pages/settings_page.dart` hides the Deploy tile when `register-device` is `N`; `src/client.rs` `LoginConfigHandler::initialize` strips any `@server?key=` / `@public` suffix from peer IDs so no session uses another server or key. `newdays/config/server.env.example` updated. |
| 2026-12-06 | Login and proxy removed, build-time edits by `newdays/apply-config.sh` (not committed), every build: `libs/hbb_common/src/config.rs` `HARD_SETTINGS` gets an initializer setting `disable-account=Y` (hides every account/login entry) and `BUILTIN_SETTINGS` adds `hide-proxy-settings=Y` (hides the Socks5/Http(s) Proxy tile); `src/ui_interface.rs` `set_socks` ignores its arguments and always stores "no proxy". |
| 2026-12-06 | Settings removed on Android, build-time edits by `newdays/apply-config.sh` (not committed), every build: `flutter/lib/mobile/pages/home_page.dart` `initPages()` adds the Settings tab only when not on Android; `flutter/lib/mobile/pages/server_page.dart` imports `url_launcher` (`launchUrl`) and ends the Share screen tab with the licence notice "Based on RustDesk (AGPL-3.0). Source: github.com/jaselee0905/newdays-remote", tappable to open https://github.com/jaselee0905/newdays-remote (AGPL-3.0 s5(d); it replaces Settings > About). |

Merge rule: any NEW file that upstream adds under `.github/workflows/` must be `git mv`d to `.github/workflows-upstream/` before pushing, or it will run here.
