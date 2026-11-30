package com.azivision.callup;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 콜업 화면을 담는 껍데기.
 * 지금은 앱 안 시험 화면(assets/index.html)을 띄우고,
 * 나중에 콜업 주소를 넣으면 같은 다리(CallupNative)로 콜업 웹이 통화 기록을 받는다.
 */
public class MainActivity extends Activity {
    private static final int REQ_AUDIO = 11;
    private static final int REQ_NOTI = 12;
    private static final String START_URL = "file:///android_asset/index.html";

    private WebView web;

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
        s.setTextZoom(100);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(true);
        web.addJavascriptInterface(new Bridge(), "CallupNative");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                String scheme = u.getScheme();
                if ("file".equals(scheme)) return false;
                if ("https".equals(scheme) && u.getHost() != null && u.getHost().endsWith("azi-vision.com")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (ActivityNotFoundException ignored) {}
                return true;
            }
        });
        setContentView(web);
        applyBars(false);
        web.loadUrl(START_URL);
    }

    @Override
    protected void onResume() {
        super.onResume();
        new Thread(() -> {
            CallScanner.scan(this, false);
            runOnUiThread(() -> js("window.onNativeRefresh && window.onNativeRefresh()"));
        }).start();
    }

    @Override
    public void onBackPressed() {
        // 화면 쪽(index.html)이 서랍·창을 먼저 닫고, 첫 화면이면 나갈지 묻는다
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
        new Thread(() -> {
            if (requestCode == REQ_AUDIO) {
                CallScanner.scan(this, false);
                ScanJobService.schedule(this);
            }
            runOnUiThread(() -> js("window.onNativeRefresh && window.onNativeRefresh()"));
        }).start();
    }

    private void js(String code) {
        if (web != null) web.evaluateJavascript(code, null);
    }

    private void applyBars(boolean dark) {
        Window w = getWindow();
        int bg = dark ? (BuildConfig.BRAND.equals("diari") ? Color.parseColor("#2B2429") : Color.parseColor("#151A17")) : getColor(R.color.paper);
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

    /** 화면(자바스크립트)과 폰 사이의 다리 */
    private final class Bridge {
        @JavascriptInterface
        public String getCalls() {
            return Store.calls(MainActivity.this).toString();
        }

        @JavascriptInterface
        public String getState() {
            JSONObject o = new JSONObject();
            try {
                o.put("perm", CallScanner.hasPermission(MainActivity.this));
                o.put("notify", CallScanner.canNotify(MainActivity.this));
                o.put("sdk", Build.VERSION.SDK_INT);
                o.put("maker", Build.MANUFACTURER);
                o.put("model", Build.MODEL);
                o.put("lastScan", Store.get(MainActivity.this, "lastScan", "0"));
                o.put("firstImported", Store.get(MainActivity.this, "firstImported", ""));
                o.put("lastError", Store.get(MainActivity.this, "lastError", ""));
                o.put("flags", Store.flags(MainActivity.this));
                o.put("version", BuildConfig.VERSION_NAME);
                o.put("brand", BuildConfig.BRAND);
                int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                o.put("systemDark", night == Configuration.UI_MODE_NIGHT_YES);
            } catch (JSONException ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public int scanNow() {
            return CallScanner.scan(MainActivity.this, false);
        }

        @JavascriptInterface
        public void setFlag(String name, String type) {
            Store.setFlag(MainActivity.this, name, type);
        }

        @JavascriptInterface
        public String getPref(String key, String def) {
            return Store.get(MainActivity.this, key, def);
        }

        @JavascriptInterface
        public void setPref(String key, String val) {
            Store.put(MainActivity.this, key, val);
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
            runOnUiThread(() -> {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null));
                startActivity(i);
            });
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
                web.setBackgroundColor(dark ? (BuildConfig.BRAND.equals("diari") ? Color.parseColor("#2B2429") : Color.parseColor("#151A17")) : getColor(R.color.paper));
            });
        }

        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(MainActivity.this::finish);
        }
    }
}
