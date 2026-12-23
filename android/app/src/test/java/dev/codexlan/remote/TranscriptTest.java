package dev.codexlan.remote;

import java.util.*;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TranscriptTest {
    private JSONObject row(String id,String type,String phase) throws Exception {
        return new JSONObject().put("id",id).put("text",id).put("type",type).put("phase",phase);
    }
    private JSONObject thread(JSONArray items,String status) throws Exception {
        JSONObject turn=new JSONObject().put("timeline",items).put("id","one").put("status",status)
            .put("startedAtMs",1000L).put("durationMs",87321L);
        return new JSONObject().put("turns",new JSONArray().put(turn)).put("id","thread");
    }
    private List<String> types(List<ChatRows.Row> rows) {
        List<String> result=new ArrayList<>();
        for(ChatRows.Row row:rows)result.add(row.type);
        return result;
    }
    @Test public void workFoldsInPlaceWithAnswersAndFollowupsOutsideIt() throws Exception {
        JSONArray items=new JSONArray().put(row("start","user","")).put(row("c","message","commentary"))
            .put(row("t1","tool","")).put(row("t2","tool",""))
            .put(row("question","message","final_answer").put("delivery","async"))
            .put(row("next","user","")).put(row("t3","tool",""))
            .put(row("progress","message","commentary")).put(row("reply","message","final_answer"));
        JSONObject thread=thread(items,"completed");
        List<ChatRows.Row> rows=ChatRows.build(thread);
        assertEquals(Arrays.asList("user","work","message","user","work","message"),types(rows));
        assertEquals("question",rows.get(2).data.getString("text"));
        assertFalse(rows.get(2).data.optBoolean("final"));
        assertEquals("用时 1分钟 27秒",ChatRows.workLabel(rows.get(4).data));
        assertEquals(88321,rows.get(5).data.getLong("time"));
        List<ChatRows.Row> full=ChatRows.visible(rows,new HashSet<>(Arrays.asList(rows.get(1).key,rows.get(4).key)));
        assertEquals(Arrays.asList("user","work","message","tools","message","user","work","tools","message","message"),types(full));
        assertEquals(2,full.get(3).data.getJSONArray("items").length());
        assertFalse(items.getJSONObject(8).has("final"));
        List<ChatRows.Row> live=ChatRows.build(thread(items,"inProgress"));
        assertEquals(Arrays.asList("user","message","tools","message","user","tools","message","message"),types(live));
    }
    @Test public void interruptedTurnsKeepTheProgressAndShowAnOutcome() throws Exception {
        List<ChatRows.Row> rows=ChatRows.build(thread(new JSONArray().put(row("start","user",""))
            .put(row("update","message","commentary")),"interrupted"));
        assertEquals(Arrays.asList("user","message","outcome"),types(rows));
        assertEquals("你已停止，已用时 1分钟 27秒",rows.get(2).data.getString("label"));
    }
    @Test public void userTextAndCitationMarkupAreKeptOutOfTheReplyBody(){
        String wrapper="# Response annotations:\n<response-annotations>[]</response-annotations>\n## My request:\n测试";
        assertEquals("测试",ChatRows.userText(wrapper));
        assertEquals("答复",ChatRows.displayText("答复\n:codex-annotation{index=\"1\" id=\"abc\"}"));
        assertEquals("已完成",ChatRows.workLabel(new JSONObject()));
    }
    @Test public void noFoldingWithoutAPublicReply() throws Exception {
        JSONArray items=new JSONArray().put(row("c","message","commentary")).put(row("t","tool",""));
        assertEquals(Arrays.asList("message","tools"),types(ChatRows.build(thread(items,"completed"))));
    }
    @Test public void repeatQuestionOnlyForLegacyThreadsWithoutTheOriginal() throws Exception {
        String reply="<send_user_message_question_reply>"+new JSONArray().put(
            new JSONObject().put("question","选择哪个？").put("answer","第二个"))+"</send_user_message_question_reply>";
        JSONObject prompt=row("q","message","final_answer").put("delivery","async").put("text","选择哪个？");
        JSONObject answer=row("answer","user","").put("text",reply);
        List<ChatRows.Row> rows=ChatRows.build(thread(new JSONArray().put(prompt).put(answer),"inProgress"));
        assertEquals("第二个",rows.get(1).data.getString("text"));
        assertEquals(reply,answer.getString("text"));
        assertEquals("选择哪个？\n已回复：第二个",ChatRows.userText(reply));
    }
    private JSONObject fieldReply(String call,int index,String title,String answer)throws Exception{
        String id=new JSONArray().put("request_user_input_async").put(call).put(index).toString();
        return new JSONObject().put("questionItemId",id).put("question",title).put("answer",answer);
    }
    private JSONObject answerRow(String id,JSONObject... replies)throws Exception{
        String text="<send_user_message_question_reply>\n"+new JSONArray(Arrays.asList(replies))+
            "\n</send_user_message_question_reply>";
        return row(id,"user","").put("text",text);
    }
    @Test public void repeatedTitlesUseCallAndFieldIdWithoutMutatingHistory()throws Exception{
        JSONObject questions=row("call_a","message","").put("delivery","async").put("questions",
            new JSONArray().put(new JSONObject().put("title","选择哪个？")).put(new JSONObject().put("title","选择哪个？")));
        JSONObject other=answerRow("unrelated",fieldReply("call_b",0,"选择哪个？","另一个"));
        JSONObject answer=answerRow("reply",fieldReply("call_a",0,"选择哪个？","甲"),
            fieldReply("call_a",1,"选择哪个?","乙"));
        JSONObject duplicate=answerRow("duplicate",fieldReply("call_a",0,"选择哪个？","重复"));
        List<ChatRows.Row> rows=ChatRows.build(thread(new JSONArray().put(questions).put(other)
            .put(answer).put(duplicate),"completed"));
        assertEquals(other.getString("text"),rows.get(1).data.getString("text"));
        assertEquals("甲\n\n乙",rows.get(2).data.getString("text"));
        assertEquals(duplicate.getString("text"),rows.get(3).data.getString("text"));
        assertTrue(answer.getString("text").startsWith("<send_user_message_question_reply>"));
    }
    @Test public void legacyTitleCannotConsumeAnEarlierTurnsQuestion()throws Exception{
        JSONObject question=row("q","message","").put("delivery","async").put("text","同名问题");
        JSONObject reply=answerRow("answer",new JSONObject().put("question","同名问题").put("answer","甲"));
        JSONObject chat=thread(new JSONArray().put(question),"completed");
        chat.getJSONArray("turns").put(new JSONObject().put("id","two").put("status","completed")
            .put("timeline",new JSONArray().put(reply)));
        List<ChatRows.Row> rows=ChatRows.build(chat);
        assertEquals("同名问题\n已回复：甲",ChatRows.bubbleText(rows.get(1).data.getString("text")));
    }
    @Test public void consecutiveDifferentToolsKeepTheDesktopAction() throws Exception {
        JSONObject read=row("a","tool","").put("toolType","commandExecution").put("action","read").put("title","读取文件");
        JSONObject search=row("b","tool","").put("toolType","commandExecution").put("action","search").put("title","搜索内容");
        List<ChatRows.Row> rows=ChatRows.build(thread(new JSONArray().put(read).put(search),"inProgress"));
        assertEquals(1,rows.size());
        assertEquals("已读取一个文件、已搜索文件 1 次",ChatRows.activityTitle(rows.get(0).data.getJSONArray("items")));
        search.put("activityGroup",1);
        assertEquals(2,ChatRows.build(thread(new JSONArray().put(read).put(search),"inProgress")).size());
    }
    @Test public void publicActivityLabelTakesPriorityOverCounts() throws Exception {
        JSONObject command=new JSONObject().put("type","tool").put("toolType","commandExecution")
            .put("activityLabel","检查界面").put("status","inProgress");
        assertEquals("检查界面",ChatRows.activityTitle(new JSONArray().put(command)));
    }
    @Test public void desktopCaptionSurvivesFailuresAndRunningToolUpdates() throws Exception {
        String caption="正在核对 GitHub 未关闭的 Issue、当前代码和测试记录";
        JSONObject first=row("a","tool","").put("toolType","commandExecution")
            .put("desktopLabel",caption).put("desktopIcon","book").put("status","completed");
        JSONObject failed=row("b","tool","").put("toolType","commandExecution").put("status","failed");
        JSONObject active=row("c","tool","").put("toolType","fileChange")
            .put("status","inProgress").put("activityLabel","编辑").put("desktopLabel","后续标题");
        JSONArray timeline=new JSONArray().put(first).put(failed).put(active);
        ChatRows.Row group=ChatRows.build(thread(timeline,"inProgress")).get(0);
        JSONArray items=group.data.getJSONArray("items");
        ToolSummary summary=new ToolSummary(items);
        assertTrue(summary.hasDesktopLabel());
        assertEquals(caption,summary.title());
        assertEquals("book",summary.icon());
        assertTrue(summary.running());
        assertEquals("失败",ToolSummary.failureLabel(items.getJSONObject(1)));
        active.put("status","completed");
        assertEquals(caption,new ToolSummary(timeline).title());
        assertEquals("超时",ToolSummary.failureLabel(failed.put("status","timedOut")));
        assertEquals("已拒绝",ToolSummary.failureLabel(failed.put("status","declined")));
    }
    @Test public void desktopIconAndCaptionFallBackIndependently() throws Exception {
        JSONObject first=row("a","tool","").put("toolType","fileChange").put("status","inProgress");
        JSONArray tools=new JSONArray().put(first);
        for(String icon:new String[]{"book","search","edit","terminal"}){
            first.put("desktopIcon",icon);
            ToolSummary summary=new ToolSummary(tools);
            assertEquals(icon,summary.icon());
            assertFalse(summary.hasDesktopLabel());
            assertEquals("正在编辑文件",summary.title());
        }
        first.put("desktopIcon","unknown").put("desktopLabel","核对变更");
        assertEquals("edit",new ToolSummary(tools).icon());
        assertEquals("核对变更",new ToolSummary(tools).title());
        tools.put(row("b","tool","").put("toolType","webSearch").put("desktopLabel","不适用")
            .put("desktopIcon","book"));
        for(Object invalid:new Object[]{"   ",JSONObject.NULL,123}){
            first.put("desktopLabel",invalid);
            ToolSummary summary=new ToolSummary(tools);
            assertFalse(summary.hasDesktopLabel());
            assertEquals("正在编辑文件",summary.title());
            assertEquals("edit",summary.icon());
        }
    }
    @Test public void activityNamesUseActionsAndTheCorrectCounter() throws Exception {
        JSONObject command=row("c","tool","").put("toolType","commandExecution");
        assertEquals("已运行命令",ChatRows.activityTitle(new JSONArray().put(command)));
        assertEquals("已运行 2 条命令",ChatRows.activityTitle(new JSONArray().put(command).put(command)));
        JSONObject edits=row("f","tool","").put("toolType","fileChange").put("actionCount",3);
        assertEquals("已编辑 3 个文件、已运行一条命令",ChatRows.activityTitle(new JSONArray().put(command).put(edits)));
        assertEquals("正在运行命令",ChatRows.activityTitle(new JSONArray().put(command.put("status","inProgress"))));
    }
    @Test public void promptEdgesDoNotAddBlankLinesOrDestroyIndentation(){
        assertEquals("第二行",ChatRows.bubbleText("第二行\n"));
        assertEquals("  第一行\n\n    第二行",ChatRows.bubbleText("\r\n  第一行\r\n\r\n    第二行\r\n \n"));
        assertEquals("  保留缩进",ChatRows.bubbleText("  保留缩进"));
        assertEquals("",ChatRows.promptLines("\n\n"));
    }
    @Test public void overridesArePerComputerAndTurnAndNeverSteer() throws Exception {
        NextTurnModels pending=new NextTurnModels();
        JSONObject thread=new JSONObject().put("modelSelectionMode","nextTurn").put("capabilities",new JSONObject().put("model",true));
        JSONObject prompt=new JSONObject().put("op","start"),steer=new JSONObject().put("op","steer");
        NextTurnModels.Choice choice=new NextTurnModels.Choice("second","high");
        pending.select("mac:one",choice);
        assertNull(pending.attach("win:one",thread,prompt));assertNull(pending.attach("mac:two",thread,prompt));
        assertNull(pending.attach("mac:one",thread,steer));assertFalse(steer.has("model"));assertFalse(prompt.has("model"));
        assertSame(choice,pending.attach("mac:one",thread,prompt));
        assertEquals("second",prompt.getString("model"));assertEquals("high",prompt.getString("effort"));
        assertSame(choice,pending.get("mac:one"));
        pending.accepted("mac:one",choice);assertNull(pending.get("mac:one"));
    }
    @Test public void unsupportedEffortCannotBeSelected() throws Exception {
        JSONObject model=new JSONObject().put("defaultEffort","persistent").put("efforts",new JSONArray().put("low").put("high"));
        assertEquals("low",NextTurnModels.initial(model,"persistent"));assertEquals("high",NextTurnModels.initial(model,"high"));
        assertFalse(NextTurnModels.supports(model,"unknown"));
    }
    @Test public void welcomeChangesWhenEmptyHistoryFinishesLoading() throws Exception {
        JSONObject chat=thread(new JSONArray(),"completed");
        String before=ChatRows.build(chat).get(0).signature;
        assertNotEquals(before,ChatRows.build(chat.put("historyReady",true)).get(0).signature);
    }
    @Test public void viewedImagesGetOneOpenGalleryPerPromptAndDoNotCountAsCommands() throws Exception{
        JSONObject a=row("a","tool","").put("toolType","commandExecution");
        JSONObject img=row("i","tool","").put("toolType","imageView").put("files",new JSONArray().put(new JSONObject().put("kind","image").put("id","f")));
        JSONObject missing=row("m","tool","").put("toolType","imageView");
        JSONArray items=new JSONArray().put(a).put(img).put(a).put(row("progress","message","commentary"))
            .put(img).put(missing).put(row("more","user","")).put(img).put(row("result","message","final_answer"));
        List<ChatRows.Row> live=ChatRows.build(thread(items,"inProgress"));
        assertEquals(Arrays.asList("tools","gallery","message","user","gallery","message"),types(live));
        assertEquals(2,live.get(0).data.getJSONArray("items").length());
        assertEquals(2,live.get(1).data.getJSONArray("files").length());
        assertEquals(1,live.get(4).data.getJSONArray("files").length());
        List<ChatRows.Row> stored=ChatRows.build(thread(items,"completed"));
        assertEquals(Arrays.asList("work","user","work","message"),types(stored));
        assertEquals("gallery",ChatRows.visible(stored,Collections.singleton(stored.get(0).key)).get(2).type);
    }
    @Test public void pendingModelDoesNotChooseTheActiveClockStyle() throws Exception{
        JSONObject t=new JSONObject().put("id","t").put("ready",true).put("activeTurnId","a").put("reasoningEffort","persistent");
        assertTrue(ChatRows.persistent(t));
        assertFalse(ChatRows.persistent(t.put("activity",new JSONObject().put("persistent",false))));
        assertEquals("1分钟 5秒",ChatRows.clockLabel(false,65900));
        assertEquals("处理中  1分钟 5秒",ChatRows.clockLabel(true,65900));
        assertEquals("0秒",ChatRows.clockLabel(false,-500));
        assertFalse(ChatRows.persistent(t.put("activeTurnId","").put("activity",new JSONObject().put("persistent",true))));
    }
    @Test public void liveActionReplacesThinkingAndAgentsHaveTheirOwnRow() throws Exception{
        JSONObject a=row("a","tool","").put("toolType","commandExecution").put("action","read").put("status","inProgress").put("actionLabel","Main.java");
        JSONObject agent=row("s","tool","").put("toolType","subAgentActivity").put("agentIndex",1).put("action","completed");
        JSONObject t=thread(new JSONArray().put(agent).put(agent).put(a),"inProgress").put("ready",true).put("activeTurnId","one");
        List<ChatRows.Row> live=ChatRows.build(t);
        assertEquals(Arrays.asList("tools","tools"),types(live));
        assertEquals("1 个智能体已完成",ChatRows.activityTitle(live.get(0).data.getJSONArray("items")));
        assertEquals("正在读取 Main.java",ChatRows.activityTitle(live.get(1).data.getJSONArray("items")));
        a.put("status","completed");live=ChatRows.build(t);
        assertEquals("正在思考",live.get(2).data.getString("label"));
    }
    @Test public void namedAgentGalleryAndLiveReadingAreSeparateRows() throws Exception{
        JSONObject agent=row("a","tool","").put("toolType","subAgentActivity").put("agentIndex",1)
            .put("agentName","Verify issues").put("agentAvatar",13).put("action","completed");
        JSONObject first=row("i1","tool","").put("toolType","imageView").put("files",
            new JSONArray().put(new JSONObject().put("id","p").put("kind","image")));
        JSONObject second=row("i2","tool","").put("toolType","imageView");
        JSONObject read=row("r","tool","").put("toolType","commandExecution").put("action","read")
            .put("activityLabel","正在核对 GitHub 未关闭的 Issue、当前代码和测试记录").put("status","inProgress");
        JSONObject t=thread(new JSONArray().put(agent).put(first).put(second).put(read),"inProgress")
            .put("ready",true).put("activeTurnId","one");
        List<ChatRows.Row> rows=ChatRows.build(t);
        assertEquals(Arrays.asList("tools","gallery","tools"),types(rows));
        ToolSummary status=new ToolSummary(rows.get(0).data.getJSONArray("items"));
        assertEquals("Verify issues 已完成",status.title());
        assertEquals(13,status.agentRows().get(0).getInt("agentAvatar"));
        assertTrue(ChatRows.canShowImages(rows.get(1).data.getJSONArray("files")));
        assertFalse(ChatRows.canShowImages(new JSONArray().put(JSONObject.NULL)));
        assertEquals(2,rows.get(1).data.getJSONArray("files").length());
        ToolSummary running=new ToolSummary(rows.get(2).data.getJSONArray("items"));
        assertEquals("book",running.icon());
        assertEquals(read.getString("activityLabel"),running.title());
    }
    @Test public void agentUpdatesDoNotInflateGroupsOrReplaceKnownStatus() throws Exception{
        JSONObject a=row("a","tool","").put("toolType","subAgentActivity").put("agentIndex",1)
            .put("agentName","Review").put("action","completed");
        JSONObject b=new JSONObject(a.toString()).put("agentIndex",2).put("agentName","Check");
        JSONObject update=new JSONObject(a.toString()).put("action","interacted");
        assertEquals("已向 Review 发送消息",ToolSummary.agentTitle(update));
        ToolSummary group=new ToolSummary(new JSONArray().put(a).put(b).put(update));
        assertEquals(2,group.agentRows().size());
        assertEquals("Review和Check 已完成",group.title());
    }
    @Test public void failedCommandDoesNotHideOtherCommands() throws Exception{
        JSONObject ok=row("ok","tool","").put("toolType","commandExecution").put("status","completed");
        JSONObject failed=row("bad","tool","").put("toolType","commandExecution").put("status","failed");
        assertEquals("已运行 2 条命令，1 项失败",ChatRows.activityTitle(new JSONArray().put(ok).put(failed)));
        assertEquals("命令执行失败",ChatRows.activityTitle(new JSONArray().put(failed)));
    }
}
