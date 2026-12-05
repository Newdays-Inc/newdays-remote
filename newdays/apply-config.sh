#!/usr/bin/env bash
# NEWDAYS: build-time configuration of the RustDesk tree (spec PHASE5 s3/s4.1).
#
# Applies branding, the baked server config, the application id and the version to the checked-out tree.
#  - Idempotent: every edit matches the upstream text OR our own already-patched text.
#  - Fails loudly if an edit target is not found (an upstream change cannot silently skip a patch).
#  - Server values come ONLY from the environment (CI: secrets, masked in the public logs). All three must be non-empty.
#  - The repo is public and its Actions logs are public: this script never prints the server values,
#    never uses `set -x`, and never prints a diff of the patched files.
#
# Usage (repo root):  NEWDAYS_RENDEZVOUS_HOST=... NEWDAYS_RELAY_HOST=... NEWDAYS_RS_PUB_KEY=... newdays/apply-config.sh
# Writes the version to $GITHUB_ENV (NEWDAYS_VERSION_CODE, NEWDAYS_VERSION_NAME) when set, and prints it.
set -euo pipefail
set +x

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

for v in NEWDAYS_RENDEZVOUS_HOST NEWDAYS_RELAY_HOST NEWDAYS_RS_PUB_KEY; do
  if [ -z "${!v:-}" ]; then
    echo "ERROR: $v is empty or unset (CI: repository/environment secret; local: export it in the shell)." >&2
    exit 1
  fi
done

# shellcheck disable=SC1091
. newdays/config/upstream.env
# shellcheck disable=SC1091
. newdays/config/branding.env

export UPSTREAM_TAG VERSION_REV APP_NAME APPLICATION_ID ICON_PATH ICON_FOREGROUND_PATH ACCENT_COLOR

PYTHON=python3
if ! python3 -c '' >/dev/null 2>&1; then PYTHON=python; fi
"$PYTHON" - <<'PY'
import os, re, sys

def fail(msg):
    print("ERROR: " + msg, file=sys.stderr)
    sys.exit(1)

def env(name, allow_space=False):
    v = os.environ.get(name, "")
    if not v:
        fail(name + " is empty")
    # isprintable() is False for newline, carriage return and tab.
    if v != v.strip() or not v.isprintable() or (not allow_space and " " in v):
        fail(name + " contains whitespace or a newline (value not echoed)")
    return v

host_re = re.compile(r"^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?$")
for name in ("NEWDAYS_RENDEZVOUS_HOST", "NEWDAYS_RELAY_HOST"):
    if not host_re.fullmatch(env(name)):
        fail(name + " is not a plain host[:port] (values are never echoed)")
if not re.fullmatch(r"[A-Za-z0-9+/]{20,}={0,2}", env("NEWDAYS_RS_PUB_KEY")):
    fail("NEWDAYS_RS_PUB_KEY is not a base64 key (values are never echoed)")

rv, relay, key = env("NEWDAYS_RENDEZVOUS_HOST"), env("NEWDAYS_RELAY_HOST"), env("NEWDAYS_RS_PUB_KEY")
app_name, app_id = env("APP_NAME", allow_space=True), env("APPLICATION_ID")
if not re.fullmatch(r"[A-Za-z0-9 ._-]{1,40}", app_name):
    fail("APP_NAME must be 1-40 chars of [A-Za-z0-9 ._-]")
if not re.fullmatch(r"[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+", app_id):
    fail("APPLICATION_ID is not a valid package id")

def edit(path, pattern, repl, flags=0, expect=1):
    with open(path, encoding="utf-8", newline="") as f:
        s = f.read()
    new, n = re.subn(pattern, lambda m: repl, s, flags=flags)
    if n != expect:
        fail("%s: expected %d match(es) for edit '%s', found %d (upstream changed?)" % (path, expect, pattern[:50], n))
    if new != s:
        with open(path, "w", encoding="utf-8", newline="") as f:
            f.write(new)

CFG = "libs/hbb_common/src/config.rs"
if not os.path.exists(CFG):
    fail(CFG + " missing: checkout with submodules: recursive")
edit(CFG, r'pub const RENDEZVOUS_SERVERS: &\[&str\] = [^\n]*',
     'pub const RENDEZVOUS_SERVERS: &[&str] = &["%s"]; // NEWDAYS: baked server' % rv)
edit(CFG, r'pub const RS_PUB_KEY: &str = [^\n]*',
     'pub const RS_PUB_KEY: &str = "%s"; // NEWDAYS: baked key' % key)
# Relay: OVERWRITE_SETTINGS cannot be changed from the device. Wave 5.2 adds the forced security options here.
edit(CFG, r'pub static ref OVERWRITE_SETTINGS: RwLock<HashMap<String, String>> = [^\n]*',
     'pub static ref OVERWRITE_SETTINGS: RwLock<HashMap<String, String>> = RwLock::new(HashMap::from([("relay-server".to_owned(), "%s".to_owned())])); // NEWDAYS: baked relay' % relay)

edit("flutter/android/app/build.gradle", r'applicationId "[^"]*"', 'applicationId "%s"' % app_id)

MF = "flutter/android/app/src/main/AndroidManifest.xml"
edit(MF, r'android:label="[^"]*"(?=\s*\n\s*android:roundIcon)', 'android:label="%s"' % app_name)
edit(MF, r'android:label="[^"]* Input"', 'android:label="%s Input"' % app_name)
edit("flutter/android/app/src/main/res/values/strings.xml",
     r'<string name="app_name">[^<]*</string>', '<string name="app_name">%s</string>' % app_name)

# Version: versionCode = major*1_000_000 + minor*10_000 + patch*100 + VERSION_REV; versionName = <upstream>-nd.<rev>
tag, rev_s = env("UPSTREAM_TAG"), env("VERSION_REV")
m = re.fullmatch(r"(\d+)\.(\d+)\.(\d+)", tag)
if not re.fullmatch(r"\d{1,2}", rev_s):
    fail("VERSION_REV must be an integer 0-99")
rev = int(rev_s)
if not m or not 0 <= rev <= 99:
    fail("UPSTREAM_TAG must be X.Y.Z and VERSION_REV 0-99")
M, N, P = map(int, m.groups())
if M > 99 or N > 99 or P > 99:
    fail("version component too large for the versionCode formula")
code = M * 1000000 + N * 10000 + P * 100 + rev
name = "%s-nd.%d" % (tag, rev)
with open("flutter/pubspec.yaml", encoding="utf-8") as f:
    if not re.search(r"^version: %s\+" % re.escape(tag), f.read(), re.M):
        fail("flutter/pubspec.yaml version does not match UPSTREAM_TAG")

# Icons: config for flutter_launcher_icons (run by CI after this script); generated, not tracked.
accent = env("ACCENT_COLOR")
if not re.fullmatch(r"#[0-9A-Fa-f]{6}", accent):
    fail("ACCENT_COLOR must be #RRGGBB")
icon, fg = env("ICON_PATH"), env("ICON_FOREGROUND_PATH")
for p in (icon, fg):
    if not os.path.isfile(p):
        fail("icon file missing: " + p)
with open("flutter/flutter_launcher_icons-newdays.yaml", "w", encoding="utf-8", newline="\n") as f:
    f.write('flutter_icons:\n  android: true\n  ios: false\n  image_path: "../%s"\n'
            '  adaptive_icon_background: "%s"\n  adaptive_icon_foreground: "../%s"\n' % (icon, accent, fg))

gh = os.environ.get("GITHUB_ENV")
if gh:
    with open(gh, "a", encoding="utf-8") as f:
        f.write("NEWDAYS_VERSION_CODE=%d\nNEWDAYS_VERSION_NAME=%s\n" % (code, name))
print("version: code=%d name=%s" % (code, name))
print("branding applied: app name, application id, placeholder icons")
print("server config applied (3 values set)")
PY
