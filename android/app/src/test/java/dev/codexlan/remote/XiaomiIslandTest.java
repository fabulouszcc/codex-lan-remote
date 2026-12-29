package dev.codexlan.remote;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class XiaomiIslandTest {
    @Test public void onlyExpandedTemplateReceivesTaskTitleAndDetails() throws Exception {
        String title = "项目 \"A\"";
        String detail = "正在搜索文件";
        String json = XiaomiFocusPayload.payload(title, detail, "运行中", false, false).toString();
        JSONObject params = new JSONObject(json).getJSONObject("param_v2");
        assertEquals("codex_task", params.getString("business"));
        assertEquals(1, params.getInt("protocol"));
        assertTrue(params.getBoolean("updatable"));
        assertFalse(params.getBoolean("filterWhenNoPermission"));
        assertFalse(params.getBoolean("islandFirstFloat"));
        assertEquals("reopen", params.getString("reopen"));
        JSONObject expanded = params.getJSONObject("baseInfo");
        assertEquals(2, expanded.getInt("type"));
        assertEquals(title, expanded.getString("title"));
        assertEquals(detail, expanded.getString("content"));
        assertEquals("运行中", params.getString("ticker"));
        assertEquals("运行中", params.getString("aodTitle"));
        JSONObject island = params.getJSONObject("param_island");
        JSONObject big = island.getJSONObject("bigIslandArea");
        assertEquals("运行中", big.getJSONObject("textInfo").getString("title"));
        assertFalse(big.getJSONObject("textInfo").getBoolean("showHighlightColor"));
        assertFalse(island.toString().contains("项目"));
        assertFalse(island.toString().contains(detail));
        String pic = params.getJSONObject("picInfo").getString("pic");
        assertTrue(pic.startsWith("miui.focus.pic_"));
        assertEquals(pic, big.getJSONObject("imageTextInfoLeft").getJSONObject("picInfo").getString("pic"));
        assertEquals(pic, island.getJSONObject("smallIslandArea").getJSONObject("picInfo").getString("pic"));
        assertEquals(pic, params.getString("aodPic"));
        assertEquals(pic, params.getString("tickerPic"));
    }

    @Test public void waitingUpdatesHighlightStatusWithoutReopeningOrFloating() throws Exception {
        JSONObject params = XiaomiFocusPayload.payload("项目", "等待你审批", "待审批", true, true)
            .getJSONObject("param_v2");
        assertEquals("close", params.getString("reopen"));
        assertFalse(params.getBoolean("enableFloat"));
        JSONObject island = params.getJSONObject("param_island");
        assertTrue(island.getString("highlightColor").matches("#[0-9A-Fa-f]{6}"));
        JSONObject text = island.getJSONObject("bigIslandArea").getJSONObject("textInfo");
        assertTrue(text.getBoolean("showHighlightColor"));
        assertEquals("待审批", text.getString("title"));
    }

    @Test public void missingTextStillProvidesRequiredTemplateFields() throws Exception {
        JSONObject params = XiaomiFocusPayload.payload(null, "  ", "", true, false).getJSONObject("param_v2");
        assertEquals("Codex 任务", params.getJSONObject("baseInfo").getString("title"));
        assertEquals("待处理", params.getJSONObject("baseInfo").getString("content"));
        assertEquals("待处理", params.getString("aodTitle"));
    }
}
