# Modifications to RustDesk (AGPL-3.0 section 5(a))

Based on rustdesk/rustdesk, release 1.5.3 (commit 95cca3f661f635b3cc85c04935fe8d96d8f432ef).

| Date | Change |
|---|---|
| 2026-12-05 | Upstream workflows moved from `.github/workflows/` to `.github/workflows-upstream/` (disabled). |
| 2026-12-05 | Added `newdays/` (build configuration, `apply-config.sh`, placeholder icons), `.github/workflows/newdays-android.yml`, `.github/dependabot.yml`. |
| 2026-12-05 | Build-time edits applied by `newdays/apply-config.sh` (not committed): server, relay, public key in `libs/hbb_common/src/config.rs`; applicationId, app label and name in `flutter/android/app/...`. |
| 2026-12-05 | Notice block at the top of `README.md`. |

Merge rule: any NEW file that upstream adds under `.github/workflows/` must be `git mv`d to `.github/workflows-upstream/` before pushing, or it will run here.
