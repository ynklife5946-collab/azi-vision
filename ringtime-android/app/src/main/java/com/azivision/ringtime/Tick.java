package com.azivision.ringtime;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CallLog.Calls;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.HashSet;

/** 30분마다 위젯을 새로 그리고, 안 받았던 사람이 받을 만한 때가 되면 알린다. */
final class Tick {
    private static final long HOUR = 3600000L;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("tick", 0);
    }

    static void schedule(Context c) {
        JobScheduler j = c.getSystemService(JobScheduler.class);
        if (j.getPendingJob(1) == null)
            j.schedule(new JobInfo.Builder(1, new ComponentName(c, TickJob.class)).setPeriodic(HOUR / 2).setPersisted(true).build());
    }

    static boolean canNotify(Context c) {
        return c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    static String num(String n) {
        String d = n == null ? "" : n.replaceAll("[^\\d+]", "");
        return d.startsWith("+82") ? "0" + d.substring(3) : d;
    }

    static JSONArray log(Context c, long from) {
        JSONArray a = new JSONArray();
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != 0) return a;
        String[] col = {Calls.CACHED_NAME, Calls.NUMBER, Calls.DATE, Calls.DURATION, Calls.TYPE};
        try (Cursor q = c.getContentResolver().query(Calls.CONTENT_URI, col, Calls.DATE + ">" + from, null, Calls.DATE + " DESC")) {
            while (q != null && q.moveToNext() && a.length() < 20000)
                a.put(new JSONArray().put(q.isNull(0) ? "" : q.getString(0)).put(q.isNull(1) ? "" : q.getString(1)).put(q.getLong(2)).put(q.getLong(3)).put(q.getInt(4)));
        } catch (Exception ignored) {
        }
        return a;
    }

    /** 시간표 칸: 요일(일요일 0) x 오전 9시부터 12칸. 밖이면 -1 */
    static int slot(Calendar t) {
        int h = t.get(Calendar.HOUR_OF_DAY);
        return h < 9 || h > 20 ? -1 : (t.get(Calendar.DAY_OF_WEEK) - 1) * 12 + h - 9;
    }

    static String hour(int h) {
        return h == 0 ? "밤 12시" : h == 12 ? "낮 12시" : h < 12 ? "오전 " + h + "시" : "오후 " + (h - 12) + "시";
    }

    static PendingIntent dial(Context c, String tel) {
        return PendingIntent.getActivity(c, tel.hashCode(), new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", tel, null)),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void run(Context c) {
        Widget.draw(c);
        try {
            JSONObject plan = new JSONObject(prefs(c).getString("plan", "{}"));
            int s = slot(Calendar.getInstance());
            if (!plan.optBoolean("on") || s < 0 || !canNotify(c)) return;
            JSONArray people = plan.getJSONArray("p"), log = log(c, System.currentTimeMillis() - 48 * HOUR);
            for (int i = 0; i < people.length(); i++) {
                JSONObject p = people.getJSONObject(i);
                String tel = num(p.getString("t"));
                if (p.getJSONArray("s").getInt(s) < plan.getInt("th")) continue;
                // 그 사람과의 가장 최근 통화가 "내가 걸었는데 안 받음"일 때만
                for (int k = 0; k < log.length(); k++) {
                    JSONArray e = log.getJSONArray(k);
                    if (!num(e.getString(1)).equals(tel)) continue;
                    long at = e.getLong(2);
                    if (e.getInt(4) == Calls.OUTGOING_TYPE && e.getLong(3) < 5 && System.currentTimeMillis() - at > HOUR
                            && prefs(c).getLong("n" + tel, 0) != at) {
                        prefs(c).edit().putLong("n" + tel, at).apply();
                        show(c, p.getString("n"), tel, at);
                    }
                    break;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void show(Context c, String name, String tel, long at) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("again", "다시 걸 때 알림", NotificationManager.IMPORTANCE_DEFAULT));
        Calendar t = Calendar.getInstance();
        int day = t.get(Calendar.DAY_OF_YEAR);
        t.setTimeInMillis(at);
        String when = (t.get(Calendar.DAY_OF_YEAR) == day ? "아까 " : "지난번 ") + hour(t.get(Calendar.HOUR_OF_DAY));
        m.notify(tel, 1, new Notification.Builder(c, "again").setSmallIcon(R.drawable.ic_call).setColor(0xFF0A8F62)
                .setContentTitle(name + ", 지금 잘 받을 시간이에요").setContentText(when + "에는 안 받았어요. 다시 걸어 볼까요?")
                .setContentIntent(dial(c, tel)).setAutoCancel(true).build());
    }

    private Tick() {
    }
}
