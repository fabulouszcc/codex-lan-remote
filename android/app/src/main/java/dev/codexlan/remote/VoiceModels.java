package dev.codexlan.remote;
import android.app.*;
import android.view.*;
import android.widget.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Explicit first-use consent; verified, atomic installation in app-private storage. */
final class VoiceModels {
    static final String URL="https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip";
    static final String SHA="3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba";
    static final long SIZE=43898754;
    private final Activity activity;private final ExecutorService worker=Executors.newSingleThreadExecutor();private final Handler ui=new Handler(Looper.getMainLooper());
    private volatile HttpURLConnection connection;
    private volatile int generation;
    private Dialog dialog;
    VoiceModels(Activity activity){this.activity=activity;}
    static File directory(android.content.Context context){return new File(new File(context.getFilesDir(),"voice"),VoiceModelArchive.NAME);}
    static boolean ready(android.content.Context context){try{File model=directory(context);VoiceModelArchive.validate(model);try(InputStream in=new FileInputStream(new File(model,"ready.sha256"))){return SHA.equals(new String(DocumentContent.bounded(in,128),StandardCharsets.UTF_8));}}catch(Exception e){return false;}}
    private int dp(int value){return Math.round(value*activity.getResources().getDisplayMetrics().density);}
    private boolean visible(int epoch){
        return generation==epoch && dialog!=null && dialog.isShowing()
            && !activity.isDestroyed() && !activity.isFinishing();
    }
    void open(Runnable after){
        if(activity.isDestroyed()||activity.isFinishing()||dialog!=null&&dialog.isShowing())return;
        int epoch=++generation;
        UiPalette palette=UiPalette.of(activity);
        AppSheet sheet=new AppSheet(activity,"离线语音模型","mic").onDismiss(()->{
            if(generation==epoch){cancel();dialog=null;}
        });
        if(ready(activity)){
            dialog=sheet.message("中文识别模型已就绪。点聊天输入框旁的麦克风即可使用，语音只在本机处理。")
                .cancel("完成").show();
            return;
        }
        LinearLayout body=new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView status=new TextView(activity);
        status.setTypeface(TranscriptFont.body());
        status.setTextSize(14);status.setTextColor(palette.muted);
        status.setPadding(0,dp(4),0,dp(6));status.setLineSpacing(dp(2),1f);
        status.setText("下载约 42 MB，使用移动网络会消耗流量。");
        body.addView(status);
        ProgressBar bar=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);bar.setVisibility(View.GONE);
        android.content.res.ColorStateList accent=android.content.res.ColorStateList.valueOf(palette.accent);
        bar.setProgressTintList(accent);bar.setIndeterminateTintList(accent);
        body.addView(bar,new LinearLayout.LayoutParams(-1,dp(12)));
        dialog=sheet.message("下载 Vosk 中文模型后即可离线听写。录音只在本机处理。")
            .content(body)
            .validate(after==null?"下载模型":"下载并使用",()->{
                if(!visible(epoch))return false;
                sheet.setPrimaryState("正在下载…",false).setCancelText("取消下载");
                bar.setVisibility(View.VISIBLE);bar.setIndeterminate(false);bar.setProgress(0);
                status.setText("正在连接模型下载站…");
                worker.execute(()->{
                    try{
                        download(epoch,value->ui.post(()->{
                            if(!visible(epoch))return;
                            bar.setIndeterminate(value<0);
                            if(value<0){
                                sheet.setPrimaryState("正在准备…",false);
                                status.setText("下载完成，正在校验并解压模型。");
                            }else{
                                bar.setProgress(value);
                                status.setText("已下载 "+value+"% · 共约 42 MB");
                            }
                        }));
                        ui.post(()->{
                            if(!visible(epoch))return;
                            sheet.dismiss();
                            if(after!=null)after.run();
                            else Toast.makeText(activity,"离线语音模型已就绪",Toast.LENGTH_SHORT).show();
                        });
                    }catch(Exception error){
                        ui.post(()->{
                            if(!visible(epoch))return;
                            bar.setIndeterminate(false);bar.setVisibility(View.GONE);
                            status.setText("存储不足".equals(error.getMessage())?"可用空间不足，请至少留出 240 MB。":"下载未完成，请检查网络和可用空间后重试。");
                            sheet.setPrimaryState("重新下载",true).setCancelText("暂不下载");
                        });
                    }
                });
                return false;
            }).cancel("暂不下载").show();
    }
    private void cancel(){
        generation++;
        HttpURLConnection active=connection;
        if(active!=null)active.disconnect();
    }
    private interface Progress{void update(int value);}
    private void download(int epoch,Progress progress)throws Exception{
        if(epoch!=generation)return;
        File root=new File(activity.getFilesDir(),"voice");if(!root.isDirectory()&&!root.mkdirs())throw new IOException("存储不可用");if(root.getUsableSpace()<240L*1024*1024)throw new IOException("存储不足");
        File archive=new File(root,"download-"+UUID.randomUUID()+".zip"),staging=new File(root,"install-"+UUID.randomUUID());
        try{HttpURLConnection http=(HttpURLConnection)new java.net.URL(URL).openConnection();connection=http;if(epoch!=generation)throw new IOException("下载取消");http.setConnectTimeout(15000);http.setReadTimeout(30000);http.setInstanceFollowRedirects(false);http.setRequestProperty("Accept-Encoding","identity");if(http.getResponseCode()!=200)throw new IOException("模型下载失败");MessageDigest digest=MessageDigest.getInstance("SHA-256");long size=0;int previous=-1;
            try(InputStream in=http.getInputStream();OutputStream out=new FileOutputStream(archive)){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1){if(epoch!=generation)throw new IOException("下载取消");size+=n;if(size>SIZE)throw new IOException("模型大小不匹配");digest.update(buffer,0,n);out.write(buffer,0,n);int value=(int)(size*100/SIZE);if(value!=previous){previous=value;progress.update(value);}}}
            StringBuilder hash=new StringBuilder();for(byte b:digest.digest())hash.append(String.format(Locale.ROOT,"%02x",b&255));if(size!=SIZE||!SHA.equals(hash.toString()))throw new IOException("模型校验失败");if(epoch!=generation)throw new IOException("下载取消");progress.update(-1);
            if(!staging.mkdirs())throw new IOException("无法准备模型");VoiceModelArchive.extract(archive,staging);if(epoch!=generation)throw new IOException("下载取消");File model=new File(staging,VoiceModelArchive.NAME);try(OutputStream out=new FileOutputStream(new File(model,"ready.sha256"))){out.write(SHA.getBytes(StandardCharsets.UTF_8));}
            File target=directory(activity);if(!ready(activity)){remove(target,root);if(!model.renameTo(target))throw new IOException("模型安装失败");}
        }finally{if(connection!=null)connection.disconnect();connection=null;remove(archive,root);remove(staging,root);}
    }
    private static void remove(File file,File root)throws IOException{if(!file.exists())return;if(!file.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator))throw new IOException("无效模型路径");if(file.isDirectory()){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child,root);}if(!file.delete())throw new IOException("无法清理模型临时文件");}
    void close(){cancel();if(dialog!=null)dialog.dismiss();dialog=null;worker.shutdownNow();}
}
