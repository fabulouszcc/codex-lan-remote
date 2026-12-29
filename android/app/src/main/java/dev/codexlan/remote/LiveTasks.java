package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Per-connection state. Never retain transcripts, commands or request payloads. */
final class LiveTasks {
    enum State { RUNNING, INPUT, APPROVAL, DONE, FAILED, INTERRUPTED }

    record Task(String threadId, String title, String summary, long startMs, State state) {
        boolean attention() { return state == State.INPUT || state == State.APPROVAL; }
        boolean active() { return state == State.RUNNING || attention(); }
    }

    private record Entry(String turnId, Task task, long endedMs, boolean actionable) {}
    private static final long FINISHED_MS = 60_000;
    private final Set<String> followed = new HashSet<>();
    private Map<String, Entry> entries = new HashMap<>();

    List<Task> update(JSONObject current, long nowMs) {
        JSONArray threads = current == null ? null : current.optJSONArray("threads");
        if (threads == null || !current.optBoolean("online")) {
            followed.clear();
            entries.clear();
            return Collections.emptyList();
        }
        String selected = current.optString("selectedThreadId");
        String missing = current.optString("missingThreadId");
        followed.remove(missing);
        Map<String, Entry> next = new HashMap<>();
        for (int i = 0; i < threads.length(); i++) {
            JSONObject thread = threads.optJSONObject(i);
            if (thread == null || !(thread.opt("id") instanceof String id) || id.trim().isEmpty()
                    || id.equals(missing) || !thread.optBoolean("ready")
                    || "offline".equals(thread.optString("connectionMode"))) continue;
            if (id.equals(selected)) followed.add(id);
            if (!followed.contains(id)) continue;
            Entry entry = read(thread, id, entries.get(id), nowMs);
            if (entry != null) next.put(id, entry);
        }
        entries = next;
        List<Task> tasks = new ArrayList<>();
        for (Entry entry : next.values()) tasks.add(entry.task);
        // One island and one tap target. A reply available on this phone must
        // not be hidden behind the currently selected desktop-only request.
        tasks.sort(Comparator.comparingInt((Task t) -> next.get(t.threadId).actionable ? 0
                : t.attention() ? 1 : t.active() ? 2 : 3)
            .thenComparingInt(t -> t.active() && selected.equals(t.threadId) ? 0 : 1)
            .thenComparingLong(t -> t.active() ? -t.startMs : -next.get(t.threadId).endedMs)
            .thenComparing(Task::threadId));
        return tasks;
    }

    private static Entry read(JSONObject thread, String id, Entry previous, long now) {
        // Cached history can retain inProgress after a disconnect. Only the live
        // owner can start a task. An empty id can finish a previously seen turn.
        if (!thread.has("activeTurnId")) return null;
        String active = MobileState.activeTurnId(thread).trim();
        if (active.isEmpty() && previous == null) return null;
        String turnId = active.isEmpty() ? previous.turnId : active;
        boolean same = previous != null && turnId.equals(previous.turnId);
        if (same && !previous.task.active())
            return now >= previous.endedMs && now - previous.endedMs < FINISHED_MS ? previous : null;

        JSONObject turn = findTurn(thread.optJSONArray("turns"), turnId);
        String status = turn == null ? "" : turn.optString("status");
        State ended = switch (status) {
            case "completed" -> State.DONE;
            case "failed" -> State.FAILED;
            case "interrupted", "cancelled" -> State.INTERRUPTED;
            default -> null;
        };
        if (ended != null) {
            if (!same) return null;
            String summary = switch (turn.optString("failureReason")) {
                case "quota" -> "额度不足";
                case "rateLimit" -> "请求受限";
                case "contextLimit" -> "上下文已满";
                default -> ended == State.DONE ? "任务已完成" : ended == State.FAILED ? "任务失败" : "任务已中断";
            };
            return new Entry(turnId, new Task(id, previous.task.title, summary, previous.task.startMs, ended), now, false);
        }
        if (active.isEmpty()) return null;

        JSONObject activity = thread.optJSONObject("activity");
        long start = turn == null ? 0 : turn.optLong("startedAtMs");
        if (start <= 0 && activity != null) start = activity.optLong("startedAtMs");
        if (start <= 0 || start > now) start = same ? previous.task.startMs : now;
        String title = title(thread);
        MobileState.QuestionState question = MobileState.questionState(thread);
        JSONObject attention = pending(thread.optJSONArray("attentionRequests"), turnId);
        State state;
        String summary;
        boolean canReply = question == MobileState.QuestionState.OPEN;
        boolean approvalHere = pending(thread.optJSONArray("approvals"), turnId) != null;
        if (canReply || question == MobileState.QuestionState.DESKTOP && !approvalHere) {
            state = State.INPUT;
            summary = question == MobileState.QuestionState.OPEN ? "等待你回复" : "请在电脑上回复";
        } else if (approvalHere) {
            state = State.APPROVAL;
            summary = "等待你审批";
        } else if (attention != null) {
            String kind = attention.optString("kind");
            boolean approval = kind.equals("waitingOnApproval") || kind.endsWith("/requestApproval");
            state = approval ? State.APPROVAL : State.INPUT;
            summary = approval ? "请在电脑上审批" : "请在电脑上处理";
        } else {
            state = State.RUNNING;
            summary = question == MobileState.QuestionState.SUBMITTED ? "等待电脑确认"
                : runningSummary(activity, thread.optBoolean("metadataOnly") ? null : turn);
        }
        return new Entry(turnId, new Task(id, title, summary, start, state), 0, canReply || approvalHere);
    }

    private static JSONObject findTurn(JSONArray turns, String turnId) {
        if (turns != null) for (int i = turns.length() - 1; i >= 0; i--) {
            JSONObject turn = turns.optJSONObject(i);
            if (turn != null && turnId.equals(turn.optString("id"))) return turn;
        }
        return null;
    }

    private static JSONObject pending(JSONArray requests, String turnId) {
        if (requests != null) for (int i = 0; i < requests.length(); i++) {
            JSONObject item = requests.optJSONObject(i);
            if (item != null && !item.isNull("id") && !item.optBoolean("submitting")
                    && turnId.equals(item.optString("turnId"))) return item;
        }
        return null;
    }

    // The sidebar can fall back to a prompt preview if the chat has no title.
    private static final Pattern SHORT_NAME = Pattern.compile("[\\p{L}\\p{N} ._#·，、（）()｜-]{1,36}");
    private static String title(JSONObject thread) {
        String fallback = "Codex 任务";
        if (!(thread.opt("name") instanceof String name) || !SHORT_NAME.matcher(name).matches()) return fallback;
        name = name.trim();
        if (name.isEmpty()) return fallback;
        JSONArray turns = thread.optJSONArray("turns");
        if (turns != null) for (int i = 0; i < turns.length(); i++) {
            JSONObject row = turns.optJSONObject(i);
            if (row != null && row.opt("input") instanceof String prompt && prompt.startsWith(name)) return fallback;
        }
        return name;
    }

    // Metadata-only rows retain old timelines. Unstructured activity headings
    // and tool titles can include private paths, commands and user input.
    private static String runningSummary(JSONObject activity, JSONObject turn) {
        JSONArray timeline = turn == null ? null : turn.optJSONArray("timeline");
        JSONObject item = timeline == null ? null : timeline.optJSONObject(timeline.length() - 1);
        if (item != null && "tool".equals(item.optString("type")) && "inProgress".equals(item.optString("status"))) {
            return switch (item.optString("toolType")) {
                case "fileChange" -> "正在编辑文件";
                case "webSearch" -> "正在搜索网页";
                case "imageView" -> "正在查看图像";
                case "imageGeneration" -> "正在生成图像";
                case "commandExecution" -> switch (item.optString("action")) {
                    case "read" -> "正在读取文件";
                    case "search" -> "正在搜索文件";
                    case "listFiles" -> "正在浏览目录";
                    default -> "正在运行命令";
                };
                default -> "正在调用工具";
            };
        }
        if (activity != null) {
            if ("正在执行工具…".equals(activity.optString("label"))) return "正在调用工具";
            if ("正在思考…".equals(activity.optString("label"))) return "正在思考";
        }
        return "正在处理";
    }
}
