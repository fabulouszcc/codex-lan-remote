package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Iterator;

/** Merge wire snapshots without erasing locally retained history on a reconnect. */
final class MobileState {
    // Keep drafts and navigation bound to the requested ID. A missing
    // selection is not a request to open the first conversation.
    static JSONObject missingSelection(JSONObject state, String id) throws Exception {
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("缺少会话编号");
        return copyFields(state).put("selectedThreadId",id).put("missingThreadId",id);
    }
    static boolean isMissing(JSONObject state, String id) {
        return state != null && id != null && !id.isEmpty() && id.equals(state.optString("missingThreadId"));
    }
    static String initialSelection(String requested, JSONArray rows) {
        if (requested != null && !requested.isEmpty()) return requested;
        if (rows != null) for (int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);
            if(row!=null&&!row.optString("id").isEmpty())return row.optString("id");
        }
        return "";
    }
    static JSONObject mergeHistory(JSONObject previous,JSONObject history) throws Exception {
        JSONObject result=copyFields(previous);JSONArray before=previous.optJSONArray("threads"),after=new JSONArray();boolean found=false;
        if(before!=null)for(int i=0;i<before.length();i++){
            JSONObject row=before.getJSONObject(i);
            if(row.optString("id").equals(history.optString("id"))){found=true;
                if(row.optBoolean("ready")&&!row.optBoolean("metadataOnly"))row=copyFields(row);
                else{
                    JSONObject live=row;
                    row=copyFields(history).put("turns",backgroundTurns(live,history));
                    for(String field:new String[]{"connectionMode","connectionNotice","capabilities"})if(live.has(field))row.put(field,live.get(field));
                    if(live.optBoolean("ready"))for(String field:new String[]{"ready","writable","activeTurnId","approvals","questions","attentionRequests","queueReadable","queueSupported","queuedMessages","metadataOnly","modelSelectionMode","model","reasoningEffort","serviceTier","revision","runtimeStatus","activity"})if(live.has(field))row.put(field,live.get(field));
                }
                row.put("historyUpdatedAt",history.optLong("historyUpdatedAt"));}
            after.put(row);
        }
        if(!found)after.put(history);result.put("threads",after);return result;
    }
    // Background history is a short, possibly older window. Place it after
    // the retained prefix but before any newer live turns not yet on disk.
    private static JSONArray backgroundTurns(JSONObject live,JSONObject history) throws Exception {
        JSONArray before=live.optJSONArray("turns"), page=history.optJSONArray("turns");
        LinkedHashMap<String,JSONObject> stored=new LinkedHashMap<>(), merged=new LinkedHashMap<>(), tail=new LinkedHashMap<>();
        long lastStored=0;
        if(page!=null)for(int i=0;i<page.length();i++){
            JSONObject turn=page.getJSONObject(i);
            stored.put(turn.getString("id"),turn);
            lastStored=Math.max(lastStored,turn.optLong("startedAtMs"));
        }
        int overlap=-1;
        if(before!=null)for(int i=0;i<before.length();i++)
            if(stored.containsKey(before.getJSONObject(i).getString("id")))overlap=i;
        if(before!=null)for(int i=0;i<before.length();i++){
            JSONObject turn=before.getJSONObject(i);
            String id=turn.getString("id");
            if(stored.containsKey(id)){
                // Only the latest turn is refreshed by metadata-only snapshots.
                // Older cached statuses can be stale after switching chats.
                if(live.optBoolean("ready") && i==before.length()-1){
                    JSONObject row=copyFields(stored.get(id));
                    for(String field:new String[]{"status","failureReason","startedAtMs"})
                        if(turn.has(field))row.put(field,turn.get(field));
                    stored.put(id,row);
                }
                continue;
            }
            long start=turn.optLong("startedAtMs");
            boolean newer=lastStored>0 && start>0 && start!=lastStored
                    ? start>lastStored : overlap>=0 && i>overlap;
            if(newer || id.equals(activeTurnId(live)))tail.put(id,turn);
            else merged.put(id,turn);
        }
        merged.putAll(stored);
        merged.putAll(tail);
        while(merged.size()>50)merged.remove(merged.keySet().iterator().next());
        return new JSONArray(merged.values());
    }
    static boolean viewportAtBottom(int count,int lastVisible,int lastBottom,int height,int paddingBottom,int tolerance){
        return count==0||(lastVisible>=count-1&&lastBottom<=height-paddingBottom+tolerance);
    }
    static boolean pollObsolete(long started,long current,String requested,String selected,boolean sameClient){
        return started!=current || !sameClient || !java.util.Objects.equals(requested,selected);
    }
    // Even a delta includes a row for every open chat. A merged cache can
    // retain old rows after the gateway has lost its per-device selection.
    static boolean selectionMissing(JSONObject incoming, String selected) {
        if (selected == null || selected.isEmpty()) return false;
        JSONArray threads = incoming.optJSONArray("threads");
        if (threads != null) for (int i = 0; i < threads.length(); i++) {
            JSONObject row = threads.optJSONObject(i);
            if (row != null && selected.equals(row.optString("id"))) return row.optBoolean("metadataOnly");
        }
        return true;
    }
    static String connectionAddress(String value) throws Exception {
        String input=value.trim();if(!input.contains("://"))input="https://"+input;
        java.net.URI uri=new java.net.URI(input);int port=uri.getPort()==-1?9443:uri.getPort();
        if(!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null || (uri.getPath()!=null&&!uri.getPath().isEmpty()&&!"/".equals(uri.getPath())) || port<1 || port>65535)throw new Exception("请输入电脑 IP:端口，仅支持 HTTPS 连接");
        return new java.net.URI("https",null,uri.getHost(),port,null,null,null).toASCIIString();
    }
    // Older gateways only advertised the queue flag. A supplied capability map is authoritative.
    static boolean supports(JSONObject thread,String operation){
        if(thread==null || !thread.optBoolean("writable",true) || "offline".equals(thread.optString("connectionMode")))return false;
        String key="approve".equals(operation)?"approvals":"queue-remove".equals(operation)?"queue":operation;
        JSONObject caps=thread.optJSONObject("capabilities");
        if(thread.has("capabilities")&&(caps==null||!Boolean.TRUE.equals(caps.opt(key))))return false;
        return !"queue".equals(key)||thread.optBoolean("queueSupported",caps!=null);
    }
    static boolean canCreateThreads(JSONObject state){
        return state!=null && state.optBoolean("online") && state.optBoolean("canCreateThreads");
    }
    static JSONObject withCatalog(JSONObject state,JSONObject response)throws Exception{
        // Older servers may omit this flag. Wait for a catalog before showing the action.
        return copyFields(state).put("catalog",response.getJSONArray("threads"))
            .put("canCreateThreads",!response.has("canCreateThreads")||Boolean.TRUE.equals(response.opt("canCreateThreads")));
    }
    static String composerAction(JSONObject state, JSONObject thread, boolean sending, String draft) {
        return composerAction(state,thread,sending,draft,"auto");
    }
    static String composerAction(JSONObject state, JSONObject thread, boolean sending, String draft,String mode) {
        if (!unavailableReason(state,thread,sending).isEmpty()) return "none";
        boolean active=!activeTurnId(thread).isEmpty(), hasText=draft!=null && !draft.trim().isEmpty();
        if(!hasText)return active && supports(thread,"interrupt") ? "interrupt" : "none";
        if(active){
            if("steer".equals(mode))return supports(thread,"steer")?"steer":"none";
            if(supports(thread,"queue"))return "queue";
            // Preserve pre-capability auto mode. Never turn an explicit queue request into a live steer.
            return "auto".equals(mode)&&!thread.has("capabilities")&&supports(thread,"steer")?"steer":"none";
        }
        JSONArray waiting=thread.optJSONArray("queuedMessages");
        if(waiting!=null&&waiting.length()>0)return supports(thread,"queue")?"queue":"none";
        return supports(thread,"start")?"start":"none";
    }
    static String composerHint(JSONObject thread,String action,String mode,boolean empty){
        boolean active=!activeTurnId(thread).isEmpty();
        if("interrupt".equals(action))return "正在回复 · 点击方形按钮停止";
        if("steer".equals(action))return "插话模式 · 立即补充到当前任务";
        if("queue".equals(action))return active?"排队模式 · 当前任务结束后按顺序发送":"消息将加入现有队列，按顺序发送";
        if(active){
            if(empty)return "正在回复 · 如需停止，请在电脑上操作";
            if(!"steer".equals(mode)&&supports(thread,"steer"))return "当前连接不支持排队，请切换为插话或等待任务结束";
            if("steer".equals(mode)&&supports(thread,"queue"))return "当前连接不支持插话，请切换为排队";
            return "当前连接不支持追加消息，请等待任务结束";
        }
        JSONArray queue = thread == null ? null : thread.optJSONArray("queuedMessages");
        if(queue != null && queue.length() > 0 && !supports(thread,"queue"))return "电脑上有排队消息，请在电脑管理或等队列发完";
        if(!empty&&"none".equals(action))return "当前无法发送，请在电脑上处理";
        String notice=thread==null?"":thread.optString("connectionNotice");
        return notice.isEmpty()?"消息发送至电脑上的 Codex":notice;
    }
    static JSONArray timeline(JSONObject turn) throws Exception {
        JSONArray ordered=turn.optJSONArray("timeline");
        if(ordered!=null && ordered.length()>0){
            boolean hasUser=false;for(int i=0;i<ordered.length();i++)if("user".equals(ordered.getJSONObject(i).optString("type")))hasUser=true;
            if(hasUser || turn.optString("input").isEmpty())return ordered;
            JSONArray result=new JSONArray().put(new JSONObject().put("id","legacy-input").put("type","user").put("text",turn.optString("input")));
            for(int i=0;i<ordered.length();i++)result.put(ordered.get(i));return result;
        }
        JSONArray result=new JSONArray(), replies=turn.optJSONArray("agentMessages"), tools=turn.optJSONArray("toolResults"), types=turn.optJSONArray("itemTypes");
        if(!turn.optString("input").isEmpty())result.put(new JSONObject().put("type","user").put("text",turn.optString("input")));
        int reply=0;java.util.HashSet<Integer> used=new java.util.HashSet<>();
        if(types!=null)for(int i=0;i<types.length();i++){
            String type=types.optString(i);
            if("agentMessage".equals(type) && replies!=null && reply<replies.length())result.put(new JSONObject().put("type","message").put("text",replies.getString(reply++)));
            else if(tools!=null)for(int j=0;j<tools.length();j++)if(!used.contains(j) && type.equals(tools.getJSONObject(j).optString("type"))){JSONObject tool=new JSONObject(tools.getJSONObject(j).toString());tool.put("toolType",type).put("type","tool");result.put(tool);used.add(j);break;}
        }
        if(replies!=null)while(reply<replies.length())result.put(new JSONObject().put("type","message").put("text",replies.getString(reply++)));
        if(tools!=null)for(int j=0;j<tools.length();j++)if(!used.contains(j)){JSONObject tool=new JSONObject(tools.getJSONObject(j).toString());tool.put("toolType",tool.optString("type")).put("type","tool");result.put(tool);}
        return result;
    }
    static boolean canQuickApprove(JSONObject request, String details) {
        if (details == null || details.trim().isEmpty() || details.length() > 1200 || request.optBoolean("truncated")) return false;
        if ("command".equals(request.optString("kind"))) {
            Object command = request.opt("command");
            return command instanceof String && !((String) command).trim().isEmpty();
        }
        if (!"file".equals(request.optString("kind"))) return false;
        JSONArray changes = request.optJSONArray("changes");
        if (changes == null || changes.length() == 0) return false;
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.optJSONObject(i);
            if (change == null || change.optBoolean("truncated")) return false;
            Object diff = change.opt("diff");
            // The desktop's actual file-change schema supplies a complete diff
            // string. Unknown object encodings must be reviewed in the chat.
            if (!(diff instanceof String) || ((String) diff).trim().isEmpty()) return false;
        }
        return true;
    }
    static String activeTurnId(JSONObject thread) {
        if (thread == null || !thread.optBoolean("ready") || "offline".equals(thread.optString("connectionMode"))) return "";
        if (thread.has("activeTurnId")) {
            Object id = thread.opt("activeTurnId");
            return id instanceof String && !"null".equals(id) ? (String) id : "";
        }
        // Compatibility with older gateways: only the latest live turn counts.
        JSONArray turns = thread.optJSONArray("turns");
        JSONObject last = turns == null || turns.length() == 0 ? null : turns.optJSONObject(turns.length() - 1);
        return last != null && "inProgress".equals(last.optString("status")) ? last.optString("id") : "";
    }
    enum QuestionState {
        NONE("",""),
        OPEN("等待回复","正在等待你的回答"),
        DESKTOP("等待电脑处理","正在等待电脑处理"),
        SUBMITTED("回答已提交","正在等待电脑确认");
        final String status,activity;
        QuestionState(String status,String activity){this.status=status;this.activity=activity;}
    }
    private static boolean liveQuestion(JSONObject request,String active){
        if(request==null||active.isEmpty()||!active.equals(request.optString("turnId")))return false;
        JSONArray fields=request.optJSONArray("questions");
        return fields!=null&&fields.length()>0;
    }
    // A successful command can precede the next gateway poll. Keep the
    // acknowledgement in the displayed copy only, never in the saved snapshot.
    static JSONArray visibleQuestions(JSONObject thread,java.util.function.Predicate<JSONObject> confirmed) throws Exception {
        String active=activeTurnId(thread);
        JSONArray result=new JSONArray(),requests=thread.optJSONArray("questions");
        if(requests!=null)for(int i=0;i<requests.length();i++){
            JSONObject request=requests.optJSONObject(i);
            if(!liveQuestion(request,active))continue;
            if(!request.optBoolean("submitting")&&confirmed.test(request))
                request=copyFields(request).put("submitting",true);
            result.put(request);
        }
        return result;
    }
    static QuestionState questionState(JSONObject thread){
        String active=activeTurnId(thread);
        if(active.isEmpty())return QuestionState.NONE;
        JSONArray requests=thread.optJSONArray("questions");
        QuestionState state=QuestionState.NONE;
        if(requests!=null)for(int i=0;i<requests.length();i++){
            JSONObject request=requests.optJSONObject(i);
            if(!liveQuestion(request,active))continue;
            if(request.optBoolean("submitting")){
                if(state==QuestionState.NONE)state=QuestionState.SUBMITTED;
            }else if(request.optBoolean("readOnly")||!supports(thread,"answer")){
                state=QuestionState.DESKTOP;
            }else return QuestionState.OPEN;
        }
        return state;
    }
    static boolean connecting(JSONObject state) {
        return state == null || state.optBoolean("connecting");
    }
    static String unavailableReason(JSONObject state, JSONObject thread, boolean sending) {
        if (sending) return "正在提交，请稍候…";
        if (connecting(state)) return "正在连接电脑…";
        if (!state.optBoolean("online")) return "连接中断，请检查 EasyTier 或重新连接";
        if (thread == null) return "正在加载所选聊天，请稍候";
        if (!thread.optBoolean("ready") || "offline".equals(thread.optString("connectionMode"))) {
            String notice=thread.optString("connectionNotice");
            if(!notice.isEmpty())return notice;
            return thread.optBoolean("historyReady")?"聊天历史可读，请先在电脑打开该聊天":"桌面聊天尚未就绪，请先在电脑打开该聊天";
        }
        if (!thread.optBoolean("writable", true)) return "此聊天仅允许读取，需要在电脑授权后发送";
        return "";
    }
    private static JSONObject copyFields(JSONObject source) throws Exception {
        JSONObject result=new JSONObject();java.util.Iterator<String> keys=source.keys();
        while(keys.hasNext()){String key=keys.next();result.put(key,source.get(key));}return result;
    }
    private static void clearLiveRequests(JSONObject thread) throws Exception {
        thread.remove("promptSuggestion");
        thread.put("ready", false).put("approvals", new JSONArray()).put("questions", new JSONArray())
            .put("attentionRequests", new JSONArray()).put("queuedMessages", new JSONArray()).put("queueReadable", false);
    }
    static JSONObject merge(JSONObject previous, JSONObject incoming) throws Exception {
        if(incoming!=null&&"delta".equals(incoming.optString("sync"))&&(previous==null||incoming.optLong("baseVersion",-1)!=previous.optLong("version",-2)))throw new Exception("增量同步基线已变化，需要完整同步");
        LinkedHashMap<String, JSONObject> threads = new LinkedHashMap<>();
        for (JSONObject source : new JSONObject[] { previous, incoming }) {
            JSONArray values = source == null ? null : source.optJSONArray("threads");
            if (values == null) continue;
            for (int i = 0; i < values.length(); i++) {
                JSONObject thread = copyFields(values.getJSONObject(i));
                if (source == previous) clearLiveRequests(thread);
                String id = thread.getString("id"); JSONObject old = threads.get(id);
                // Published transcript arrays are immutable. Retained history for
                // unrelated chats must not be copied on every streaming delta.
                JSONArray retained = thread.optJSONArray("turns");
                if (source == previous && old == null && retained != null && retained.length() <= 50) {
                    threads.put(id, thread);
                    continue;
                }
                if (source == incoming && old != null && retained != null && retained.length() == 0
                        && sameOrder(old.optJSONArray("turns"), thread.optJSONArray("turnOrder"))) {
                    thread.put("turns", old.getJSONArray("turns"));
                    threads.put(id, thread);
                    continue;
                }
                LinkedHashMap<String, JSONObject> turns = new LinkedHashMap<>();
                for (JSONObject version : new JSONObject[] { old, thread }) {
                    JSONArray entries = version == null ? null : version.optJSONArray("turns"); if (entries == null) continue;
                    for (int j = 0; j < entries.length(); j++) {
                        JSONObject next = entries.getJSONObject(j); String key = next.getString("id");
                        JSONObject prior = turns.get(key);
                        // Only copies may receive fallback text or metadata.
                        if (version == thread || prior != null) next = copyFields(next);
                        if (prior != null && version == thread && thread.optBoolean("metadataOnly")) {
                            // A background poll only describes status. Keep the
                            // cached transcript, timings and tool details intact.
                            JSONObject combined = copyFields(prior);
                            Iterator<String> fields = next.keys();
                            while (fields.hasNext()) {
                                String field = fields.next();
                                combined.put(field, next.get(field));
                            }
                            next = combined;
                        }
                        if (prior != null) {
                            if (next.optString("input").isEmpty()) next.put("input", prior.optString("input"));
                            if (next.optJSONArray("agentMessages") == null || next.getJSONArray("agentMessages").length() == 0) next.put("agentMessages", prior.optJSONArray("agentMessages"));
                            if (next.optJSONArray("timeline") == null || next.getJSONArray("timeline").length() == 0) next.put("timeline", prior.optJSONArray("timeline"));
                        }
                        // Incoming order is authoritative, including when repairing
                        // a cached snapshot whose last entry was actually old.
                        turns.remove(key); turns.put(key, next);
                    }
                }
                JSONArray order=thread.optJSONArray("turnOrder");
                if(source==incoming&&order!=null){LinkedHashMap<String,JSONObject> ordered=new LinkedHashMap<>();for(int j=0;j<order.length();j++){String key=order.getString(j);JSONObject value=turns.get(key);if(value==null)throw new Exception("聊天缓存缺失，需要完整同步");ordered.put(key,value);}turns=ordered;}
                while (turns.size() > 50) turns.remove(turns.keySet().iterator().next());
                thread.put("turns", new JSONArray(turns.values())); threads.put(id, thread);
            }
        }
        // Keep all catalog chats; each chat retains a bounded recent-turn window.
        JSONObject result = new JSONObject().put("threads", new JSONArray(threads.values()));
        if (previous != null) {
            result.put("selectedThreadId",previous.optString("selectedThreadId"))
                .put("canCreateThreads",previous.optBoolean("canCreateThreads"))
                .put("catalog",previous.optJSONArray("catalog"))
                .put("missingThreadId",previous.optString("missingThreadId"));
        }
        if (incoming != null) result.put("version", incoming.optLong("version")).put("savedAt", System.currentTimeMillis())
            .put("sync", incoming.optString("sync"));
        if(incoming!=null&&incoming.has("desktopVersion"))result.put("desktopVersion",incoming.optString("desktopVersion"));else if(previous!=null)result.put("desktopVersion",previous.optString("desktopVersion"));
        JSONObject connections=incoming==null?null:incoming.optJSONObject("connectionAddresses");if(connections==null&&previous!=null)connections=previous.optJSONObject("connectionAddresses");if(connections!=null)result.put("connectionAddresses",connections);
        return result;
    }
    private static boolean sameOrder(JSONArray before, JSONArray order) throws Exception {
        if (before == null) return false;
        if (order == null) return true;
        if (order.length() != before.length()) return false;
        for (int i = 0; i < before.length(); i++)
            if (!order.getString(i).equals(before.getJSONObject(i).getString("id"))) return false;
        return true;
    }
    static JSONObject offline(JSONObject value) throws Exception {
        // Timeline arrays are immutable after publication. Copy only the
        // containers whose live controls change, even for a very large chat.
        JSONObject result = copyFields(value).put("online",false);
        JSONArray threads = value.optJSONArray("threads");
        if(threads!=null){
            JSONArray offline=new JSONArray();
            for(int i=0;i<threads.length();i++){
                JSONObject thread=copyFields(threads.getJSONObject(i));
                clearLiveRequests(thread);
                offline.put(thread);
            }
            result.put("threads",offline);
        }
        return result;
    }
    // Only offline snapshots from SessionTarget.offlineCache or close() are
    // eligible. A slower disk read cannot roll back the selected chat, a live
    // delta baseline, a deletion, a connection failure or a permission change.
    static JSONObject restoreHistory(JSONObject current, JSONObject cached, String selected, boolean received) throws Exception {
        String computer = current.optString("computer");
        if (cached == null || cached.optBoolean("online") || computer.isEmpty()
                || !computer.equals(cached.optString("computer"))) return current;
        if (!received) {
            JSONObject restored = copyFields(cached).put("online", false).put("selectedThreadId",selected);
            if (connecting(current)) restored.put("connecting",true);
            else restored.remove("connecting");
            return restored;
        }
        JSONArray previous = cached.optJSONArray("threads");
        if (previous == null || previous.length() == 0) return current;
        LinkedHashMap<String, JSONObject> rows = new LinkedHashMap<>();
        JSONArray active = current.optJSONArray("threads");
        if (active != null) for (int i = 0; i < active.length(); i++) {
            JSONObject row = active.getJSONObject(i);
            rows.put(row.getString("id"), row);
        }
        boolean changed = false;
        for (int i = 0; i < previous.length(); i++) {
            JSONObject history = previous.getJSONObject(i);
            String id = history.getString("id");
            JSONObject row = rows.get(id);
            if (row == null) {
                rows.put(id, history);
                changed = true;
            } else if (row.optBoolean("metadataOnly") && !row.optBoolean("historyReady")
                    && history.optBoolean("historyReady") && history.optJSONArray("turns") != null) {
                // A background row only has status. Keep its live metadata.
                JSONObject combined = copyFields(row).put("turns",backgroundTurns(row,history))
                        .put("historyReady",true).put("historyUpdatedAt",history.optLong("historyUpdatedAt"));
                rows.put(id, combined);
                changed = true;
            }
        }
        return changed ? copyFields(current).put("threads", new JSONArray(rows.values())) : current;
    }
    static JSONArray alerts(JSONObject previous, JSONObject current) throws Exception {
        LinkedHashMap<String, JSONObject> previousThreads = new LinkedHashMap<>();
        JSONArray before = previous == null ? null : previous.optJSONArray("threads");
        if (before != null) for (int i = 0; i < before.length(); i++) {
            JSONObject thread = before.getJSONObject(i);
            previousThreads.put(thread.getString("id"), thread);
        }
        JSONArray result = new JSONArray(), threads = current.optJSONArray("threads");
        if (threads == null) return result;
        for (int i = 0; i < threads.length(); i++) {
            JSONObject thread = threads.getJSONObject(i); String threadId = thread.getString("id");
            if (!thread.optBoolean("ready")) continue;
            // Only compare the turns of a currently live chat. Questions and
            // approvals can change even when its transcript did not.
            JSONObject prior = previousThreads.get(threadId);
            JSONArray old = prior == null ? null : prior.optJSONArray("turns");
            JSONArray turns = thread.optJSONArray("turns");
            if (turns != null && old != turns) {
                LinkedHashMap<String,String> statuses = new LinkedHashMap<>();
                long latest = 0;
                if (old != null) for (int j = 0; j < old.length(); j++) {
                    JSONObject turn = old.getJSONObject(j);
                    statuses.put(turn.getString("id"), turn.optString("status"));
                    latest = Math.max(latest, turn.optLong("startedAtMs"));
                }
                boolean liveBaseline = old != null && previous.optBoolean("online")
                        && prior.optBoolean("ready") && prior.optBoolean("historyReady");
                for (int j = 0; j < turns.length(); j++) {
                    JSONObject turn = turns.getJSONObject(j); String id = turn.getString("id"), status = turn.optString("status");
                    String failure=turn.optString("failureReason");boolean limited=failure.equals("quota")||failure.equals("rateLimit")||failure.equals("contextLimit");
                    boolean finished = status.equals("completed") || status.equals("failed") || limited&&(status.equals("interrupted")||status.equals("cancelled"));
                    boolean newlyFinished = !statuses.containsKey(id) && liveBaseline && turn.optLong("startedAtMs") > latest;
                    if (finished && ("inProgress".equals(statuses.get(id)) || newlyFinished))
                        result.put(new JSONObject().put("kind", "result").put("threadId", threadId).put("turnId", id).put("status", status).put("failureReason",failure));
                }
            }
            String active = activeTurnId(thread);
            if (!active.isEmpty()) for (String field : new String[]{"questions", "attentionRequests"}) {
                JSONArray requests = thread.optJSONArray(field);
                if (requests == null) continue;
                boolean question = field.equals("questions");
                for (int j = 0; j < requests.length(); j++) {
                    JSONObject request = requests.optJSONObject(j);
                    if (request == null || request.isNull("id") || request.optBoolean("submitting")
                        || !active.equals(request.optString("turnId",active))) continue;
                    JSONArray fields = request.optJSONArray("questions");
                    if (question && (fields == null || fields.length() == 0)) continue;
                    result.put(new JSONObject().put("kind", question ? "question" : "attention")
                        .put("threadId",threadId).put("request",request));
                }
            }
            JSONArray approvals = supports(thread,"approve")?thread.optJSONArray("approvals"):null;
            if (approvals != null) for (int j = 0; j < approvals.length(); j++) {
                JSONObject approval = approvals.getJSONObject(j);
                if (!approval.optBoolean("submitting")) result.put(new JSONObject().put("kind", "approval").put("threadId", threadId).put("request", approval));
            }
        }
        return result;
    }
}
