package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionTargetTest {
    @Test public void offlineRestoreKeepsHistoryAndIsolatesControlsWithoutCloningEveryTurn() throws Exception {
        JSONArray turns=new JSONArray().put(new JSONObject().put("id","t").put("input","a".repeat(50000)));
        JSONObject live=new JSONObject().put("ready",true).put("turns",turns)
            .put("approvals",new JSONArray().put(new JSONObject().put("id","p")));
        JSONObject source=new JSONObject().put("computer","A").put("online",true)
            .put("threads",new JSONArray().put(live));
        assertNull(SessionTarget.offlineCache(source,"B"));
        JSONObject copy=SessionTarget.offlineCache(source,"A");
        assertFalse(copy.getBoolean("online"));
        JSONObject cached=copy.getJSONArray("threads").getJSONObject(0);
        assertSame(turns,cached.getJSONArray("turns"));
        assertFalse(cached.getBoolean("ready"));
        assertEquals(0,cached.getJSONArray("approvals").length());
        assertTrue(live.getBoolean("ready"));
        assertTrue(source.getBoolean("online"));
        assertEquals(1,live.getJSONArray("approvals").length());
        assertEquals("A",SessionTarget.offlineCache(new JSONObject(),"A").getString("computer"));
    }
    @Test public void anOldConnectionCannotClaimAFailoverAfterSwitchOrRepair() throws Exception {
        String address = "https://desktop:9443";
        JSONObject saved = new JSONObject().put("address", address).put("fingerprint", "A")
            .put("token", "initial").put("networkMode", "lan");
        assertTrue(SessionTarget.matches(saved, "A", address, "initial", true));
        assertFalse(SessionTarget.matches(saved, "B", address, "initial", true));
        assertFalse(SessionTarget.matches(saved, "A", "https://other:9443", "initial", true));
        assertFalse(SessionTarget.matches(saved, "A", address, "initial", false));
        assertFalse(SessionTarget.matches(saved, "A", address, "repaired", true));
        assertFalse(SessionTarget.matches(null, "A", address, "initial", true));
    }

    @Test public void quickApprovalRequiresTheExactLiveComputerTurnAndRequest() throws Exception {
        JSONObject request = new JSONObject().put("id", 7).put("turnId", "turn").put("kind", "command")
            .put("command", "echo ok").put("decisions", new JSONArray().put("accept").put("decline"));
        JSONObject thread = new JSONObject().put("id", "thread").put("ready", true)
            .put("capabilities", new JSONObject().put("approvals", true))
            .put("approvals", new JSONArray().put(request));
        JSONObject snapshot = new JSONObject().put("computer", "A").put("online", true)
            .put("threads", new JSONArray().put(thread));
        JSONObject command = new JSONObject().put("op", "approve").put("requestId", 7)
            .put("threadId", "thread").put("turnId", "turn").put("decision", "accept");
        assertTrue(SessionTarget.canApprove(snapshot, "A", command));
        assertFalse(SessionTarget.canApprove(snapshot, "B", command));
        assertFalse(SessionTarget.canApprove(MobileState.offline(snapshot), "A", command));
        assertFalse(SessionTarget.canApprove(snapshot, "A", new JSONObject(command.toString()).put("turnId", "new")));
        assertFalse(SessionTarget.canApprove(snapshot, "A", new JSONObject(command.toString()).put("requestId", "7")));
        assertFalse(SessionTarget.canApprove(snapshot, "A", new JSONObject(command.toString()).put("decision", "cancel")));
        request.put("truncated", true);
        assertFalse(SessionTarget.canApprove(snapshot, "A", command));
        command.put("decision", "decline");
        assertTrue(SessionTarget.canApprove(snapshot, "A", command));
        request.put("submitting", true);
        assertFalse(SessionTarget.canApprove(snapshot, "A", command));
    }
}
