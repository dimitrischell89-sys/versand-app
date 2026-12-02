package de.schellwerk.versand;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {

    private static final int REQ_PICK = 2;
    private static final String AUTH = "de.schellwerk.versand.files";
    private static final String REPO = "dimitrischell89-sys/versand-app";

    private WebView web;
    private ValueCallback<Uri[]> pending;
    private boolean pageReady = false;
    private Intent pendingIntent;
    private String lang = "ru";

    private String tr(String ru, String de, String en) {
        return "de".equals(lang) ? de : "en".equals(lang) ? en : ru;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setTextZoom(100);

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                if (pendingIntent != null) {
                    Intent i = pendingIntent;
                    pendingIntent = null;
                    handleIntent(i);
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (pending != null) pending.onReceiveValue(null);
                pending = callback;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/*"});
                    startActivityForResult(Intent.createChooser(i, null), REQ_PICK);
                } catch (Exception e) {
                    pending = null;
                    return false;
                }
                return true;
            }
        });

        web.loadUrl("file:///android_asset/www/index.html");
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** A PDF opened with or shared to the app goes straight into the label editor. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        Uri uri = null;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action)) uri = intent.getData();
        else if (Intent.ACTION_SEND.equals(action)) uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (uri == null) return;
        if (!pageReady) {
            pendingIntent = intent;
            return;
        }
        final Uri u = uri;
        final String type = intent.getType() != null ? intent.getType() : getContentResolver().getType(u);
        intent.setAction(null); // handle once
        new Thread(() -> {
            try {
                byte[] bytes;
                try (InputStream in = getContentResolver().openInputStream(u)) {
                    bytes = readBytes(in);
                }
                String name = displayName(u);
                String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
                js("window.openShared&&openShared(" + JSONObject.quote(b64) + ","
                        + JSONObject.quote(name) + "," + JSONObject.quote(type == null ? "" : type) + ")");
            } catch (Exception e) {
                toast(tr("Не удалось открыть файл: ", "Datei konnte nicht geöffnet werden: ", "Could not open file: ") + e.getMessage());
            }
        }).start();
    }

    private String displayName(Uri u) {
        String name = "DHL.pdf";
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) name = n;
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (pending == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK && requestCode == REQ_PICK && data != null) {
            if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                result = new Uri[]{data.getClipData().getItemAt(0).getUri()};
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        pending.onReceiveValue(result);
        pending = null;
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.appBack?String(appBack()):'false'", value -> {
            if (!"\"true\"".equals(value)) {
                super.onBackPressed();
            }
        });
    }

    private long versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private void js(final String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private void toast(final String msg) {
        runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show());
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private class Bridge {
        /** Prints the current page through the Android print service, A4 without margins. */
        @JavascriptInterface
        public void print() {
            runOnUiThread(() -> {
                try {
                    PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    PrintDocumentAdapter ad = web.createPrintDocumentAdapter("Versand-Etiketten");
                    PrintAttributes attrs = new PrintAttributes.Builder()
                            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                            .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
                            .build();
                    pm.print("Versand-Etiketten", ad, attrs);
                } catch (Exception e) {
                    toast(tr("Печать не запустилась: ", "Drucken konnte nicht gestartet werden: ", "Printing could not start: ") + e.getMessage());
                }
            });
        }

        /** Envelope printing: page size in mm (width x height as seen on screen). */
        @JavascriptInterface
        public void printSize(final double wMm, final double hMm) {
            runOnUiThread(() -> {
                try {
                    int a = (int) Math.round(Math.min(wMm, hMm) / 25.4 * 1000);
                    int b = (int) Math.round(Math.max(wMm, hMm) / 25.4 * 1000);
                    boolean a4 = Math.abs(Math.min(wMm, hMm) - 210) < 1 && Math.abs(Math.max(wMm, hMm) - 297) < 1;
                    PrintAttributes.MediaSize ms = a4 ? PrintAttributes.MediaSize.ISO_A4 : new PrintAttributes.MediaSize(
                            "env_" + a + "x" + b, "Kuvert " + Math.round(wMm) + " x " + Math.round(hMm) + " mm", a, b);
                    if (wMm > hMm) ms = ms.asLandscape();
                    PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    PrintDocumentAdapter ad = web.createPrintDocumentAdapter("Kuverts");
                    PrintAttributes attrs = new PrintAttributes.Builder()
                            .setMediaSize(ms)
                            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                            .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
                            .build();
                    pm.print("Kuverts", ad, attrs);
                } catch (Exception e) {
                    toast(tr("Печать не запустилась: ", "Drucken konnte nicht gestartet werden: ", "Printing could not start: ") + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void setLang(String l) {
            lang = l == null ? "ru" : l;
        }

        @JavascriptInterface
        public String version() {
            return versionName();
        }

        @JavascriptInterface
        public void checkUpdate() {
            new Thread(() -> {
                JSONObject r = new JSONObject();
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(
                            "https://api.github.com/repos/" + REPO + "/releases/latest").openConnection();
                    c.setRequestProperty("Accept", "application/vnd.github+json");
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    int code = c.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    JSONObject o = new JSONObject(new String(readBytes(c.getInputStream()), "UTF-8"));
                    String tag = o.getString("tag_name");
                    long latest = Long.parseLong(tag.substring(tag.lastIndexOf('.') + 1));
                    String url = "";
                    JSONArray as = o.getJSONArray("assets");
                    for (int i = 0; i < as.length(); i++) {
                        JSONObject a = as.getJSONObject(i);
                        if (a.getString("name").endsWith(".apk")) url = a.getString("browser_download_url");
                    }
                    r.put("ok", true);
                    r.put("current", versionCode());
                    r.put("latest", latest);
                    r.put("name", tag.startsWith("v") ? tag.substring(1) : tag);
                    r.put("url", url);
                } catch (Exception e) {
                    try {
                        r.put("ok", false);
                        r.put("error", String.valueOf(e.getMessage()));
                    } catch (Exception ignored) {
                    }
                }
                js("window.onUpdate&&onUpdate(" + r.toString() + ")");
            }).start();
        }

        @JavascriptInterface
        public void installUpdate(final String url) {
            new Thread(() -> {
                try {
                    if (!url.startsWith("https://github.com/" + REPO + "/releases/")) throw new Exception("bad url");
                    File dir = new File(getCacheDir(), "update");
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, "Versand.apk");
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    int code = c.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    long total = c.getContentLengthLong();
                    try (InputStream in = c.getInputStream(); FileOutputStream os = new FileOutputStream(f)) {
                        byte[] buf = new byte[16384];
                        long done = 0;
                        int last = -1, n;
                        while ((n = in.read(buf)) > 0) {
                            os.write(buf, 0, n);
                            done += n;
                            if (total > 0) {
                                int pct = (int) (done * 100 / total);
                                if (pct != last) {
                                    last = pct;
                                    js("window.onUpdateProgress&&onUpdateProgress(" + pct + ")");
                                }
                            }
                        }
                    }
                    final Uri uri = FileProvider.getUriForFile(MainActivity.this, AUTH, f);
                    runOnUiThread(() -> {
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(uri, "application/vnd.android.package-archive");
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                        try {
                            startActivity(i);
                        } catch (Exception e) {
                            toast(tr("Не удалось открыть установщик: ", "Installer konnte nicht geöffnet werden: ", "Could not open installer: ") + e.getMessage());
                        }
                        js("window.onUpdateProgress&&onUpdateProgress(-1)");
                    });
                } catch (Exception e) {
                    js("window.onUpdateError&&onUpdateError(" + JSONObject.quote(String.valueOf(e.getMessage())) + ")");
                }
            }).start();
        }
    }
}
