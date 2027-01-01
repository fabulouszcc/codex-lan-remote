package dev.codexlan.remote;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** A completed snapshot can own the live animation, but never start one from history. */
final class ReplyTarget {
    private String scope = "", previous = "";
    private ChatRows.Row tail;
    private boolean running;
    boolean animate, newMessage;

    void clear() {
        scope = previous = "";
        tail = null;
        running = animate = newMessage = false;
    }

    boolean matches(ChatRows.Row row) {
        return tail != null && tail.key.equals(row.key) && tail.signature.equals(row.signature);
    }

    void observe(String computer, JSONObject thread, List<ChatRows.Row> rows) {
        JSONArray turns = thread == null ? null : thread.optJSONArray("turns");
        JSONObject latest = turns == null ? null : turns.optJSONObject(turns.length()-1);
        if (latest == null || !thread.optBoolean("ready") || "offline".equals(thread.optString("connectionMode"))
                || !thread.optBoolean("historyReady") || computer.isEmpty() || thread.optBoolean("metadataOnly")
                || MobileState.questionState(thread) != MobileState.QuestionState.NONE) {
            clear();
            return;
        }
        String turn = latest.optString("id");
        String active = MobileState.activeTurnId(thread);
        String prefix = thread.optString("id") + ":" + turn + ":";
        String nextScope = computer + ":" + prefix;
        boolean live = "inProgress".equals(latest.optString("status")) && turn.equals(active);
        boolean complete = "completed".equals(latest.optString("status")) && (active.isEmpty() || active.equals(turn));
        boolean continuing = scope.equals(nextScope);
        if (turn.isEmpty() || !live && !(complete && continuing)) {
            clear();
            return;
        }

        int end = rows.size() - 1;
        if (end >= 0 && "activity".equals(rows.get(end).type)) end--;
        ChatRows.Row last = end >= 0 ? rows.get(end) : null;
        ChatRows.Row next = last != null && last.key.startsWith(prefix) && prose(last) ? last : null;
        // Completion also folds the preceding tools into a work row and adds
        // copy/time controls. Neither change should restart or skip the clock.
        boolean same = next != null && tail != null && next.key.equals(tail.key)
            && commentary(next) == commentary(tail);
        newMessage = continuing && running && next != null && !next.key.equals(previous)
            && (previous.isEmpty() || follows(rows, end, previous));
        boolean carry = same && continuing && (running
            ? next.data.optString("text").startsWith(tail.data.optString("text"))
            : complete && animate && next.data.optString("text").equals(tail.data.optString("text")));
        animate = newMessage || carry;
        scope = nextScope;
        previous = last == null ? "" : last.key;
        tail = next;
        running = live;
    }

    private static boolean follows(List<ChatRows.Row> rows, int end, String previous) {
        for (int i=end-1; i>=0; i--) {
            ChatRows.Row row = rows.get(i);
            if (previous.equals(row.key)) return true;
            for (ChatRows.Row child : row.children) if (previous.equals(child.key)) return true;
        }
        return false;
    }

    private static boolean commentary(ChatRows.Row row) {
        return "commentary".equals(row.data.optString("phase"));
    }

    private static boolean prose(ChatRows.Row row) {
        JSONObject item = row.data;
        return "message".equals(row.type) && !"async".equals(item.optString("delivery"))
            && item.optJSONArray("questions") == null && !item.optString("text").isEmpty();
    }
}
