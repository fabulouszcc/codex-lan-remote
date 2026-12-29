package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;

/** Only a saved computer can be offered. Never take the displayed name or network from an intent. */
record NotificationTarget(String computer, String chat, String name) {
    static NotificationTarget offer(String active, String computer, String chat, JSONArray saved) {
        if (computer == null || computer.isEmpty() || computer.equals(active) || chat == null ||
                !chat.matches("[a-zA-Z0-9_-]{1,128}") || saved == null) return null;
        for (int i=0;i<saved.length();i++) {
            JSONObject row = saved.optJSONObject(i);
            if (row != null && computer.equals(row.optString("fingerprint")))
                return new NotificationTarget(computer, chat, row.optString("name", "已配对电脑"));
        }
        return null;
    }
}
