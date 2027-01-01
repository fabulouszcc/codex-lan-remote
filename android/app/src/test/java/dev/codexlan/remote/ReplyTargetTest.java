package dev.codexlan.remote;

import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReplyTargetTest {
    private final ReplyTarget target = new ReplyTarget();

    private static JSONObject thread(String id, String turn, JSONObject... messages) throws Exception {
        JSONArray timeline = new JSONArray().put(new JSONObject().put("type","user").put("text","问题").put("id","u"));
        for (JSONObject item : messages) timeline.put(item);
        JSONObject latest = new JSONObject().put("id",turn).put("timeline",timeline).put("status","inProgress");
        return new JSONObject().put("ready",true).put("id",id).put("activeTurnId",turn)
            .put("historyReady",true).put("turns",new JSONArray().put(latest));
    }

    private static JSONObject reply(String text) throws Exception {
        return new JSONObject().put("type","message").put("phase","final_answer").put("text",text).put("id","a");
    }

    private List<ChatRows.Row> observe(String computer, JSONObject thread) throws Exception {
        List<ChatRows.Row> rows = ChatRows.visible(ChatRows.build(thread), Collections.emptySet());
        target.observe(computer,thread,rows);
        return rows;
    }

    @Test public void firstSnapshotAndChangingChatComputerOrTurnNeverReplay() throws Exception {
        observe("mac",thread("c","t",reply("旧")));
        assertFalse(target.animate);
        List<ChatRows.Row> rows = observe("mac",thread("c","t",reply("旧文字新内容")));
        assertTrue(target.animate);
        assertTrue(target.matches(rows.get(rows.size()-1)));
        assertFalse(target.matches(rows.get(0)));
        observe("win",thread("c","t",reply("旧文字新内容！")));
        assertFalse(target.animate);
        observe("win",thread("d","t",reply("旧文字新内容！！")));
        assertFalse(target.animate);
        observe("win",thread("d","s",reply("旧文字新内容！！！")));
        assertFalse(target.animate);
    }

    @Test public void activityCanBecomeCommentaryThenAnswerAndItemCompletionContinues() throws Exception {
        observe("mac",thread("c","t"));
        JSONObject note = reply("正在检查").put("id","n").put("phase","commentary");
        List<ChatRows.Row> rows = observe("mac",thread("c","t",note));
        assertEquals("activity",rows.get(rows.size()-1).type);
        assertTrue(target.matches(rows.get(rows.size()-2)));
        assertTrue(target.animate && target.newMessage);
        observe("mac",thread("c","t",note,reply("结论")));
        assertTrue(target.animate && target.newMessage);
        observe("mac",thread("c","t",note,reply("改写")));
        assertFalse(target.animate);
        observe("mac",thread("c","t",note,reply("改写后")));
        assertTrue(target.animate && !target.newMessage);
        observe("mac",thread("c","t",note,reply("改写后的全文").put("completedAtMs",1500L)));
        assertTrue(target.animate && !target.newMessage);
        for (String status : new String[]{"interrupted","cancelled","failed"}) {
            observe("mac",thread("c","t"));
            JSONObject stopped = thread("c","t",reply("结论"));
            stopped.getJSONArray("turns").getJSONObject(0).put("status",status);
            observe("mac",stopped);
            assertFalse(target.animate);
        }
    }

    private static JSONObject completed(JSONObject... messages) throws Exception {
        JSONObject value=thread("c","t",messages).put("activeTurnId","");
        value.getJSONArray("turns").getJSONObject(0).put("status","completed").put("completedAtMs",2000L);
        return value;
    }

    @Test public void terminalOnlyPacketStartsAtOneCharacterAndRepeatedSnapshotsKeepDraining() throws Exception {
        observe("mac",thread("c","t"));
        String text = "海上日出".repeat(55);
        JSONObject done=completed(reply(text).put("completedAtMs",1800L));
        List<ChatRows.Row> rows=observe("mac",done);
        assertTrue(target.animate && target.newMessage);
        assertTrue(target.matches(rows.get(rows.size()-1)));
        assertTrue(rows.get(rows.size()-1).data.optBoolean("final"));
        ReplyStream clock = new ReplyStream();
        clock.append(text,false,target.animate,1000);
        assertEquals(1,clock.shown());
        for (long time=1100; time<6900; time+=100) {
            observe("mac",done);
            assertTrue(target.animate && !target.newMessage);
            clock.append(text,false,target.animate,time);
            clock.tick(time);
            if (time==1400) assertTrue(clock.shown()>5 && clock.shown()<25);
            if (time==3900) assertEquals(110,clock.shown(),5);
        }
        clock.tick(7200);
        assertFalse(clock.playing());
        assertEquals(text.length(),clock.shown());
        observe("mac",completed(reply(text+"更正")));
        assertFalse(target.animate);
        target.clear();
        observe("mac",done);
        assertFalse(target.animate);
        observe("mac",done);
        assertFalse(target.animate);
    }

    @Test public void firstAnswerAfterToolFoldingIsNotMistakenForBackfill() throws Exception {
        JSONObject note = reply("核对中").put("id","n").put("phase","commentary");
        observe("mac",thread("c","t",note));
        List<ChatRows.Row> rows = observe("mac",completed(note,reply("正文")));
        assertEquals("work",rows.get(rows.size()-2).type);
        assertTrue(target.animate && target.newMessage);
    }

    @Test public void completedSuffixExtendsTheInFlightTextButNeverReplaysHistory() throws Exception {
        observe("mac",thread("c","t"));
        observe("mac",thread("c","t",reply("这里是")));
        assertTrue(target.animate && target.newMessage);
        observe("mac",completed(reply("这里是终稿")));
        assertTrue(target.animate && !target.newMessage);
        observe("mac",completed(reply("替换后的内容")));
        assertFalse(target.animate);
        observe("win",completed(reply("替换后的内容")));
        assertFalse(target.animate);
        observe("mac",thread("c","t").put("historyReady",false));
        observe("mac",completed(reply("历史")));
        assertFalse(target.animate);
    }

    @Test public void cachedMetadataConnectionLossAndReturningToForegroundRebaseTheMessage() throws Exception {
        for (JSONObject cached : new JSONObject[]{
            thread("a","t",reply("甲")).put("metadataOnly",true),
            thread("a","t",reply("甲")).put("ready",false),
            thread("a","t",reply("甲")).put("connectionMode","offline"),
            thread("a","t",reply("甲")).put("historyReady",false),
            thread("a","t",reply("甲")).put("activeTurnId","")
        }) {
            observe("mac",cached);
            assertFalse(target.animate);
            observe("mac",thread("a","t",reply("甲乙")));
            assertFalse(target.animate);
            observe("mac",thread("a","t",reply("甲乙丙")));
            assertTrue(target.animate);
        }
        target.clear();
        observe("mac",thread("a","t",reply("甲乙丙丁")));
        assertFalse(target.animate);
    }

    @Test public void cardsAndToolRowsNeverStream() throws Exception {
        observe("mac",thread("c","t"));
        for (JSONObject item : new JSONObject[]{
            reply("请作答").put("delivery","async"),
            reply("请选择").put("questions",new JSONArray()),
            new JSONObject().put("type","tool").put("id","cmd").put("toolType","commandExecution")
        }) {
            for (ChatRows.Row row : observe("mac",thread("c","t",item))) assertFalse(target.matches(row));
            assertFalse(target.animate);
        }
    }

    @Test public void realDeltaMergeRetainsTheBaselineAndDoesNotMutateIt() throws Exception {
        JSONObject base = MobileState.merge(null,new JSONObject().put("version",11).put("sync","full")
            .put("threads",new JSONArray().put(thread("c","t",reply("这")))));
        assertEquals("full",base.getString("sync"));
        observe("mac",base.getJSONArray("threads").getJSONObject(0));
        String snapshot = base.toString();
        JSONObject next = MobileState.merge(base,new JSONObject().put("version",12).put("baseVersion",11)
            .put("sync","delta").put("threads",new JSONArray().put(thread("c","t",reply("这是新回复")))));
        assertEquals("delta",next.getString("sync"));
        observe("mac",next.getJSONArray("threads").getJSONObject(0));
        assertTrue(target.animate);
        assertEquals(snapshot,base.toString());
    }
}
