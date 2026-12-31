package com.codeprint.tasks;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Native WebView host for the Todoery web app.
 *
 * Replaces the Trusted Web Activity launcher: the page now runs inside an in-app
 * WebView instead of Chrome custom tabs, so the system autofill bar (the black
 * strip with the key / card / location icons above the keyboard) never appears.
 * Autofill is switched off at the view level here and in AndroidManifest.xml,
 * and the WebView's own form/password saving is disabled too.
 *
 * The two things Chrome used to do for the page are wired up here so the app
 * behaves as before: the file picker for "import backup" and saving the
 * "export backup" JSON file.
 */
public class WebViewActivity extends Activity {

    private static final String HOST = "todoery.jarvis-c6dff1.workers.dev";
    private static final String START_URL =
            "https://todoery.jarvis-c6dff1.workers.dev/a/d2775a0d4cf672e3a99fe3e9de5feb9b/";
    private static final int REQ_FILE = 1001;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;

    /** Catches the page's blob download (settings -> export backup) and hands it to Android. */
    private static final String DOWNLOAD_SHIM =
            "(function(){if(window.__androidDlShim)return;window.__androidDlShim=1;"
            + "var orig=HTMLAnchorElement.prototype.click;"
            + "HTMLAnchorElement.prototype.click=function(){"
            + "try{if(this.href&&this.href.indexOf('blob:')===0){"
            + "var name=this.download||'download';var a=this;"
            + "var x=new XMLHttpRequest();x.open('GET',a.href,true);x.responseType='blob';"
            + "x.onload=function(){var fr=new FileReader();"
            + "fr.onloadend=function(){try{AndroidSave.onBlob(fr.result,name);}catch(e){}};"
            + "fr.readAsDataURL(x.response);};x.send();return;}}catch(e){}"
            + "return orig.apply(this,arguments);};})();";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setBackgroundColor(Color.WHITE);
        disableAutofill(root);

        webView = new WebView(this);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.setBackgroundColor(Color.WHITE);
        disableAutofill(webView);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadsImagesAutomatically(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // Keep the app from offering to save or fill form data / passwords.
        try {
            s.setSaveFormData(false);
        } catch (Throwable ignored) {
        }
        try {
            s.setSavePassword(false);
        } catch (Throwable ignored) {
        }

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new SaveBridge(), "AndroidSave");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                view.evaluateJavascript(DOWNLOAD_SHIM, null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(Uri.parse(url));
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE);
                    pick.setType("*/*");
                    startActivityForResult(Intent.createChooser(pick, "اختيار ملف"), REQ_FILE);
                    return true;
                } catch (Throwable t) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                if (url != null && (url.startsWith("blob:") || url.startsWith("data:"))) {
                    fetchAndSaveBlob(url, null);
                } else if (url != null) {
                    openExternally(Uri.parse(url));
                }
            }
        });

        root.addView(webView);
        setContentView(root);

        boolean restored = false;
        if (savedInstanceState != null) {
            restored = webView.restoreState(savedInstanceState) != null;
        }
        if (!restored) {
            webView.loadUrl(urlFromIntent(getIntent()));
        }

        // Native reminders (a WebView cannot receive Web Push).
        TodoNotify.ensureChannel(this);
        TodoNotify.schedule(this, 60L * 1000L);
        requestNotificationPermission();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        try {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2001);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Keeps the app's own pages inside the WebView; sends everything else to a real browser. */
    private boolean handleUrl(Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if ("blob".equals(scheme) || "data".equals(scheme)) {
            fetchAndSaveBlob(uri.toString(), null);
            return true;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if (("http".equals(scheme) || "https".equals(scheme)) && HOST.equals(host)) {
            return false;
        }
        openExternally(uri);
        return true;
    }

    private void openExternally(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private String urlFromIntent(Intent intent) {
        if (intent != null && intent.getData() != null) {
            Uri data = intent.getData();
            String host = data.getHost() == null ? "" : data.getHost().toLowerCase();
            if (HOST.equals(host)) {
                return data.toString();
            }
        }
        return START_URL;
    }

    /** Asks the page to read a blob: URL and hand it back as a data: URL. */
    private void fetchAndSaveBlob(final String blobUrl, final String name) {
        if (webView == null) {
            return;
        }
        if (blobUrl.startsWith("data:")) {
            new SaveBridge().onBlob(blobUrl, name);
            return;
        }
        String js = "(function(){try{var x=new XMLHttpRequest();x.open('GET',"
                + jsString(blobUrl) + ",true);x.responseType='blob';"
                + "x.onload=function(){var fr=new FileReader();fr.onloadend=function(){"
                + "AndroidSave.onBlob(fr.result," + jsString(name == null ? "" : name) + ");};"
                + "fr.readAsDataURL(x.response);};x.send();}catch(e){}})();";
        webView.evaluateJavascript(js, null);
    }

    private static String jsString(String value) {
        String escaped = value.replace("\\", "\\\\").replace("'", "\\'");
        return "'" + escaped + "'";
    }

    /** Writes a data: URL the page handed over to a file and opens the share sheet. */
    public class SaveBridge {
        @JavascriptInterface
        public void onBlob(final String dataUrl, final String name) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        saveDataUrl(dataUrl, name);
                    } catch (Throwable t) {
                        Toast.makeText(WebViewActivity.this,
                                "تعذّر حفظ الملف", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
    }

    private void saveDataUrl(String dataUrl, String name) throws Exception {
        if (dataUrl == null || !dataUrl.startsWith("data:")) {
            return;
        }
        int comma = dataUrl.indexOf(',');
        if (comma < 0) {
            return;
        }
        String meta = dataUrl.substring(5, comma);
        String payload = dataUrl.substring(comma + 1);
        boolean base64 = meta.endsWith(";base64");
        String mime = meta.split(";")[0];
        if (mime.isEmpty()) {
            mime = "application/octet-stream";
        }
        byte[] bytes = base64
                ? Base64.decode(payload, Base64.DEFAULT)
                : Uri.decode(payload).getBytes("UTF-8");

        String fileName = (name == null || name.isEmpty()) ? "todoery-backup.json" : name;
        File dir = new File(getCacheDir(), "dl");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("no cache dir");
        }
        File out = new File(dir, fileName);
        OutputStream os = new FileOutputStream(out);
        try {
            os.write(bytes);
        } finally {
            os.close();
        }

        String authority = getPackageName() + ".fileprovider";
        int id = getResources().getIdentifier("providerAuthority", "string", getPackageName());
        if (id != 0) {
            authority = getString(id);
        }
        Uri uri = fileUri(out, authority);
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType(mime);
        share.putExtra(Intent.EXTRA_STREAM, uri);
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(share, fileName));
    }

    /** androidx.core.content.FileProvider lives inside the base APK's dex, not on the compile path. */
    private Uri fileUri(File file, String authority) throws Exception {
        Class<?> provider = Class.forName("androidx.core.content.FileProvider");
        return (Uri) provider
                .getMethod("getUriForFile", android.content.Context.class, String.class, File.class)
                .invoke(null, this, authority, file);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            if (filePathCallback != null) {
                Uri[] result = null;
                if (resultCode == RESULT_OK && data != null) {
                    if (data.getData() != null) {
                        result = new Uri[]{data.getData()};
                    } else if (data.getClipData() != null) {
                        int count = data.getClipData().getItemCount();
                        result = new Uri[count];
                        for (int i = 0; i < count; i++) {
                            result[i] = data.getClipData().getItemAt(i).getUri();
                        }
                    }
                }
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (webView != null) {
            webView.loadUrl(urlFromIntent(intent));
        }
    }

    private static void disableAutofill(View view) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) {
            webView.saveState(outState);
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
