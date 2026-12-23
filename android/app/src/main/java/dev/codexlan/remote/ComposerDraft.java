package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/** A snapshot of the user's choices. File contents are opened only on Send. */
final class ComposerDraft {
    static final int LIMIT=8;
    static final long ITEM_BYTES=32L*1024*1024, TOTAL_BYTES=64L*1024*1024;
    private static final Pattern RESERVED=Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])([.].*)?");
    static final class File {
        final String uri,name;
        final long size;
        File(String uri,String name,long size) throws Exception {
            if(uri==null||!uri.startsWith("content://")||uri.length()>4096)throw new Exception("请从系统文件选择器选择文件");
            name=name==null?"":Normalizer.normalize(name,Normalizer.Form.NFC);
            String lower=name.toLowerCase(Locale.ROOT);
            if(name.isEmpty()||name.getBytes(StandardCharsets.UTF_8).length>200||!name.equals(name.trim())||name.endsWith(".")||
                name.matches("(?s).*%[0-9a-fA-F]{2}.*")||name.contains("\u2028")||name.contains("\u2029")||
                name.matches("(?s).*[\\\\/:*?\\\"<>|\\p{Cntrl}\\p{Cf}].*")||RESERVED.matcher(name).matches()||
                lower.equals(".env")||lower.startsWith(".env.")||lower.matches(".*[.](pem|key|keystore|pfx|p12|exe|local[.](json|toml))"))
                throw new Exception("文件名或类型不支持，请更换文件");
            if(size==0||size>ITEM_BYTES||size< -1)throw new Exception("请选择非空且不超过 32 MB 的文件");
            this.uri=uri;this.name=name;this.size=size;
        }
    }
    static final class Skill {
        final String id,name,description;
        Skill(JSONObject row) throws Exception {
            id=row.getString("id");name=row.getString("name");description=row.optString("description").trim();
            if(id.isEmpty()||id.length()>512||name.isEmpty()||name.length()>128||name.matches("(?s).*[\\p{Cntrl}\\p{Cf}].*"))
                throw new Exception("技能信息无效，请刷新");
        }
    }

    final List<File> files=new ArrayList<>();
    Skill skill;
    boolean empty(){return files.isEmpty()&&skill==null;}
    ComposerDraft snapshot(){
        ComposerDraft draft=new ComposerDraft();
        draft.files.addAll(files);draft.skill=skill;
        return draft;
    }
    void add(List<File> items) throws Exception {
        List<File> next=new ArrayList<>(files);
        for(File item:items)if(next.stream().noneMatch(existing->existing.uri.equals(item.uri)))next.add(item);
        if(next.size()>LIMIT)throw new Exception("一条消息最多附加 8 个文件");
        long bytes=0;
        for(File file:next)bytes+=Math.max(0,file.size);
        if(bytes>TOTAL_BYTES)throw new Exception("附件总大小不能超过 64 MB");
        files.clear();files.addAll(next);
    }
    void accepted(ComposerDraft sent){
        files.removeAll(sent.files);
        if(skill==sent.skill)skill=null;
    }
    String blocked(JSONObject thread,String operation){
        JSONObject caps=thread==null?null:thread.optJSONObject("capabilities");
        if(!files.isEmpty()&&(caps==null||!caps.optBoolean("attachments")))return "当前连接不支持附件，请同步或更新电脑插件";
        if(skill!=null&&(caps==null||!caps.optBoolean("skills")))return "当前连接不支持技能，请同步或更新电脑插件";
        if("queue".equals(operation)){
            if(skill!=null&&!caps.optBoolean("queueSkills"))return "技能暂不支持排队，请改为插话或等当前任务结束";
            if(!files.isEmpty()&&!caps.optBoolean("queueAttachments"))return "附件暂不支持排队，请改为插话或等当前任务结束";
        }
        return "";
    }
    JSONObject json() throws Exception {
        JSONArray rows=new JSONArray();
        for(File f:files)rows.put(new JSONObject().put("uri",f.uri).put("name",f.name).put("size",f.size));
        JSONObject value=new JSONObject().put("files",rows);
        if(skill!=null)value.put("skill",new JSONObject().put("id",skill.id).put("name",skill.name));
        return value;
    }
    static ComposerDraft restore(JSONObject json) throws Exception {
        ComposerDraft draft=new ComposerDraft();
        JSONArray rows=json.getJSONArray("files");
        List<File> items=new ArrayList<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            items.add(new File(row.getString("uri"),row.getString("name"),row.getLong("size")));
        }
        draft.add(items);
        if(json.has("skill"))draft.skill=new Skill(json.getJSONObject("skill"));
        return draft;
    }

    static long stream(InputStream source,OutputStream output,long expected,long budget,LongConsumer progress)throws Exception {
        byte[] buffer=new byte[32*1024];
        long total=0;
        for(int n;(n=source.read(buffer))!=-1;){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            total+=n;
            if(total>ITEM_BYTES||total>budget)throw new Exception("附件过大，单个上限 32 MB，合计上限 64 MB");
            if(expected>=0&&total>expected)throw new Exception("文件已变化，请重新选择");
            output.write(buffer,0,n);progress.accept(total);
        }
        if(total==0||expected>=0&&total!=expected)throw new Exception("文件为空或读取不完整，请重新选择");
        return total;
    }
}
