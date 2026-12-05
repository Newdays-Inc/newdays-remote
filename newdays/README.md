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
* **Server settings are not in the source.** Define them as GitHub Actions repository variables (preferably as
  secrets of the same name, which are masked in the public logs):
  `NEWDAYS_RENDEZVOUS_HOST`, `NEWDAYS_RELAY_HOST`, `NEWDAYS_RS_PUB_KEY`.
  `newdays/config/server.env.example` shows the shape with placeholders; for a local dry run copy it to
  `newdays/config/server.env` (git-ignored), `set -a; . newdays/config/server.env; set +a`, run
  `newdays/apply-config.sh`, then `git checkout -- . && git -C libs/hbb_common checkout -- .`.
* Dev builds are signed in CI with the dev keystore from the secrets `DEV_KEYSTORE_B64`, `DEV_KEYSTORE_PASSWORD`,
  `DEV_KEY_ALIAS`, `DEV_KEY_PASSWORD`. Release signing keys never go to GitHub.
* Pull requests only run the `unit` job (tests and an `apply-config.sh` dry run with placeholder values); they use no
  variables or secrets. The APK is built on `workflow_dispatch` and on tags `v*`.

## Running a build

```
gh workflow run newdays-android.yml
gh run watch
gh run download <run-id> -n newdays-remote-DEV-build-<versionName>   # kept 7 days
```

Version: `versionCode = major*1_000_000 + minor*10_000 + patch*100 + VERSION_REV`, `versionName = <upstream>-nd.<rev>`.

## Pinned toolchain

NDK, Rust, Flutter, cargo-ndk and vcpkg versions live in `newdays/config/upstream.env`, copied from upstream's own
workflows at the pinned tag. Bump them together with `UPSTREAM_TAG`.
