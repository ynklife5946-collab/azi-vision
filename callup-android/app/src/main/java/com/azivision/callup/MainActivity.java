package com.azivision.callup;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;

/**
 * 다이아리(또는 콜업) 웹을 그대로 담는 껍데기 + 통화 비서.
 * 웹 화면은 diari.azi-vision.com 을 그대로 열고,
 * 같은 다리(CallupNative)로 통화 기록을 웹에 넘겨 준다.
 */
public class MainActivity extends Activity {
    private static final int REQ_AUDIO = 11;
    private static final int REQ_NOTI = 12;
    private static final int REQ_LOC = 13;
    private static final int REQ_FILE = 21;
    private static final String LOCAL_URL = "file:///android_asset/index.html";

    private WebView web;
    private volatile String curHost = "";
    private ValueCallback<Uri[]> fileCb;
    private GeolocationPermissions.Callback geoCb;
    private String geoOrigin;
    private boolean fellBack = false;

    private static String homeUrl() {
        return BuildConfig.HOME_URL == null ? "" : BuildConfig.HOME_URL;
    }

    /** 앱 안에서 그대로 열어도 되는 주소 (로그인·지도 포함) */
    private static boolean inApp(Uri u) {
        String h = u.getHost();
        if (h == null) return false;
        return h.endsWith("azi-vision.com") || h.endsWith("kakao.com") || h.endsWith("kakaocdn.net")
                || h.endsWith("daumcdn.net") || h.endsWith("ynklife5946.workers.dev");
    }

    /** 통화 기록을 꺼내 갈 수 있는 곳은 우리 주소와 앱 안 화면뿐 */
    private boolean trusted() {
        String h = curHost;
        return h.isEmpty() || h.endsWith("azi-vision.com");
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CallScanner.ensureChannel(this);
        ScanJobService.schedule(this);

        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.paper));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setTextZoom(100);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(true);
        s.setGeolocationEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " DiariApp/" + BuildConfig.VERSION_NAME + " brand/" + BuildConfig.BRAND);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "CallupNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if ("file".equals(scheme)) return false;
                if (("https".equals(scheme) || "http".equals(scheme)) && inApp(u)) return false;
                openOutside(u.toString());
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                Uri u = Uri.parse(url);
                curHost = "file".equals(u.getScheme()) ? "" : (u.getHost() == null ? "?" : u.getHost());
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                Uri u = Uri.parse(url);
                curHost = "file".equals(u.getScheme()) ? "" : (u.getHost() == null ? "?" : u.getHost());
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                // 인터넷이 안 될 때 첫 화면이 안 열리면 폰 안의 통화 화면으로 대신 연다
                if (req.isForMainFrame() && !fellBack && !homeUrl().isEmpty()) {
                    fellBack = true;
                    view.loadUrl(LOCAL_URL);
                    Toast.makeText(MainActivity.this, "인터넷이 안 돼서 통화 기록만 보여 드려요.", Toast.LENGTH_LONG).show();
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                Uri u = Uri.parse(origin);
                if (u.getHost() == null || !u.getHost().endsWith("azi-vision.com")) {
                    cb.invoke(origin, false, false);
                    return;
                }
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == 0) {
                    cb.invoke(origin, true, false);
                } else {
                    geoCb = cb;
                    geoOrigin = origin;
                    requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
                }
            }
        });
        web.setDownloadListener((url, ua, disposition, mime, len) -> {
            String name = URLUtil.guessFileName(url, disposition, mime);
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                // 백업 파일처럼 화면에서 만든 파일은 자바스크립트로 읽어서 저장한다
                String js = "(function(){fetch('" + url.replace("'", "\\'") + "').then(function(r){return r.blob();}).then(function(b){"
                        + "var fr=new FileReader();fr.onload=function(){CallupNative.saveFile(fr.result,'" + name.replace("'", "") + "','"
                        + (mime == null ? "" : mime.replace("'", "")) + "');};fr.readAsDataURL(b);});})()";
                web.evaluateJavascript(js, null);
            } else {
                openOutside(url);
            }
        });

        setContentView(web);
        applyBars(false);
        web.loadUrl(startUrl(getIntent()));

        // 처음 한 번만: 녹음 파일 읽기 허용을 묻는다. 그 뒤로는 아무것도 묻지 않는다.
        if (!"1".equals(Store.get(this, "askedAudio", "0")) && !CallScanner.hasPermission(this)) {
            Store.put(this, "askedAudio", "1");
            requestPermissions(new String[]{Build.VERSION.SDK_INT >= 33
                    ? Manifest.permission.READ_MEDIA_AUDIO
                    : Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_AUDIO);
        }
    }

    private String startUrl(Intent i) {
        boolean calls = i != null && "calls".equals(i.getStringExtra("open"));
        String home = homeUrl();
        if (home.isEmpty()) return LOCAL_URL;
        return calls ? home + "calls.html" : home;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && "calls".equals(intent.getStringExtra("open"))) {
            web.loadUrl(startUrl(intent));
        }
    }

    private void openOutside(String url) {
        try {
            Intent i;
            if (url.startsWith("intent:")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                if (getPackageManager().resolveActivity(i, 0) == null) {
                    String fb = i.getStringExtra("browser_fallback_url");
                    if (fb != null) i = new Intent(Intent.ACTION_VIEW, Uri.parse(fb));
                    else if (i.getPackage() != null)
                        i = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + i.getPackage()));
                }
            } else {
                i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            }
            startActivity(i);
        } catch (URISyntaxException | ActivityNotFoundException e) {
            Toast.makeText(this, "열 수 있는 앱이 없어요.", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        new Thread(() -> {
            int n = CallScanner.scan(this, false);
            runOnUiThread(() -> js("window.onNativeRefresh && window.onNativeRefresh(" + n + ")"));
        }).start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCb = null;
        }
    }

    @Override
    public void onBackPressed() {
        // 화면 쪽이 창·서랍을 먼저 닫고, 다이아리 웹은 웹 안에서 뒤로 간다
        web.evaluateJavascript("(window.onNativeBack ? window.onNativeBack() : false)", v -> {
            if (!"true".equals(v)) {
                if (web.canGoBack()) web.goBack();
                else finish();
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOC && geoCb != null) {
            boolean ok = grantResults.length > 0 && grantResults[0] == 0;
            geoCb.invoke(geoOrigin, ok, false);
            geoCb = null;
            return;
        }
        new Thread(() -> {
            int n = 0;
            if (requestCode == REQ_AUDIO) {
                n = CallScanner.scan(this, false);
                ScanJobService.schedule(this);
            }
            final int f = n;
            runOnUiThread(() -> js("window.onNativeRefresh && window.onNativeRefresh(" + f + ")"));
        }).start();
    }

    private void js(String code) {
        if (web != null) web.evaluateJavascript(code, null);
    }

    private void applyBars(boolean dark) {
        Window w = getWindow();
        int bg = dark ? Color.parseColor("#25272B") : getColor(R.color.paper);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        View d = w.getDecorView();
        int flags = d.getSystemUiVisibility();
        if (dark) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        d.setSystemUiVisibility(flags);
    }

    /** 화면(자바스크립트)과 폰 사이의 다리 — 우리 주소에서만 통한다 */
    private final class Bridge {
        @JavascriptInterface
        public String getCalls() {
            if (!trusted()) return "[]";
            return Store.calls(MainActivity.this).toString();
        }

        @JavascriptInterface
        public String getState() {
            JSONObject o = new JSONObject();
            try {
                o.put("app", true);
                o.put("brand", BuildConfig.BRAND);
                o.put("version", BuildConfig.VERSION_NAME);
                if (!trusted()) return o.toString();
                o.put("perm", CallScanner.hasPermission(MainActivity.this));
                o.put("notify", CallScanner.canNotify(MainActivity.this));
                o.put("sdk", Build.VERSION.SDK_INT);
                o.put("maker", Build.MANUFACTURER);
                o.put("model", Build.MODEL);
                o.put("lastScan", Store.get(MainActivity.this, "lastScan", "0"));
                o.put("firstImported", Store.get(MainActivity.this, "firstImported", ""));
                o.put("lastError", Store.get(MainActivity.this, "lastError", ""));
                o.put("flags", Store.flags(MainActivity.this));
                int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                o.put("systemDark", night == Configuration.UI_MODE_NIGHT_YES);
            } catch (JSONException ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public int scanNow() {
            if (!trusted()) return 0;
            return CallScanner.scan(MainActivity.this, false);
        }

        @JavascriptInterface
        public void setFlag(String name, String type) {
            if (trusted()) Store.setFlag(MainActivity.this, name, type);
        }

        @JavascriptInterface
        public String getPref(String key, String def) {
            if (!trusted()) return def;
            return Store.get(MainActivity.this, key, def);
        }

        @JavascriptInterface
        public void setPref(String key, String val) {
            if (trusted()) Store.put(MainActivity.this, key, val);
        }

        @JavascriptInterface
        public void requestAudio() {
            runOnUiThread(() -> {
                String p = Build.VERSION.SDK_INT >= 33
                        ? Manifest.permission.READ_MEDIA_AUDIO
                        : Manifest.permission.READ_EXTERNAL_STORAGE;
                // 두 번 거절하면 창이 안 뜨므로, 그때는 화면에서 앱 설정으로 보낸다
                requestPermissions(new String[]{p}, REQ_AUDIO);
            });
        }

        @JavascriptInterface
        public void requestNotify() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
                } else {
                    openAppSettings();
                }
            });
        }

        @JavascriptInterface
        public void openAppSettings() {
            runOnUiThread(() -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null))));
        }

        @JavascriptInterface
        public void openPhoneApp() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_DIAL));
                } catch (ActivityNotFoundException ignored) {}
            });
        }

        @JavascriptInterface
        public void setDark(boolean dark) {
            runOnUiThread(() -> {
                applyBars(dark);
                web.setBackgroundColor(dark ? Color.parseColor("#25272B") : getColor(R.color.paper));
            });
        }

        @JavascriptInterface
        public void openCalls() {
            runOnUiThread(() -> {
                String home = homeUrl();
                web.loadUrl(home.isEmpty() || fellBack ? LOCAL_URL : home + "calls.html");
            });
        }

        @JavascriptInterface
        public void goHome() {
            runOnUiThread(() -> {
                String home = homeUrl();
                if (home.isEmpty()) return;
                fellBack = false;
                web.loadUrl(home);
            });
        }

        @JavascriptInterface
        public void saveFile(String dataUrl, String name, String mime) {
            if (!trusted()) return;
            try {
                int comma = dataUrl.indexOf(',');
                byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
                String fname = (name == null || name.isEmpty()) ? "diari-backup.json" : name;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, fname);
                    cv.put(MediaStore.Downloads.MIME_TYPE, mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    ContentResolver cr = getContentResolver();
                    Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) throw new IllegalStateException("no uri");
                    try (OutputStream os = cr.openOutputStream(uri)) {
                        if (os == null) throw new IllegalStateException("no stream");
                        os.write(bytes);
                    }
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("no dir");
                    try (FileOutputStream fo = new FileOutputStream(new File(dir, fname))) {
                        fo.write(bytes);
                    }
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "다운로드 폴더에 저장했어요.", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "저장하지 못했어요.", Toast.LENGTH_SHORT).show());
            }
        }

        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(MainActivity.this::finish);
        }
    }
}
