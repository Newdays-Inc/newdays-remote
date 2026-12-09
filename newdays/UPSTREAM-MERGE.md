# Merging a newer upstream RustDesk release (runbook)

Spec: PHASE5 section 3.4. Owner decision Q7: **security releases within a week, others within a month** (or skip a
release). `.github/workflows/newdays-upstream-watch.yml` runs every Monday (06:17 UTC, from `main` only), compares
`UPSTREAM_TAG` in `newdays/config/upstream.env` with upstream's latest non-prerelease release and opens or updates
one issue labelled `upstream-update`. It never merges anything. When the pinned tag is current it closes that issue. To skip a release, close its issue: the watch does not
open the same tag again. GitHub disables scheduled workflows after 60 days without repository activity, so if the Monday issue
stops coming, re-enable the workflow in the Actions tab.

Why this is cheap: our code lives in new files (`newdays/`, `flutter/lib/newdays/`, `ca/newdays/remote/`,
`src/newdays.rs`). Edits to upstream files are made at build time by `newdays/apply-config.sh` (each one a marked
`NEWDAYS:` line, replaced line or block) and are **not committed**, so a merge only conflicts on the few upstream
files we changed in git (see "Files we changed in git" below).

## Procedure

1. **Read the release notes** of the new tag (the issue links them and says whether they mention a security fix).
   Decide: merge now, or skip to a later release.
2. **Branch.** `git fetch upstream --tags`, then `git switch -c merge/<tag> origin/main`.
3. **Merge, do not rebase** (keeps the history auditable for the AGPL "relevant date" notices):
   `git merge --no-ff <tag>`.
4. **Resolve conflicts only in files we changed in git** (below). For a `NEWDAYS:` hook that moved, fix the *anchor
   text* in `apply-config.sh`, never the upstream file. Take upstream's side everywhere else.
5. **Move upstream's new workflows.** Any file upstream adds under `.github/workflows/` must be moved to
   `.github/workflows-upstream/` before pushing: `git mv .github/workflows/<new>.yml .github/workflows-upstream/`.
   Otherwise it runs in this repository (this happened in the rehearsal: `pr-evidence-check.yml`). Leave our two
   workflows (`newdays-android.yml`, `newdays-upstream-watch.yml`) alone. Check upstream's other new or changed
   files under `.github/` too (`git diff --name-status <old tag> <tag> -- .github`): a PR template, issue template,
   `dependabot.yml` or `FUNDING.yml` acts on this repository even though it is not a workflow. Keep ours where the
   table below says so (1.5.4 added `pull_request_template.md`, now replaced by ours).
6. **Submodule.** `git submodule update --init libs/hbb_common` (upstream bumps it; the merge records the new commit).
7. **Bump the pin.** In `newdays/config/upstream.env` set `UPSTREAM_TAG=<tag>` and `VERSION_REV=0`. Compare the
   toolchain values (`NDK_VERSION`, `RUST_VERSION`, `CARGO_NDK_VERSION`, `ANDROID_FLUTTER_VERSION`,
   `BRIDGE_FLUTTER_VERSION`, `CARGO_EXPAND_VERSION`, `FLUTTER_RUST_BRIDGE_VERSION`, `VCPKG_COMMIT_ID`) with the env blocks
   of the new tag's `.github/workflows-upstream/flutter-build.yml` and `bridge.yml` and update them together with the tag.
   `flutter/pubspec.yaml` must say `version: <tag>+...`; `apply-config.sh` refuses a mismatch.
   * Diff the install steps too, not only the env values: `git diff <old tag> <tag> -- .github/workflows/bridge.yml
     .github/workflows/flutter-build.yml` (upstream's paths at the tags), and compare what changed in the bridge job
     ("Install flutter rust bridge deps": pubspec edits, lock patches, `pub get` flags) and in the Android build job
     with our `newdays-android.yml` (`bridge` job, `unit` and `android-arm64` jobs). Mirror what applies to our
     Android build (1.5.4: the bridge lockfile patch and `flutter pub get --enforce-lockfile`).
8. **Dry run of the patches.** From the repository root, with the three server values exported in the shell (placeholders
   are fine; never write them to a tracked file):
   `NEWDAYS_RENDEZVOUS_HOST=rd.example.com NEWDAYS_RELAY_HOST=relay.example.com NEWDAYS_RS_PUB_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA= newdays/apply-config.sh`.
   It fails loudly if any edit target moved and ends with its self-check (every hook present exactly once). Run it a second
   time: the tree must not change. The patched upstream files then show in `git status`; **do not commit them**. Do the
   dry run in a throw-away worktree of the merge branch so the merge branch itself stays clean.
   `grep -rn "NEWDAYS:"` must list the same hooks as before the merge (the self-check enforces the count).
9. **CI.** Open the PR. The `unit` job repeats the dry run twice, runs the JUnit, Flutter and `cargo test` suites and the
   merged-manifest checks. Then dispatch `newdays-android.yml` on the branch (dev build) and download the encrypted APKs
   (`newdays/README.md`, "Running a build").
10. **Device regression.** On the D3 Pro run the rows of PHASE5 section 8 marked "regression" (password-only approval,
    capture, input, overlay, report, password rotation). Semantic checks that a green build cannot give: our hook in
    `validate_password` (`src/server/connection.rs`, the rotation grace) still sits in the right place when upstream
    changed that file, and `MainService.kt` still starts the capture and input paths in the order our hooks assume.
    When upstream touches the `InputService` / `enable-keyboard` sync (`FFI.setInputServiceOpen`, `notifyInputState`,
    `main_set_option` for `enable-keyboard`, `switch_permission_all`), re-check what the two pos-skip lines
    (`pos-keep-keyboard` in `MainService.kt`, `pos-keep-keyboard-input` in `InputService.kt`) still skip: a matching
    anchor is not enough if the call moved, gained a second caller or changed what it does.
11. **Update the records.** `newdays/MODIFICATIONS.md` (a dated row: "merged upstream <tag>", plus any new
    hook or replaced line), `newdays/DEVIATIONS.md` if the procedure changed. Merge the PR.
12. **Release.** Tag `v<tag>-nd.0` on `main` (`v` + versionName; the release job refuses any other tag name). The release
    path is in `newdays/README.md` ("Releasing"): the tag builds an unsigned APK, the owner signs it offline with
    `tools/sign-remote.ps1` (private repo) and uploads it to the fleet.

## Files we changed in git (where a merge can conflict)

| File | Our change | Upstream conflict handling |
|---|---|---|
| `.github/workflows/*` | Upstream workflows moved to `.github/workflows-upstream/`; ours added | git follows the rename; new upstream workflows must be moved (step 5) |
| `README.md` | Notice block at the top | Keep our block, take upstream's text below it |
| `.github/pull_request_template.md` | Upstream's (added in 1.5.4) replaced by the Newdays template | Keep ours |
| `newdays/**`, `flutter/lib/newdays/**`, `flutter/android/app/src/{pos,dev}/**`, `flutter/android/app/src/main/kotlin/ca/newdays/**`, `src/newdays.rs`, `flutter/test/newdays*/**`, `flutter/assets/newdays_logo.svg`, `flutter/assets/LEGAL.txt`, `.github/dependabot.yml` | New files | Cannot conflict |
| `libs/hbb_common` | Submodule pointer, upstream's commit | Take upstream's (step 6) |

Everything else we do to upstream files is a build-time edit by `apply-config.sh`, so it does not appear in `git diff`.

## Rehearsal: merge of `1.5.4` into the state of `main` at `0206aa6f8` (2026-12-08)

Done in a scratch branch and worktree, never pushed (both deleted afterwards). The merge base was `1.5.3`
(`95cca3f66`); `1.5.4` is `244a2dc3e`, the latest non-prerelease upstream release that day (`1.5.5` was a prerelease).

* `git merge --no-commit --no-ff 1.5.4`: **no conflicts** ("Automatic merge went well"). Upstream changed 243 files
  (+9208/-2058). `README.md` merged automatically (our notice block and upstream's edits do not overlap).
* Upstream added **`.github/workflows/pr-evidence-check.yml`**, which landed in the live workflow directory. Moving it
  (step 5) is the only manual fix; this is the reason step 5 exists.
* `libs/hbb_common` moved from `fae47e024` to `4aa4ed265`.
* Toolchain env blocks (`NDK_VERSION`, `RUST_VERSION`, `CARGO_NDK_VERSION`, `ANDROID_FLUTTER_VERSION`, `VCPKG_COMMIT_ID`,
  `CARGO_EXPAND_VERSION`, `FLUTTER_RUST_BRIDGE_VERSION`, bridge Flutter `3.22.3`) are **identical** in `1.5.3` and `1.5.4`.
* After bumping `UPSTREAM_TAG` to `1.5.4`, `apply-config.sh` ran to the end: version `1.5.4-nd.0`, versionCode `1050400`,
  33 hooks, 10 replaced lines (9 before wave 5.6 plus the unsigned-release signing line), 2 blocks, self-check passed.
  Upstream had changed seven files we patch at build time (`src/client.rs` +30, `src/ui_interface.rs` +7/-1,
  `src/server/connection.rs` +377/-35, `settings_page.dart` +1/-1, `MainService.kt` +1, `pubspec.yaml`, the submodule), and
  every anchor still matched.
* Not done in the rehearsal (needs CI and the device): the Gradle/Flutter build, the JUnit and device regression rows.
  A real merge of `1.5.4` still needs steps 9 and 10.
* Correction from the real merge (2026-12-09, PR into `main` from `merge/1.5.4`): the count above should read
  **11 replaced lines** (10 before wave 5.6 plus the unsigned-release signing line). `main` before the merge (1.5.3)
  and the merge (1.5.4) both report 33 hooks, 11 replaced lines, 2 blocks; the merge itself changed no count.
  Upstream 1.5.4 also adds `.github/pull_request_template.md` (RustDesk's PR template); it is not a workflow. It was
  kept in the merge and replaced by the Newdays template afterwards (step 5 now covers such files).
