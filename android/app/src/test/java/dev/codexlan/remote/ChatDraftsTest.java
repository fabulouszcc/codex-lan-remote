package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;
import static dev.codexlan.remote.ChatDrafts.Status.*;

public class ChatDraftsTest {
    private static JSONObject thread(String turn) throws Exception {
        return new JSONObject().put("ready",true).put("activeTurnId",turn);
    }

    private static ChatDrafts draft() throws Exception {
        ChatDrafts value=new ChatDrafts();
        value.text.put("chat","message");
        value.text.put("other","keep");
        ComposerDraft extra=new ComposerDraft();
        extra.files.add(new ComposerDraft.File("content://photos/1","photo.jpg",20));
        extra.files.add(new ComposerDraft.File("content://docs/2","report.txt",13));
        value.extras.put("mac:chat",extra);
        value.models.select("mac:chat",new NextTurnModels.Choice("m","high"));
        return value;
    }

    private static ChatDrafts.Receipt send(ChatDrafts book) throws Exception {
        JSONObject command=ChatDrafts.message("start","message",thread("")).put("threadId","chat")
            .put("model","m").put("effort","high");
        ChatDrafts.Receipt receipt=new ChatDrafts.Receipt(UUID.randomUUID().toString(),command,book.extras.get("mac:chat"));
        book.receipts.put("chat",receipt);
        return receipt;
    }

    private static ChatDrafts recover(ChatDrafts value) throws Exception {
        ChatDrafts recovered=new ChatDrafts();
        recovered.restore("mac",new JSONObject(value.snapshot("mac").toString()),uri->true);
        return recovered;
    }

    @Test public void steeringBindsTurnBeforeUploadAndRejectsChangedOrEndedTask() throws Exception {
        JSONObject cmd=ChatDrafts.message("steer","answer",thread("old"));
        assertEquals("old",cmd.getString("turnId"));
        assertTrue(ChatDrafts.sameTurn(cmd,thread("old")));
        assertFalse(ChatDrafts.sameTurn(cmd,thread("new")));
        assertFalse(ChatDrafts.sameTurn(cmd,thread("")));
        assertFalse(ChatDrafts.sameTurn(cmd,null));
        assertThrows(Exception.class,()->ChatDrafts.message("steer","answer",thread("")));
        assertFalse(ChatDrafts.message("queue","later",thread("old")).has("turnId"));
    }

    @Test public void switchingComputersIsolatesSameChatAndRechecksAttachmentPermissions() throws Exception {
        ChatDrafts mac=draft();
        JSONObject saved=mac.snapshot("mac");
        ChatDrafts win=new ChatDrafts();
        win.text.put("chat","win draft");
        win.restore("win",saved,uri->true);
        assertEquals("win draft",win.text.get("chat"));
        assertTrue(win.extras.isEmpty());
        assertNull(win.models.get("mac:chat"));
        ChatDrafts restored=new ChatDrafts();
        assertEquals(1,restored.restore("mac",saved,uri->uri.endsWith("/2")));
        assertEquals("message",restored.text.get("chat"));
        assertEquals("keep",restored.text.get("other"));
        assertEquals("high",restored.models.get("mac:chat").effort);
        assertEquals(1,restored.extras.get("mac:chat").files.size());
        assertEquals("report.txt",restored.extras.get("mac:chat").files.get(0).name);
    }

    @Test public void backgroundBeforeDispatchNeverPostsAndKeepsDraft() throws Exception {
        ChatDrafts value=draft();
        ChatDrafts.Receipt receipt=send(value);
        receipt.stopPreparing();
        assertFalse(receipt.dispatch());
        assertEquals(FAILED,receipt.status);
        assertTrue(value.settle("mac",receipt));
        assertEquals("message",value.text.get("chat"));
        assertNotNull(value.models.get("mac:chat"));
    }

    @Test public void backgroundAfterDispatchRetainsIdAndOnlyMatchingReceiptClearsDraft() throws Exception {
        ChatDrafts value=draft();
        ChatDrafts.Receipt original=send(value);
        assertTrue(original.dispatch());
        original.stopPreparing();
        ChatDrafts restored=recover(value);
        ChatDrafts.Receipt r=restored.receipts.get("chat");
        assertEquals(original.id,r.id);
        assertFalse(r.dispatch());
        r.reconcile(new JSONObject().put("status","pending"));
        assertEquals(PENDING,r.status);
        assertFalse(restored.settle("mac",r));
        r.reconcile(new JSONObject().put("status","accepted").put("op","start").put("threadId","other"));
        assertEquals(UNKNOWN,r.status);
        assertFalse(restored.settle("mac",r));
        r.reconcile(null);
        assertEquals(UNKNOWN,r.status);
        assertFalse(restored.settle("mac",r));
        r.reconcile(new JSONObject().put("status","accepted").put("op","start").put("threadId","chat"));
        assertTrue(restored.settle("mac",r));
        assertNull(restored.text.get("chat"));
        assertNull(restored.extras.get("mac:chat"));
        assertNull(restored.models.get("mac:chat"));
        assertEquals("keep",restored.text.get("other"));
    }

    @Test public void lateReplyCannotEraseNewerEditsOrAnotherOperation() throws Exception {
        ChatDrafts book=draft();
        ChatDrafts.Receipt old=send(book);
        old.dispatch();
        old.finish(ACCEPTED);
        ChatDrafts.Receipt next=send(book);
        assertFalse(book.settle("mac",old));
        book.text.put("chat","new");
        book.extras.get("mac:chat").files.remove(0);
        book.models.select("mac:chat",new NextTurnModels.Choice("m","low"));
        next.dispatch();
        next.finish(ACCEPTED);
        next.reconcile(null);
        assertTrue(book.settle("mac",next));
        assertEquals("new",book.text.get("chat"));
        assertEquals("low",book.models.get("mac:chat").effort);
        assertEquals(1,book.extras.get("mac:chat").files.size());
    }

    @Test public void unconfirmedCommandSurvivesRestartWithoutPersistingSecretAnswer() throws Exception {
        ChatDrafts book=new ChatDrafts();
        JSONObject command=new JSONObject().put("threadId","chat").put("op","answer")
            .put("answers",new JSONObject().put("secret","PRIVATE"));
        ChatDrafts.Receipt r=new ChatDrafts.Receipt(UUID.randomUUID().toString(),command,null);
        book.receipts.put("chat",r);
        assertFalse(book.snapshot("mac").toString().contains("PRIVATE"));
        ChatDrafts restored=recover(book);
        ChatDrafts.Receipt pending=restored.receipts.get("chat");
        assertEquals(UNKNOWN,pending.status);
        assertFalse(pending.dispatch());
        pending.reconcile(new JSONObject().put("status","failed"));
        assertTrue(restored.settle("mac",pending));
        assertNull(restored.receipts.get("chat"));
    }

    @Test public void resultNotificationOnlyOffersKnownOtherComputerWithOriginalChat() throws Exception {
        JSONArray computers=new JSONArray().put(new JSONObject().put("fingerprint","win").put("name","我的电脑"));
        assertNull(NotificationTarget.offer("win","win","chat",computers));
        assertNull(NotificationTarget.offer("mac","gone","chat",computers));
        assertNull(NotificationTarget.offer("mac","win","",computers));
        assertNull(NotificationTarget.offer("mac","win","bad/path",computers));
        NotificationTarget target=NotificationTarget.offer("mac","win","thread-1",computers);
        assertEquals("我的电脑",target.name());
        assertEquals("thread-1",target.chat());
    }
}
