package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One live request. Only UI state is retained, never serialized to a Bundle or preferences. */
final class QuestionAnswers {
    final JSONArray questions;
    private final int[] selected;
    private final String[] custom;
    int page;
    boolean accepted,collapsed;

    QuestionAnswers(JSONArray items){
        questions=items;
        selected=new int[items.length()];
        custom=new String[items.length()];
        for(int i=0;i<items.length();i++){
            JSONArray choices=options(i);
            // Codex suggests the first option. Only an explicit submit sends it.
            selected[i]=choices.length()>0?0:-1;
            custom[i]="";
        }
    }
    static String label(JSONArray choices,int i){
        JSONObject option=choices.optJSONObject(i);
        return option!=null?option.optString("label"):choices.optString(i,"");
    }
    // read_thread can supply the same question both as Markdown (title plus
    // bullets) and as structured fields from history. Keep additional prose.
    static boolean repeatsForm(String body,JSONArray questions){
        if(questions==null||questions.length()==0)return false;
        StringBuilder titles=new StringBuilder(),bulletList=new StringBuilder();
        for(int i=0;i<questions.length();i++){
            JSONObject field=questions.optJSONObject(i);
            if(field==null)return false;
            if(i>0){titles.append('\n');bulletList.append('\n');}
            String title=field.optString("title").trim();
            titles.append(title);bulletList.append(title);
            JSONArray options=field.optJSONArray("options");
            if(options!=null)for(int j=0;j<options.length();j++)bulletList.append("\n- ").append(label(options,j));
        }
        String text=normalize(body);
        return text.equals(normalize(titles.toString()))||text.equals(normalize(bulletList.toString()));
    }
    private static String normalize(String text){
        return text.trim().replaceAll("\\s+"," ");
    }
    JSONObject question(int i){return questions.optJSONObject(i);}
    JSONArray options(int i){
        JSONArray choices=question(i).optJSONArray("options");
        return choices==null?new JSONArray():choices;
    }
    boolean allowsCustom(int i){return options(i).length()==0||question(i).optBoolean("isOther");}
    String draft(){return custom[page];}
    int choice(){return selected[page];}
    void choose(int index){
        if(index>=0&&index<options(page).length())selected[page]=index;
    }
    void edit(String value){
        if(!allowsCustom(page))return;
        custom[page]=value;selected[page]=-1;
    }
    String value(int i){
        return selected[i]<0?custom[i]:label(options(i),selected[i]);
    }
    boolean valid(int i){
        String answer=value(i);
        return !answer.trim().isEmpty()&&answer.length()<=16000;
    }
    void clearSecrets(){
        for(int i=0;i<questions.length();i++)if(question(i).optBoolean("isSecret")){
            custom[i]="";selected[i]=-1;
        }
    }
    void collapse(boolean value){
        collapsed=value;
        if(value)clearSecrets();
    }
    JSONObject payload(JSONObject request) throws JSONException {
        JSONObject answers=new JSONObject();
        for(int i=0;i<questions.length();i++){
            String id=question(i).getString("id");
            if(!valid(i)||id.isEmpty()||answers.has(id))throw new IllegalStateException("请检查问题和回答");
            answers.put(id,new JSONObject().put("answers",new JSONArray().put(value(i))));
        }
        return new JSONObject().put("op","answer").put("requestId",request.get("id"))
            .put("turnId",request.get("turnId")).put("answers",answers);
    }
    static boolean canAnswer(JSONObject thread,JSONObject request){
        if(thread==null||!thread.optBoolean("ready")||request.optBoolean("readOnly")
            ||request.optBoolean("submitting")||!MobileState.supports(thread,"answer"))return false;
        String turn=MobileState.activeTurnId(thread);
        if(turn.isEmpty()||!turn.equals(request.optString("turnId")))return false;
        JSONArray current=thread.optJSONArray("questions");
        if(current!=null)for(int i=0;i<current.length();i++){
            JSONObject q=current.optJSONObject(i);
            if(q!=null&&request.toString().equals(q.toString()))return true;
        }
        return false;
    }
}
