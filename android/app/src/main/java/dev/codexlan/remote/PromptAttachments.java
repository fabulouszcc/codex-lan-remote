package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashSet;
import java.util.Set;

/** Separate sent photos from file cards without changing cached messages. */
final class PromptAttachments {
    final JSONArray photos=new JSONArray();
    final JSONArray files=new JSONArray();

    PromptAttachments(JSONArray refs){
        Set<String> seen=new HashSet<>();
        for(int i=0;refs!=null&&i<refs.length();i++){
            JSONObject ref=refs.optJSONObject(i);
            if(ref==null)continue;
            String id=ref.isNull("id")?"":ref.optString("id");
            if(!id.isEmpty()&&!seen.add(id))continue;
            if(!id.isEmpty()&&"image".equals(ref.optString("kind")))photos.put(ref);
            else files.put(ref);
        }
    }

    // Keep ChatRows' placeholder in navigation, and preserve any literal
    // caption the user typed, including the single word “附件”.
    String caption(String raw,String content){
        if(photos.length()==0)return content;
        if(raw.trim().isEmpty())return "";
        String text=ChatRows.stripAmbient(raw).trim();
        if(text.startsWith("# Files mentioned by the user:")||text.startsWith("# Files pasted by the user:")){
            int request=text.indexOf("## My request:");
            if(request<0)return "";
            text=text.substring(request+"## My request:".length()).trim();
        }
        if(text.startsWith("<image "))text=text.replaceAll("<image\\s+[^>]*>\\s*(?:</image>)?","").trim();
        return text.isEmpty()?"":content;
    }
}
