package com.azivision.ringtime;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.ContactsContract.PhoneLookup;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

/** RINGTIME 화면을 담고, 허락받은 통화 기록만 그 화면에 넘긴다. 어디로도 보내지 않는다. */
public class MainActivity extends Activity {
    private static final String HOST = "ringtime.azi-vision.com", HOME = "https://" + HOST + "/";
    private static final int REQ_LOG = 1, REQ_FILE = 2, REQ_NOTI = 3, REQ_PHOTO = 4, MAX_SHARE = 12_000_000;
    private WebView web;
    private volatile boolean ours;
    private ValueCallback<Uri[]> fileCb;
    private JSONArray shared = new JSONArray();

    private static boolean isOurs(String url) {
        Uri u = Uri.parse(url == null ? "" : url);
        return "https".equals(u.getScheme()) && HOST.equals(u.getHost());
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setTextZoom(100);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(false);
        web.addJavascriptInterface(new Bridge(), "RT");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (isOurs(r.getUrl().toString())) return false;
                if (r.isForMainFrame()) outside(r.getUrl());
                return true;
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap b) {
                ours = isOurs(url);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                v.loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width'><body style='font:18px sans-serif;display:grid;place-content:center;height:90vh;text-align:center;color:#17211d'>인터넷에 연결되면<br>바로 열어 드릴게요.<p><a style='color:#0a8f62;font-weight:700' href='" + HOME + "'>다시 열기</a>", "text/html", "utf-8", null);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = p.createIntent();
                if (p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(i, REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
        web.setDownloadListener((url, ua, d, m, n) -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (ActivityNotFoundException ignored) {
            }
        });
        setContentView(web);
        keep(getIntent());
        web.loadUrl(HOME);
    }

    private void outside(Uri u) {
        String s = u.getScheme();
        try {
            if ("tel".equals(s)) startActivity(new Intent(Intent.ACTION_DIAL, u));
            else if ("sms".equals(s)) startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + u.getSchemeSpecificPart())));
            else if ("https".equals(s) || "mailto".equals(s)) startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private void js(String code) {
        web.evaluateJavascript(code, null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        js("window.rtSync&&rtSync()");
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        keep(i);
        js("window.rtShared&&rtShared()");
    }

    /** 카톡에서 공유한 대화 파일을 읽어 둔다 */
    private void keep(Intent i) {
        if (i == null) return;
        ArrayList<Uri> l = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) l.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            ArrayList<Uri> m = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (m != null) l.addAll(m);
        }
        for (Uri u : l) {
            if (u == null || !"content".equals(u.getScheme())) continue;
            String name = "share.txt";
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
            } catch (Exception ignored) {
            }
            if (!name.toLowerCase().endsWith(".txt")) continue;
            try (InputStream in = getContentResolver().openInputStream(u)) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[65536];
                int n;
                while (in != null && o.size() < MAX_SHARE && (n = in.read(b)) > 0) o.write(b, 0, n);
                synchronized (this) {
                    shared.put(new JSONArray().put(name).put(o.toString("UTF-8")));
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (req != REQ_FILE || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && d != null && d.getClipData() != null) {
            out = new Uri[d.getClipData().getItemCount()];
            for (int k = 0; k < out.length; k++) out[k] = d.getClipData().getItemAt(k).getUri();
        } else if (res == RESULT_OK && d != null && d.getData() != null) out = new Uri[]{d.getData()};
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        super.onRequestPermissionsResult(req, p, g);
        if (req == REQ_PHOTO) js("window.rtPhoto&&rtPhoto()");
        if (req == REQ_NOTI) js("window.rtNoti&&rtNoti()");
        if (req == REQ_LOG) js("window.rtSync&&rtSync(1)");
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else finish();
    }

    private boolean allowed() {
        return checkSelfPermission(Manifest.permission.READ_CALL_LOG) == 0;
    }

    /** 우리 화면에서만 통하는 다리 */
    private final class Bridge {
        @JavascriptInterface
        public boolean perm() {
            return ours && allowed();
        }

        /** 처음엔 허용 창, 두 번 거절해서 창이 막혔으면 앱 설정을 연다 */
        @JavascriptInterface
        public void ask() {
            if (!ours) return;
            runOnUiThread(() -> {
                boolean asked = getPreferences(0).getBoolean("asked", false);
                if (asked && !allowed() && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                    return;
                }
                getPreferences(0).edit().putBoolean("asked", true).apply();
                requestPermissions(new String[]{Manifest.permission.READ_CALL_LOG}, REQ_LOG);
            });
        }

        /** 최근 1년 통화: [이름, 번호, 시각, 통화 초, 종류(1 받음 2 검 3 부재중 5 거절)] */
        @JavascriptInterface
        public String log() {
            return ours ? Tick.log(MainActivity.this, System.currentTimeMillis() - 365L * 86400000L).toString() : "[]";
        }

        @JavascriptInterface
        public int ver() {
            return 4;
        }

        /** 화면이 계산한 시간표를 폰에 맡긴다. 알림과 위젯이 이것만 본다 */
        @JavascriptInterface
        public void plan(String json) {
            if (!ours) return;
            Tick.prefs(MainActivity.this).edit().putString("plan", json).apply();
            Tick.schedule(MainActivity.this);
            Widget.draw(MainActivity.this);
        }

        @JavascriptInterface
        public boolean noti() {
            return Tick.canNotify(MainActivity.this);
        }

        @JavascriptInterface
        public void askNoti() {
            if (!ours) return;
            runOnUiThread(() -> {
                boolean asked = getPreferences(0).getBoolean("askedNoti", false);
                if (Build.VERSION.SDK_INT >= 33 && (!asked || shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS"))) {
                    getPreferences(0).edit().putBoolean("askedNoti", true).apply();
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTI);
                } else startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            });
        }

        @JavascriptInterface
        public boolean photoOk() {
            return ours && checkSelfPermission(Manifest.permission.READ_CONTACTS) == 0;
        }

        @JavascriptInterface
        public void askPhoto() {
            if (!ours) return;
            runOnUiThread(() -> {
                boolean asked = getPreferences(0).getBoolean("askedPhoto", false);
                if (asked && !photoOk() && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                    return;
                }
                getPreferences(0).edit().putBoolean("askedPhoto", true).apply();
                requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_PHOTO);
            });
        }

        /** 그 번호의 연락처 사진만 작게 줄여 넘긴다. 없으면 빈 글자 */
        @JavascriptInterface
        public String photo(String tel) {
            if (!photoOk()) return "";
            String uri = null;
            try (Cursor c = getContentResolver().query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(tel)),
                    new String[]{PhoneLookup.PHOTO_URI}, null, null, null)) {
                while (c != null && uri == null && c.moveToNext()) uri = c.getString(0);
            } catch (Exception ignored) {
            }
            if (uri == null) return "";
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(uri))) {
                Bitmap b = BitmapFactory.decodeStream(in);
                if (b == null) return "";
                int s = Math.min(b.getWidth(), b.getHeight());
                Bitmap q = Bitmap.createBitmap(b, (b.getWidth() - s) / 2, (b.getHeight() - s) / 2, s, s);
                if (s > 320) q = Bitmap.createScaledBitmap(q, 320, 320, true);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                q.compress(Bitmap.CompressFormat.JPEG, 86, o);
                return "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        /** 홈 화면에 위젯 놓기. 못 하는 폰이면 false */
        @JavascriptInterface
        public boolean pin() {
            AppWidgetManager m = getSystemService(AppWidgetManager.class);
            return ours && m != null && m.isRequestPinAppWidgetSupported() && m.requestPinAppWidget(new ComponentName(MainActivity.this, Widget.class), null, null);
        }

        @JavascriptInterface
        public String shared() {
            if (!ours) return "[]";
            synchronized (MainActivity.this) {
                String r = shared.toString();
                shared = new JSONArray();
                return r;
            }
        }

        @JavascriptInterface
        public void share(String t) {
            if (ours) startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null));
        }

        /** 화면이 그린 내 시계 그림을 보내기 창으로 넘긴다 */
        @JavascriptInterface
        public void shareImg(String b64, String t) {
            if (!ours) return;
            try (FileOutputStream o = new FileOutputStream(ShareFile.file(MainActivity.this))) {
                o.write(Base64.decode(b64, Base64.DEFAULT));
            } catch (Exception e) {
                return;
            }
            Intent i = new Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, ShareFile.URI)
                    .putExtra(Intent.EXTRA_TEXT, t).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri("RINGTIME", ShareFile.URI));
            startActivity(Intent.createChooser(i, null));
        }

        @JavascriptInterface
        public void copy(String t) {
            if (ours) ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("RINGTIME", t));
        }

        @JavascriptInterface
        public void dark(boolean on) {
            if (!ours) return;
            runOnUiThread(() -> {
                int c = on ? 0xFF121517 : 0xFFEEF2F7;
                getWindow().setStatusBarColor(c);
                getWindow().setNavigationBarColor(on ? 0xFF1B2023 : 0xFFFFFFFF);
                getWindow().getDecorView().setSystemUiVisibility(on ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            });
        }
    }
}
