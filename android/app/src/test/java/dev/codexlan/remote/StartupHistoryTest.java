package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class StartupHistoryTest {
    private static JSONObject startup() throws Exception {
        return new JSONObject().put("computer","A").put("online",false).put("connecting",true);
    }

    private static JSONObject row(String id) throws Exception {
        return new JSONObject().put("id",id).put("ready",true).put("writable",true).put("historyReady",true)
                .put("promptSuggestion","private").put("approvals",new JSONArray().put(new JSONObject()))
                .put("turns",new JSONArray().put(new JSONObject().put("id","turn")
                        .put("input","retained").put("status","inProgress")));
    }

    private static JSONObject history() throws Exception {
        return new JSONObject().put("computer","A").put("online",true).put("version",5)
                .put("selectedThreadId","old")
                .put("threads",new JSONArray().put(row("old")).put(row("selected")).put(row("background")));
    }

    @Test public void sameComputerOfflineMemoryCannotGrantLiveActions() throws Exception {
        JSONObject old = history();
        JSONObject retained = MobileState.offline(old);
        JSONObject result = MobileState.restoreHistory(startup(),retained,"selected",false);
        JSONObject selected = SessionTarget.findThread(result,"selected");
        assertFalse(result.getBoolean("online"));
        assertFalse(selected.getBoolean("ready"));
        assertFalse(selected.has("promptSuggestion"));
        assertEquals(0,selected.getJSONArray("approvals").length());
        assertEquals("selected",result.getString("selectedThreadId"));
        assertEquals("old",old.getString("selectedThreadId"));
        assertEquals("none",MobileState.composerAction(result,selected,false,"hello","auto"));
        assertEquals("connecting",UsagePresentation.connection(result,selected,""));
        assertTrue(MobileState.unavailableReason(result,selected,false).contains("正在连接"));
        assertFalse(MobileState.unavailableReason(null,null,false).contains("中断"));
        assertSame(SessionTarget.findThread(old,"selected").getJSONArray("turns"),selected.getJSONArray("turns"));
    }

    @Test public void cacheCannotCrossComputersOrBypassOfflineConversion() throws Exception {
        JSONObject state = startup();
        assertSame(state,MobileState.restoreHistory(state,history(),"selected",false));
        JSONObject other = MobileState.offline(history()).put("computer","B");
        assertSame(state,MobileState.restoreHistory(state,other,"selected",false));
        assertSame(state,MobileState.restoreHistory(state,other,"selected",true));
    }

    @Test public void lateCacheCanOnlyFillHistoryAndPreservesTheLiveBaseline() throws Exception {
        JSONObject fresh = row("selected").put("writable",false).put("turns",new JSONArray());
        JSONObject summary = row("background").put("metadataOnly",true).put("historyReady",false)
                .put("turns",new JSONArray().put(new JSONObject().put("id","turn").put("status","completed")));
        JSONObject current = new JSONObject().put("computer","A").put("online",true).put("version",91)
                .put("catalog",new JSONArray().put(fresh)).put("selectedThreadId","selected")
                .put("threads",new JSONArray().put(fresh).put(summary));
        JSONObject result = MobileState.restoreHistory(current,MobileState.offline(history()),"old",true);
        assertTrue(result.getBoolean("online"));
        assertEquals(91,result.getInt("version"));
        assertSame(current.getJSONArray("catalog"),result.getJSONArray("catalog"));
        assertEquals("selected",result.getString("selectedThreadId"));
        assertSame(fresh,SessionTarget.findThread(result,"selected"));
        assertEquals(0,fresh.getJSONArray("turns").length());
        assertFalse(fresh.getBoolean("writable"));
        JSONObject background = SessionTarget.findThread(result,"background");
        JSONObject turn = background.getJSONArray("turns").getJSONObject(0);
        assertEquals("retained",turn.getString("input"));
        assertEquals("completed",turn.getString("status"));
        assertFalse(SessionTarget.findThread(result,"old").getBoolean("ready"));
        assertFalse(ChatCatalog.canOpen(result,"old"));
        assertEquals(2,current.getJSONArray("threads").length());
    }

    @Test public void failuresAndMissingChatsRemainAuthoritativeWhenDiskFinishesLast() throws Exception {
        JSONObject lost = startup().put("connecting",false);
        JSONObject cached = MobileState.offline(history());
        JSONObject result = MobileState.restoreHistory(lost,cached,"selected",false);
        assertFalse(MobileState.connecting(result));
        assertTrue(MobileState.unavailableReason(result,null,false).contains("中断"));
        JSONObject missing = MobileState.missingSelection(lost,"selected").put("online",true);
        JSONObject filled = MobileState.restoreHistory(missing,cached,"selected",true);
        assertTrue(MobileState.isMissing(filled,"selected"));
        assertFalse(ChatCatalog.canOpen(filled,"selected"));
        assertFalse(SessionTarget.findThread(filled,"selected").getBoolean("ready"));
    }
}
