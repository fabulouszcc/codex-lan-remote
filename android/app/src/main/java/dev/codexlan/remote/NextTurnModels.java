package dev.codexlan.remote;

import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** A draft applies to one new turn, never to an existing task or a different host. */
final class NextTurnModels {
    static final class Choice {
        final String model,effort;
        Choice(String model,String effort){this.model=model;this.effort=effort;}
    }
    private final Map<String,Choice> choices=new HashMap<>();
    static boolean onStart(JSONObject thread){
        return thread!=null&&"nextTurn".equals(thread.optString("modelSelectionMode"));
    }
    static boolean supports(JSONObject model,String effort){
        JSONArray values=model.optJSONArray("efforts");
        if(effort.isEmpty()||values==null)return false;
        for(int i=0;i<values.length();i++)if(effort.equals(values.optString(i)))return true;
        return false;
    }
    static String initial(JSONObject model,String preferred){
        if(supports(model,preferred))return preferred;
        String fallback=model.optString("defaultEffort");
        if(supports(model,fallback))return fallback;
        JSONArray values=model.optJSONArray("efforts");
        return values==null?"":values.optString(0);
    }
    Choice get(String key){return choices.get(key);}
    void select(String key,Choice choice){
        if(choice==null)choices.remove(key);else choices.put(key,choice);
    }
    Choice attach(String key,JSONObject thread,JSONObject command) throws Exception {
        Choice choice=get(key);
        if(choice==null||!"start".equals(command.optString("op")))return null;
        if(!onStart(thread)||!MobileState.supports(thread,"model"))
            throw new IllegalStateException("模型选择能力已变化，请重新同步后确认");
        command.put("model",choice.model).put("effort",choice.effort);
        return choice;
    }
    void accepted(String key,Choice sent){if(sent!=null)choices.remove(key,sent);}
    JSONObject snapshot(String computer) throws Exception {
        JSONObject out=new JSONObject();
        String prefix=computer+":";
        for(Map.Entry<String,Choice> entry:choices.entrySet())if(entry.getKey().startsWith(prefix)){
            Choice value=entry.getValue();
            out.put(entry.getKey().substring(prefix.length()),new JSONObject().put("model",value.model).put("effort",value.effort));
        }
        return out;
    }
    void restore(String computer,JSONObject source) throws Exception {
        for(java.util.Iterator<String> ids=source.keys();ids.hasNext();){
            String id=ids.next();
            JSONObject row=source.getJSONObject(id);
            select(computer+":"+id,new Choice(row.getString("model"),row.getString("effort")));
        }
    }
}
