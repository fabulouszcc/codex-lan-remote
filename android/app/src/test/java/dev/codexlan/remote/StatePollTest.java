package dev.codexlan.remote;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class StatePollTest {
    @Test public void onlyVisibleSelectedChatsRequestLiveAndKeepTheirBaseline() {
        StatePoll poll = new StatePoll();
        AtomicInteger cancelled = new AtomicInteger();
        Runnable old = cancelled::incrementAndGet;
        assertEquals("/v1/state?delta=1&after=41", poll.begin("41", true, old));
        poll.visibility(true);
        assertEquals(1, cancelled.get());

        Runnable current = cancelled::incrementAndGet;
        assertEquals("/v1/state?delta=1&after=41&live=1", poll.begin("41", true, current));
        poll.finish(old); // A delayed close cannot remove the new reader.
        poll.visibility(true);
        poll.visibility(false);
        assertEquals(1, cancelled.get());
        poll.visibility(false);
        assertEquals(2, cancelled.get());
        assertEquals("/v1/state?delta=1&after=42", poll.begin("42", true, current));
        poll.finish(current);
        poll.visibility(true);
        assertEquals(2, cancelled.get());
        assertEquals("/v1/state?delta=1&live=1", poll.begin("", true, current));
        poll.finish(current);
        assertEquals("/v1/state?delta=1", poll.begin("", false, current));
        poll.visibility(false);
        assertEquals(2, cancelled.get());
    }

    @Test public void aSlowWriteKeepsOnlyTheNewestSnapshotQueued() {
        ArrayDeque<Runnable> disk = new ArrayDeque<>();
        AtomicInteger version = new AtomicInteger(), written = new AtomicInteger();
        PendingSave[] save = new PendingSave[1];
        save[0] = new PendingSave(disk::add, () -> {
            written.set(version.get());
            if (version.get() == 20) {
                for (int i = 21; i <= 60; i++) {
                    version.set(i);
                    save[0].request();
                }
            }
        });
        for (int i = 1; i <= 20; i++) {
            version.set(i);
            save[0].request();
        }
        assertEquals(0, written.get());
        assertEquals(1, disk.size());
        disk.remove().run();
        assertEquals(20, written.get());
        assertEquals(1, disk.size());
        disk.remove().run();
        assertEquals(60, written.get());
        assertTrue(disk.isEmpty());
    }

    @Test public void isolatedEventsRenderImmediatelyAndBurstsHaveABoundedDelay() {
        RenderGate gate = new RenderGate();
        assertEquals(0, gate.delay(1000));
        assertTrue(gate.begin(1000));
        assertFalse(gate.begin(1020));
        assertEquals(28, gate.delay(1020));
        assertTrue(gate.complete(5, true));
        assertEquals(0, gate.delay(1048));
        assertTrue(gate.begin(1048));
        assertTrue(gate.complete(6, true));
        assertEquals(0, gate.delay(1480));
    }

    @Test public void unchangedHistoryIsReusedWhileRequestsAndStatusStayCurrent() throws Exception {
        JSONObject priorTurn = new JSONObject().put("id","a").put("input","hello").put("status","inProgress");
        JSONObject active = new JSONObject().put("id","live").put("ready",true).put("historyReady",true)
                .put("turns",new JSONArray().put(priorTurn));
        JSONObject cached = new JSONObject(active.toString()).put("id","other")
                .put("promptSuggestion","old").put("approvals",new JSONArray().put(new JSONObject()));
        JSONObject before = new JSONObject().put("version",1).put("online",true)
                .put("threads",new JSONArray().put(active).put(cached));
        JSONObject pending = new JSONObject().put("id","form").put("turnId","a")
                .put("questions",new JSONArray().put(new JSONObject()));
        JSONObject row = new JSONObject().put("id","live").put("turnOrder",new JSONArray().put("a"))
                .put("ready",true).put("historyReady",true).put("turns",new JSONArray())
                .put("questions",new JSONArray().put(pending));
        JSONObject wire = new JSONObject().put("version",2).put("sync","delta").put("baseVersion",1)
                .put("threads",new JSONArray().put(row));
        JSONObject merged = MobileState.merge(before,wire).put("online",true);
        JSONObject retained = SessionTarget.findThread(merged,"other");
        assertSame(cached.getJSONArray("turns"), retained.getJSONArray("turns"));
        assertFalse(retained.optBoolean("ready"));
        assertFalse(retained.has("promptSuggestion"));
        assertEquals(0, retained.getJSONArray("approvals").length());
        assertTrue(cached.optBoolean("ready"));
        assertEquals(1, cached.getJSONArray("approvals").length());
        assertSame(active.getJSONArray("turns"), SessionTarget.findThread(merged,"live").getJSONArray("turns"));
        assertEquals("question",MobileState.alerts(before,merged).getJSONObject(0).getString("kind"));

        JSONObject end = new JSONObject().put("id","a").put("status","completed");
        row.put("turns",new JSONArray().put(end)).put("questions",new JSONArray());
        JSONObject finished = MobileState.merge(merged,wire.put("version",3).put("baseVersion",2));
        JSONObject fresh = SessionTarget.findThread(finished,"live").getJSONArray("turns").getJSONObject(0);
        assertEquals("hello",fresh.getString("input"));
        assertEquals("completed",fresh.getString("status"));
        assertEquals("inProgress",priorTurn.getString("status"));
        assertFalse(end.has("input"));
        assertEquals("result",MobileState.alerts(merged,finished).getJSONObject(0).getString("kind"));

        row.put("turnOrder",new JSONArray()).put("turns",new JSONArray());
        JSONObject cleared = MobileState.merge(finished,wire.put("version",4).put("baseVersion",3));
        assertEquals(0, SessionTarget.findThread(cleared,"live").getJSONArray("turns").length());
    }
}
