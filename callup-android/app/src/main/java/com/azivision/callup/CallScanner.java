package com.azivision.callup;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 갤럭시 기본 전화·에이닷 전화가 남긴 통화 녹음 파일을 찾아
 * "누구와, 언제, 몇 초" 통화했는지만 장부에 적는다. 녹음 내용은 읽지 않는다.
 */
final class CallScanner {
    static final String CHANNEL = "calls";
    private static final String PARSER_VER = "2";
    private static final long NOTIFY_WINDOW_MS = 30L * 60L * 1000L;

    // 통화 녹음 홍길동_261130_143210 / Call recording 홍길동_261130_143210
    private static final Pattern P_SAMSUNG = Pattern.compile(
            "^(?:통화\\s*녹음|Call\\s*recording)\\s*(.+?)_(\\d{6})_(\\d{6})$", Pattern.CASE_INSENSITIVE);
    // 에이닷: 이름_01012345678_20261022160818 또는 01012345678_20261022160818
    private static final Pattern P_ADOT = Pattern.compile("^(?:(.+?)_)?(\\+?\\d{8,13})_(\\d{8})(\\d{6})$");
    // 이름_YYMMDD_HHMMSS 또는 이름_YYYYMMDD_HHMMSS
    private static final Pattern P_GENERIC = Pattern.compile("^(.+?)[_\\s-]+(\\d{6}|\\d{8})[_\\s-]?(\\d{6})$");
    // 20261130143210_이름 처럼 날짜가 앞에 오는 경우
    private static final Pattern P_DATE_FIRST = Pattern.compile("^(\\d{8})[_\\s-]?(\\d{6})[_\\s-]+(.+)$");
    private static final Pattern P_NUMBER = Pattern.compile("^[0-9+\\-\\s()]{7,}$");

    private CallScanner() {}

    static boolean hasPermission(Context c) {
        String p = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean canNotify(Context c) {
        if (Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** @return 새로 적은 통화 수 */
    static synchronized int scan(Context ctx, boolean notify) {
        Context c = ctx.getApplicationContext();
        if (!hasPermission(c)) return 0;

        // 읽는 방법이 바뀌면 장부를 새로 만든다 (나눈 고객·지인 표시는 그대로 둔다)
        if (!PARSER_VER.equals(Store.get(c, "parserVer", ""))) {
            Store.saveCalls(c, new JSONArray());
            Store.put(c, "firstDone", "0");
            Store.put(c, "parserVer", PARSER_VER);
        }
        boolean first = !"1".equals(Store.get(c, "firstDone", "0"));
        long sinceSec = 0L;

        JSONArray calls = Store.calls(c);
        Set<String> seen = new HashSet<>();
        Set<String> seenFiles = new HashSet<>();
        for (int i = 0; i < calls.length(); i++) {
            JSONObject o = calls.optJSONObject(i);
            if (o != null) {
                seen.add(o.optString("id"));
                seenFiles.add(o.optString("file"));
            }
        }

        List<JSONObject> added = new ArrayList<>();
        Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        boolean q = Build.VERSION.SDK_INT >= 29;
        String pathCol = q ? MediaStore.Audio.Media.RELATIVE_PATH : MediaStore.Audio.Media.DATA;
        String[] proj = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                pathCol,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATE_ADDED
        };
        String folderKey = Store.get(c, "folderKey", "").trim().toLowerCase(Locale.ROOT);
        StringBuilder sel = new StringBuilder("(LOWER(" + pathCol + ") LIKE ?");
        List<String> args = new ArrayList<>();
        args.add("%call%"); // Recordings/Call, Call, Recording/TPhoneCallRecords 모두 포함
        if (!folderKey.isEmpty()) {
            sel.append(" OR LOWER(").append(pathCol).append(") LIKE ?");
            args.add("%" + folderKey + "%");
        }
        sel.append(")");
        if (sinceSec > 0) {
            sel.append(" AND ").append(MediaStore.Audio.Media.DATE_ADDED).append(" >= ?");
            args.add(String.valueOf(sinceSec));
        }

        ContentResolver cr = c.getContentResolver();
        try (Cursor cur = cr.query(uri, proj, sel.toString(), args.toArray(new String[0]),
                MediaStore.Audio.Media.DATE_ADDED + " ASC")) {
            if (cur != null) {
                while (cur.moveToNext()) {
                    String id = "m" + cur.getLong(0);
                    if (seen.contains(id)) continue;
                    String file = cur.getString(1);
                    String path = cur.getString(2);
                    if (file != null && seenFiles.contains(file)) { seen.add(id); continue; }
                    long durMs = cur.isNull(3) ? 0 : cur.getLong(3);
                    long addedSec = cur.getLong(4);
                    JSONObject rec = parse(id, file, path, durMs, addedSec);
                    if (rec == null) continue;
                    calls.put(rec);
                    seen.add(id);
                    seenFiles.add(file);
                    added.add(rec);
                }
            }
        } catch (Exception e) {
            Store.put(c, "lastError", String.valueOf(e.getMessage()));
        }

        if (!added.isEmpty()) Store.saveCalls(c, calls);
        Store.put(c, "lastScan", String.valueOf(System.currentTimeMillis()));
        if (first) {
            Store.put(c, "firstDone", "1");
            Store.put(c, "firstImported", String.valueOf(added.size()));
        } else if (notify && !added.isEmpty()) {
            notifyAdded(c, added);
        }
        return added.size();
    }

    private static JSONObject parse(String id, String file, String path, long durMs, long addedSec) {
        if (file == null) return null;
        String base = file.replaceAll("\\.[A-Za-z0-9]{2,4}$", "").trim();
        String name = null;
        String phone = "";
        long ts = 0;

        Matcher m = P_ADOT.matcher(base);
        if (m.find()) {
            phone = m.group(2);
            name = m.group(1) != null && !m.group(1).trim().isEmpty() ? m.group(1) : prettyPhone(phone);
            ts = toMillis(m.group(3), m.group(4));
        } else if ((m = P_SAMSUNG.matcher(base)).find()) {
            name = m.group(1);
            ts = toMillis(m.group(2), m.group(3));
        } else {
            m = P_GENERIC.matcher(base);
            if (m.find()) {
                name = m.group(1);
                ts = toMillis(m.group(2), m.group(3));
            } else {
                m = P_DATE_FIRST.matcher(base);
                if (m.find()) {
                    name = m.group(3);
                    ts = toMillis(m.group(1), m.group(2));
                }
            }
        }
        if (name == null) name = base;
        name = name.replaceFirst("^(?:통화\\s*녹음|Call\\s*recording)\\s*", "")
                .replace('_', ' ').trim();
        if (name.isEmpty()) name = "이름 없음";
        if (ts <= 0) ts = addedSec * 1000L;

        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("number", P_NUMBER.matcher(name).matches());
            o.put("phone", phone);
            o.put("ts", ts);
            o.put("sec", Math.round(durMs / 1000.0));
            o.put("file", file);
            o.put("folder", path == null ? "" : path);
            o.put("src", path != null && path.toLowerCase(Locale.ROOT).contains("tphone") ? "adot" : "galaxy");
        } catch (JSONException e) {
            return null;
        }
        return o;
    }

    static String prettyPhone(String p) {
        String d = p.replaceAll("[^0-9]", "");
        if (d.length() == 11) return d.substring(0, 3) + "-" + d.substring(3, 7) + "-" + d.substring(7);
        if (d.length() == 10 && d.startsWith("02")) return d.substring(0, 2) + "-" + d.substring(2, 6) + "-" + d.substring(6);
        if (d.length() == 10) return d.substring(0, 3) + "-" + d.substring(3, 6) + "-" + d.substring(6);
        return p;
    }

    /** YYMMDD 또는 YYYYMMDD + HHMMSS → 밀리초 */
    private static long toMillis(String d, String t) {
        try {
            int y, mo, da;
            if (d.length() == 8) {
                y = Integer.parseInt(d.substring(0, 4));
                mo = Integer.parseInt(d.substring(4, 6));
                da = Integer.parseInt(d.substring(6, 8));
            } else {
                y = 2000 + Integer.parseInt(d.substring(0, 2));
                mo = Integer.parseInt(d.substring(2, 4));
                da = Integer.parseInt(d.substring(4, 6));
            }
            int h = Integer.parseInt(t.substring(0, 2));
            int mi = Integer.parseInt(t.substring(2, 4));
            int s = Integer.parseInt(t.substring(4, 6));
            if (mo < 1 || mo > 12 || da < 1 || da > 31 || h > 23 || mi > 59 || s > 59) return 0;
            Calendar cal = Calendar.getInstance();
            cal.set(y, mo - 1, da, h, mi, s);
            cal.set(Calendar.MILLISECOND, 0);
            long v = cal.getTimeInMillis();
            // 미래 날짜거나 10년 넘게 지난 날짜면 믿지 않는다
            long now = System.currentTimeMillis();
            if (v > now + 86400000L || v < now - 3650L * 86400000L) return 0;
            return v;
        } catch (Exception e) {
            return 0;
        }
    }

    static void ensureChannel(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "통화 기록 알림", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("통화가 끝나고 콜업에 기록되면 알려 드려요.");
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private static void notifyAdded(Context c, List<JSONObject> added) {
        if (!canNotify(c)) return;
        if (!"1".equals(Store.get(c, "notify", "0"))) return;
        int minSec = Store.minSec(c);
        JSONObject flags = Store.flags(c);
        List<JSONObject> shown = new ArrayList<>();
        for (JSONObject o : added) {
            if (o.optLong("sec") < minSec) continue;
            if (System.currentTimeMillis() - o.optLong("ts") > NOTIFY_WINDOW_MS) continue;
            if ("skip".equals(flags.optString(o.optString("name")))) continue;
            shown.add(o);
        }
        if (shown.isEmpty()) return;

        String title;
        String text;
        if (shown.size() == 1) {
            JSONObject o = shown.get(0);
            title = o.optString("name") + " 님 통화를 기록했어요.";
            text = durText(o.optLong("sec")) + " 통화예요. 눌러서 확인해 보세요.";
        } else {
            title = "통화 " + shown.size() + "건을 기록했어요.";
            text = "눌러서 고객별로 확인해 보세요.";
        }
        ensureChannel(c);
        Intent open = new Intent(c, MainActivity.class).putExtra("open", "calls").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setColor(c.getColor(R.color.green))
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(1001, n);
    }

    static String durText(long sec) {
        if (sec < 60) return sec + "초";
        long m = sec / 60;
        long s = sec % 60;
        return s == 0 ? m + "분" : m + "분 " + s + "초";
    }
}
