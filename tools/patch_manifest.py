#!/usr/bin/env python3
"""Patch the decoded base APK: swap the TWA launcher for the native WebView activity.

Run against the apktool output directory. Edits AndroidManifest.xml and apktool.yml
in place and fails loudly if the expected anchors are missing (so a silently
different base APK can never produce a wrong build).
"""
import sys
import os

ACTIVITY_XML = (
    '<activity android:name="com.codeprint.tasks.WebViewActivity"'
    ' android:exported="true"'
    ' android:label="@string/launcherName"'
    ' android:launchMode="singleTask"'
    ' android:configChanges="orientation|screenSize|keyboardHidden|smallestScreenSize|screenLayout|uiMode|density|fontScale"'
    ' android:windowSoftInputMode="adjustResize"'
    ' android:theme="@android:style/Theme.Material.Light.NoActionBar"'
    ' android:importantForAutofill="noExcludeDescendants"'
    ' android:hardwareAccelerated="true">\n'
    '            <intent-filter>\n'
    '                <action android:name="android.intent.action.MAIN"/>\n'
    '                <category android:name="android.intent.category.LAUNCHER"/>\n'
    '            </intent-filter>\n'
    '            <intent-filter>\n'
    '                <action android:name="android.intent.action.VIEW"/>\n'
    '                <category android:name="android.intent.category.DEFAULT"/>\n'
    '                <category android:name="android.intent.category.BROWSABLE"/>\n'
    '                <data android:scheme="https" android:host="@string/hostName"'
    ' android:pathPrefix="/a/d2775a0d4cf672e3a99fe3e9de5feb9b/"/>\n'
    '            </intent-filter>\n'
    '        </activity>'
)

VERSION_CODE = "8"
VERSION_NAME = "2.0"
BASE_PACKAGE = "com.codeprint.tasks"
TARGET_PACKAGE = os.environ.get("PACKAGE", BASE_PACKAGE).strip() or BASE_PACKAGE


def patch_manifest(path):
    with open(path, encoding="utf-8") as fh:
        xml = fh.read()

    if "com.codeprint.tasks.WebViewActivity" in xml:
        print("manifest already patched")
        return

    anchor = '<application android:allowBackup="true"'
    if xml.count(anchor) != 1:
        raise SystemExit("unexpected <application> tag: %d matches" % xml.count(anchor))
    xml = xml.replace(
        anchor,
        '<application android:importantForAutofill="noExcludeDescendants" android:allowBackup="true"',
    )

    start = xml.find('<activity android:alwaysRetainTaskState="true"')
    if start < 0:
        raise SystemExit("TWA launcher activity not found in manifest")
    end = xml.find("</activity>", start)
    if end < 0:
        raise SystemExit("could not find end of TWA launcher activity")
    end += len("</activity>")

    xml = xml[:start] + ACTIVITY_XML + xml[end:]

    with open(path, "w", encoding="utf-8") as fh:
        fh.write(xml)
    print("manifest patched")


def patch_filepaths(root):
    """The share sheet needs a cache-path entry the TWA base APK never declared."""
    path = os.path.join(root, "res", "xml", "filepaths.xml")
    if not os.path.exists(path):
        print("filepaths.xml missing, skipping")
        return
    with open(path, encoding="utf-8") as fh:
        xml = fh.read()
    if "cache-path" in xml:
        print("filepaths.xml already patched")
        return
    xml = xml.replace("</paths>", '    <cache-path name="dl" path="dl/" />\n</paths>')
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(xml)
    print("filepaths.xml patched")


REMINDER_XML = (
    '<receiver android:name="com.codeprint.tasks.ReminderReceiver" android:exported="false"/>\n'
    '        <receiver android:name="com.codeprint.tasks.BootReminderReceiver" android:exported="false">\n'
    '            <intent-filter>\n'
    '                <action android:name="android.intent.action.BOOT_COMPLETED"/>\n'
    '            </intent-filter>\n'
    '        </receiver>\n        '
)


def patch_receivers(root):
    """Register the native reminder alarm + its reboot hook."""
    path = os.path.join(root, "AndroidManifest.xml")
    with open(path, encoding="utf-8") as fh:
        xml = fh.read()
    if "ReminderReceiver" in xml:
        print("receivers already patched")
        return
    anchor = '<receiver android:enabled="true" android:exported="false" android:name="com.codeprint.tasks.BootReceiver">'
    if xml.count(anchor) != 1:
        raise SystemExit("boot receiver anchor not found")
    xml = xml.replace(anchor, REMINDER_XML + anchor)
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(xml)
    print("receivers patched")


def patch_package(root):
    """Optionally ship under a different app id (used when the original signing key is lost).

    Only the manifest package attribute and the two provider authorities change:
    component class names stay com.codeprint.tasks.*, and the compiled R class keeps
    pointing at the same resource ids, so the widget keeps working.
    """
    if TARGET_PACKAGE == BASE_PACKAGE:
        print("package unchanged: " + BASE_PACKAGE)
        return
    manifest = os.path.join(root, "AndroidManifest.xml")
    with open(manifest, encoding="utf-8") as fh:
        xml = fh.read()
    old = 'package="%s"' % BASE_PACKAGE
    if xml.count(old) != 1:
        raise SystemExit("manifest package attribute not found")
    xml = xml.replace(old, 'package="%s"' % TARGET_PACKAGE)
    xml = xml.replace(BASE_PACKAGE + ".androidx-startup", TARGET_PACKAGE + ".androidx-startup")
    with open(manifest, "w", encoding="utf-8") as fh:
        fh.write(xml)

    strings = os.path.join(root, "res", "values", "strings.xml")
    with open(strings, encoding="utf-8") as fh:
        values = fh.read()
    values = values.replace(BASE_PACKAGE + ".fileprovider", TARGET_PACKAGE + ".fileprovider")
    with open(strings, "w", encoding="utf-8") as fh:
        fh.write(values)
    print("package patched to " + TARGET_PACKAGE)


def patch_yml(path):
    with open(path, encoding="utf-8") as fh:
        text = fh.read()
    lines = text.splitlines()
    out = []
    for line in lines:
        stripped = line.strip()
        if stripped.startswith("versionCode:"):
            out.append("  versionCode: " + VERSION_CODE)
        elif stripped.startswith("versionName:"):
            out.append("  versionName: " + VERSION_NAME)
        else:
            out.append(line)
    with open(path, "w", encoding="utf-8") as fh:
        fh.write("\n".join(out) + "\n")
    print("apktool.yml patched")


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: patch_manifest.py <decoded-dir>")
    root = sys.argv[1]
    patch_manifest(os.path.join(root, "AndroidManifest.xml"))
    patch_yml(os.path.join(root, "apktool.yml"))
    patch_filepaths(root)
    patch_receivers(root)
    patch_package(root)


if __name__ == "__main__":
    main()
