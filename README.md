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

- package `com.codeprint.tasks`, same signing key → installs as an in-place
  update of the current app (versionCode 8, versionName 2.0).
- the home-screen widget (`TaskWidget`, `TaskWidgetService`, boot receiver,
  10-minute refresh, tap-to-complete) is untouched.
- the widget's `VIEW` intents (`/a/<key>/`, `?new=1`, `?task=<id>`) now open
  the in-app WebView instead of Chrome.
- service worker and offline cache work (WebView supports them since API 24).

Known limitation: WebView has no Web Push. The web app registers a push
subscription through its service worker; that registration cannot happen inside
a WebView, so push notifications while the app is closed need a native
notification service (the widget's polling loop is the obvious model).

## Layout

- `base/todoery.apk` — the shipped 1.2.4 TWA APK, used as the base.
- `src/com/codeprint/tasks/WebViewActivity.java` — the new launcher.
- `tools/patch_manifest.py` — swaps the TWA launcher for the WebView activity,
  sets the autofill flags, bumps the version.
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
and names the output `-dev.apk`, which cannot update an installed copy.

GitHub Actions (`.github/workflows/build.yml`) runs the same script with the
same secrets and uploads the APK as a build artifact.
