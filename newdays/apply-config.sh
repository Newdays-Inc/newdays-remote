#!/usr/bin/env bash
# NEWDAYS: build-time configuration of the RustDesk tree (spec PHASE5 s3/s4.1).
#
# Applies branding, the baked (and locked) server config, the application id and the version to the checked-out tree.
#  - Idempotent: every edit matches the upstream text OR our own already-patched text.
#  - Fails loudly if an edit target is not found (an upstream change cannot silently skip a patch).
#  - Server values come ONLY from the environment (CI: secrets, masked in the public logs). All three must be non-empty.
#  - The repo is public and its Actions logs are public: this script never prints the server values,
#    never uses `set -x`, and never prints a diff of the patched files.
#
# Usage (repo root):  NEWDAYS_RENDEZVOUS_HOST=... NEWDAYS_RELAY_HOST=... NEWDAYS_RS_PUB_KEY=... newdays/apply-config.sh
# Optional: NEWDAYS_OWN_CERT_SHA256 (64 hex): the signing-certificate pin baked as BuildConfig.OWN_CERT_SHA256 (wave
# 5.9, spec s4.6/s5). Empty or unset = an empty pin: every issue hand-off then fails closed (reports stay pending).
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
import base64, binascii, os, re, sys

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
try:
    _key_len = len(base64.b64decode(env("NEWDAYS_RS_PUB_KEY"), validate=True))
except (binascii.Error, ValueError):
    _key_len = -1
if _key_len != 32:
    fail("NEWDAYS_RS_PUB_KEY must base64-decode to exactly 32 bytes (an Ed25519 public key; value not echoed)")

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
# Wave 5.2 adds the forced security options here.
#
# Server lock (every build; this is the server-lock part of the wave 5.2 forced options). The lock comes from read
# precedence: Config::get_option / get_options (and LocalConfig::get_option for the local map) read the OVERWRITE
# map before any stored option, so whatever the settings dialog, an imported/scanned config, a server strategy or a
# remote session stores is never used. is_option_can_save() also refuses to save these keys. The consts above stay
# as the built-in defaults.
#  - custom-rendezvous-server: a stored value would win over RENDEZVOUS_SERVERS (Config::get_rendezvous_server).
#  - relay-server: as before.
#  - key: a stored value would win over RS_PUB_KEY (common.rs get_key).
#  - api-server "": belt and braces. register-device=N below already makes get_api_server() return "" (API off),
#    but hbb_common websocket.rs still reads the raw option (ws vs wss); locked so a stored value is never used.
#  - allow-remote-config-modification "N": also its default; locked so it cannot be switched on.
#  - proxy-url is deliberately NOT in this list: Config::get_network_type() returns ProxySocks whenever this map has
#    the key at all, even "", which would route every connection through a non-existent proxy. set_socks below is
#    neutralised instead.
# Key names: libs/base/src/config/keys.rs (OPTION_CUSTOM_RENDEZVOUS_SERVER, OPTION_API_SERVER, OPTION_KEY,
# OPTION_ALLOW_REMOTE_CONFIG_MODIFICATION) and hbb_common keys::OPTION_RELAY_SERVER. Values were validated above
# (host[:port] / base64), so they cannot break out of the Rust string literals.
def rs_map(pairs):
    return "RwLock::new(HashMap::from([%s]))" % ", ".join(
        '("%s".to_owned(), "%s".to_owned())' % kv for kv in pairs)

LOCKED = [
    ("custom-rendezvous-server", rv),
    ("relay-server", relay),
    ("key", key),
    ("api-server", ""),
    ("allow-remote-config-modification", "N"),
]
edit(CFG, r'pub static ref OVERWRITE_SETTINGS: RwLock<HashMap<String, String>> = [^\n]*',
     'pub static ref OVERWRITE_SETTINGS: RwLock<HashMap<String, String>> = %s; // NEWDAYS: server lock' % rs_map(LOCKED))
# Built-in options (only otherwise set by a custom.txt signed with RustDesk's key, so not changeable on the device):
#  - hide-server-settings "Y": hides the "ID/Relay Server" tile (flutter/lib/mobile/pages/settings_page.dart).
#  - allow-deep-link-server-settings "N": rustdesk://config/... is refused (flutter/lib/common.dart
#    urlLinkToCmdArgs); "N" is also the behaviour when unset, made explicit here.
#  - register-device "N": API off. Config::no_register_device() makes common.rs get_api_server() return "", so
#    heartbeat/sysinfo/strategy sync, login and deploy never run (ui_interface.rs deploy_device fails closed).
#    The rendezvous registration (RegisterPk) still happens; the flag is only sent along in it.
#  - hide-proxy-settings "Y": hides the "Socks5/Http(s) Proxy" tile (settings_page.dart _hideProxy), the only mobile
#    entry to changeSocks5Proxy (why proxy-url is not locked: see LOCKED above).
BUILTIN = [
    ("hide-server-settings", "Y"),
    ("allow-deep-link-server-settings", "N"),
    ("register-device", "N"),
    ("hide-proxy-settings", "Y"),
]
edit(CFG, r'pub static ref BUILTIN_SETTINGS: RwLock<HashMap<String, String>> = [^\n]*',
     'pub static ref BUILTIN_SETTINGS: RwLock<HashMap<String, String>> = %s; // NEWDAYS: server lock' % rs_map(BUILTIN))
# Hard options: disable-account "Y" makes config::is_disable_account() true (bind.isDisableAccount() in Flutter), which
# hides every mobile login entry: the Account section (Login/Logout) and the note-at-end-of-connection switch in
# settings_page.dart, the session toolbar "Note" item (toolbar.dart), the Address book / Accessible devices tabs
# (peer_tab_model.dart, the only place their Login buttons live), and skips the account refresh (user_model.dart).
# Login cannot work anyway without the API (register-device=N). HARD_SETTINGS is otherwise only filled from a
# custom.txt signed with RustDesk's key (common.rs inserts keys, never clears), so it cannot be undone on the device.
# conn-type "incoming" (owner decision: the device is only ever controlled) makes config::is_incoming_only() true
# (bind.isIncomingOnly()). src/client.rs Client::_start, the entry of every outgoing session (remote, file transfer,
# view camera, terminal, port forward), then bails "Incoming only mode" before connecting, so ID, ID@host, direct IP
# and host:port are all refused. Its one exception, is_switch_sides_back, is always false on Android (switch sides is
# desktop-only, like the second incoming-only check in handle_hash). home_page.dart initPages() already skips the
# Connection tab for it. Nothing else on Android reads it: the server, the rendezvous registration and incoming
# sessions only test conn-type "outgoing". A signed custom.txt setting conn-type "outgoing" is unsupported.
HARD = [
    ("disable-account", "Y"),
    ("conn-type", "incoming"),
]
edit(CFG, r'pub static ref HARD_SETTINGS: RwLock<HashMap<String, String>> = [^\n]*',
     'pub static ref HARD_SETTINGS: RwLock<HashMap<String, String>> = %s; // NEWDAYS: server lock' % rs_map(HARD))
# Local options: enable-check-update "N" stops the start-up update check, which POSTs a device fingerprint to
# api.rustdesk.com (common.rs check_software_update reads LocalConfig::get_option -> OVERWRITE_LOCAL_SETTINGS first).
LOCAL_LOCKED = [
    ("enable-check-update", "N"),
]
edit(CFG, r'pub static ref OVERWRITE_LOCAL_SETTINGS: RwLock<HashMap<String, String>> = [^\n]*',
     'pub static ref OVERWRITE_LOCAL_SETTINGS: RwLock<HashMap<String, String>> = %s; // NEWDAYS: server lock' % rs_map(LOCAL_LOCKED))
# The QR scanner in the settings app bar opens the server dialog (with its clipboard import) for a "config=" code;
# hide it whenever the server settings are hidden. Nothing else on mobile reaches that dialog.
edit("flutter/lib/mobile/pages/settings_page.dart",
     r'final appBarActions = bind\.isDisableSettings\(\)[^\r\n]*\[ScanButton\(\)\];[^\r\n]*',
     "final appBarActions = bind.isDisableSettings() || bind.mainGetBuildinOption(key: kOptionHideServerSetting) == 'Y' ? [] : [ScanButton()]; // NEWDAYS: server lock")
# The Deploy tile needs the API; hide it when register-device is N (deploy_device would only fail anyway).
DEPLOY_IF = "if (isAndroid && !bind.isOutgoingOnly() && bind.mainGetBuildinOption(key: 'register-device') != 'N') // NEWDAYS: API off"
edit("flutter/lib/mobile/pages/settings_page.dart",
     r"if \(isAndroid && !bind\.isOutgoingOnly\(\)[^\r\n]*(?=\r?\n\s*SettingsTile\(\r?\n\s*title: Text\(translate\('Deploy'\)\))",
     DEPLOY_IF)
# id@server: LoginConfigHandler::initialize turns "ID@host?key=K" (and "ID@public") into a session through another
# rendezvous server and key (self.other_server, the only place it is set). Reduce every peer ID to the part before
# '@' first, whatever its source (typed, pasted, deep link, recents), so other_server is never set.
CLIENT = "src/client.rs"
ID_STRIP = ("        let mut id = id;\n"
            "        // NEWDAYS: server lock. Drop any \"@server?key=...\" / \"@public\" suffix: no session through another server.\n"
            "        id = id.split('@').next().unwrap_or_default().to_owned();\n"
            "        if id.contains(\"@\") {")
edit(CLIENT, r'        let mut id = id;\r?\n(?:        // NEWDAYS[^\r\n]*\r?\n        id = [^\r\n]*\r?\n)?        if id\.contains\("@"\) \{', ID_STRIP)
# Proxy: ui_interface.rs set_socks (Flutter main_set_socks, the proxy dialog's save) builds the Socks5Server from its
# arguments; make it always build the empty one, so on Android it stores "no proxy" (Config::set_socks(None)) whatever
# a dialog reached some other way passes. A proxy stored before would be overwritten by any call to it; with the tile
# hidden, nothing calls it. The other writers of Config2::socks are the IPC handler and ipc::set_socks/get_socks, which
# only a desktop UI process talks to (ui_interface calls ipc::set_socks only off Android/iOS); Android has no such
# client. The arguments are consumed so rustc reports no unused variables.
UI = "src/ui_interface.rs"
SOCKS_OFF = ("pub fn set_socks(proxy: String, username: String, password: String) {\n"
             "    // NEWDAYS: proxy lock. Ignore the arguments: never store a proxy (an empty one means \"none\").\n"
             "    let _ = (proxy, username, password);\n"
             "    let socks = config::Socks5Server::default();\n")
edit(UI, r'pub fn set_socks\(proxy: String, username: String, password: String\) \{\r?\n'
         r'(?:    let socks = config::Socks5Server \{\r?\n        proxy,\r?\n        username,\r?\n        password,\r?\n    \};\r?\n'
         r'|    // NEWDAYS[^\r\n]*\r?\n    let _ = [^\r\n]*\r?\n    let socks = config::Socks5Server::default\(\);\r?\n)',
     SOCKS_OFF)
# No Settings tab on Android (owner decision: our defaults only). HomePageState.initPages() adds SettingsPage last and
# unconditionally; skip it on Android, keep it elsewhere. Nothing else on Android opens SettingsPage (no route, push,
# deep link or notification does).
HOME = "flutter/lib/mobile/pages/home_page.dart"
NO_SETTINGS_TAB = "    if (!isAndroid) _pages.add(SettingsPage()); // NEWDAYS: no Settings tab on Android (defaults only)"
edit(HOME, r'^    (?:if \(!isAndroid\) )?_pages\.add\(SettingsPage\(\)\);[^\r\n]*', NO_SETTINGS_TAB, flags=re.M)
# Single screen on Android (owner decision): the Share screen only, no Connect or Chat tab and no tab bar. The
# Connection tab is already gone (conn-type=incoming above). The Android-only block of initPages() adds ChatPage then
# ServerPage; add ServerPage alone, leaving _chatPageTabIndex at -1 so isChatPageCurrentTab stays false (the AppBar
# title is the app name, incoming chat messages count as unread). BottomNavigationBar asserts 2+ items, so build none
# for a single page; _selectedIndex then stays 0 and the back button leaves the app as before. Incoming chat still
# works: chat_model.dart showChatIconOverlay() only skips its floating chat button while the bar's tab 1 is selected,
# and with no bar it always shows it (it opens the floating chat window). The client card's chat button selected tab 1
# through the bar (navigationBarKey); with no Chat tab it would do nothing, so it is hidden on Android.
NO_CHAT_TAB = "      _pages.add(ServerPage()); // NEWDAYS: Share screen only on Android (no Chat tab)"
edit(HOME, r'      _chatPageTabIndex = _pages\.length;\r?\n      _pages\.addAll\(\[ChatPage\(type: ChatPageType\.mobileMain\), ServerPage\(\)\]\);'
           r'|      _pages\.add\(ServerPage\(\)\); // NEWDAYS[^\r\n]*', NO_CHAT_TAB)
NO_TAB_BAR = "          bottomNavigationBar: _pages.length < 2 ? null : BottomNavigationBar( // NEWDAYS: no tab bar for one page"
edit(HOME, r'^          bottomNavigationBar: (?:_pages\.length < 2 \? null : )?BottomNavigationBar\([^\r\n]*', NO_TAB_BAR,
     flags=re.M)
SERVER_PAGE = "flutter/lib/mobile/pages/server_page.dart"
NO_CHAT_BUTTON = "child: isAndroid || client.isFileTransfer || !client.authorized // NEWDAYS: no Chat tab to open"
edit(SERVER_PAGE, r'child: (?:isAndroid \|\| )?client\.isFileTransfer \|\| !client\.authorized[^\r\n]*', NO_CHAT_BUTTON)
# Licence notice: AGPL-3.0 s5(d) asks an interactive UI to show Appropriate Legal Notices. Upstream shows them in
# Settings > About, which Android no longer has, so the Share screen gets one line at the bottom of its scroll view
# (after the spacer that ends the column), tappable to open our source. Plain English: no translate() key fits.
# 12 px; #555555 on the white light-theme background is 7.4:1, #B0B0B0 on the dark theme's #18191E is 8:1 (both above
# WCAG AA 4.5:1; the theme follows the system on Android). The builder's `context` picks the theme.
SOURCE_URL = "https://github.com/Newdays-Inc/newdays-remote"
NOTICE_IMPORT = "import 'package:url_launcher/url_launcher.dart' show launchUrl; // NEWDAYS: licence notice link"
edit(SERVER_PAGE, r"import 'package:provider/provider\.dart';(?:\r?\nimport 'package:url_launcher/[^\r\n]*// NEWDAYS[^\r\n]*)?",
     "import 'package:provider/provider.dart';\n" + NOTICE_IMPORT)
NOTICE = ("                        InkWell(onTap: () => launchUrl(Uri.parse('%s')), child: Padding("
          "padding: const EdgeInsets.all(8), child: Text('Based on RustDesk (AGPL-3.0). Source: %s', "
          "textAlign: TextAlign.center, style: TextStyle(fontSize: 12, color: Theme.of(context).brightness == "
          "Brightness.dark ? const Color(0xFFB0B0B0) : const Color(0xFF555555), "
          "decoration: TextDecoration.underline)))), // NEWDAYS: licence notice"
          % (SOURCE_URL, SOURCE_URL[len("https://"):]))
edit(SERVER_PAGE, r"SizedBox\.fromSize\(size: const Size\(0, 15\.0\)\),(?:\r?\n[^\r\n]*// NEWDAYS: licence notice)?",
     "SizedBox.fromSize(size: const Size(0, 15.0)),\n" + NOTICE)

# Self-check: re-read the patched files and confirm every lock is present (never prints the values).
with open(CFG, encoding="utf-8") as f:
    cfg_text = f.read()
for name, pairs in (("OVERWRITE_SETTINGS", LOCKED), ("BUILTIN_SETTINGS", BUILTIN),
                    ("OVERWRITE_LOCAL_SETTINGS", LOCAL_LOCKED), ("HARD_SETTINGS", HARD)):
    lines = re.findall(r'pub static ref %s: [^\n]*' % name, cfg_text)
    if len(lines) != 1 or "// NEWDAYS" not in lines[0]:
        fail(CFG + ": " + name + " must be declared once, with our initializer")
    line = re.search(r'pub static ref %s: RwLock<HashMap<String, String>> = [^\n]*' % name, cfg_text)
    if not line:
        fail(CFG + ": " + name + " initializer missing after edit")
    for k, v in pairs:
        if ('("%s".to_owned(), "%s".to_owned())' % (k, v)) not in line.group(0):
            fail(CFG + ": " + name + " does not lock '" + k + "' (value not echoed)")
with open("flutter/lib/mobile/pages/settings_page.dart", encoding="utf-8") as f:
    sp = f.read()
if "mainGetBuildinOption(key: kOptionHideServerSetting) == 'Y' ? [] : [ScanButton()]" not in sp:
    fail("settings_page.dart: QR scanner is not hidden")
if sp.count(DEPLOY_IF) != 1:
    fail("settings_page.dart: Deploy tile is not hidden")
with open(CLIENT, encoding="utf-8") as f:
    if f.read().count(ID_STRIP) != 1:
        fail(CLIENT + ": id@server is not blocked")
with open(UI, encoding="utf-8") as f:
    if f.read().count(SOCKS_OFF) != 1:
        fail(UI + ": set_socks still stores a proxy")
with open(HOME, encoding="utf-8") as f:
    home = f.read()
if home.count(NO_SETTINGS_TAB) != 1 or re.search(r'^\s*_pages\.add\(SettingsPage\(\)\);', home, re.M):
    fail(HOME + ": the Settings tab is still added on Android")
if home.count(NO_CHAT_TAB) != 1 or "ChatPage(type: ChatPageType.mobileMain)" in home or "_chatPageTabIndex = _pages" in home:
    fail(HOME + ": the Chat tab is still added on Android")
if home.count(NO_TAB_BAR) != 1:
    fail(HOME + ": the tab bar is still built for a single page")
with open(SERVER_PAGE, encoding="utf-8") as f:
    srv = f.read()
if srv.count(NO_CHAT_BUTTON) != 1:
    fail(SERVER_PAGE + ": the client card's chat button is still shown on Android")
if srv.count(NOTICE_IMPORT) != 1 or srv.count(NOTICE) != 1:
    fail(SERVER_PAGE + ": licence notice missing")

# ---------------------------------------------------------------------------------------------------------------
# Wave 5.2: the Newdays Support app (spec PHASE5 s4.2 flavors, s7.1 headless start and notification, s14 zero prompts,
# Support screen, chat). Flavors: dev = the stock UI (as before), pos = the Newdays Support app. Both share one
# applicationId and one librustdesk.so; every pos behaviour below is a one-line hook guarded by
# BuildConfig.NEWDAYS_POS (Kotlin) / isNewdaysPos (Dart, from `--flavor pos`), never a removal of dev behaviour.
# New code lives in new files (no merge conflicts): flutter/android/app/src/main/kotlin/ca/newdays/remote/,
# flutter/android/app/src/pos/ (manifest overlay and resources), flutter/lib/newdays/, flutter/assets/newdays_logo.svg,
# flutter/assets/LEGAL.txt, src/newdays.rs. Prompt map P1-P11: newdays/MODIFICATIONS.md.
def _read(path):
    with open(path, encoding="utf-8", newline="") as f:
        return f.read()

def _write(path, s):
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(s)

def hook(path, anchor, line, expect=1):
    """Insert `line` right after the line that is exactly `anchor`. `line` carries '// NEWDAYS: <tag>'; an existing
    line with the same tag right after the anchor is replaced (idempotent; the file's CRLF/LF is kept)."""
    tag = re.search(r'// NEWDAYS: (\S+)', line)
    if not tag:
        fail("hook line without a '// NEWDAYS: <tag>' marker: " + line[:60])
    pat = (r'(?m)^' + re.escape(anchor) + r'(\r?\n)'
           r'(?:[^\r\n]*// NEWDAYS: ' + re.escape(tag.group(1)) + r'[^\r\n]*\r?\n)?')
    s = _read(path)
    new, n = re.subn(pat, lambda m: anchor + m.group(1) + line + m.group(1), s)
    if n != expect:
        fail("%s: expected %d match(es) for hook anchor '%s', found %d (upstream changed?)" % (path, expect, anchor[:60], n))
    if new != s:
        _write(path, new)
    HOOKS.append((path, line))

def block(path, anchor, body, tag):
    """Insert the lines `body` between '// NEWDAYS: <tag> begin' and '... end' markers right after the line `anchor`
    (idempotent: an existing block with the same tag is replaced)."""
    s = _read(path)
    eol = "\r\n" if "\r\n" in s else "\n"
    text = eol.join(body) + eol
    pat = (r'(?m)^' + re.escape(anchor) + r'\r?\n'
           r'(?:[ \t]*// NEWDAYS: ' + re.escape(tag) + r' begin.*?// NEWDAYS: ' + re.escape(tag) + r' end[^\r\n]*\r?\n)?')
    new, n = re.subn(pat, lambda m: anchor + eol + text, s, flags=re.S)
    if n != 1:
        fail("%s: expected 1 match for block anchor '%s', found %d (upstream changed?)" % (path, anchor[:60], n))
    if new != s:
        _write(path, new)
    BLOCKS.append((path, text))

HOOKS, BLOCKS, REPLACED, ORIGINALS = [], [], [], []

def replace_line(path, original, patched):
    """Replace the whole line `original` by `patched` (which carries '// NEWDAYS'); idempotent."""
    pat = r'(?m)^(?:' + re.escape(original) + r'|' + re.escape(patched) + r')(?=\r?$)'
    edit(path, pat, patched)
    REPLACED.append((path, patched))
    ORIGINALS.append((path, original))

_KR = "flutter/android/app/src/main/kotlin/ca/newdays/remote/"
for f in ("src/newdays.rs",
          "flutter/android/app/src/pos/AndroidManifest.xml",
          "flutter/android/app/src/pos/res/drawable/launch_background.xml",
          "flutter/android/app/src/pos/res/drawable-v21/launch_background.xml",
          "flutter/android/app/src/pos/res/values/strings.xml",
          "flutter/android/app/src/main/res/drawable/newdays_stat.xml",
          _KR + "PosService.kt", _KR + "PosPolicy.kt", _KR + "PosEvents.kt", _KR + "PosNotification.kt",
          _KR + "NewdaysNative.kt", _KR + "NewdaysColors.kt", _KR + "chat/ChatOverlay.kt", _KR + "chat/ChatState.kt",
          _KR + "CapabilityPolicy.kt", _KR + "capture/CaptureSource.kt", _KR + "capture/MirrorCapture.kt",
          _KR + "capture/FrameCheck.kt", _KR + "capture/NewdaysCapture.kt", _KR + "capture/CaptureLifecycle.kt",
          _KR + "input/InputSink.kt", _KR + "input/InputLifecycle.kt", _KR + "input/HeldKeys.kt",
          _KR + "input/InjectInputSink.kt", _KR + "input/PointerMapper.kt", _KR + "input/KeyPlan.kt",
          _KR + "input/InjectQueue.kt", _KR + "input/InjectOutcome.kt",
          _KR + "input/NewdaysInput.kt", "flutter/android/app/src/dev/AndroidManifest.xml",
          _KR + "overlay/MouseRouter.kt", _KR + "overlay/OverlayModel.kt", _KR + "overlay/OverlayLifecycle.kt",
          _KR + "overlay/OverlayView.kt", _KR + "overlay/NewdaysOverlay.kt",
          "flutter/lib/newdays/support_app.dart", "flutter/lib/newdays/support_screen.dart",
          "flutter/lib/newdays/theme.dart", "flutter/lib/newdays/report_api.dart", "flutter/lib/newdays/report_screen.dart",
          "flutter/lib/newdays/primary_button.dart",
          _KR + "report/ReportText.kt", _KR + "report/IssueContract.kt", _KR + "report/IssueBridge.kt",
          _KR + "report/AndroidProviderAccess.kt", _KR + "report/PendingReports.kt", _KR + "report/ReportSender.kt",
          _KR + "report/RetryTriggers.kt", _KR + "report/NewdaysReports.kt", _KR + "report/ReportChannel.kt",
          "newdays/harness/settings.gradle", "newdays/harness/build.gradle", "newdays/harness/app/build.gradle",
          "newdays/harness/app/src/main/AndroidManifest.xml",
          "newdays/harness/app/src/main/kotlin/ca/newdays/fleet/remote/harness/FakeIssueProvider.kt",
          "newdays/harness/app/src/main/kotlin/ca/newdays/fleet/remote/harness/FakeOutbox.kt",
          "newdays/harness/app/src/main/kotlin/ca/newdays/fleet/remote/harness/HarnessActivity.kt",
          "newdays/harness/app/src/main/kotlin/ca/newdays/fleet/remote/harness/ControlClient.kt",
          _KR + "control/ControlContract.kt", _KR + "control/PasswordGenerator.kt", _KR + "control/ControlState.kt",
          _KR + "control/ControlStore.kt", _KR + "control/PasswordController.kt", _KR + "control/ControlDispatcher.kt",
          _KR + "control/KeystoreSecretBox.kt", _KR + "control/NewdaysControl.kt", _KR + "control/ControlProvider.kt",
          "newdays/auth/Cargo.toml", "newdays/auth/src/lib.rs",
          "flutter/assets/newdays_logo.svg", "flutter/assets/LEGAL.txt"):
    if not os.path.isfile(f):
        fail("Newdays file missing: " + f)

# Gradle: product flavors dev/pos (same applicationId; SUNMI grants are per package), BuildConfig.NEWDAYS_POS (AGP 8
# generates BuildConfig only when asked), JUnit for the JVM tests in app/src/test.
# Wave 5.9: the issue hand-off target per flavor and the certificate pin (BuildConfig.OWN_CERT_SHA256, s4.6). The pin
# is a public certificate fingerprint (CI passes the dev certificate's; see the workflow), never a secret.
UPDATER_AUTHORITY, UPDATER_PACKAGE = "ca.newdays.fleet.updater.issues", "ca.newdays.fleet.updater"
HARNESS_AUTHORITY, HARNESS_PACKAGE = "ca.newdays.fleet.remote.harness.issues", "ca.newdays.fleet.remote.harness"
OWN_CERT = os.environ.get("NEWDAYS_OWN_CERT_SHA256", "").strip().lower()
if OWN_CERT and not re.fullmatch(r"[0-9a-f]{64}", OWN_CERT):
    fail("NEWDAYS_OWN_CERT_SHA256 must be empty or 64 hex digits (a certificate SHA-256)")
GRADLE = "flutter/android/app/build.gradle"
block(GRADLE, '    namespace "com.carriez.flutter_hbb"', [
    '    // NEWDAYS: flavors begin (spec PHASE5 s4.2): dev = stock UI, pos = Newdays Support app; one applicationId.',
    '    buildFeatures { buildConfig true }',
    '    flavorDimensions "newdays"',
    '    productFlavors {',
    '        dev { dimension "newdays"; buildConfigField "boolean", "NEWDAYS_POS", "false" }',
    '        pos { dimension "newdays"; buildConfigField "boolean", "NEWDAYS_POS", "true" }',
    # Wave 5.9 (spec s4.6, PHASE4 s6.5): who receives an issue report. pos: fixed to the updater; dev: the test
    # harness app (newdays/harness). The pin is baked for the build being made (both CI APKs are dev-signed).
    '        dev { buildConfigField "String", "ISSUE_AUTHORITY", \'"%s"\'; buildConfigField "String", "ISSUE_PACKAGE", \'"%s"\' }'
    % (HARNESS_AUTHORITY, HARNESS_PACKAGE),
    '        pos { buildConfigField "String", "ISSUE_AUTHORITY", \'"%s"\'; buildConfigField "String", "ISSUE_PACKAGE", \'"%s"\' }'
    % (UPDATER_AUTHORITY, UPDATER_PACKAGE),
    # Wave 5.3 (s4.5): who may call the ControlProvider besides the updater. dev: also the test harness; pos: never.
    '        dev { buildConfigField "boolean", "CONTROL_ALLOW_HARNESS", "true" }',
    '        pos { buildConfigField "boolean", "CONTROL_ALLOW_HARNESS", "false" }',
    '    }',
    '    defaultConfig { buildConfigField "String", "OWN_CERT_SHA256", \'"%s"\' }' % OWN_CERT,
    '    // NEWDAYS: flavors end',
], "flavors")
# Wave 5.6: without key.properties the release build is UNSIGNED (the tagged release job; the real key never reaches
# GitHub, spec s5, and tools/sign-remote.ps1 signs offline). Upstream's `signingConfig signingConfigs.release` has a null
# storeFile in that case, which AGP rejects (validateSigningRelease). With key.properties (the dev build) nothing changes.
replace_line(GRADLE, "            signingConfig signingConfigs.release",
             "            signingConfig keystoreProperties['storeFile'] ? signingConfigs.release : null // NEWDAYS: unsigned-release (no key.properties = unsigned APK, signed offline)")
hook(GRADLE, '    implementation "rustls:rustls-platform-verifier:0.1.1"',
     "    testImplementation 'junit:junit:4.13.2'; testImplementation 'org.json:json:20240303' // NEWDAYS: junit (JVM tests of ca.newdays.remote; real org.json, android.jar only has stubs)")

# Rust: src/newdays.rs (JNI lockOption/sendChat, chat and session-end events to MainService). The connection manager
# hands every chat message and every session end to it as well as to the Flutter UI (which may not be running).
hook("src/lib.rs", 'mod ui_cm_interface;',
     '#[cfg(target_os = "android")] mod newdays; // NEWDAYS: module src/newdays.rs')
hook("src/flutter.rs", '        fn new_message(&self, id: i32, text: String) {',
     '            #[cfg(target_os = "android")] crate::newdays::on_chat_message(id, &text); // NEWDAYS: chat-to-service (pos chat window)')
hook("src/flutter.rs", '        fn remove_connection(&self, id: i32, close: bool) {',
     '            #[cfg(target_os = "android")] crate::newdays::on_remove_connection(id); // NEWDAYS: session-end-to-service (pos chat window)')

KT = "flutter/android/app/src/main/kotlin/com/carriez/flutter_hbb/"
MS, MA, BR = KT + "MainService.kt", KT + "MainActivity.kt", KT + "BootReceiver.kt"
# MainService: options/config dir/clipboard before the server starts; headless start (P2); no consent (P2); chat and
# session events; minimal notification (s7.1); no stock channel; no per-connection notifications (s7.1, P8).
hook(MS, '        FFI.init(this)',
     '        if (BuildConfig.NEWDAYS_POS) ca.newdays.remote.PosService.onServiceCreate(this) // NEWDAYS: pos-create (forced options, config dir, clipboard)')
hook(MS, '        super.onStartCommand(intent, flags, startId)',
     '        if (BuildConfig.NEWDAYS_POS) return ca.newdays.remote.PosService.onStartCommand(this) // NEWDAYS: pos-headless-start (never the MediaProjection consent, P2)')
replace_line(MS, '        FFI.startServer(configPath, homePath, "")',
             '        if (!BuildConfig.NEWDAYS_POS || ca.newdays.remote.PosService.serverAllowed) FFI.startServer(configPath, homePath, "") // NEWDAYS: pos-fail-closed (no server unless the forced options hold)')
# Upstream 1.5.4 (#17064) syncs enable-keyboard with the accessibility InputService: FFI.setInputServiceOpen ->
# main_set_option -> switch_permission_all("keyboard", open) on every LIVE connection. pos has no InputService (isOpen is
# always false) and locks enable-keyboard=Y in OVERWRITE_SETTINGS, so in pos the call could only switch the keyboard
# permission off on live sessions (and with it all Android input, connection.rs). Skipped in pos, not passed `true`:
# the lock already gives every new session the permission, and skipping sends nothing to live sessions. dev unchanged.
IS = KT + "InputService.kt"
replace_line(MS, '        FFI.setInputServiceOpen(InputService.isOpen)',
             '        if (!BuildConfig.NEWDAYS_POS) FFI.setInputServiceOpen(InputService.isOpen) // NEWDAYS: pos-keep-keyboard (no keyboard sync from InputService in pos; enable-keyboard is locked Y)')
replace_line(IS, '        FFI.setInputServiceOpen(isOpen)',
             '        if (!BuildConfig.NEWDAYS_POS) FFI.setInputServiceOpen(isOpen) // NEWDAYS: pos-keep-keyboard-input (no keyboard sync from InputService in pos; enable-keyboard is locked Y)')
hook(MS, '    override fun onDestroy() {',
     '        if (BuildConfig.NEWDAYS_POS) ca.newdays.remote.PosService.onServiceDestroy() // NEWDAYS: pos-destroy (remove the chat window)')
hook(MS, '    private fun requestMediaProjection(recovery: Boolean = false) {',
     '        if (BuildConfig.NEWDAYS_POS) return // NEWDAYS: P2-service (no MediaProjection consent in pos)')
hook(MS, '    fun rustSetByName(name: String, arg1: String, arg2: String) {',
     '        if (BuildConfig.NEWDAYS_POS && ca.newdays.remote.PosService.onRustSetByName(this, name, arg1)) return // NEWDAYS: pos-events (chat window, sessions)')
hook(MS, '    private fun createForegroundNotification() {',
     '        if (BuildConfig.NEWDAYS_POS) { ca.newdays.remote.PosNotification.startForeground(this); return } // NEWDAYS: pos-notification (s7.1)')
replace_line(MS, '        notificationChannel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {',
             '        notificationChannel = if (!BuildConfig.NEWDAYS_POS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { // NEWDAYS: no stock channel in pos')
replace_line(MS, '                        onClientAuthorizedNotification(id, type, username, peerId)',
             '                        if (!BuildConfig.NEWDAYS_POS) onClientAuthorizedNotification(id, type, username, peerId) // NEWDAYS: no per-connection notification in pos')
replace_line(MS, '                        loginRequestNotification(id, type, username, peerId)',
             '                        if (!BuildConfig.NEWDAYS_POS) loginRequestNotification(id, type, username, peerId) // NEWDAYS: no accept prompt notification in pos (P8)')
replace_line(MS, '                            voiceCallRequestNotification(id, "Voice Call Request", username, peerId)',
             '                            if (!BuildConfig.NEWDAYS_POS) voiceCallRequestNotification(id, "Voice Call Request", username, peerId) // NEWDAYS: no voice call prompt in pos (P11)')
# MainActivity: clipboard manager without the UI; start the service when the app opens; no consent (P2); refuse every
# prompting channel method (P2-P7, P9); no floating window (P10).
hook(MA, '            get() = _rdClipboardManager;',
     '        fun newdaysSetClipboardManager(m: RdClipboardManager) { _rdClipboardManager = m } // NEWDAYS: clipboard-setter (pos; logic in ca.newdays.remote.PosService)')
hook(MA, '        super.onCreate(savedInstanceState)',
     '        if (BuildConfig.NEWDAYS_POS) ca.newdays.remote.PosService.ensureRunning(this) // NEWDAYS: pos-start-on-open')
hook(MA, '    private fun requestMediaProjection() {',
     '        if (BuildConfig.NEWDAYS_POS) return // NEWDAYS: P2-activity (no MediaProjection consent in pos)')
hook(MA, '        flutterMethodChannel.setMethodCallHandler { call, result ->',
     '            if (BuildConfig.NEWDAYS_POS && !ca.newdays.remote.PosPolicy.isChannelMethodAllowed(call.method)) { result.success(false); return@setMethodCallHandler } // NEWDAYS: pos-channel-guard (zero prompts)')
replace_line(MA, '        if (!disableFloatingWindow && MainService.isReady) {',
             '        if (!BuildConfig.NEWDAYS_POS && !disableFloatingWindow && MainService.isReady) { // NEWDAYS: P10 no floating window in pos')
# BootReceiver: pos starts on boot and after an update, without the start-on-boot setting, permission checks or toast.
hook(BR, '    override fun onReceive(context: Context, intent: Intent) {',
     '        if (BuildConfig.NEWDAYS_POS) { ca.newdays.remote.PosService.onBroadcast(context, intent.action); return } // NEWDAYS: pos-boot (boot and MY_PACKAGE_REPLACED, no toast)')
# Flutter: the pos APK runs the Newdays Support app instead of the stock UI, before any upstream start-up code.
MAIN_DART = "flutter/lib/main.dart"
hook(MAIN_DART, "import 'models/platform_model.dart';",
     "import 'newdays/support_app.dart'; // NEWDAYS: pos-import")
hook(MAIN_DART, 'void runMobileApp() async {',
     '  if (isNewdaysPos) { await runNewdaysSupportApp(); return; } // NEWDAYS: pos-ui (Newdays Support app, s14)')

# ---------------------------------------------------------------------------------------------------------------
# Wave 5.5: consent-free capture and input with the SUNMI Remote Control grant (spec PHASE5 s7.1, s2.7), both flavors.
# CapabilityPolicy (ca.newdays.remote) picks the path per session: CAPTURE_VIDEO_OUTPUT -> MirrorCapture (DisplayManager
# AUTO_MIRROR|PUBLIC into an ImageReader, frames to the same FFI.onVideoFrameUpdate as stock), INJECT_EVENTS ->
# InjectInputSink (untargeted InputManager.injectInputEvent). Without a grant: pos `none` (never a dialog), dev
# upstream's MediaProjection and accessibility paths, untouched. The permissions are declared by the flavor manifest
# overlays (src/dev, src/pos).
# MainService: a helper method (block) + start/stop/destroy hooks around upstream's capture; the three InputService
# calls run only when NewdaysInput did not inject.
block(MS, '    private var isHalfScale: Boolean? = null;', [
    '    // NEWDAYS: capture begin (wave 5.5, spec PHASE5 s7.1; logic in ca.newdays.remote.capture.NewdaysCapture)',
    '    // Consent-free capture chosen by CapabilityPolicy (SUNMI CAPTURE_VIDEO_OUTPUT): MirrorCapture feeds the same',
    '    // FFI.onVideoFrameUpdate path as the stock ImageReader. Null: not ours, the stock MediaProjection path runs (dev).',
    '    // False: no capture (pos without the grant: `none`, never the consent).',
    '    // Raw frames are enabled BEFORE the mirror starts or resumes, so its first frame reaches the core.',
    '    // On success this repeats the bookkeeping at the end of upstream startCapture (_isStart, raw frames, clipboard):',
    '    // if upstream adds a step there, add it here too.',
    '    private fun newdaysStartCapture(): Boolean? {',
    '        updateScreenInfo(resources.configuration.orientation)',
    '        FFI.setFrameRawEnable("video", true)',
    '        val started = ca.newdays.remote.capture.NewdaysCapture.start(this, SCREEN_INFO.width, SCREEN_INFO.height, SCREEN_INFO.dpi)',
    '        if (started != true) FFI.setFrameRawEnable("video", false)',
    '        if (started == true) {',
    '            _isStart = true',
    '            MainActivity.rdClipboardManager?.setCaptureStarted(true)',
    '        }',
    '        return started',
    '    }',
    '    // NEWDAYS: capture end',
], "capture")
hook(MS, '    private fun startCapture(inVoiceCall: Boolean): Boolean {',
     '        if (!isStart) newdaysStartCapture()?.let { return it } // NEWDAYS: capture-start (mirror, or none in pos; null = the stock MediaProjection path)')
hook(MS, '    fun stopCapture() {',
     '        ca.newdays.remote.capture.NewdaysCapture.stop() // NEWDAYS: capture-stop (stop the mirror frames; it is freed 30 s after the last session)')
hook(MS, '                Log.d(logTag, "from rust:stop_capture")',
     '                ca.newdays.remote.capture.NewdaysCapture.onSessionsEnded() // NEWDAYS: capture-sessions-ended (every session ended: retry the mirror and re-decide input next time)')
# Every session end (Rust remove_connection, src/newdays.rs; both flavors): release that session's held finger/keys.
hook(MS, '        when (name) {',
     '            ca.newdays.remote.PosEvents.EVT_REMOVE_CONNECTION -> ca.newdays.remote.input.NewdaysInput.releaseHeld() // NEWDAYS: input-session-end (lift a held finger and keys)')
# pos keeps capture at the real screen size (scale 1): no mid-session coordinate change between Rust, the supporter's
# client and injection (CapabilityPolicy.halfScale; wave 5.5 device test: clicks landed scaled twice).
replace_line(MS, '                val halfScale = arg1.toBoolean()',
             '                val halfScale = ca.newdays.remote.CapabilityPolicy.halfScale(BuildConfig.NEWDAYS_POS, arg1.toBoolean()) // NEWDAYS: pos-full-scale (capture and input at scale 1 in pos)')
hook(MS, '        super.onDestroy()',
     '        ca.newdays.remote.capture.NewdaysCapture.release() // NEWDAYS: capture-release (free the mirror with the service)')
replace_line(MS, '                    InputService.ctx?.onTouchInput(mask, x, y)',
             '                    if (!ca.newdays.remote.input.NewdaysInput.touch(this, mask, x, y)) InputService.ctx?.onTouchInput(mask, x, y) // NEWDAYS: input-touch (INJECT_EVENTS, else stock)')
replace_line(MS, '                    InputService.ctx?.onMouseInput(mask, x, y)',
             '                    if (!ca.newdays.remote.input.NewdaysInput.mouse(this, mask, x, y)) InputService.ctx?.onMouseInput(mask, x, y) // NEWDAYS: input-mouse (INJECT_EVENTS, else stock)')
replace_line(MS, '        InputService.ctx?.onKeyEvent(input)',
             '        if (!ca.newdays.remote.input.NewdaysInput.key(this, input)) InputService.ctx?.onKeyEvent(input) // NEWDAYS: input-key (INJECT_EVENTS, else stock)')

# ---------------------------------------------------------------------------------------------------------------
# Wave 5.9: "Report an issue" (spec PHASE5 s14.4, s4.6; the code is ca.newdays.remote.report and flutter/lib/newdays).
# Both flavors: pending reports are retried at service start and every 15 min while the service runs (MainService),
# and the Flutter report screen reaches the Kotlin ReportText / sender through its own platform channel (MainActivity).
hook(MS, '        createForegroundNotification()',
     '        ca.newdays.remote.report.NewdaysReports.onServiceStart(this) // NEWDAYS: report-service-start (retry pending reports now and every 15 min)')
# Chained after the capture-release hook (its own anchor, super.onDestroy(), already carries that hook).
hook(MS, '        ca.newdays.remote.capture.NewdaysCapture.release() // NEWDAYS: capture-release (free the mirror with the service)',
     '        ca.newdays.remote.report.NewdaysReports.onServiceStop() // NEWDAYS: report-service-stop (stop the 15-min retry timer)')
hook(MA, '        super.configureFlutterEngine(flutterEngine)',
     '        ca.newdays.remote.report.ReportChannel.register(this, flutterEngine.dartExecutor.binaryMessenger) // NEWDAYS: report-channel (ReportText, send, retry)')
# dev (stock UI): the report screen is reached from a link under the Share screen's licence notice, so the hand-off
# can be tested with the harness (checklist row 26a: dev + harness). pos never builds the Share screen.
hook(SERVER_PAGE, NOTICE_IMPORT,
     "import '../../newdays/report_screen.dart' show ReportScreen; // NEWDAYS: dev-report-import (wave 5.9)")
hook(SERVER_PAGE, NOTICE,
     "                        TextButton(onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => "
     "const ReportScreen())), child: const Text('Report an issue')), // NEWDAYS: dev-report-entry (wave 5.9, row 26a)")

# ---------------------------------------------------------------------------------------------------------------
# Wave 5.3: device password and the updater interface (spec PHASE5 s4.3-s4.5; code: ca.newdays.remote.control,
# src/newdays.rs, newdays/auth). Both flavors.
# MainService: after FFI.startServer (the report hook follows createForegroundNotification()), generate the first-run
# password, set the active one in the core if needed, install the grace of a committed rotation; on destroy,
# serverRunning becomes false. Chained after the wave 5.9 hooks (their anchors already carry them).
hook(MS, '        ca.newdays.remote.report.NewdaysReports.onServiceStart(this) // NEWDAYS: report-service-start (retry pending reports now and every 15 min)',
     '        ca.newdays.remote.control.NewdaysControl.onServiceStart(this) // NEWDAYS: control-service-start (first-run password, re-apply, rotation grace)')
hook(MS, '        ca.newdays.remote.report.NewdaysReports.onServiceStop() // NEWDAYS: report-service-stop (stop the 15-min retry timer)',
     '        ca.newdays.remote.control.NewdaysControl.onServiceStop() // NEWDAYS: control-service-stop (serverRunning false)')
# connection.rs: during a committed rotation the PREVIOUS password is accepted too (s4.4), until finishRotation or 24 h
# after the commit (newdays/auth). First statement of validate_password; only while permanent passwords are enabled
# (pos forces use-permanent-password); the stock check of a password (validate_password_plain: the client's hash over
# the current salt and challenge) and the stock audit value of the permanent password.
CONN = "src/server/connection.rs"
hook(CONN, '    fn validate_password(&mut self, allow_permanent_password: bool) -> bool {',
     '        #[cfg(target_os = "android")] { if password::permanent_enabled() && crate::newdays::rotation_grace_accepts(&self.hash.salt, |h1| self.verify_h1(h1)) { self.set_conn_audit_primary_auth(ConnAuditPrimaryAuth::PermanentPassword); return true; } } // NEWDAYS: rotation-grace (PHASE5 s4.4: the previous password, kept as its salted hash, until finishRotation, at most 24 h)')

# ---------------------------------------------------------------------------------------------------------------
# Wave 5.4: the supporter overlay (spec PHASE5 s6; code: ca.newdays.remote.overlay), both flavors. The mouse router runs
# inside NewdaysInput (the existing input-touch / input-mouse lines), so no input hook changes. MainService: observe the
# authorized session starts (add_connection) and every session end (newdays_remove_connection) right after the pos
# events hook (pos consumes only chat there), the end of all screen sessions (stop_capture, after the capture hook) and
# the service's end (after the control-service-stop line). Chained after existing hooks (their anchors carry them).
hook(MS, '        if (BuildConfig.NEWDAYS_POS && ca.newdays.remote.PosService.onRustSetByName(this, name, arg1)) return // NEWDAYS: pos-events (chat window, sessions)',
     '        ca.newdays.remote.overlay.NewdaysOverlay.onRustEvent(this, name, arg1) // NEWDAYS: overlay-session-events (show the overlay while a session is authorized)')
hook(MS, '                ca.newdays.remote.capture.NewdaysCapture.onSessionsEnded() // NEWDAYS: capture-sessions-ended (every session ended: retry the mirror and re-decide input next time)',
     '                ca.newdays.remote.overlay.NewdaysOverlay.onAllSessionsEnded() // NEWDAYS: overlay-sessions-ended (no screen session left: remove the overlay and its ink)')
hook(MS, '        ca.newdays.remote.control.NewdaysControl.onServiceStop() // NEWDAYS: control-service-stop (serverRunning false)',
     '        ca.newdays.remote.overlay.NewdaysOverlay.onServiceStop() // NEWDAYS: overlay-service-stop (no overlay window outlives the service)')

# Self-check: every hook, block and replaced line is present exactly once.
for path, line in HOOKS + REPLACED:
    if _read(path).replace("\r\n", "\n").count(line + "\n") != 1:
        fail("%s: Newdays hook missing or duplicated: %s" % (path, line.strip()[:70]))
for path, text in BLOCKS:
    if _read(path).replace("\r\n", "\n").count(text.replace("\r\n", "\n")) != 1:
        fail("%s: Newdays block missing or duplicated" % path)
for path, original in ORIGINALS:
    if re.search(r'(?m)^' + re.escape(original) + r'\r?$', _read(path)):
        fail("%s: unpatched line left: %s" % (path, original.strip()[:70]))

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
print("server config applied (3 values set, locked: %s; local: %s; built-in: %s; hard: %s; id@server blocked; "
      "proxy setter off; Android: Share screen only (no Settings/Connect/Chat tab, no tab bar), licence notice)"
      % (", ".join(k for k, _ in LOCKED), ", ".join(k for k, _ in LOCAL_LOCKED), ", ".join(k for k, _ in BUILTIN),
         ", ".join(k for k, _ in HARD)))
print("wave 5.2/5.5/5.9/5.3/5.4 applied: flavors dev/pos, %d hooks, %d replaced lines, %d blocks (pos: Newdays Support app, "
      "zero prompts, headless start, minimal notification, native chat window; both: SUNMI mirror capture and injected "
      "input when granted, Report an issue, device password, rotation grace and ControlProvider, supporter overlay; certificate pin %s)"
      % (len(HOOKS), len(REPLACED), len(BLOCKS), "set" if OWN_CERT else "EMPTY (hand-off fails closed)"))
PY
