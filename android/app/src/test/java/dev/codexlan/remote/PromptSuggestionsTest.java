package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PromptSuggestionsTest {
    private final PromptSuggestions suggestions=new PromptSuggestions();
    private static final String TEXT="继续检查  Wi-Fi 👩‍💻\n保留这条原文。";

    private JSONObject thread()throws Exception{
        JSONObject turn=new JSONObject().put("id","done").put("status","completed");
        return new JSONObject().put("id","chat").put("ready",true).put("activeTurnId","")
                .put("turns",new JSONArray().put(turn))
                .put("capabilities",new JSONObject().put("start",true).put("queue",true))
                .put("promptSuggestion",new JSONObject().put("turnId","done").put("text",TEXT));
    }
    private JSONObject online(JSONObject row)throws Exception{
        return new JSONObject().put("online",true).put("computer","mac").put("version",1)
                .put("selectedThreadId","chat").put("threads",new JSONArray().put(row));
    }
    private PromptSuggestions.Offer current(JSONObject state){
        return suggestions.current(state,SessionTarget.findThread(state,"chat"),"mac","chat","",false);
    }

    @Test public void hintStaysSeparateFromTheDraftAndRequiresAnExplicitChoice()throws Exception{
        JSONObject row=thread(),state=online(row);
        String before=state.toString();
        PromptSuggestions.Offer offer=current(state);
        assertEquals(TEXT,offer.text());
        assertEquals("none",MobileState.composerAction(state,row,false,""));
        assertEquals(before,state.toString());
        assertEquals(offer,current(state));
        for(String draft:new String[]{" ","\n","我是草稿","/model"})
            assertNull(suggestions.current(state,row,"mac","chat",draft,false));
        assertNull(suggestions.current(state,row,"mac","chat","",true));
        ChatDrafts.Receipt receipt=receipt(offer);
        receipt.finish(ChatDrafts.Status.ACCEPTED);
        suggestions.acknowledged("mac",receipt);
        assertNull(current(state));
        assertEquals(TEXT,suggestions.current(state.put("computer","win"),row,"win","chat","",false).text());
        row.getJSONArray("turns").put(new JSONObject().put("id","next").put("status","completed"));
        row.getJSONObject("promptSuggestion").put("turnId","next");
        assertEquals(TEXT,current(state.put("computer","mac")).text());
    }
    private ChatDrafts.Receipt receipt(PromptSuggestions.Offer offer)throws Exception{
        JSONObject command=new JSONObject().put("op","start").put("threadId","chat").put("text",TEXT);
        ChatDrafts.Receipt receipt=new ChatDrafts.Receipt(java.util.UUID.randomUUID().toString(),
                command,null,offer.origin());
        assertFalse(command.has("turnId"));
        return receipt;
    }
    @Test public void clearingAnUnsentDraftRestoresTheHintWithoutReplacingEdits()throws Exception{
        JSONObject row=thread(),state=online(row);
        PromptSuggestions.Offer offer=current(state);
        String draft=offer.draftIfCurrent(current(state));
        assertEquals(TEXT,draft);
        assertNull(suggestions.current(state,row,"mac","chat",draft,false));
        assertEquals(offer,suggestions.current(state,row,"mac","chat","",false));
        PromptSuggestions.Offer editing=suggestions.current(state,row,"mac","chat","已修改",false);
        assertNull(offer.draftIfCurrent(editing));
        row.getJSONObject("promptSuggestion").put("text","桌面已替换");
        assertNull(offer.draftIfCurrent(current(state)));
        assertNull(offer.draftIfCurrent(null));
        assertEquals("桌面已替换",current(state).text());
    }
    @Test public void previewKeepsAllUnicodeUntilNativeLayoutAndFillsTheExactOriginal()throws Exception{
        JSONObject row=thread(),state=online(row);
        String sequence="建议 🧑🏽‍💻 café e\u0301 安卓端";
        String original="  "+sequence+"\r\n\u3000\u00a0\t"+"移动端 ".repeat(60)+"结束🚀";
        row.getJSONObject("promptSuggestion").put("text",original);
        PromptSuggestions.Offer offer=current(state);
        assertEquals(original,offer.text());
        assertEquals(original,offer.draftIfCurrent(current(state)));
        for(String blank:new String[]{"\u3000","\u00a0\t","\u200b\uFEFF"}){
            row.getJSONObject("promptSuggestion").put("text",blank);
            assertNull(current(state));
        }
    }
    @Test public void previewUsesFourLinesNormallyAndAdaptsToTheKeyboardAndLargeFonts(){
        assertEquals(4,PromptSuggestions.previewLines(780,23));
        assertEquals(4,PromptSuggestions.previewLines(780,38));
        assertEquals(3,PromptSuggestions.previewLines(390,23));
        assertEquals(2,PromptSuggestions.previewLines(390,38));
        assertEquals(1,PromptSuggestions.previewLines(140,45));
        assertEquals(4,PromptSuggestions.previewLines(0,0));
        assertEquals(4,PromptSuggestions.previewLines(780,23));
    }
    @Test public void tappingCanStartTypingButScrollingAndCanceledGesturesCannot(){
        PromptSuggestions.Tap tap=new PromptSuggestions.Tap(8);
        tap.down(12,30);
        tap.move(14,28);
        assertTrue(tap.up(13,28));
        assertFalse(tap.up(13,28));
        tap.down(12,30);
        tap.move(13,100);
        tap.move(12,30);
        assertFalse(tap.up(12,30));
        tap.down(12,30);
        assertFalse(tap.up(12,2));
        tap.down(12,30);
        tap.cancel();
        assertFalse(tap.up(12,30));
        tap.down(12,30);
        assertTrue(tap.up(12,30));
    }
    @Test public void scrollIdentitySurvivesRepeatedPollsButNotAChangedTextOrChat()throws Exception{
        JSONObject row=thread(),state=online(row);
        String entire="段落 🏞️ 含有空格  和换行\n".repeat(40)+"最后一行。";
        row.getJSONObject("promptSuggestion").put("text",entire);
        PromptSuggestions.Offer first=current(state);
        assertEquals(entire,first.text());
        assertEquals(first,current(new JSONObject(state.toString())));
        row.getJSONObject("promptSuggestion").put("text",entire+"新内容");
        assertNotEquals(first,current(state));
        row.getJSONObject("promptSuggestion").put("text",entire);
        row.put("id","other");
        PromptSuggestions.Offer other=suggestions.current(state.put("selectedThreadId","other"),
                row,"mac","other","",false);
        assertNotNull(other);
        assertNotEquals(first,other);
        assertNull(first.draftIfCurrent(other));
        assertNull(suggestions.current(state,row,"mac","other","已在编辑",false));
    }
    @Test public void regainingFocusUsesLateReplacementOrWithdrawalOnlyForTheVisibleTurn()throws Exception{
        JSONObject row=thread(),state=online(row);
        row.remove("promptSuggestion");
        JSONObject latest=online(thread());
        PromptSuggestions.Offer first=suggestions.forDisplay(state,row,latest,"mac","chat","",false);
        assertEquals(TEXT,first.text());
        assertNull(suggestions.forDisplay(state,row,latest,"mac","chat","已输入",false));
        assertNull(suggestions.forDisplay(state,row,latest,"mac","chat","",true));
        JSONObject newer=SessionTarget.findThread(latest,"chat");
        newer.getJSONObject("promptSuggestion").put("text","替换后的建议");
        PromptSuggestions.Offer next=suggestions.forDisplay(state,row,latest,"mac","chat","",false);
        assertNull(first.draftIfCurrent(next));
        assertEquals("替换后的建议",next.text());
        assertNull(suggestions.forDisplay(latest,newer,state,"mac","chat","",false));
        assertNull(suggestions.forDisplay(latest,newer,MobileState.offline(latest),"mac","chat","",false));
        assertNull(suggestions.forDisplay(state,row,latest.put("computer","win"),"mac","chat","",false));
        latest.put("computer","mac");
        newer.getJSONArray("turns").put(new JSONObject().put("id","next").put("status","completed"));
        newer.getJSONObject("promptSuggestion").put("turnId","next");
        assertNull(suggestions.forDisplay(state,row,latest,"mac","chat","",false));
        assertEquals("next",suggestions.forDisplay(latest,newer,latest,"mac","chat","",false).origin().turn());
    }
    @Test public void onlyAcceptedReceiptSuppressesItsOriginalCompletedTurn()throws Exception{
        JSONObject row=thread(),state=online(row);
        PromptSuggestions.Offer offer=current(state);
        ChatDrafts.Receipt failed=receipt(offer);
        failed.finish(ChatDrafts.Status.FAILED);
        suggestions.acknowledged("mac",failed);
        assertEquals(offer,current(state));
        ChatDrafts book=new ChatDrafts();
        ChatDrafts.Receipt pending=receipt(offer);
        pending.dispatch();
        book.receipts.put("chat",pending);
        suggestions.acknowledged("mac",pending);
        assertEquals(offer,current(state));
        ChatDrafts restored=new ChatDrafts();
        restored.restore("mac",book.snapshot("mac"),uri->true);
        ChatDrafts.Receipt late=restored.receipts.get("chat");
        late.reconcile(new JSONObject().put("status","accepted").put("threadId","chat").put("op","start"));
        suggestions.acknowledged("mac",late);
        assertNull(current(state));
        row.getJSONArray("turns").put(new JSONObject().put("id","next").put("status","completed"));
        row.getJSONObject("promptSuggestion").put("turnId","next");
        assertNotNull(current(state));
    }
    @Test public void returningToAnIdleMissingHintCanRefreshWithoutInterruptingOtherChats()throws Exception{
        JSONObject row=thread().put("connectionMode","native").put("runtimeStatus","idle"),state=online(row);
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","chat","",false));
        row.remove("promptSuggestion");
        assertTrue(suggestions.refreshOnReturn(60000,state,row,"mac","chat","",false));
        assertFalse(suggestions.refreshOnReturn(1000,state,row,"mac","chat","",false));
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","chat","草稿",false));
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","chat","",true));
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","other","",false));
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"win","chat","",false));
        row.put("runtimeStatus","active");
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","chat","",false));
        row.put("runtimeStatus","idle").put("activeTurnId","running");
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","chat","",false));
        row.put("activeTurnId","").put("queuedMessages",new JSONArray().put(new JSONObject()));
        assertFalse(suggestions.refreshOnReturn(60000,state,row,"mac","chat","",false));
    }
    @Test public void cannotReuseAHintAfterSwitchOrAnotherTurn()throws Exception{
        JSONObject row=thread(),state=online(row);
        assertNull(suggestions.current(state,row,"win","chat","",false));
        assertNull(suggestions.current(state,row,"mac","other","",false));
        assertNull(current(state.put("selectedThreadId","other")));
        state.put("selectedThreadId","chat");
        assertNull(current(MobileState.missingSelection(state,"chat")));
        assertNull(current(state.put("online",false)));
        state.put("online",true);
        row.put("activeTurnId","running");
        assertNull(current(state));
        row.put("activeTurnId","");
        for(String status:new String[]{"inProgress","failed","interrupted"}){
            row.getJSONArray("turns").getJSONObject(0).put("status",status);
            assertNull(current(state));
        }
        row.getJSONArray("turns").put(new JSONObject().put("id","later").put("status","completed"));
        assertNull(current(state));
    }
    @Test public void liveControlsAndReadOnlyStateTakePrecedence()throws Exception{
        for(String field:new String[]{"questions","approvals","attentionRequests","queuedMessages"})
            assertNull(current(online(thread().put(field,new JSONArray().put(new JSONObject())))));
        assertNull(current(online(thread().put("metadataOnly",true))));
        assertNull(current(online(thread().put("ready",false))));
        assertNull(current(online(thread().put("connectionMode","offline"))));
        assertNull(current(online(thread().put("writable",false))));
        assertNull(current(online(thread().put("capabilities",new JSONObject()))));
    }
    @Test public void malformedAndLocalCommandHintsAreIgnored()throws Exception{
        JSONObject row=thread(),state=online(row);
        JSONObject hint=row.getJSONObject("promptSuggestion");
        for(Object invalid:new Object[]{JSONObject.NULL,123,"\n ","/compact"," /NEW ","x".repeat(16001)}){
            hint.put("text",invalid);
            assertNull(current(state));
        }
        hint.put("text",TEXT).put("turnId",JSONObject.NULL);
        assertNull(current(state));
        row.remove("promptSuggestion");
        assertNull(current(state));
    }
    @Test public void lateHintAndWithdrawalBothArriveWithoutTranscriptChanges()throws Exception{
        JSONObject original=thread();
        original.remove("promptSuggestion");
        JSONObject before=online(original);
        JSONObject row=thread().put("turnOrder",new JSONArray().put("done")).put("turns",new JSONArray());
        JSONObject delta=online(row).put("sync","delta").put("baseVersion",1).put("version",2);
        JSONObject live=MobileState.merge(before,delta).put("online",true).put("computer","mac");
        assertEquals(TEXT,current(live).text());
        JSONObject offline=MobileState.offline(live);
        assertFalse(SessionTarget.findThread(offline,"chat").has("promptSuggestion"));
        assertEquals(TEXT,current(live).text());
        row.remove("promptSuggestion");
        JSONObject next=MobileState.merge(live,delta.put("baseVersion",2).put("version",3))
                .put("online",true).put("computer","mac");
        assertNull(current(next));
        assertEquals("done",SessionTarget.findThread(next,"chat").getJSONArray("turns").getJSONObject(0).getString("id"));
    }
}
