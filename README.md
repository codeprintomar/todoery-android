# To Do Task (Todoery) — native WebView build

The Todoery Android app shipped on CodePrint was a Trusted Web Activity
(`android-browser-helper`): it handed the web app to Chrome, so Chrome's
autofill UI — the black strip with the key / card / location icons above the
keyboard — showed up on every form field and could not be turned off from the
app.

This repo builds the same app with a native `WebView` launcher instead, with
autofill disabled at every level:

- `android:importantForAutofill="noExcludeDescendants"` on `<application>`,
  on the activity, and programmatically on the WebView and its container
  (`IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`).
- `WebSettings.setSaveFormData(false)` and `setSavePassword(false)`.
- No Chrome involvement at all: no custom tabs, no TWA, no browser autofill.

Everything else the shipped APK does is kept, because the build starts from the
shipped APK itself:

- package `com.codeprint.tasks`, versionCode 8, versionName 2.0.
- the home-screen widget (`TaskWidget`, `TaskWidgetService`, boot receiver,
  10-minute refresh, tap-to-complete) is untouched.
- the widget's `VIEW` intents (`/a/<key>/`, `?new=1`, `?task=<id>`) now open
  the in-app WebView instead of Chrome.
- service worker and offline cache work (WebView supports them since API 24).
- the file picker (settings → import backup) and the backup download
  (settings → export) are wired to Android, as Chrome used to do them.

## Native reminders

A WebView cannot receive Web Push, so reminders are done natively
(`TodoNotify`, `ReminderReceiver`, `BootReminderReceiver`): an inexact alarm
polls `GET /api/todo/state` and posts a system notification for each task that
comes due, once per task and due slot. Tapping a notification opens the app on
that task. The alarm repeats every 15 minutes while something is due today and
backs off to at most once every 6 hours when nothing is due; it re-arms after a
reboot.

## Signing

Built APKs are signed with `todoery-2.0.keystore` (alias `android`), stored in
the Instinct vault as "ToDo Task 2.0 keystore password" and on Drive under
`Instinct - Organized / Android signing`. The Dec-6 key that signed 1.2.4 is
not recoverable, so this build cannot update the old app in place: the old app
has to be uninstalled first. **Future versions must use this same key.**

## Layout

- `base/todoery.apk` — the shipped 1.2.4 TWA APK, used as the base.
- `src/com/codeprint/tasks/` — the WebView launcher, reminder poller, receivers.
- `tools/patch_manifest.py` — swaps the TWA launcher for the WebView activity,
  sets the autofill flags, registers the reminder receivers, bumps the version,
  and (with `PACKAGE=...`) can ship under another app id.
- `build.sh` — decode → patch → compile → rebuild → sign → verify.

## Building

```bash
JAVA_HOME=/path/to/jdk17 \
APKTOOL_JAR=/path/to/apktool_2.11.1.jar \
BUILD_TOOLS=/path/to/build-tools/36.0.0 \
ANDROID_JAR=/path/to/platforms/android-36/android.jar \
./build.sh
```

Signing uses `KEYSTORE_BASE64` (or `KEYSTORE_PATH`), `KEYSTORE_PASS`,
`KEY_ALIAS`, `KEY_PASS`. Without them the script signs with a throwaway dev key
and names the output `-dev.apk`, which cannot be installed over anything.

GitHub Actions (`.github/workflows/build.yml`) runs the same script with the
same secrets and uploads the APK as a build artifact.
