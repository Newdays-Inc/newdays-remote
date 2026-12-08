#!/usr/bin/env python3
# NEWDAYS: checks a merged (text) AndroidManifest.xml of the dev or pos flavor (spec PHASE5 s10 row 5.2: pos has the
# LAUNCHER entry, no accessibility service, no mediaProjection FGS type; s7.1, s14.2; wave 5.5: both declare
# CAPTURE_VIDEO_OUTPUT and INJECT_EVENTS, neither CAPTURE_SECURE_VIDEO_OUTPUT; wave 5.9: the SUBMIT_ISSUE signature
# permission declared and requested, allowBackup off, the issue provider's package in <queries>; wave 5.3: the
# REMOTE_CONTROL signature permission and the ControlProvider behind it; wave 5.4: WRITE_SETTINGS in dev only). Used by the unit job on every
# PR (Gradle's processXxxDebugManifest output); the android job checks the built APKs again with aapt2.
# Usage: check_manifest.py pos|dev path/to/AndroidManifest.xml. Exit 1 with ::error:: lines on any failure.
# Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
PKG = "com.carriez.flutter_hbb"


def name(el):
    n = el.get(A + "name", "")
    return PKG + n if n.startswith(".") else n


def main():
    flavor, path = sys.argv[1], sys.argv[2]
    root = ET.parse(path).getroot()
    app = root.find("application")
    errors = []

    def err(msg):
        errors.append("%s: %s" % (flavor, msg))

    perms = {name(p) for p in root.iter("uses-permission")}
    comps = {}
    for tag in ("activity", "activity-alias", "service", "receiver"):
        for el in app.iter(tag):
            comps[name(el)] = el
    actions = {name(a) for a in app.iter("action")}
    launcher = any(name(c) == "android.intent.category.LAUNCHER" for c in app.iter("category"))
    accessibility = [n for n, el in comps.items()
                     if el.get(A + "permission") == "android.permission.BIND_ACCESSIBILITY_SERVICE"]
    main_service = comps.get(PKG + ".MainService")
    fgs = set((main_service.get(A + "foregroundServiceType", "") if main_service is not None else "").split("|"))

    if not launcher:
        err("no LAUNCHER entry")
    # Wave 5.5 (s7.1, s2.7), both flavors: the SUNMI Remote Control permissions for consent-free capture and input.
    for p in ("CAPTURE_VIDEO_OUTPUT", "INJECT_EVENTS"):
        if "android.permission." + p not in perms:
            err("%s not declared (wave 5.5: SUNMI capture/input)" % p)
    # Provisional until open question 7: FLAG_SECURE windows stay out of the mirror, so the secure capture permission
    # is not declared (ca.newdays.remote.CapabilityPolicy.MIRROR_FLAGS has no VIRTUAL_DISPLAY_FLAG_SECURE either).
    if "android.permission.CAPTURE_SECURE_VIDEO_OUTPUT" in perms:
        err("CAPTURE_SECURE_VIDEO_OUTPUT declared (FLAG_SECURE windows must stay hidden, s7.1)")
    if main_service is None:
        err("MainService missing")
    # Wave 5.9 (s4.6, s14.4; PHASE4 s6.5), both flavors: the issue hand-off permission, declared here too (signature)
    # and requested; the pending reports file is never backed up.
    submit = "ca.newdays.fleet.permission.SUBMIT_ISSUE"
    if submit not in perms:
        err("%s not requested (wave 5.9)" % submit)
    declared = {name(p): p.get(A + "protectionLevel", "") for p in root.iter("permission")}
    if declared.get(submit) != "signature":
        err("%s not declared with protectionLevel signature: %r" % (submit, declared.get(submit)))
    if app.get(A + "allowBackup") != "false":
        err("allowBackup is not false (pending reports, s14.4)")
    queried = {p.get(A + "name", "") for q in root.iter("queries") for p in q.iter("package")}
    issue_pkg = "ca.newdays.fleet.updater" if flavor == "pos" else "ca.newdays.fleet.remote.harness"
    if issue_pkg not in queried:
        err("%s not in <queries> (issue provider check, wave 5.9)" % issue_pkg)
    # Wave 5.3 (s4.5), both flavors: the updater interface. The signature permission declared here too, the provider
    # exported only behind it, and the updater visible (the provider's caller check looks up its packages).
    control = "ca.newdays.fleet.permission.REMOTE_CONTROL"
    if declared.get(control) != "signature":
        err("%s not declared with protectionLevel signature: %r" % (control, declared.get(control)))
    providers = {name(p): p for p in app.iter("provider")}
    cp = providers.get("ca.newdays.remote.control.ControlProvider")
    if cp is None:
        err("ControlProvider not declared (wave 5.3)")
    else:
        if cp.get(A + "authorities") != "ca.newdays.fleet.remote.control":
            err("ControlProvider authority is %r" % cp.get(A + "authorities"))
        if cp.get(A + "exported") != "true":
            err("ControlProvider is not exported")
        if cp.get(A + "permission") != control:
            err("ControlProvider is not protected by %s: %r" % (control, cp.get(A + "permission")))
    if "ca.newdays.fleet.updater" not in queried:
        err("ca.newdays.fleet.updater not in <queries> (ControlProvider caller check, wave 5.3)")
    if flavor == "pos":
        if accessibility:
            err("accessibility service declared (P3): %s" % ", ".join(accessibility))
        for c in ("InputService", "FloatingWindowService", "PermissionRequestTransparentActivity"):
            if PKG + "." + c in comps:
                err("%s declared (P2/P3/P10)" % c)
        for p in ("RECORD_AUDIO", "FOREGROUND_SERVICE_MEDIA_PROJECTION", "FOREGROUND_SERVICE_MICROPHONE"):
            if "android.permission." + p in perms:
                err("%s declared (P2/P11)" % p)
        # Wave 5.4: the show-taps probe's WRITE_SETTINGS is dev only (pos: zero prompts, nothing to grant).
        if "android.permission.WRITE_SETTINGS" in perms:
            err("WRITE_SETTINGS declared (dev only, s6.4 probe)")
        for p in ("POST_NOTIFICATIONS", "SYSTEM_ALERT_WINDOW", "FOREGROUND_SERVICE_SPECIAL_USE"):
            if "android.permission." + p not in perms:
                err("%s must stay declared" % p)
        if fgs != {"specialUse"}:
            err("MainService foregroundServiceType is not specialUse only (s7.1): %s" % "|".join(sorted(fgs)))
        for a in ("android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED"):
            if a not in actions:
                err("no %s start (s14.2)" % a)
    elif flavor == "dev":
        if PKG + ".InputService" not in comps:
            err("InputService missing (dev must stay stock)")
        if not {"specialUse", "mediaProjection", "microphone"} <= fgs:
            err("MainService foregroundServiceType lost stock types: %s" % "|".join(sorted(fgs)))
        if "android.permission.RECORD_AUDIO" not in perms:
            err("RECORD_AUDIO missing (dev must stay stock)")
        if "android.permission.WRITE_SETTINGS" not in perms:
            err("WRITE_SETTINGS missing (dev show-taps probe, s6.4)")
    else:
        err("unknown flavor")

    for e in errors:
        print("::error::" + e)
    if not errors:
        print("%s merged manifest OK: %s" % (flavor, path))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
