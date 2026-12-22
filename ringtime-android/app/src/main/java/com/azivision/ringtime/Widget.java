package com.azivision.ringtime;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/** 홈 화면 위젯: 지금 전화하기 좋은 한 사람 */
public class Widget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        Tick.schedule(c);
        draw(c);
    }

    static void draw(Context c) {
        AppWidgetManager m = c.getSystemService(AppWidgetManager.class);
        ComponentName me = new ComponentName(c, Widget.class);
        if (m == null || m.getAppWidgetIds(me).length == 0) return;
        String top = "RINGTIME", name = "앱을 한 번 열어 주세요", tel = null;
        try {
            JSONObject plan = new JSONObject(Tick.prefs(c).getString("plan", "{}"));
            JSONArray p = plan.getJSONArray("p");
            int th = plan.getInt("th"), from = Tick.slot(Calendar.getInstance());
            Calendar t = Calendar.getInstance();
            top = "오늘은 여기까지예요";
            name = "내일 다시 알려 드려요";
            JSONObject night = plan.optJSONObject("nt");
            int h = t.get(Calendar.HOUR_OF_DAY);
            if (night != null && (h > 20 || h < 5)) {
                top = "밤에 자주 통화했어요";
                name = night.getString("n");
                tel = night.getString("t");
                from = -1;
            } else if (h < 9) {
                t.set(Calendar.HOUR_OF_DAY, 9);
                from = Tick.slot(t);
            }
            for (int s = from; s >= 0 && s / 12 == from / 12; s++) {
                int best = -1, v = th - 1;
                for (int i = 0; i < p.length(); i++) {
                    int x = p.getJSONObject(i).getJSONArray("s").getInt(s);
                    if (x > v) {
                        v = x;
                        best = i;
                    }
                }
                if (best < 0) continue;
                boolean now = s == Tick.slot(Calendar.getInstance());
                top = now ? "지금 전화하기 좋아요" : Tick.hour(9 + s % 12) + "에 잘 받아요";
                name = p.getJSONObject(best).getString("n");
                tel = p.getJSONObject(best).getString("t");
                break;
            }
        } catch (Exception ignored) {
        }
        RemoteViews r = new RemoteViews(c.getPackageName(), R.layout.widget);
        r.setTextViewText(R.id.top, top);
        r.setTextViewText(R.id.name, name);
        r.setViewVisibility(R.id.call, tel == null ? View.GONE : View.VISIBLE);
        if (tel != null) r.setOnClickPendingIntent(R.id.call, Tick.dial(c, tel));
        r.setOnClickPendingIntent(R.id.box, PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        m.updateAppWidget(me, r);
    }
}
