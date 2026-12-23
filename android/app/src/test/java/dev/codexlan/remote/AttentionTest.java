package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class AttentionTest {
    private JSONObject thread() throws Exception {
        return new JSONObject().put("id","chat").put("ready",true).put("activeTurnId","turn")
            .put("connectionMode","native").put("capabilities",new JSONObject().put("queue",false).put("answer",false))
            .put("turns",new JSONArray().put(new JSONObject().put("id","turn").put("status","inProgress")));
    }
    private JSONObject state(JSONObject thread) throws Exception {
        return new JSONObject().put("online",true).put("threads",new JSONArray().put(thread));
    }
    @Test public void liveQuestionAlertsRequireAnUnansweredFieldOnTheActiveTurn() throws Exception {
        JSONObject request = new JSONObject().put("id",4).put("turnId","turn").put("readOnly",true)
            .put("questions",new JSONArray().put(new JSONObject().put("title","Which?")));
        JSONObject chat = thread().put("questions",new JSONArray().put(request));
        JSONObject current = state(chat);
        assertEquals("question",MobileState.alerts(null,current).getJSONObject(0).getString("kind"));
        request.put("submitting",true);
        assertEquals(0,MobileState.alerts(null,current).length());
        request.put("submitting",false).put("turnId","old");
        assertEquals(0,MobileState.alerts(null,current).length());
        request.put("turnId","turn").put("questions",new JSONArray());
        assertEquals(0,MobileState.alerts(null,current).length());
    }
    @Test public void readOnlyAttentionAndQueueSurviveBackgroundHistoryAndClearOffline() throws Exception {
        JSONObject chat = thread().put("metadataOnly",true).put("queueReadable",true)
            .put("queuedMessages",new JSONArray().put(new JSONObject().put("id","queued").put("text","next")))
            .put("attentionRequests",new JSONArray().put(new JSONObject().put("id",8).put("turnId","turn")));
        JSONObject current = MobileState.mergeHistory(state(chat), new JSONObject().put("id","chat").put("turns",new JSONArray()));
        JSONObject live = current.getJSONArray("threads").getJSONObject(0);
        assertTrue(live.getBoolean("queueReadable"));
        assertEquals("waiting",UsagePresentation.connection(current,live,""));
        assertEquals("attention",MobileState.alerts(null,current).getJSONObject(0).getString("kind"));
        JSONObject offline = MobileState.offline(current);
        assertEquals(0,MobileState.alerts(null,offline).length());
        JSONObject stale = offline.getJSONArray("threads").getJSONObject(0);
        assertEquals(0,stale.getJSONArray("attentionRequests").length());
        assertEquals(0,stale.getJSONArray("queuedMessages").length());
        assertFalse(stale.getBoolean("queueReadable"));
        assertEquals(1,live.getJSONArray("attentionRequests").length());
        assertEquals(1,live.getJSONArray("queuedMessages").length());
    }
}
