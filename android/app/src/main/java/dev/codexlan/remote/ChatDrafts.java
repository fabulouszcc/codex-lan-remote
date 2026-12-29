package dev.codexlan.remote;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;

/** One encrypted document per computer. Never store upload contents, tool responses or answers. */
final class ChatDrafts {
    final Map<String,String> text = new HashMap<>();
    final Map<String,ComposerDraft> extras = new HashMap<>();
    final NextTurnModels models = new NextTurnModels();
    final Map<String,Receipt> receipts = new HashMap<>();

    enum Status { PREPARING, PENDING, UNKNOWN, ACCEPTED, FAILED }

    static JSONObject message(String op, String text, JSONObject current) throws Exception {
        JSONObject command = new JSONObject().put("op", op).put("text", text);
        if ("steer".equals(op)) {
            String turn = MobileState.activeTurnId(current);
            if (turn.isEmpty()) throw new Exception("原任务已结束，请核对聊天后再发送");
            command.put("turnId", turn);
        }
        return command;
    }

    static boolean sameTurn(JSONObject command, JSONObject latest) {
        if (!"steer".equals(command.optString("op"))) return true;
        String id = command.optString("turnId");
        return !id.isEmpty() && id.equals(MobileState.activeTurnId(latest));
    }

    static final class Receipt {
        final String id, op, chat, turn, submitted, attachments, model, effort;
        volatile Status status;

        Receipt(String id, JSONObject command, ComposerDraft extra) throws Exception {
            this(id,command,extra,null);
        }

        Receipt(String id, JSONObject command, ComposerDraft extra, PromptSuggestions.Origin previous) throws Exception {
            this.id = id;
            op = command.getString("op");
            chat = command.getString("threadId");
            // Only the local receipt references the completed turn for start.
            // A late acknowledgement must not dismiss a newer suggestion.
            turn = "start".equals(op)&&previous!=null&&chat.equals(previous.chat())
                    ? previous.turn() : command.optString("turnId");
            submitted = isMessage() ? command.optString("text") : "";
            attachments = extra == null ? "" : extra.json().toString();
            model = "start".equals(op) ? command.optString("model") : "";
            effort = "start".equals(op) ? command.optString("effort") : "";
            status = Status.PREPARING;
        }

        private Receipt(JSONObject value) throws Exception {
            id = java.util.UUID.fromString(value.getString("id")).toString();
            op = value.getString("op");
            chat = value.getString("chat");
            turn = value.optString("turn");
            submitted = value.optString("submitted");
            attachments = value.optString("attachments");
            model = value.optString("model");
            effort = value.optString("effort");
            // Process death may have happened on either side of the HTTP write.
            status = Status.valueOf(value.getString("status"));
            if (status == Status.PREPARING) status = Status.UNKNOWN;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("id",id).put("chat",chat).put("op",op).put("turn",turn)
                .put("submitted",submitted).put("attachments",attachments).put("model",model)
                .put("effort",effort).put("status",status.name());
        }

        boolean isMessage() { return "start".equals(op) || "steer".equals(op) || "queue".equals(op); }

        // onStop and the upload worker can race. Only one may advance PREPARING.
        synchronized boolean dispatch() {
            if (status != Status.PREPARING) return false;
            status = Status.PENDING;
            return true;
        }
        synchronized void stopPreparing() {
            if (status == Status.PREPARING) status = Status.FAILED;
        }
        synchronized void finish(Status next) {
            if (status != Status.ACCEPTED && status != Status.FAILED) status = next;
        }
        synchronized void reconcile(JSONObject result) {
            if (result == null || (result.has("threadId") && !chat.equals(result.optString("threadId")))
                    || (result.has("op") && !op.equals(result.optString("op")))) {
                finish(Status.UNKNOWN);
                return;
            }
            switch (result.optString("status")) {
                case "accepted" -> finish(chat.equals(result.optString("threadId")) && op.equals(result.optString("op"))
                    ? Status.ACCEPTED : Status.UNKNOWN);
                case "pending" -> finish(Status.PENDING);
                case "failed" -> finish(Status.FAILED);
                default -> finish(Status.UNKNOWN);
            }
        }
    }

    /** A late acknowledgement may clear only the submitted draft, never subsequent edits. */
    boolean settle(String computer, Receipt receipt) throws Exception {
        if (receipts.get(receipt.chat) != receipt) return false;
        if (receipt.status == Status.FAILED) return receipts.remove(receipt.chat,receipt);
        if (receipt.status != Status.ACCEPTED) return false;
        if (receipt.isMessage()) {
            String key = computer + ":" + receipt.chat;
            text.remove(receipt.chat,receipt.submitted);
            ComposerDraft current = extras.get(key);
            if (current != null && current.json().toString().equals(receipt.attachments)) extras.remove(key);
            NextTurnModels.Choice choice = models.get(key);
            if (choice != null && choice.model.equals(receipt.model) && choice.effort.equals(receipt.effort))
                models.select(key,null);
        }
        return receipts.remove(receipt.chat,receipt);
    }

    JSONObject snapshot(String computer) throws Exception {
        JSONObject messages = new JSONObject(), files = new JSONObject();
        for (Map.Entry<String,String> row : text.entrySet())
            if (!row.getKey().isEmpty() && !row.getValue().isEmpty()) messages.put(row.getKey(), row.getValue());
        String prefix = computer + ":";
        for (Map.Entry<String,ComposerDraft> row : extras.entrySet())
            if (row.getKey().startsWith(prefix) && !row.getValue().empty())
                files.put(row.getKey().substring(prefix.length()), row.getValue().json());
        JSONArray pending = new JSONArray();
        for (Receipt receipt : receipts.values()) pending.put(receipt.json());
        return new JSONObject().put("computer",computer).put("text",messages).put("files",files)
            .put("models",models.snapshot(computer)).put("receipts",pending);
    }

    int restore(String computer, JSONObject value, Predicate<String> readable) throws Exception {
        if (value == null || !computer.equals(value.optString("computer"))) return 0;
        int missing = 0;
        JSONObject messages = value.getJSONObject("text"), files = value.getJSONObject("files");
        for (Iterator<String> ids = messages.keys(); ids.hasNext();) {
            String id = ids.next();
            text.put(id,messages.getString(id));
        }
        for (Iterator<String> ids = files.keys(); ids.hasNext();) {
            String id = ids.next();
            ComposerDraft draft = ComposerDraft.restore(files.getJSONObject(id));
            int before = draft.files.size();
            draft.files.removeIf(file -> !readable.test(file.uri));
            missing += before - draft.files.size();
            if (!draft.empty()) extras.put(computer + ":" + id,draft);
        }
        models.restore(computer,value.getJSONObject("models"));
        JSONArray pending = value.getJSONArray("receipts");
        for (int i=0;i<pending.length();i++) {
            Receipt receipt = new Receipt(pending.getJSONObject(i));
            receipts.put(receipt.chat,receipt);
        }
        return missing;
    }
}
