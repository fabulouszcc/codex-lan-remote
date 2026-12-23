package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Presentation data only; prepare off the UI thread, instantiate views on demand. */
final class ChatRows {
    static String stripAmbient(String value){
        String text=value.trim();boolean changed=false;
        for(int pass=0;pass<24;pass++){
            String close=null;
            if(text.startsWith("<in-app-browser-context source=\"ambient-ui-state\""))close="</in-app-browser-context>";
            else if(text.startsWith("<external_codex_apps_open_page>"))close="</external_codex_apps_open_page>";
            if(close!=null){int end=text.indexOf(close);if(end<0)break;text=text.substring(end+close.length()).trim();changed=true;continue;}
            if(changed){String next=text.replaceFirst("^#{1,6}\\s*My request:\\s*","").trim();if(!next.equals(text)){text=next;continue;}}
            break;
        }
        return changed?text:value;
    }
    // Desktop text parts may end with a transport newline. Remove blank
    // edge lines at display time only, preserving indentation and paragraphs.
    static String promptLines(String raw) {
        String value=raw.replace("\r\n","\n").replace('\r','\n');
        int start=0,end=value.length(),i=0;
        while(i<end&&Character.isWhitespace(value.charAt(i))){
            if(value.charAt(i)=='\n')start=i+1;
            i++;
        }
        if(i==end)return "";
        for(i=end-1;i>=start&&Character.isWhitespace(value.charAt(i));i--)
            if(value.charAt(i)=='\n')end=i;
        return value.substring(start,end);
    }
    static String bubbleText(String raw){return promptLines(userText(raw));}
    static String userText(String value){
        String text=stripAmbient(value),wrapper=text.trim();
        // Older gateways may return the entire structured annotation envelope.
        if(wrapper.startsWith("# Response annotations:") && wrapper.contains("<response-annotations>")) {
            int end=wrapper.indexOf("</response-annotations>");
            int request=wrapper.indexOf("## My request:",end);
            if(end>=0 && request>end) { text=wrapper.substring(request+14).trim();wrapper=text; }
        }
        if(wrapper.startsWith("# Files mentioned by the user:")||wrapper.startsWith("# Files pasted by the user:")){
            text=wrapper;
            java.util.regex.Matcher request=java.util.regex.Pattern.compile("(?m)^## My request:\\s*").matcher(text);
            if(request.find())text=text.substring(request.end()).trim();
            else text="";
            text=text.replaceAll("<image\\b[^>]*>\\s*(?:</image>)?","").trim();
            return text.isEmpty()?"附件":displayText(text);
        }
        return text.isEmpty()?"已同步页面上下文":displayText(text);
    }
    static String displayText(String value){
        String clean=value.replaceAll(":{1,2}(?:codex-file-citation|codex-annotation)\\{(?:[^}\\\"'\\r\\n]|\\\"[^\\\"\\r\\n]*\\\"|'[^'\\r\\n]*')*\\}","");if(!clean.equals(value))value=clean.trim();
        String trimmed=value.trim();
        if(!trimmed.startsWith("<send_user_message_question_reply>")||!trimmed.endsWith("</send_user_message_question_reply>"))return value;
        try{
            Object parsed=new org.json.JSONTokener(trimmed.substring(34,trimmed.length()-35)).nextValue();
            JSONArray replies=parsed instanceof JSONArray?(JSONArray)parsed:new JSONArray().put(parsed);StringBuilder result=new StringBuilder();
            for(int i=0;i<replies.length();i++){JSONObject reply=replies.getJSONObject(i);if(result.length()>0)result.append("\n\n");String question=reply.optString("question");if(!question.isEmpty())result.append(question).append("\n");result.append("已回复：").append(reply.getString("answer"));}
            return result.toString();
        }catch(Exception ignored){return value;}
    }
    static String navigationText(JSONObject item){
        String value=stripAmbient(item.optString("text")).trim();
        if(value.startsWith("<send_user_message_question_reply>"))try{
            JSONArray replies=new JSONArray(value.substring(value.indexOf('['),value.lastIndexOf(']')+1));StringBuilder answers=new StringBuilder();
            for(int i=0;i<replies.length();i++){String answer=replies.getJSONObject(i).optString("answer");if(!answer.isEmpty()){if(answers.length()>0)answers.append("；");answers.append(answer);}}
            if(answers.length()>0)value=answers.toString();
        }catch(Exception ignored){}
        int contextEnd=value.indexOf("</in-app-browser-context>");if(value.startsWith("<in-app-browser-context")&&contextEnd>=0)value=value.substring(contextEnd+25).trim();
        value=userText(value);
        if(value.contains("](")||value.contains("github.com/")){
            StringBuilder preview=new StringBuilder();
            boolean issue=false;
            for(MarkdownInline.Run run:MarkdownInline.prompt(value)){
                if(issue&&!run.text.isEmpty()&&!Character.isWhitespace(run.text.charAt(0)))preview.append(' ');
                preview.append(run.text);
                issue=MarkdownInline.issue(run);
            }
            value=preview.toString();
        }
        value=value.replaceFirst("^#+\\s*My request:\\s*","").replace('\n',' ').trim();
        return value.substring(0,Math.min(120,value.length()));
    }
    static final class Row {
        final String key, type, signature;
        final JSONObject data;
        final List<Row> children;
        Row(String key, String type, JSONObject data) {
            this(key,type,data,java.util.Collections.emptyList());
        }
        Row(String key, String type, JSONObject data, List<Row> children) {
            this.key=key; this.type=type; this.data=data;
            this.children=children;
            signature=type+":"+data.toString();
        }
    }

    private static JSONObject copy(JSONObject item) throws Exception {
        JSONObject out=new JSONObject();
        java.util.Iterator<String> keys=item.keys();
        while(keys.hasNext()){String key=keys.next();out.put(key,item.get(key));}
        return out;
    }
    private static boolean present(JSONObject item) {
        if(item==null)return false;
        JSONArray files=item.optJSONArray("files");
        return !item.optString("text").trim().isEmpty() || files!=null&&files.length()>0;
    }
    private static boolean async(JSONObject item) {
        return "async".equals(item.optString("delivery")) || item.optJSONArray("questions")!=null;
    }
    // Each run ends at the next visible prompt, question or reply. Keeping
    // children as rows lets ListView virtualize expanded work on long turns.
    private static void flushWork(List<Row> rows,List<Row> work,boolean fold,long elapsed) throws Exception {
        if(work.isEmpty())return;
        if(fold){
            JSONObject info=new JSONObject();
            if(elapsed>=0)info.put("durationMs",elapsed);
            rows.add(new Row(work.get(0).key+":work","work",info,new ArrayList<>(work)));
        } else rows.addAll(work);
        work.clear();
    }
    static List<Row> visible(List<Row> all,java.util.Set<String> expanded) {
        List<Row> rows=new ArrayList<>();
        for(Row row:all) {
            if("question".equals(row.type))continue;
            rows.add(row);
            if(expanded.contains(row.key))rows.addAll(row.children);
        }
        return rows;
    }
    static boolean persistent(JSONObject thread){
        if(thread==null||MobileState.activeTurnId(thread).isEmpty())return false;
        JSONObject activity=thread.optJSONObject("activity");
        if(activity!=null&&activity.has("persistent"))return activity.optBoolean("persistent");
        return "persistent".equals(thread.optString("reasoningEffort"));
    }
    static String clockLabel(boolean persistent,long ms){
        return (persistent?"处理中  ":"")+elapsed(Math.max(0,ms));
    }
    static String elapsed(long milliseconds) {
        long n=Math.max(0,milliseconds/1000),days=n/86400,hours=n/3600%24,minutes=n/60%60,seconds=n%60;
        return ((days>0?days+"天 ":"")+(hours>0?hours+"小时 ":"")+(minutes>0?minutes+"分钟 ":"")+
                (seconds>0||n==0?seconds+"秒":"")).trim();
    }
    static String workLabel(JSONObject data){
        return data.has("durationMs")?"用时 "+elapsed(data.optLong("durationMs")):"已完成";
    }
    // The gateway identifies each async field by call ID and index, even
    // when two questions have the same title. Older replies only carry text.
    private static final class VisibleQuestion {
        final String id,title;
        VisibleQuestion(JSONObject item,JSONObject field,int index){
            String call=item.optString("id");
            String explicit=field==null?"":field.optString("id");
            id=!explicit.isEmpty()?explicit:call.isEmpty()?"":
                new JSONArray().put("request_user_input_async").put(call).put(index).toString();
            title=(field==null?item.optString("text"):field.optString("title")).trim();
        }
        boolean matches(JSONObject reply){
            String key=reply.optString("questionItemId");
            if(!key.isEmpty()&&!id.isEmpty())return key.equals(id);
            return !title.isEmpty()&&title.equals(reply.optString("question").trim());
        }
    }
    private static String replyToVisibleQuestion(String raw,List<VisibleQuestion> questions){
        String value=raw.trim();
        if(questions.isEmpty()||!value.startsWith("<send_user_message_question_reply>")||
                !value.endsWith("</send_user_message_question_reply>"))return raw;
        try{
            Object parsed=new org.json.JSONTokener(value.substring(34,value.length()-35)).nextValue();
            JSONArray replies=parsed instanceof JSONArray?(JSONArray)parsed:new JSONArray().put(parsed);
            List<VisibleQuestion> remaining=new ArrayList<>(questions);
            StringBuilder result=new StringBuilder();
            for(int i=0;i<replies.length();i++){
                JSONObject part=replies.getJSONObject(i);
                int found=-1;
                for(int j=0;j<remaining.size();j++)if(remaining.get(j).matches(part)){found=j;break;}
                if(found<0)return raw;
                remaining.remove(found);
                String answer=part.getString("answer");if(answer.trim().isEmpty())return raw;
                if(i>0)result.append("\n\n");
                result.append(answer);
            }
            questions.clear();questions.addAll(remaining);
            return result.length()>0?result.toString():raw;
        }catch(Exception ignored){return raw;}
    }
    private static boolean imageRead(JSONObject item){
        return item!=null&&"tool".equals(item.optString("type"))&&"imageView".equals(item.optString("toolType"));
    }
    private static boolean agents(JSONObject item){
        String type=item.optString("toolType");
        return "subAgentActivity".equals(type)||"collabAgentToolCall".equals(type);
    }
    private static boolean sameActivity(JSONObject a,JSONObject b){
        return "tool".equals(b.optString("type"))&&!"imageGeneration".equals(b.optString("toolType"))
            &&agents(a)==agents(b)&&(agents(a)||a.optInt("activityGroup")==b.optInt("activityGroup"));
    }
    // A read contributes to a single gallery per prompt. It neither counts
    // as a command nor splits an otherwise continuous group of actions.
    private static java.util.Map<Integer,JSONArray> galleries(JSONArray timeline){
        java.util.Map<Integer,JSONArray> groups=new java.util.HashMap<>();
        java.util.Set<String> seen=new java.util.HashSet<>();
        JSONArray current=null;
        for(int i=0;i<timeline.length();i++){
            JSONObject item=timeline.optJSONObject(i);if(item==null)continue;
            if("user".equals(item.optString("type"))){current=null;seen.clear();}
            if(!imageRead(item)||!seen.add(item.optString("id","#"+i)))continue;
            if(current==null){current=new JSONArray();groups.put(i,current);}
            JSONArray refs=item.optJSONArray("files");
            JSONObject ref=refs==null?null:refs.optJSONObject(0);
            current.put(ref!=null&&"image".equals(ref.optString("kind"))?ref:JSONObject.NULL);
        }
        return groups;
    }
    private static Row images(String prefix,JSONObject item,JSONArray files) throws Exception{
        return new Row(prefix+item.optString("id")+":gallery","gallery",new JSONObject().put("files",files));
    }
    static boolean canShowImages(JSONArray refs){
        for(int i=0;refs!=null&&i<refs.length();i++){
            JSONObject ref=refs.optJSONObject(i);
            if(ref!=null&&"image".equals(ref.optString("kind"))&&!ref.isNull("id")&&!ref.optString("id").isEmpty())return true;
        }
        return false;
    }
    static String activityTitle(JSONArray items){return new ToolSummary(items).title();}
    static List<Row> build(JSONObject thread) throws Exception {
        List<Row> rows=new ArrayList<>();
        String chat=thread.optString("id");
        JSONArray turns=thread.optJSONArray("turns");
        JSONArray questions=thread.optJSONArray("questions");
        java.util.Set<String> pending=new java.util.HashSet<>();
        if(thread.optBoolean("ready")&&questions!=null)for(int i=0;i<questions.length();i++){
            JSONObject request=questions.optJSONObject(i);
            if(request!=null&&"async".equals(request.optString("kind"))&&request.has("id")
                &&MobileState.activeTurnId(thread).equals(request.optString("turnId")))pending.add(request.optString("id"));
        }
        JSONObject latest=null;
        if(turns!=null)for(int i=0;i<turns.length();i++) {
            JSONObject turn=turns.getJSONObject(i);
            String prefix=chat+":"+turn.optString("id","turn-"+i)+":";
            boolean active=!MobileState.activeTurnId(thread).isEmpty()&&turn.optString("id").equals(MobileState.activeTurnId(thread));
            List<VisibleQuestion> visibleQuestions=new ArrayList<>();
            JSONArray timeline=MobileState.timeline(turn);
            if(active)latest=timeline.optJSONObject(timeline.length()-1);
            java.util.Map<Integer,JSONArray> galleries=galleries(timeline);
            String status=turn.optString("status");
            boolean completed="completed".equals(status);
            int lastReply=-1;
            for(int j=0;j<timeline.length();j++) {
                JSONObject item=timeline.optJSONObject(j);
                if(present(item)&&"message".equals(item.optString("type"))&&!async(item)
                    &&!"commentary".equals(item.optString("phase")))lastReply=j;
            }
            boolean fold=completed&&lastReply>=0;
            List<Row> work=new ArrayList<>();
            for(int j=0;j<timeline.length();j++){
                JSONObject item=timeline.optJSONObject(j);
                if(item==null)continue;
                String type=item.optString("type");
                String key=prefix+item.optString("id","item-"+j);
                if(imageRead(item)){
                    if(galleries.containsKey(j))work.add(images(prefix,item,galleries.get(j)));
                    continue;
                }
                if("tool".equals(type)){
                    if("imageGeneration".equals(item.optString("toolType"))){
                        flushWork(rows,work,fold&&j<=lastReply,-1);
                        rows.add(new Row(key+":result","generated",item));
                        continue;
                    }
                    JSONArray tools=new JSONArray().put(item);
                    Row gallery=null;
                    while(j+1<timeline.length()){
                        JSONObject next=timeline.optJSONObject(j+1);
                        if(next==null)break;
                        if(imageRead(next)){
                            if(agents(item))break;
                            j++;
                            if(galleries.containsKey(j))gallery=images(prefix,next,galleries.get(j));
                        }else if(sameActivity(item,next)){tools.put(next);j++;}
                        else break;
                    }
                    JSONObject data=new JSONObject().put("items",tools);
                    if(active&&new ToolSummary(tools).running())data.put("running",true);
                    work.add(new Row(key+":tools","tools",data));
                    if(gallery!=null)work.add(gallery);
                    continue;
                }
                if(!("user".equals(type)||"message".equals(type))||!present(item))continue;
                if(active&&"message".equals(type)&&pending.contains(item.optString("id")))continue;
                JSONObject display=copy(item);
                boolean message="message".equals(type);
                if(message&&async(item)){
                    JSONArray titles=item.optJSONArray("questions");
                    if(titles==null||titles.length()==0)visibleQuestions.add(new VisibleQuestion(item,null,0));
                    else for(int q=0;q<titles.length();q++){
                        JSONObject question=titles.optJSONObject(q);
                        if(question!=null)visibleQuestions.add(new VisibleQuestion(item,question,q));
                    }
                }else if(!message&&item.has("text")){
                    display.put("text",replyToVisibleQuestion(item.optString("text"),visibleQuestions));
                }
                boolean answer=message&&!async(item)&&("final_answer".equals(item.optString("phase"))||completed&&j==lastReply);
                if(message&&(!completed||!answer))display.remove("files");
                if(message&&"commentary".equals(item.optString("phase"))&&!async(item)){
                    work.add(new Row(key,type,display));continue;
                }
                flushWork(rows,work,fold&&j<=lastReply,j==lastReply?turn.optLong("durationMs",-1):-1);
                if(answer&&completed){
                    display.put("final",true);
                    long end=item.optLong("completedAtMs",turn.optLong("completedAtMs"));
                    if(end<=0&&turn.optLong("startedAtMs")>0&&turn.optLong("durationMs")>0)
                        end=turn.optLong("startedAtMs")+turn.optLong("durationMs");
                    if(j==lastReply&&end>0)display.put("time",end);
                }
                rows.add(new Row(key,type,display));
            }
            flushWork(rows,work,false,0);
            if("interrupted".equals(status)||"cancelled".equals(status)||"failed".equals(status)){
                String label="failed".equals(status)?"处理失败":"你已停止"+(turn.optLong("durationMs")>0?"，已用时 "+elapsed(turn.optLong("durationMs")):"");
                switch(turn.optString("failureReason")){
                    case "quota":label="已达到用量上限";break;
                    case "rateLimit":label="请求过于频繁";break;
                    case "contextLimit":label="已达到上下文长度上限";break;
                }
                rows.add(new Row(prefix+"outcome","outcome",new JSONObject().put("label",label)));
            }
        }
        if(rows.isEmpty()&&pending.isEmpty()&&MobileState.activeTurnId(thread).isEmpty())rows.add(new Row(chat+":welcome","welcome",new JSONObject().put("historyReady",thread.optBoolean("historyReady"))));
        JSONArray confirmed=thread.optJSONArray("confirmedMessages");if(confirmed!=null)for(int i=0;i<confirmed.length();i++){JSONObject item=confirmed.getJSONObject(i);rows.removeIf(row->row.type.equals("welcome"));rows.add(new Row(chat+":sent:"+item.optString("id"),"user",item));}
        JSONObject activity=thread.optJSONObject("activity");
        JSONArray approvals=thread.optJSONArray("approvals");
        JSONArray attention=thread.optJSONArray("attentionRequests");
        if(!MobileState.activeTurnId(thread).isEmpty()){
            boolean notice=false;
            if(thread.optBoolean("ready")&&attention!=null)for(int i=0;i<attention.length();i++){
                JSONObject request=attention.optJSONObject(i);
                if(request==null||!MobileState.activeTurnId(thread).equals(request.optString("turnId")))continue;
                rows.add(new Row(chat+":attention:"+request.optString("id",String.valueOf(i)),"attention",request));
                notice=true;
            }
            JSONObject live=activity==null?new JSONObject():copy(activity);
            MobileState.QuestionState state=MobileState.questionState(thread);
            boolean waiting=state!=MobileState.QuestionState.NONE;
            boolean blocked=notice||approvals!=null&&approvals.length()>0;
            boolean answer=latest!=null&&"message".equals(latest.optString("type"))&&!async(latest)
                &&!"commentary".equals(latest.optString("phase"));
            boolean tool=latest!=null&&"tool".equals(latest.optString("type"))&&"inProgress".equals(latest.optString("status"));
            if(waiting){
                live.remove("summary");live.put("label",state.activity);
            }
            if(waiting||!blocked&&!answer&&!tool){
                String name=live.optString("label").replaceFirst("…$","");
                if(name.isEmpty()||name.equals("正在执行工具"))name="正在思考";
                live.put("label",name);
                rows.add(new Row(chat+":activity","activity",live));
            }
        }
        if(thread.optBoolean("ready")&&!MobileState.activeTurnId(thread).isEmpty()&&questions!=null)for(int i=0;i<questions.length();i++)rows.add(new Row(chat+":question:"+questions.getJSONObject(i).optString("id"),"question",questions.getJSONObject(i)));
        if(approvals!=null)for(int i=0;i<approvals.length();i++)rows.add(new Row(chat+":approval:"+approvals.getJSONObject(i).optString("id",String.valueOf(i)),"approval",approvals.getJSONObject(i)));
        return rows;
    }
}
