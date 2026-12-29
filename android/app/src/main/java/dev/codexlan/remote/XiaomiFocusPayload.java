package dev.codexlan.remote;

import org.json.JSONException;
import org.json.JSONObject;

/** Pure template builder. No Android framework classes or device state required. */
final class XiaomiFocusPayload {
    static final String PIC = "miui.focus.pic_codex";

    private XiaomiFocusPayload() {}

    static JSONObject payload(String title, String detail, String brief, boolean attention, boolean update)
            throws JSONException {
        // Keep chat names and details off the collapsed island and always-on display.
        if (brief == null || brief.trim().isEmpty()) brief = attention ? "待处理" : "运行中";
        if (title == null || title.trim().isEmpty()) title = "Codex 任务";
        if (detail == null || detail.trim().isEmpty()) detail = brief;

        // Summary template 2 places the app icon and a short status on opposite
        // sides of the camera. The secondary island shows only the app icon.
        JSONObject icon = new JSONObject().put("type", 1).put("pic", PIC);
        JSONObject left = new JSONObject().put("type", 1).put("picInfo", icon);
        JSONObject right = new JSONObject().put("title", brief).put("showHighlightColor", attention);
        JSONObject island = new JSONObject()
            .put("islandProperty", 1)
            .put("bigIslandArea", new JSONObject().put("imageTextInfoLeft", left).put("textInfo", right))
            .put("smallIslandArea", new JSONObject().put("picInfo", icon));
        if (attention) island.put("highlightColor", "#FFBE62");

        // Expanded template 2. Existing approval/input notifications handle alerts.
        JSONObject params = new JSONObject()
            .put("protocol", 1)
            .put("business", "codex_task")
            .put("updatable", true)
            .put("reopen", update ? "close" : "reopen")
            .put("filterWhenNoPermission", false)
            .put("islandFirstFloat", false)
            .put("enableFloat", false)
            .put("ticker", brief).put("tickerPic", PIC)
            .put("aodTitle", brief).put("aodPic", PIC)
            .put("param_island", island)
            .put("baseInfo", new JSONObject().put("type", 2).put("title", title).put("content", detail))
            .put("picInfo", new JSONObject().put("type", 1).put("pic", PIC).put("picDark", PIC));
        return new JSONObject().put("param_v2", params);
    }
}
