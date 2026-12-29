package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static dev.codexlan.remote.LiveTasks.State.*;
import static org.junit.Assert.*;

public class LiveTasksTest {
    private final LiveTasks live = new LiveTasks();

    private static JSONObject chat(String id) throws Exception {
        JSONObject turn = new JSONObject().put("id", "t").put("status", "inProgress").put("startedAtMs", 100);
        return new JSONObject().put("id", id).put("name", "测试 " + id).put("ready", true)
            .put("activeTurnId", "t").put("turns", new JSONArray().put(turn));
    }

    private static JSONObject snapshot(String selected, JSONObject... chats) throws Exception {
        JSONArray rows = new JSONArray();
        for (JSONObject chat : chats) rows.put(chat);
        return new JSONObject().put("online", true).put("selectedThreadId", selected).put("threads", rows);
    }

    private static JSONObject turn(JSONObject chat) throws Exception {
        return chat.getJSONArray("turns").getJSONObject(0);
    }

    private static void finish(JSONObject chat, String status) throws Exception {
        chat.put("activeTurnId", "");
        turn(chat).put("status", status);
    }

    @Test public void requiresLiveSelectionAndExplicitOwnerDespiteCachedHistory() throws Exception {
        JSONObject a = chat("a"), b = chat("b");
        JSONObject state = snapshot("a", a, b);
        a.remove("activeTurnId");
        assertTrue(live.update(state, 200).isEmpty());
        for (Object id : new Object[]{"", "null", JSONObject.NULL, 42}) {
            a.put("activeTurnId", id);
            assertTrue(live.update(state, 200).isEmpty());
        }
        a.put("activeTurnId", "t").put("connectionMode", "offline");
        assertTrue(live.update(state, 200).isEmpty());
        a.put("connectionMode", "native").put("ready", false);
        assertTrue(live.update(state, 200).isEmpty());
        a.put("ready", true);
        assertTrue(live.update(state.put("missingThreadId", "a"), 200).isEmpty());
        state.remove("missingThreadId");
        finish(a, "completed");
        assertTrue(live.update(state, 200).isEmpty());
        assertEquals("b", live.update(snapshot("b", a, b), 300).get(0).threadId());
        assertTrue(live.update(MobileState.offline(state), 400).isEmpty());
        assertTrue(live.update(state, 500).isEmpty());
        assertTrue(live.update(null, 600).isEmpty());
    }

    @Test public void unchangedDeltaAndMissingClockDoNotRestartTheTask() throws Exception {
        JSONObject a = chat("a");
        turn(a).remove("startedAtMs");
        JSONObject full = snapshot("a", a).put("version", 1);
        List<LiveTasks.Task> first = live.update(full, 200);
        assertEquals(200, first.get(0).startMs());
        JSONObject incoming = snapshot("a", chat("a").put("turns", new JSONArray()))
            .put("sync", "delta").put("baseVersion", 1).put("version", 2);
        JSONObject delta = MobileState.merge(full, incoming).put("online", true);
        assertEquals(first, live.update(delta, 900));
        assertEquals(first, live.update(delta, 1100));
        a.put("activity", new JSONObject().put("startedAtMs", 150));
        assertEquals(150, live.update(full, 1200).get(0).startMs());
        a.put("activeTurnId", "new");
        a.remove("activity");
        assertEquals(1300, live.update(full, 1300).get(0).startMs());
        finish(a, "completed"); // Old turn t finished, no outcome for new.
        assertTrue(live.update(full, 1400).isEmpty());
    }

    @Test public void selectedAndPreviouslySelectedTasksRankByAttentionThenRecency() throws Exception {
        JSONObject a = chat("a"), b = chat("b"), c = chat("c"), other = chat("other");
        JSONObject state = snapshot("a", a, b, c, other);
        assertEquals(1, live.update(state, 200).size());
        assertEquals("b", live.update(state.put("selectedThreadId", "b"), 300).get(0).threadId());
        JSONObject request = new JSONObject().put("id", 1).put("turnId", "t").put("kind", "waitingOnApproval");
        a.put("metadataOnly", true).put("attentionRequests", new JSONArray().put(request));
        List<LiveTasks.Task> tasks = live.update(state.put("selectedThreadId", "c"), 400);
        assertEquals(3, tasks.size());
        assertEquals("a", tasks.get(0).threadId());
        assertEquals(APPROVAL, tasks.get(0).state());
        assertEquals("c", tasks.get(1).threadId());
        finish(a, "failed");
        assertEquals(FAILED, live.update(state, 500).get(2).state());
        finish(c, "cancelled");
        tasks = live.update(state, 600);
        assertEquals(RUNNING, tasks.get(0).state());
        assertEquals(INTERRUPTED, tasks.get(1).state());
        assertEquals(FAILED, tasks.get(2).state());
    }

    @Test public void terminalStateExpiresOnceAndNewTurnReplacesIt() throws Exception {
        JSONObject a = chat("a"), state = snapshot("a", a);
        live.update(state, 200);
        finish(a, "completed");
        LiveTasks.Task done = live.update(state, 300).get(0);
        assertEquals(DONE, done.state());
        assertFalse(done.active());
        assertEquals(100, done.startMs());
        assertEquals(done, live.update(state, 60_299).get(0));
        assertTrue(live.update(state, 60_300).isEmpty());
        assertTrue(live.update(state, 60_500).isEmpty());

        JSONObject b = chat("b"), next = snapshot("b", b);
        live.update(next, 61_000);
        turn(b).put("failureReason", "quota");
        finish(b, "interrupted");
        assertEquals("额度不足", live.update(next, 62_000).get(0).summary());
        b.put("activeTurnId", "next");
        List<LiveTasks.Task> tasks = live.update(next, 63_000);
        assertEquals(1, tasks.size());
        assertEquals(RUNNING, tasks.get(0).state());
    }

    @Test public void islandTapPrefersAnswerableChatOverSelectedDesktopOnlyRequest() throws Exception {
        JSONObject a=chat("a"), b=chat("b");
        JSONObject request=new JSONObject().put("id",1).put("turnId","t")
            .put("questions",new JSONArray().put(new JSONObject().put("title","请确认")));
        a.put("questions",new JSONArray().put(request)).put("capabilities",new JSONObject().put("answer",true));
        b.put("questions",new JSONArray().put(new JSONObject(request.toString()).put("readOnly",true)));
        live.update(snapshot("a",a,b),200);
        assertEquals("a",live.update(snapshot("b",a,b),300).get(0).threadId());
        request.put("submitting",true);
        assertEquals("b",live.update(snapshot("b",a,b),400).get(0).threadId());
    }

    @Test public void onlyCurrentUnansweredRequestsNeedAttention() throws Exception {
        JSONObject a = chat("a"), state = snapshot("a", a);
        JSONObject request = new JSONObject().put("id", 1).put("turnId", "t")
            .put("questions", new JSONArray().put(new JSONObject().put("title", "PRIVATE").put("isSecret", true)));
        a.put("questions", new JSONArray().put(request));
        LiveTasks.Task input = live.update(state, 200).get(0);
        assertTrue(input.active());
        assertTrue(input.attention());
        assertEquals(INPUT, input.state());
        assertFalse(input.toString().contains("PRIVATE"));
        request.put("readOnly", true);
        assertEquals("请在电脑上回复", live.update(state, 300).get(0).summary());
        request.put("submitting", true);
        assertFalse(live.update(state, 400).get(0).attention());
        request.put("turnId", "old").put("submitting", false);
        JSONObject approval = new JSONObject().put("id", 2).put("turnId", "t").put("command", "PRIVATE");
        a.put("approvals", new JSONArray().put(approval));
        LiveTasks.Task task = live.update(state, 500).get(0);
        assertEquals(APPROVAL, task.state());
        assertFalse(task.toString().contains("PRIVATE"));
        approval.put("submitting", true);
        assertEquals(RUNNING, live.update(state, 600).get(0).state());
        approval.put("turnId", "old").put("submitting", false);
        assertEquals(RUNNING, live.update(state, 700).get(0).state());
        a.put("attentionRequests", new JSONArray().put(new JSONObject()
            .put("turnId", "t").put("id", 3).put("kind", "waitingOnUserInput")));
        assertEquals(INPUT, live.update(state, 800).get(0).state());
    }

    @Test public void usesOnlyShortLabelsAndIgnoresStaleBackgroundTools() throws Exception {
        JSONObject a = chat("a"), state = snapshot("a", a);
        a.put("activity", new JSONObject().put("label", "PRIVATE").put("summary", "PRIVATE"));
        JSONObject tool = new JSONObject().put("type", "tool").put("toolType", "commandExecution")
            .put("status", "inProgress").put("action", "read").put("actionLabel", "/PRIVATE");
        turn(a).put("input", "PRIVATE prompt").put("timeline", new JSONArray().put(tool));
        for (String name : new String[]{"PRIVATE prompt", "PRIVATE\ntext", "/PRIVATE/file", "C:\\PRIVATE"}) {
            a.put("name", name);
            LiveTasks.Task task = live.update(state, 200).get(0);
            assertFalse(task.toString().contains("PRIVATE"));
            assertEquals("正在读取文件", task.summary());
        }
        a.put("metadataOnly", true).put("name", "修复界面");
        LiveTasks.Task background = live.update(snapshot("b", a), 300).get(0);
        assertEquals("修复界面", background.title());
        assertEquals("正在处理", background.summary());
    }
}
