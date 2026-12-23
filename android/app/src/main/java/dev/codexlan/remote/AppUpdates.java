package dev.codexlan.remote;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.concurrent.*;

/** Update checks and system-managed downloads never share the chat worker. */
final class AppUpdates {
    private final Activity activity;
    private final java.util.function.Supplier<RemoteApi> connection;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final java.util.Set<String> prompted=new java.util.HashSet<>();
    private final SharedPreferences preferences;
    private JSONObject available;
    private String desktop="",computer="";
    private boolean checking,manualWanted,closed,started,skipResume;
    private TextView status,versions;
    private Dialog prompt,settings,permissionPrompt;
    private AppSheet settingsSheet;
    private boolean permissionPending,permissionPageOpen;
    private ProgressBar progress;
    private final Runnable startup=()->{if(!offerInstallPermission())check(false);};
    AppUpdates(Activity activity,java.util.function.Supplier<RemoteApi> connection){this.activity=activity;this.connection=connection;preferences=activity.getSharedPreferences("updates",Context.MODE_PRIVATE);try{available=new JSONObject(preferences.getString("release","{}"));}catch(Exception ignored){}}
    private String installed(){try{return activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName;}catch(Exception e){return "";}}
    private void ui(Runnable action){activity.runOnUiThread(()->{if(!closed&&!activity.isDestroyed())action.run();});}
    private void toast(String value){Toast.makeText(activity,value,Toast.LENGTH_LONG).show();}
    void launch(){if(prompt!=null&&prompt.isShowing())return;prompted.clear();handler.removeCallbacks(startup);handler.postDelayed(startup,2200);}
    void resume(){if(!started){started=true;return;}if(skipResume){skipResume=false;return;}launch();}
    void external(){skipResume=true;}
    void navigationFailed(){skipResume=false;}
    void desktop(String value,String fingerprint){if(!computer.equals(fingerprint)){computer=fingerprint;desktop="";refreshVersions();}if(UpdatePolicy.numbers(value)==null)return;boolean changed=!value.equals(desktop);desktop=value;if(changed){refreshVersions();maybePrompt(false);}}
    private String computerKey(){RemoteApi api=connection.get();return api==null?"":api.fingerprint;}
    private void refreshVersions(){if(versions!=null)versions.setText(desktop.isEmpty()||!computer.equals(computerKey())?"连接电脑后确认":desktop);}
    private TextView text(String value,int size){TextView view=new TextView(activity);view.setText(value);view.setTextSize(size);view.setTypeface(TranscriptFont.body());view.setIncludeFontPadding(false);view.setTextColor(UiPalette.of(activity).foreground);view.setPadding(0,dp(6),0,dp(6));return view;}
    private int dp(int n){return Math.round(n*activity.getResources().getDisplayMetrics().density);}
    private LinearLayout column(){LinearLayout view=new LinearLayout(activity);view.setOrientation(LinearLayout.VERTICAL);return view;}
    private android.graphics.drawable.GradientDrawable rounded(int color,int radius){android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;}
    private LinearLayout card(){
        LinearLayout view=column();
        view.setPadding(dp(14),dp(6),dp(14),dp(6));
        view.setBackground(rounded(UiPalette.of(activity).dark?0xff303030:0xfff4f4f5,16));
        return view;
    }
    private TextView versionRow(LinearLayout card,String title,String value,String symbol){
        UiPalette palette=UiPalette.of(activity);
        LinearLayout row=new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon=new ImageView(activity);
        icon.setImageDrawable(new UiIcon(symbol,palette.muted));
        row.addView(icon,new LinearLayout.LayoutParams(dp(20),dp(20)));
        TextView label=text(title,14);
        label.setPadding(dp(10),dp(10),dp(8),dp(10));
        row.addView(label,new LinearLayout.LayoutParams(-2,-2));
        TextView version=text(value,13);
        version.setTextColor(palette.muted);
        version.setGravity(Gravity.END);
        row.addView(version,new LinearLayout.LayoutParams(0,-2,1));
        card.addView(row);
        return version;
    }
    private void checkingUi(boolean busy){
        if(settingsSheet!=null)settingsSheet.setPrimaryState(busy?"正在检查…":"重新检查",!busy);
        if(progress!=null)progress.setVisibility(busy?View.VISIBLE:View.GONE);
    }
    void open(){
        if(closed||activity.isFinishing()||settings!=null&&settings.isShowing())return;
        UiPalette palette=UiPalette.of(activity);
        LinearLayout current=card();
        versionRow(current,"手机 App",installed(),"phone");
        versions=versionRow(current,"电脑插件","","desktop");
        refreshVersions();
        LinearLayout state=new LinearLayout(activity);
        state.setGravity(Gravity.CENTER_VERTICAL);
        status=text("",13);
        status.setTextColor(palette.muted);
        status.setLineSpacing(dp(2),1.1f);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        state.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        progress=new ProgressBar(activity);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(palette.accent));
        state.addView(progress,new LinearLayout.LayoutParams(dp(18),dp(18)));
        current.addView(state);
        AppSheet sheet=new AppSheet(activity,"检查更新","refresh")
            .content(current)
            .row("shield","安装权限",installPermissionLabel(),this::requestInstallPermission)
            .row("download","下载管理",downloadStatus(),this::downloads)
            .row("external","版本说明","在 GitHub 查看发布记录",()->browse(UpdatePolicy.PAGE));
        if(preferences.contains("ignoredAndroid")||preferences.contains("ignoredDesktop")){
            sheet.row("reset","恢复更新提醒","重新提醒已忽略的版本",()->{
                preferences.edit().remove("ignoredAndroid").remove("ignoredDesktop").apply();
                prompted.clear();
                toast("已恢复更新提醒");
            });
        }
        settingsSheet=sheet;
        settings=sheet.message("主版本和次版本更新会自动提醒。手动检查也会显示补丁版本。")
            .validate("检查更新",()->{check(true);return false;})
            .onDismiss(()->{
                if(settingsSheet!=sheet)return;
                settings=null;settingsSheet=null;status=null;versions=null;progress=null;
            }).show();
        check(true);
    }
    void check(boolean manual){
        if(closed||!manual&&settings!=null&&settings.isShowing())return;
        manualWanted|=manual;
        checkingUi(true);
        if(status!=null)status.setText("正在检查已发布版本…");
        if(checking)return;
        checking=true;
        String current=installed();RemoteApi api=connection.get();
        worker.execute(()->{
            JSONObject result=null;String remoteDesktop="",failure=null;
            if(api!=null){RemoteApi channel=api.readChannel();try{remoteDesktop=channel.call("GET","/v1/info",null,null,3000,5000).optString("desktopVersion");}catch(Exception ignored){}finally{channel.cancel();}}
            try{long age=System.currentTimeMillis()-preferences.getLong("checkedAt",0);if(!manual&&available!=null&&available.has("tag")&&(current.contains("-")||!available.optString("tag").contains("-"))&&age>=0&&age<6*60*60*1000)result=available;else{result=GitHubUpdates.fetch(current);if(result==null||!result.has("tag")||!result.has("android")&&!result.has("desktop"))throw new Exception("发布页尚无可下载安装包");preferences.edit().putString("release",result.toString()).putLong("checkedAt",System.currentTimeMillis()).apply();}}catch(Exception error){failure=error.getMessage()==null?"暂时无法连接发布页":error.getMessage();}
            JSONObject release=result;String version=remoteDesktop,error=failure;
            ui(()->{
                checking=false;checkingUi(false);
                boolean wanted=manualWanted;
                manualWanted=false;
                if(api==connection.get()&&UpdatePolicy.numbers(version)!=null){
                    computer=computerKey();desktop=version;refreshVersions();
                }
                if(error!=null){
                    if(status!=null)status.setText("检查失败，稍后重试或查看版本说明。\n"+error);
                    return;
                }
                available=release;
                if(status!=null)status.setText("最新发布版本  "+release.optString("tag"));
                maybePrompt(wanted);
            });
        });
    }
    void focus(){if(permissionPending&&offerInstallPermission())return;maybePrompt(false);}
    private void maybePrompt(boolean manual){
        if(closed||checking||activity.isFinishing()||permissionPageOpen||available==null||!available.has("tag")
            ||permissionPrompt!=null&&permissionPrompt.isShowing()||prompt!=null&&prompt.isShowing())return;
        if(manual){
            // A delayed check must not open a sheet over another screen.
            if(settings==null||!settings.isShowing()||!settings.getWindow().getDecorView().hasWindowFocus())return;
        }else if(settings!=null&&settings.isShowing()||!activity.hasWindowFocus()
            ||!preferences.getBoolean("installPermissionAsked",false)&&!installAllowed())return;
        JSONObject release=available;
        String tag=release.optString("tag");
        String key=computerKey();
        boolean phone=release.has("android")&&UpdatePolicy.notify(tag,installed(),preferences.getString("ignoredAndroid",""),manual);
        boolean pc=computer.equals(key)&&release.has("desktop")&&UpdatePolicy.notify(tag,desktop,preferences.getString("ignoredDesktop",""),manual);
        String minimum=release.optString("minDesktopVersion");
        if(computer.equals(key)&&release.has("desktop")&&UpdatePolicy.numbers(desktop)!=null
            &&UpdatePolicy.numbers(minimum)!=null&&UpdatePolicy.compare(minimum,desktop)>0
            &&(manual||!tag.equals(preferences.getString("ignoredDesktop",""))))pc=true;
        if(!manual){
            phone&=!prompted.contains(tag+":android");
            pc&=!prompted.contains(tag+":desktop:"+key);
        }
        if(!phone&&!pc){
            if(manual&&status!=null)status.append(" · 暂无可用更新");
            return;
        }
        final boolean app=phone,plugin=pc;
        LinearLayout current=card();
        if(app){
            prompted.add(tag+":android");
            versionRow(current,"手机 App",installed()+" → "+tag,"phone");
        }
        if(plugin){
            prompted.add(tag+":desktop:"+key);
            versionRow(current,"电脑插件",desktop+" → "+tag,"desktop");
        }
        AppSheet sheet=new AppSheet(activity,"发现新版本","download").content(current);
        if(plugin)sheet.message("电脑插件需要在电脑上更新，现有配对和网络设置可保留。");
        boolean downloaded=app&&hasDownload(tag);
        prompt=sheet.primary(app?(downloaded?"查看下载":"下载手机更新"):"查看电脑端更新",()->{
                if(app)download(release.optJSONObject("android"),tag);
                else browse(release.optString("page",UpdatePolicy.PAGE));
            })
            .secondary("忽略此版本",()->{
                SharedPreferences.Editor edit=preferences.edit();
                if(app)edit.putString("ignoredAndroid",tag);
                if(plugin)edit.putString("ignoredDesktop",tag);
                edit.apply();
            })
            .cancel("稍后提醒")
            .onDismiss(()->prompt=null).show();
    }
    private boolean installAllowed(){try{return activity.getPackageManager().canRequestPackageInstalls();}catch(Exception ignored){return false;}}
    private String installPermissionLabel(){return installAllowed()?"已允许安装应用":"未开启 · 点击前往系统设置";}
    private boolean offerInstallPermission(){
        if(closed||activity.isFinishing())return false;
        if(installAllowed()){preferences.edit().putBoolean("installPermissionAsked",true).apply();permissionPending=false;return false;}
        if(preferences.getBoolean("installPermissionAsked",false)){permissionPending=false;return false;}
        if(!activity.hasWindowFocus()){permissionPending=true;return true;}
        if(permissionPrompt!=null&&permissionPrompt.isShowing())return true;
        permissionPending=false;
        preferences.edit().putBoolean("installPermissionAsked",true).apply();
        permissionPrompt=new AppSheet(activity,"允许安装更新","shield")
            .message("要安装下载的更新，请在系统设置中开启“允许来自此来源的应用”。跳过也能正常聊天，之后可在“检查更新”中开启。")
            .primary("前往系统设置",this::requestInstallPermission)
            .cancel("暂时跳过")
            .onDismiss(()->{
                permissionPrompt=null;
                if(!closed&&!permissionPageOpen){
                    handler.removeCallbacks(startup);
                    handler.postDelayed(startup,300);
                }
            }).show();
        return true;
    }
    private void requestInstallPermission(){
        preferences.edit().putBoolean("installPermissionAsked",true).apply();permissionPageOpen=true;Intent intent=new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.getPackageName()));
        try{activity.startActivityForResult(intent,209);}catch(ActivityNotFoundException unavailable){try{activity.startActivityForResult(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+activity.getPackageName())),209);toast("请在应用信息中查找安装未知应用权限");}catch(ActivityNotFoundException missing){permissionPageOpen=false;toast("请在系统设置中为 Codex LAN 开启安装应用权限");}}
    }
    boolean activityResult(int request){
        if(request!=209)return false;
        permissionPageOpen=false;
        toast(installAllowed()?"应用安装权限已开启":"可稍后在检查更新中开启安装权限");
        handler.removeCallbacks(startup);
        handler.postDelayed(startup,300);
        return true;
    }
    private DownloadManager manager(){return (DownloadManager)activity.getSystemService(Context.DOWNLOAD_SERVICE);}
    private int state(){long id=preferences.getLong("downloadId",-1);if(id<0)return -1;try(Cursor cursor=manager().query(new DownloadManager.Query().setFilterById(id))){return cursor!=null&&cursor.moveToFirst()?cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)):-1;}catch(Exception e){return -1;}}
    private boolean hasDownload(String tag){
        if(!tag.equals(preferences.getString("downloadTag","")))return false;
        int existing=state();
        return existing==DownloadManager.STATUS_PENDING||existing==DownloadManager.STATUS_RUNNING
            ||existing==DownloadManager.STATUS_PAUSED||existing==DownloadManager.STATUS_SUCCESSFUL;
    }
    private String downloadStatus(){
        int state=state();
        if(state==DownloadManager.STATUS_SUCCESSFUL)return "更新包已下载，点此查看并安装";
        if(state==DownloadManager.STATUS_PENDING||state==DownloadManager.STATUS_RUNNING||state==DownloadManager.STATUS_PAUSED)
            return "更新包下载中，点此查看进度";
        if(state==DownloadManager.STATUS_FAILED)return "上次下载失败，可重新检查并下载";
        return "查看安装包和下载进度";
    }
    private void download(JSONObject asset,String tag){
        if(asset==null||UpdatePolicy.downloadUrl(asset.optString("url")).isEmpty()){toast("此版本尚无安卓安装包");return;}
        if(hasDownload(tag)){downloads();return;}
        try{String name=asset.optString("name").replaceAll("[^a-zA-Z0-9._-]","_");if(!name.endsWith(".apk"))throw new Exception("安装包格式无效");DownloadManager.Request request=new DownloadManager.Request(Uri.parse(asset.getString("url"))).setTitle("Codex LAN "+tag).setDescription("从 GitHub 下载应用更新").setMimeType("application/vnd.android.package-archive").setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED).setAllowedOverMetered(true);
            name=name.substring(0,name.length()-4)+"-"+System.currentTimeMillis()+".apk";
            if(Build.VERSION.SDK_INT>=29)request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,name);else request.setDestinationInExternalFilesDir(activity,Environment.DIRECTORY_DOWNLOADS,name);
            long id=manager().enqueue(request);preferences.edit().putLong("downloadId",id).putString("downloadTag",tag).apply();toast("已开始从 GitHub 下载，完成后可在系统下载列表安装");if(status!=null)status.setText(downloadStatus());
        }catch(Exception e){toast("无法开始下载："+e.getMessage());}
    }
    private void downloads(){try{activity.startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));}catch(ActivityNotFoundException e){toast("系统未提供下载列表，请在文件管理器查看 Downloads");}}
    private void browse(String page){MessageBody.webLink(activity,page);}
    void close(){closed=true;handler.removeCallbacks(startup);if(prompt!=null)prompt.dismiss();if(settings!=null)settings.dismiss();if(permissionPrompt!=null)permissionPrompt.dismiss();worker.shutdownNow();}
}
