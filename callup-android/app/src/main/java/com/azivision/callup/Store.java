package com.azivision.callup;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 폰 안에만 저장하는 작은 장부. 서버로 아무것도 보내지 않는다. */
final class Store {
    private static final String NAME = "callup";
    private static final int MAX_CALLS = 5000;

    private Store() {}

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static synchronized JSONArray calls(Context c) {
        try {
            return new JSONArray(prefs(c).getString("calls", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    static synchronized void saveCalls(Context c, JSONArray arr) {
        // 오래된 것부터 잘라 용량을 지킨다
        if (arr.length() > MAX_CALLS) {
            JSONArray cut = new JSONArray();
            for (int i = arr.length() - MAX_CALLS; i < arr.length(); i++) cut.put(arr.opt(i));
            arr = cut;
        }
        prefs(c).edit().putString("calls", arr.toString()).apply();
    }

    static synchronized JSONObject flags(Context c) {
        try {
            return new JSONObject(prefs(c).getString("flags", "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static synchronized void setFlag(Context c, String name, String type) {
        JSONObject f = flags(c);
        try {
            if (type == null || type.isEmpty()) f.remove(name);
            else f.put(name, type);
        } catch (JSONException ignored) {}
        prefs(c).edit().putString("flags", f.toString()).apply();
    }

    static String get(Context c, String key, String def) {
        return prefs(c).getString("p_" + key, def);
    }

    static void put(Context c, String key, String val) {
        prefs(c).edit().putString("p_" + key, val).apply();
    }

    static int minSec(Context c) {
        try {
            return Integer.parseInt(get(c, "minSec", "30"));
        } catch (NumberFormatException e) {
            return 30;
        }
    }
}
