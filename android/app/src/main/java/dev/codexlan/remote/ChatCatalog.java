package dev.codexlan.remote;

import org.json.*;
import java.util.*;

final class ChatCatalog {
    private static final String[] SIDEBAR_FIELDS={
        "id","name","ready","historyReady","groupId","groupName","projectPinned","groupOrder","order"
    };
    private static final String[] LIVE_FIELDS={"name","ready","historyReady"};

    static boolean contains(JSONArray rows, String id) {
        if (rows == null || id == null || id.isEmpty()) return false;
        for (int i=0; i<rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && id.equals(row.optString("id"))) return true;
        }
        return false;
    }

    // A cached transcript is not a directory entry. Only fall back to
    // transcripts when this computer has never supplied a directory.
    static boolean canOpen(JSONObject state, String id) {
        if (state == null || id == null || id.isEmpty() || id.equals(state.optString("missingThreadId"))) return false;
        JSONArray catalog = state.optJSONArray("catalog");
        return contains(catalog == null ? state.optJSONArray("threads") : catalog, id);
    }

    static List<JSONObject> rows(JSONObject state) throws Exception {
        LinkedHashMap<String,JSONObject> rows=new LinkedHashMap<>();
        boolean hasCatalog=state.optJSONArray("catalog")!=null;
        for(String key:new String[]{"catalog","threads"}){
            JSONArray source=state.optJSONArray(key);if(source==null)continue;
            boolean live="threads".equals(key);
            for(int i=0;i<source.length();i++){
                JSONObject next=source.getJSONObject(i);
                String id=next.getString("id");
                if(id.isEmpty() || id.equals(state.optString("missingThreadId")))continue;
                JSONObject row=rows.get(id);
                if(live && hasCatalog && row==null)continue;
                // The list needs only its own labels. Don't serialize full transcripts
                // or keep references to the payload of an active tool call.
                String[] fields=row==null?SIDEBAR_FIELDS:LIVE_FIELDS;
                if(row==null){row=new JSONObject();rows.put(id,row);}
                for(String field:fields) {
                    if(live && field.equals("name") && !row.optString("name").isEmpty())continue;
                    if(next.has(field))row.put(field,next.get(field));
                }
                if(live&&state.optBoolean("online"))addActivity(row,next);
            }
        }
        ArrayList<JSONObject> result=new ArrayList<>(rows.values());
        boolean create=MobileState.canCreateThreads(state);
        for(JSONObject row:result)row.put("baseThreadId",create&&row.optString("groupId").startsWith("project:")?row.getString("id"):"");
        result.sort(Comparator.comparingInt((JSONObject row)->row.optInt("groupOrder",Integer.MAX_VALUE)).thenComparing(row->row.optString("groupId","chats")).thenComparingInt(row->row.optInt("order",Integer.MAX_VALUE)));
        return result;
    }

    private static String plain(JSONObject source,String key){
        if(source==null||!(source.opt(key) instanceof String))return "";
        return source.optString(key).replaceAll("[\\s\\u2028\\u2029]+"," ").trim();
    }

    private static void addActivity(JSONObject row,JSONObject thread) throws Exception {
        // Cached turns may keep an old inProgress status after reconnect. An
        // explicit live id is required even for hosts with legacy history.
        if(!thread.has("activeTurnId"))return;
        String id=MobileState.activeTurnId(thread);
        if(id.trim().isEmpty())return;
        JSONObject activity=thread.optJSONObject("activity"),turn=null;
        JSONArray turns=thread.optJSONArray("turns");
        if(turns!=null)for(int i=turns.length()-1;i>=0;i--){
            JSONObject candidate=turns.optJSONObject(i);
            if(candidate!=null&&id.equals(candidate.optString("id"))){turn=candidate;break;}
        }
        if(turn!=null&&Arrays.asList("completed","failed","interrupted","cancelled").contains(turn.optString("status")))return;
        long started=activity==null?0:activity.optLong("startedAtMs");
        if(started<=0&&turn!=null)started=turn.optLong("startedAtMs");
        String title=plain(activity,"summary"),icon="clock";
        JSONArray items=turn==null?null:turn.optJSONArray("timeline");
        if(items!=null)for(int i=items.length()-1;i>=0;i--){
            JSONObject item=items.optJSONObject(i);
            if(item==null||!"tool".equals(item.optString("type"))||!"inProgress".equals(item.optString("status")))continue;
            ToolSummary tool=new ToolSummary(new JSONArray().put(item));
            icon=tool.icon();
            if(title.isEmpty())title=tool.title().replaceAll("[\\s\\u2028\\u2029]+"," ").trim();
            break;
        }
        if(title.isEmpty())title=plain(activity,"label").replaceFirst("(?:…|\\.{3})+$","").trim();
        if(title.isEmpty())title="正在思考";
        row.put("runningTitle",title).put("runningIcon",icon).put("runningSince",Math.max(0,started));
    }

    static String duration(long elapsedMs){
        long seconds=Math.max(0L,elapsedMs/1000L);
        return (seconds>=60?seconds/60+"分钟 ":"")+seconds%60+"秒";
    }
}
