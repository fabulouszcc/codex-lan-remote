package dev.codexlan.remote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Per-computer, per-chat attachment and skill drafts. No uploads on selection. */
final class ComposerTools {
    static final int REQUEST=211;
    private final Activity activity;
    private final ExecutorService worker;
    private final Runnable changed;
    private final Consumer<String> command;
    private final UiPalette palette;
    private final Map<String,ComposerDraft> drafts=new HashMap<>();
    private final Map<String,String> progress=new HashMap<>();
    private final Set<String> reading=new HashSet<>();
    private LinearLayout chips,options;
    private ScrollView choices;
    private HorizontalScrollView strip;
    private String key="",picker="",query="",loaded="",failed="";
    private boolean busy,onlySkills;
    private RemoteApi loading;
    private JSONObject thread;
    private final List<ComposerDraft.Skill> skills=new ArrayList<>();

    ComposerTools(Activity activity,ExecutorService worker,Runnable changed,Consumer<String> command){
        this.activity=activity;this.worker=worker;this.changed=changed;this.command=command;
        palette=UiPalette.of(activity);
    }
    private int dp(int v){return Math.round(activity.getResources().getDisplayMetrics().density*v);}
    private void toast(String msg){Toast.makeText(activity,msg,Toast.LENGTH_LONG).show();}
    private TextView label(String value,int color){
        TextView t=new TextView(activity);t.setText(value);t.setTextSize(14);t.setTextColor(color);t.setTypeface(TranscriptFont.body());
        t.setSingleLine(true);t.setEllipsize(android.text.TextUtils.TruncateAt.END);t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(10),0,dp(8),0);t.setMinHeight(dp(42));return t;
    }
    void attach(LinearLayout dock){
        strip=new HorizontalScrollView(activity);chips=new LinearLayout(activity);
        strip.addView(chips);strip.setVisibility(View.GONE);dock.addView(strip,new LinearLayout.LayoutParams(-1,-2));
        choices=new ScrollView(activity);options=new LinearLayout(activity);options.setOrientation(LinearLayout.VERTICAL);
        choices.addView(options);choices.setVisibility(View.GONE);dock.addView(choices,new LinearLayout.LayoutParams(-1,-2));
        query="";key="";
    }
    private ComposerDraft draft(String k){return drafts.computeIfAbsent(k,v->new ComposerDraft());}
    boolean has(String k){return drafts.containsKey(k)&&!drafts.get(k).empty();}
    boolean reading(String k){return reading.contains(k);}
    ComposerDraft snapshot(String k){return draft(k).snapshot();}
    void accepted(String k,ComposerDraft sent){
        if(sent!=null)draft(k).accepted(sent);
        if(k.equals(key))renderChips();
    }
    void save(Bundle state){
        state.putString("pickerChat",picker);
        Bundle rows=new Bundle();
        for(Map.Entry<String,ComposerDraft> e:drafts.entrySet())if(!e.getValue().empty())try{
            rows.putString(e.getKey(),e.getValue().json().toString());
        }catch(Exception ignored){}
        state.putBundle("composerExtras",rows);
    }
    void restore(Bundle state){
        picker=state.getString("pickerChat","");
        Bundle rows=state.getBundle("composerExtras");
        if(rows!=null)for(String k:rows.keySet())try{drafts.put(k,ComposerDraft.restore(new JSONObject(rows.getString(k))));}
        catch(Exception ignored){}
    }
    void pick(String chat,boolean images){
        if(chat.isEmpty()||busy||reading(chat)){toast("请稍后再选择文件");return;}
        picker=chat;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(images?"image/*":"*/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{activity.startActivityForResult(intent,REQUEST);}
        catch(Exception e){picker="";toast("无法打开系统文件选择器");}
    }
    private ComposerDraft.File inspect(Uri uri)throws Exception{
        if(uri==null||!"content".equals(uri.getScheme())||uri.getAuthority()==null||
                uri.getAuthority().equals(activity.getPackageName()+".previews"))throw new Exception("请选择系统文件选择器中的文件");
        String name=null;long size=-1;
        try(android.database.Cursor cursor=activity.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst()){
                int n=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=cursor.getColumnIndex(OpenableColumns.SIZE);
                if(n>=0)name=cursor.getString(n);
                if(s>=0&&!cursor.isNull(s))size=cursor.getLong(s);
            }
        }catch(Exception e){throw new Exception("无法读取文件信息，请重新选择");}
        return new ComposerDraft.File(uri.toString(),name,size);
    }
    void result(String computer,Intent data){
        String k=picker;picker="";
        if(data==null||!k.startsWith(computer+":"))return;
        android.content.ClipData clip=data.getClipData();
        int count=clip==null?1:clip.getItemCount();
        if(count>ComposerDraft.LIMIT){toast("每次最多选择 8 个文件");return;}
        reading.add(k);changed.run();
        worker.execute(()->{
            List<ComposerDraft.File> selected=new ArrayList<>();
            try{
                for(int i=0;i<count;i++)selected.add(inspect(clip==null?data.getData():clip.getItemAt(i).getUri()));
                activity.runOnUiThread(()->{
                    if(activity.isDestroyed())return;
                    try{draft(k).add(selected);if(k.equals(key))renderChips();}
                    catch(Exception e){toast(e.getMessage());}
                });
            }catch(Exception e){activity.runOnUiThread(()->toast(e.getMessage()));}
            finally{activity.runOnUiThread(()->{reading.remove(k);if(!activity.isDestroyed())changed.run();});}
        });
    }

    private void chip(String value,String icon,Runnable remove){
        TextView t=label(value,palette.foreground);t.setMaxWidth(dp(214));t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        UiIcon left=new UiIcon(icon,palette.accent),right=new UiIcon("close",palette.muted);
        left.setBounds(0,0,dp(17),dp(17));right.setBounds(0,0,dp(15),dp(15));
        t.setCompoundDrawables(left,null,right,null);t.setCompoundDrawablePadding(dp(7));
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(palette.dark?0xff242424:0xfff2f3f4);bg.setCornerRadius(dp(12));t.setBackground(bg);
        t.setContentDescription("移除 "+value);
        t.setOnClickListener(v->{if(!busy){remove.run();renderChips();changed.run();}});
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,dp(42));p.leftMargin=dp(5);chips.addView(t,p);
    }
    private void renderChips(){
        if(chips==null)return;
        chips.removeAllViews();ComposerDraft draft=drafts.get(key);
        strip.setVisibility(draft==null||draft.empty()?View.GONE:View.VISIBLE);
        if(draft==null)return;
        if(draft.skill!=null)chip("/"+draft.skill.name,"terminal",()->draft.skill=null);
        for(ComposerDraft.File f:draft.files)chip(f.name,f.name.matches("(?i).*\\.(png|jpe?g|webp|gif|bmp)")?"image":"file",()->draft.files.remove(f));
    }
    void bind(RemoteApi client,String chat,JSONObject current,String text,boolean sending){
        if(chips==null||client==null)return;
        String next=client.fingerprint+":"+chat;
        boolean switched=!next.equals(key);
        if(switched){
            key=next;onlySkills=false;resetSkills();renderChips();
        }
        boolean update=switched||busy!=sending||!query.equals(text)||can("skills")!=cap(current,"skills")||can("compact")!=cap(current,"compact");
        thread=current;busy=sending;query=text;
        if(update){
            if(!SlashCommands.suggesting(query))onlySkills=false;
            if(query.isEmpty())resetSkills();
            if(!sending&&SlashCommands.suggesting(query)&&can("skills")&&!key.equals(loaded)&&loading==null)load(client,chat);
            renderOptions();
        }
    }
    private boolean can(String feature){return cap(thread,feature);}
    private static boolean cap(JSONObject thread,String feature){
        return thread!=null&&thread.optBoolean("ready")&&thread.optJSONObject("capabilities")!=null&&
            Boolean.TRUE.equals(thread.optJSONObject("capabilities").opt(feature));
    }
    void resetSkills(){
        if(loading!=null)loading.cancel();loading=null;loaded="";failed="";skills.clear();
    }
    private void load(RemoteApi client,String chat){
        String target=key;
        RemoteApi channel=client.readChannel();loading=channel;
        worker.execute(()->{
            List<ComposerDraft.Skill> result=new ArrayList<>();
            boolean ok=false;
            try{
                JSONObject reply=channel.call("GET","/v1/commands?threadId="+java.net.URLEncoder.encode(chat,"UTF-8"),null,null);
                JSONArray list=reply.getJSONArray("skills");
                for(int i=0;i<list.length();i++)result.add(new ComposerDraft.Skill(list.getJSONObject(i)));
                ok=true;
            }catch(Exception ignored){}finally{channel.cancel();}
            boolean success=ok;
            activity.runOnUiThread(()->{
                if(channel!=loading||activity.isDestroyed()||!key.equals(target))return;
                loading=null;loaded=target;
                if(success)skills.addAll(result);else failed="未能读取技能，请重新输入 / 重试";
                renderOptions();
            });
        });
    }
    void skillsOnly(){onlySkills=true;renderOptions();}
    private void renderOptions(){
        options.removeAllViews();choices.setVisibility(View.GONE);
        if(busy||!SlashCommands.suggesting(query))return;
        String target=key;
        if(!onlySkills)for(Map.Entry<String,String> action:SlashCommands.LOCAL.entrySet()){
            String name=action.getKey();
            if(!SlashCommands.matches(query,name)||"compact".equals(name)&&!can("compact"))continue;
            TextView row=label("/"+name+"   "+action.getValue(),palette.foreground);
            row.setOnClickListener(v->{if(target.equals(key)&&!busy)command.accept(name);});options.addView(row);
        }
        for(ComposerDraft.Skill skill:skills){
            if(!can("skills")||!SlashCommands.matches(query,skill.name))continue;
            TextView row=label("/"+skill.name+"   "+skill.description,palette.accent);
            row.setOnClickListener(v->{
                if(!target.equals(key)||busy)return;
                draft(target).skill=skill;renderChips();command.accept("");
            });options.addView(row);
        }
        if(loading!=null)options.addView(label("正在读取电脑技能…",palette.muted));
        else if(!failed.isEmpty())options.addView(label(failed,palette.muted));
        else if(options.getChildCount()==0&&onlySkills)options.addView(label(can("skills")?"未找到匹配的技能":"当前连接未提供技能",palette.muted));
        if(options.getChildCount()==0)return;
        choices.setVisibility(View.VISIBLE);
        choices.getLayoutParams().height=Math.min(dp(42)*Math.min(options.getChildCount(),5),activity.getResources().getDisplayMetrics().heightPixels/5);
        choices.requestLayout();choices.scrollTo(0,0);
    }
    String hint(String k){
        if(reading(k))return "正在读取附件…";
        return progress.getOrDefault(k,"");
    }
    void progress(String k,String value){
        if(value.isEmpty())progress.remove(k);else progress.put(k,value);
        if(k.equals(key)&&!activity.isDestroyed())changed.run();
    }
    void clearProgress(){progress.clear();}
    void upload(String k,RemoteApi api,String chat,JSONObject payload,ComposerDraft snapshot,java.util.function.BooleanSupplier current)throws Exception{
        if(snapshot.skill!=null)payload.put("skillId",snapshot.skill.id);
        if(snapshot.files.isEmpty())return;
        JSONArray ids=new JSONArray();
        long remaining=ComposerDraft.TOTAL_BYTES;
        try{
            for(ComposerDraft.File file:snapshot.files){
                if(!current.getAsBoolean())throw new InterruptedException();
                String label="正在上传 "+(ids.length()+1)+"/"+snapshot.files.size()+" · ";
                activity.runOnUiThread(()->{if(current.getAsBoolean())progress(k,label+file.name);});
                long[] sent={0},last={0};
                try(InputStream in=activity.getContentResolver().openInputStream(Uri.parse(file.uri))){
                    if(in==null)throw new java.io.IOException();
                    String id=api.upload(chat,file,in,remaining,count->{
                        sent[0]=count;
                        long now=android.os.SystemClock.uptimeMillis();
                        if(now-last[0]<160)return;
                        last[0]=now;
                        String detail=file.size>0?count*100/file.size+"%":count/1024+" KB";
                        activity.runOnUiThread(()->{if(current.getAsBoolean())progress(k,label+detail);});
                    });
                    ids.put(id);
                    remaining-=sent[0];
                }catch(SecurityException|java.io.FileNotFoundException e){
                    throw new Exception("原文件不可用，请移除后重新选择");
                }
            }
            if(!current.getAsBoolean())throw new InterruptedException();
            payload.put("attachmentIds",ids);
            activity.runOnUiThread(()->{if(current.getAsBoolean())progress(k,"附件已上传，正在提交…");});
        }catch(Exception e){
            // No command has been submitted yet. Never remove a file on an ambiguous send.
            for(int i=0;i<ids.length();i++)api.dropUpload(chat,ids.optString(i));
            throw e;
        }
    }
}
