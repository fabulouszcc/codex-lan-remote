package dev.codexlan.remote;

import java.util.List;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class QuestionAnswersTest {
    private static final String ROOT="https://github.com/fabulouszcc/codex-lan-remote/issues/";
    @Test public void markdownAndStructuredOptionsAreRenderedOnce()throws Exception{
        JSONArray fields=new JSONArray().put(new JSONObject().put("title","选哪项？")
            .put("options",new JSONArray().put("甲").put("乙")));
        assertTrue(QuestionAnswers.repeatsForm("选哪项？\n- 甲\n- 乙",fields));
        assertTrue(QuestionAnswers.repeatsForm("选哪项？",fields));
        assertFalse(QuestionAnswers.repeatsForm("选哪项？\n- 甲\n- 乙\n请先保存文件。",fields));
        assertFalse(QuestionAnswers.repeatsForm("选哪项？\n- 丙",fields));
        String input="[#2]("+ROOT+"2)[#9]("+ROOT+"9)[#7]("+ROOT+"7)先不管";
        assertEquals("#2 #9 #7 先不管",ChatRows.navigationText(new JSONObject().put("text",input)));
    }
    @Test public void adjacentIssuesInRealPromptRemainIndependent(){
        String input="[#2]("+ROOT+"2)[#9]("+ROOT+"9)[#7]("+ROOT+"7)这个几先不管，修复其他的";
        for(List<MarkdownInline.Run> runs:java.util.Arrays.asList(MarkdownInline.prompt(ChatRows.bubbleText(input)),MarkdownInline.parse(input))){
            assertEquals(4,runs.size());
            for(int i=0;i<3;i++){
                assertTrue(MarkdownInline.issue(runs.get(i)));
                assertEquals(ROOT+"297".charAt(i),runs.get(i).link);
                assertEquals("#"+"297".charAt(i),runs.get(i).text);
            }
            assertEquals("这个几先不管，修复其他的",runs.get(3).text);
        }
    }
    @Test public void literalContentAndUnsafeDestinationsArePreserved(){
        String input="**foo** #2 [#2](intent://foo) [#2](https://who@github.com/a/b/issues/2) [f](/tmp/a) "
            +"`[#2]("+ROOT+"2)`\n```\n"+ROOT+"9\n```\nhttps://example.org/?u="+ROOT+"4";
        List<MarkdownInline.Run> result=MarkdownInline.prompt(input);
        assertEquals(1,result.size());assertEquals(input,result.get(0).text);assertNull(result.get(0).link);
        String url=ROOT+"20#issuecomment-42";
        assertEquals("#20",MarkdownInline.prompt(url+"，已处理").get(0).text);
        assertEquals(url,MarkdownInline.parse(url).get(0).link);
        assertFalse(MarkdownInline.issue(MarkdownInline.prompt("[#8]("+ROOT+"7)").get(0)));
    }
    private JSONArray questions()throws Exception{
        return new JSONArray().put(new JSONObject().put("id","first").put("isOther",true).put("options",new JSONArray()
            .put("甲").put(new JSONObject().put("label","乙").put("description","说明"))))
            .put(new JSONObject().put("id","second").put("isSecret",true))
            .put(new JSONObject().put("id","third").put("options",new JSONArray().put("a").put("b")));
    }
    @Test public void multipleQuestionsKeepDraftsAndSubmitOnlySelectedAnswer()throws Exception{
        QuestionAnswers model=new QuestionAnswers(questions());
        assertEquals("甲",model.value(0));assertFalse(model.valid(1));
        model.edit("自定义");model.choose(1);assertEquals("乙",model.value(0));
        model.page=1;model.edit("  ");assertFalse(model.valid(1));model.edit("secret");
        model.page=2;model.choose(1);model.edit("unexpected");assertEquals("b",model.value(2));
        model.page=0;assertEquals("自定义",model.draft());assertEquals(1,model.choice());
        JSONObject request=new JSONObject().put("id",2).put("turnId","turn");
        JSONObject payload=model.payload(request);
        assertEquals(2,payload.get("requestId"));assertEquals("answer",payload.getString("op"));
        assertEquals("乙",payload.getJSONObject("answers").getJSONObject("first").getJSONArray("answers").getString(0));
        model.collapse(true);assertTrue(model.collapsed);
        model.collapse(false);assertFalse(model.collapsed);
        assertFalse(model.valid(1));assertTrue(model.valid(0));assertEquals("自定义",model.draft());
        assertThrows(IllegalStateException.class,()->model.payload(request));
    }
    @Test public void onlyCurrentWritableQuestionsCanSubmitAndNoDuplicateTranscript()throws Exception{
        JSONObject ask=new JSONObject().put("turnId","turn").put("id","item").put("kind","async").put("questions",questions());
        JSONObject msg=new JSONObject().put("id","item").put("type","message").put("delivery","async").put("text","提问");
        JSONObject turn=new JSONObject().put("id","turn").put("status","inProgress").put("timeline",new JSONArray().put(msg));
        JSONObject caps=new JSONObject().put("answer",true);
        JSONObject thread=new JSONObject().put("turns",new JSONArray().put(turn)).put("ready",true)
            .put("questions",new JSONArray().put(ask)).put("capabilities",caps).put("activeTurnId","turn");
        assertTrue(QuestionAnswers.canAnswer(thread,ask));
        assertFalse(ChatRows.build(thread).stream().anyMatch(row->"message".equals(row.type)));
        assertFalse(QuestionAnswers.canAnswer(thread,new JSONObject(ask.toString()).put("readOnly",true)));
        caps.put("answer",false);assertFalse(QuestionAnswers.canAnswer(thread,ask));caps.put("answer",true);
        thread.put("questions",new JSONArray());assertFalse(QuestionAnswers.canAnswer(thread,ask));
        assertTrue(ChatRows.build(thread).stream().anyMatch(row->"message".equals(row.type)));
        thread.put("attentionRequests",new JSONArray().put(new JSONObject().put("id","waiting").put("turnId","turn")));
        assertTrue(ChatRows.build(thread).stream().anyMatch(row->"attention".equals(row.type)));
        thread.put("activeTurnId","");assertFalse(ChatRows.build(thread).stream().anyMatch(row->"attention".equals(row.type)));
    }
    private JSONObject ask(String id)throws Exception{
        return new JSONObject().put("id",id).put("turnId","live").put("kind","async").put("questions",questions());
    }
    private JSONObject waiting(JSONArray requests)throws Exception{
        return new JSONObject().put("id","chat").put("ready",true).put("activeTurnId","live")
            .put("questions",requests).put("capabilities",new JSONObject().put("answer",true))
            .put("activity",new JSONObject().put("summary","正在等待你的回答"));
    }
    private void assertStatus(JSONObject thread,String status,String activity)throws Exception{
        assertEquals(status,MobileState.questionState(thread).status);
        List<ChatRows.Row> rows=ChatRows.build(thread);
        ChatRows.Row row=rows.stream().filter(r->"activity".equals(r.type)).findFirst().orElseThrow(AssertionError::new);
        assertEquals(activity,row.data.getString("label"));
        assertFalse(row.data.has("summary"));
    }
    @Test public void confirmedAnswerSurvivesStalePollWithoutChangingStoredQuestion()throws Exception{
        JSONObject request=ask("mine");
        JSONObject snapshot=waiting(new JSONArray().put(request).put(ask("older").put("turnId","old")));
        JSONArray shown=MobileState.visibleQuestions(snapshot,q->"mine".equals(q.optString("id")));
        assertEquals(1,shown.length());
        assertTrue(shown.getJSONObject(0).getBoolean("submitting"));
        assertFalse(request.has("submitting"));
        JSONObject projected=waiting(shown);
        assertStatus(projected,"回答已提交","正在等待电脑确认");
        assertFalse(QuestionAnswers.canAnswer(projected,shown.getJSONObject(0)));
        assertEquals(0,MobileState.alerts(null,new JSONObject().put("threads",new JSONArray().put(projected))).length());
        assertStatus(snapshot,"等待回复","正在等待你的回答");
        request.put("submitting",true);
        assertStatus(snapshot,"回答已提交","正在等待电脑确认");
        snapshot.put("questions",new JSONArray());
        assertEquals(0,MobileState.visibleQuestions(snapshot,q->true).length());
        assertEquals(MobileState.QuestionState.NONE,MobileState.questionState(snapshot));
    }
    @Test public void unansweredRequestsTakePriorityOverSubmittedOnes()throws Exception{
        JSONArray requests=new JSONArray().put(ask("done").put("submitting",true))
            .put(ask("desktop").put("readOnly",true)).put(ask("old").put("turnId","old"));
        JSONObject thread=waiting(requests);
        assertStatus(thread,"等待电脑处理","正在等待电脑处理");
        requests.put(ask("available"));
        assertStatus(thread,"等待回复","正在等待你的回答");
        thread.getJSONObject("capabilities").put("answer",false);
        assertStatus(thread,"等待电脑处理","正在等待电脑处理");
        thread.put("ready",false);
        assertEquals(MobileState.QuestionState.NONE,MobileState.questionState(thread));
    }
}
