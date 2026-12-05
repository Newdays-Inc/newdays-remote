# Deviations from PHASE5.md (this repo's copy; the spec file lives elsewhere)

| Date | Wave | Deviation | Reason |
|---|---|---|---|
| 2026-12-05 | 5.1 | Pinned tag is **1.5.3** (latest stable, commit 95cca3f6...), not 1.5.4 | The spec examples name 1.5.4, but 1.5.4 is flagged Pre-release on GitHub today; 1.5.3 is "Latest". Safer reading: pin a stable release. versionCode for 1.5.3 rev 0 = 1050300. |
| 2026-12-05 | 5.1 | Upstream workflows are **moved** to `.github/workflows-upstream/` instead of left in place and disabled in settings | Spec 3.2 says "stay in the tree, disabled in Actions settings"; the 5.1 task says they must never run. Moving cannot be forgotten and works before the first push; git detects the rename so upstream merges still apply. A blanket `gh workflow disable` is not needed. Upstream's `bridge.yml` is not reused (its actions are node20 and it builds two bridges); the bridge job is inlined. |
| 2026-12-05 | 5.1 | Forced security options (password-only approval, permanent-only, no remote config, no direct IP) are NOT in `apply-config.sh` yet; only server, key and relay are | Spec s4.1 lists them, wave table puts them in 5.2. Keys found in pinned source: `approve-mode`, `verification-method`, `allow-remote-config-modification` (string literals; values still to verify). They belong in the same `OVERWRITE_SETTINGS` initializer that now carries `relay-server`. |
| 2026-12-05 | 5.1 | Relay is set via an `OVERWRITE_SETTINGS` initializer in `hbb_common/src/config.rs` (key `relay-server`), not `HARD_SETTINGS` | `HARD_SETTINGS` is only filled from a signed `custom.txt`; `OVERWRITE_SETTINGS` is read first by `Config::get_option` and cannot be changed from the device. |
| 2026-12-05 | 5.1 | `flutter build apk` has no `--flavor`; the APK is the single un-flavored build | `dev`/`pos` flavors do not exist in the pinned tree until wave 5.2. |
| 2026-12-05 | 5.1 | `unit` job: no coverage gate and the cargo/Gradle test steps skip themselves while no tests exist; it also runs a placeholder `apply-config.sh` dry run | Nothing to test before 5.3; the dry run catches upstream drift on PRs without secrets. |
| 2026-12-05 | 5.1 | Server values read as `secrets.X \|\| vars.X` | Repository variables are not masked and the first step that receives them prints its `env:` header with the values in public logs; `::add-mask::` only takes effect afterwards. Defining the same names as secrets avoids it. Variables still work (spec Q9). |
| 2026-12-05 | 5.1 | vcpkg is cloned and bootstrapped in a step with `actions/cache` (`files` binary source); NDK via `nttld/setup-ndk`; no `lukka/run-vcpkg`, `github-script` or `free-disk-space` | Fewer third-party actions; upstream's `x-gha` vcpkg cache needs an exported cache token. |
| 2026-12-05 | 5.1 | Signing via `flutter/android/key.properties` (upstream's own Gradle release config) written from the secrets, no `signingConfigs.debug` sed | Smaller patch; file is removed in an `always()` step. |
| 2026-12-05 | 5.1 | Root `README.md` gets a notice block; `.github/dependabot.yml` added | AGPL visibility; spec s5 requires Dependabot for actions. |

## Unverified until the first CI run
Cold/warm build time; runner disk space (14 GB); bridge generation with Flutter 3.22.3; `--build-name 1.5.3-nd.0` accepted by Flutter;
`flutter_launcher_icons` adaptive-icon output replacing the stock icons; NDK r28c via setup-ndk; relay port derivation vs
CortenDesk; the client still contacts `rustdesk.com` for the update check (`do_check_software_update`; to disable in 5.2);
`api-server` fallback (with a custom rendezvous host the client derives `http://<host>:21114`, not `admin.rustdesk.com`).
