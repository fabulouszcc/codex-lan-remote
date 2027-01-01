package dev.codexlan.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.app.Service;
import android.content.Context;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import android.os.Build;
import com.easytier.jni.EasyTierJNI;
import org.json.JSONObject;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class EasyTierService extends Service {
    public static volatile String state = "未连接";
    public static volatile boolean running;
    private static volatile EasyTierService instance;
    private ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private boolean nativeStarted;
    private volatile boolean stopping;
    private volatile boolean cleanupComplete;
    private EasyTierProfile profile;
    private volatile JSONObject activeSettings;
    private volatile String owner = "";
    private volatile String temporaryAttempt = "";

    private volatile EasyTierLinks links;
    private volatile Set<String> reachable=Collections.emptySet();
    private volatile String virtualAddress="";
    private volatile String source="";
    private volatile String verifiedOwner="";

    @Override public android.os.IBinder onBind(Intent intent){return null;}

    // The app-owned network can still be discovering peers after the service
    // has started. No gateway request has been sent in this case.
    static final class Connecting extends IOException {
        Connecting(String message) { super(message); }
    }
    static boolean ready(){
        EasyTierService s=instance;
        return s!=null && running && !s.stopping && !s.virtualAddress.isEmpty();
    }
    static boolean covers(String url){
        EasyTierService s=instance;
        EasyTierLinks table=s==null?null:s.links;
        if(!ready() || table==null)return false;
        String target=EasyTierLinks.target(table.profile,url);
        return target!=null && !s.virtualAddress.equals(EasyTierLinks.host(target));
    }

    // A computer with only an ET address can borrow an already verified network,
    // without copying the network name or password into another profile.
    private static String profileKey(Context context,ComputerStore store,String key) throws Exception {
        if(key.isEmpty() || store.et(key)!=null)return key;
        String shared=context.getSharedPreferences("et-shared",MODE_PRIVATE).getString(key,"");
        if(!shared.isEmpty() && !paused(context,shared) && store.et(shared)!=null)return shared;
        return key;
    }
    static boolean hasProfile(Context context,String key){
        try {
            ComputerStore store=new ComputerStore(context);
            return store.et(profileKey(context,store,key))!=null;
        }catch(Exception unavailable){return false;}
    }
    static void rememberVerified(RemoteApi api) {
        EasyTierService s=instance;
        EasyTierLinks active=s==null?null:s.links;
        if(active==null || !ready() || api.forwardGeneration!=active.generation
                || s.source.isEmpty() || !s.temporaryAttempt.isEmpty()
                || api.fingerprint.equals(s.source) || s.verifiedOwner.equals(api.fingerprint))return;
        try {
            s.getSharedPreferences("et-shared",MODE_PRIVATE).edit()
                    .putString(api.fingerprint,s.source).apply();
            s.verifiedOwner=api.fingerprint;
        } catch (RuntimeException ignored) {}
    }

    static boolean paused(android.content.Context context,String key){
        return !key.isEmpty() && context.getSharedPreferences("et-paused",MODE_PRIVATE).getBoolean(key,false);
    }
    private void setPaused(boolean paused) {
        setPaused(owner,paused);
    }
    private void setPaused(String key,boolean paused) {
        if(key.isEmpty() || !temporaryAttempt.isEmpty())return;
        getSharedPreferences("et-paused",MODE_PRIVATE).edit().putBoolean(key,paused).apply();
    }
    static boolean canRestore(android.content.Context context,String key) {
        return !key.isEmpty() && ConnectionRoutes.mayRestore(paused(context,key),running,true);
    }
    static void restore(android.content.Context context,String key){
        if(!canRestore(context,key))return;
        context.startForegroundService(new Intent(context,EasyTierService.class)
            .putExtra("computer",key).setAction("restore"));
    }
    static void startForSwitch(android.content.Context context,String key){
        if(!canRestore(context,key))return;
        context.startForegroundService(new Intent(context,EasyTierService.class)
            .putExtra("computer",key).setAction("switch"));
    }
    static boolean pairingOwns(String attempt){
        EasyTierService service=instance;
        return running && service!=null && ConnectionRoutes.sameAttempt(service.temporaryAttempt,attempt);
    }
    static void endPairing(String attempt,boolean accepted){
        EasyTierService service=instance;
        if(service==null||!ConnectionRoutes.sameAttempt(service.temporaryAttempt,attempt))return;
        if(accepted){service.temporaryAttempt="";service.setPaused(false);}
        else service.stopNetwork("已断开");
    }

    static void start(android.content.Context context,String key) {
        context.startForegroundService(new Intent(context,EasyTierService.class).putExtra("computer",key));
    }
    static void startPairing(android.content.Context context,String fingerprint,String attempt) {
        context.startForegroundService(new Intent(context,EasyTierService.class)
            .putExtra("computer",fingerprint).putExtra("attempt",attempt).setAction("pair"));
    }
    static boolean belongsTo(String key) {
        EasyTierService service=instance;
        return running && service!=null && ConnectionDraft.inUse(key,service.owner,service.source);
    }
    static void bindDraft(String fingerprint) {
        EasyTierService service=instance;
        if (service!=null && service.owner.isEmpty()) service.source=service.owner=fingerprint;
    }
    static boolean matches(JSONObject settings) {
        EasyTierService service=instance;
        JSONObject active=service==null?null:service.activeSettings;
        if (!running || settings==null || active==null) return false;
        for(String key:new String[]{"name","secret","cidr","networkCidr","peers"})
            if (!settings.optString(key).equals(active.optString(key))) return false;
        return settings.optBoolean("dhcp")==active.optBoolean("dhcp");
    }
    static String statusFor(String key) {
        return running && !belongsTo(key) ? "其他电脑的 EasyTier 正在运行" : state;
    }
    private long startedAt;
    private String notifiedState = "";

    @Override public void onCreate(){super.onCreate();instance=this;}

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || "stop".equals(intent.getAction())) {
            if(intent!=null && running)setPaused(true);
            stopNetwork("已断开"); return START_NOT_STICKY;
        }
        if(stopping){
            if(!cleanupComplete)return START_NOT_STICKY;
            worker=Executors.newSingleThreadScheduledExecutor();stopping=false;cleanupComplete=false;
        }
        if (running) return START_NOT_STICKY;
        owner = intent.getStringExtra("computer");
        if (owner==null) { stopSelf(); return START_NOT_STICKY; }
        temporaryAttempt="pair".equals(intent.getAction())?intent.getStringExtra("attempt"):"";
        if(temporaryAttempt==null){stopSelf();return START_NOT_STICKY;}
        boolean switching="switch".equals(intent.getAction());
        boolean restoring="restore".equals(intent.getAction())||switching;
        if(restoring && paused(this,owner)){stopSelf();return START_NOT_STICKY;}
        source=owner; verifiedOwner="";
        running = true; state = "正在启动 EasyTier…";
        NotificationManager notifications = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel("easytier", "EasyTier 运行提示（可关闭）", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false); channel.setSound(null, null); channel.enableVibration(false);
        notifications.createNotificationChannel(channel);
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(7, notification());
        worker.execute(() -> {
            try {
                JSONObject saved; String candidate=null;
                if ("pair".equals(intent.getAction())) {
                    JSONObject pending=PairingCoordinator.pending(this);
                    if(!ConnectionRoutes.sameAttempt(temporaryAttempt,pending.optString("attempt")))throw new Exception();
                    JSONObject request = pending.getJSONObject("request");
                    if (!owner.equals(request.getString("fingerprint"))) throw new Exception();
                    saved = request.getJSONObject("easytier");
                    candidate=request.getString("address");
                } else {
                    ComputerStore store=new ComputerStore(this);
                    if(restoring){
                        JSONObject current=store.load();
                        if(current==null||!owner.equals(current.optString("fingerprint"))||paused(this,owner)||
                                (!switching&&!"easytier".equals(current.optString("networkMode"))&&!current.optBoolean("autoRoute"))){
                            stopNetwork("已断开");return;
                        }
                    }
                    source=profileKey(this,store,owner);
                    saved=store.et(source);
                }
                activeSettings = saved;
                if (saved == null) throw new Exception();
                boolean dhcp = saved.optBoolean("dhcp");
                profile = new EasyTierProfile(saved.getString("name"), saved.optString("secret"), saved.getString(dhcp?"networkCidr":"cidr"), saved.getString("peers"),dhcp);
                if (stopping) return;
                launch(owner,candidate);
                if(!restoring && !stopping)setPaused(false);

                worker.scheduleWithFixedDelay(this::monitor, 0, 1, TimeUnit.SECONDS);
            } catch (Throwable error) { stopNetwork("EasyTier 启动失败，请检查配置和原生库兼容性"); }
        });
        return START_NOT_STICKY;
    }
    // Only the single native worker starts, refreshes and stops this app's instance.
    private void launch(String pin,String address)throws Exception {
        EasyTierLinks next=new EasyTierLinks(profile,new ComputerStore(this).etTargets(),pin,address);
        String config=profile.toml(next);
        if(EasyTierJNI.INSTANCE.parseConfig(config)!=0)throw new IOException();
        if(stopping)return;
        if(nativeStarted){
            virtualAddress="";reachable=Collections.emptySet();
            if(EasyTierJNI.INSTANCE.retainNetworkInstance(null)!=0)throw new IOException();
            nativeStarted=false;
        }
        // Never log native config/status/errors: they can contain credentials.
        if(EasyTierJNI.INSTANCE.runNetworkInstance(config)!=0)throw new IOException();
        nativeStarted=true;links=next;
        startedAt=System.currentTimeMillis();state="正在等待虚拟网络…";
    }

    // Drop a removed peer or a temporary candidate once setup finishes. A LAN
    // change or an already matching set of forwards must not interrupt ET.
    static void refreshTargets() {
        EasyTierService s=instance;
        if(s==null || !running || s.stopping)return;
        try {
            s.worker.execute(()->{
                if(s.stopping || s.links==null || !s.temporaryAttempt.isEmpty())return;
                try{
                    if(!s.links.matches(new ComputerStore(s).etTargets()))s.launch(null,null);
                }catch(Exception error){s.stopNetwork("更新电脑地址失败，请重连组网");}
            });
        }catch(java.util.concurrent.RejectedExecutionException stopping){ /* already closing */ }
    }

    // Called on the HTTPS worker, never on the main thread. Normal traffic uses
    // the preloaded forwards. A manually changed ET address or a new QR might
    // need one new native mapping. This ABI can install mappings only at startup.
    static EasyTierLinks channel(String pin,String address,boolean setup)throws IOException {
        EasyTierService s=instance;
        if(s==null || !running)return null; // An independently managed network.
        EasyTierLinks current=s.links;
        if(current==null || s.stopping)throw new Connecting("应用内组网正在启动");
        String target=EasyTierLinks.target(current.profile,address);
        if(target==null){
            if(current.profile.address.equals(java.net.URI.create(address).getHost()))
                throw new IOException("电脑地址与手机虚拟地址相同");
            return null;
        }
        String host=EasyTierLinks.host(target);
        if(host.equals(s.virtualAddress))throw new IOException("电脑地址与手机虚拟地址相同");
        if(current.port(pin,target)==0){
            if(!setup)throw new IOException("请在连接方式中验证新的 EasyTier 地址");
            if(!s.reachable.contains(host))throw new IOException("组网节点尚未就绪");
            try {
                s.worker.submit(()->{
                    if(s.stopping || s.links!=current)return;
                    try { s.launch(pin,address); }
                    catch(Exception error){ if(!s.nativeStarted)s.stopNetwork("添加电脑地址失败，请重连组网"); }
                }).get(4,TimeUnit.SECONDS);
                long until=android.os.SystemClock.elapsedRealtime()+7500;
                while(!s.stopping && s.links!=current && !s.reachable.contains(host)
                        && android.os.SystemClock.elapsedRealtime()<until)Thread.sleep(120);
            }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException("已取消");}
            catch(Exception unavailable){throw new IOException("暂时无法添加组网地址");}
        }
        EasyTierLinks next=s.links;
        if(s.stopping || s!=instance || next==null || next.port(pin,target)==0
                || !s.reachable.contains(host) || host.equals(s.virtualAddress))
            throw new Connecting("尚未连接到 EasyTier 中的电脑");
        return next;
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, EasyTierService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "easytier").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Codex LAN · EasyTier").setContentText(state).setContentIntent(open)
            .setOngoing(false).setOnlyAlertOnce(true).setShowWhen(false)
            .addAction(new Notification.Action.Builder(null, "断开组网", stop).build()).build();
    }
    private void monitor() {
        if (stopping) return;
        try {
            JSONObject map = new JSONObject(EasyTierJNI.INSTANCE.collectNetworkInfos()).optJSONObject("map");
            JSONObject instance = map == null ? null : map.optJSONObject(EasyTierProfile.INSTANCE);
            if (instance == null || !instance.optBoolean("running")) {
                virtualAddress="";reachable=Collections.emptySet();
                if (System.currentTimeMillis() - startedAt > 30000) { stopNetwork("EasyTier 实例未就绪，请检查配置"); }
                return;
            }
            JSONObject node = instance.optJSONObject("my_node_info");
            if (node == null || node.optJSONObject("virtual_ipv4") == null) {
                virtualAddress="";reachable=Collections.emptySet();
                state=profile.dhcp?"正在自动分配虚拟 IP…":"正在等待虚拟地址…";
                if(System.currentTimeMillis()-startedAt>60000)stopNetwork("未获得虚拟地址，请检查网络节点及电脑是否在线");
                return;
            }
            EasyTierProfile assigned=profile.assigned(node.getJSONObject("virtual_ipv4"));
            String cidr=assigned.address+"/"+assigned.prefix;
            reachable=EasyTierLinks.peers(assigned,instance.optJSONArray("routes"));
            virtualAddress=assigned.address;
            state = "虚拟地址 " + cidr + (profile.dhcp?" · DHCP":"") + " · 在线节点 " + reachable.size();
            if (!state.equals(notifiedState)) {
                notifiedState = state;
                getSystemService(NotificationManager.class).notify(7, notification());
            }
        } catch (Throwable error) { stopNetwork("虚拟网络连接异常，请检查配置后重连"); }
    }
    static void pause(String key){
        EasyTierService service=instance;
        if(service!=null && belongsTo(key)){
            service.setPaused(key,true);
            service.stopNetwork("已断开");
        }
    }
    public static void disconnect(android.content.Context context){
        EasyTierService service=instance;
        if(service!=null)service.stopNetwork("已断开");
        else context.stopService(new Intent(context,EasyTierService.class));
    }
    private synchronized void stopNetwork(String finalState){
        if(stopping)return;stopping=true;running=false;
        virtualAddress="";reachable=Collections.emptySet();links=null;
        worker.execute(()->{
            try{if(nativeStarted)EasyTierJNI.INSTANCE.retainNetworkInstance(null);}catch(Throwable ignored){}
            links=null;reachable=Collections.emptySet();virtualAddress="";nativeStarted=false;activeSettings=null;state=finalState;
            new android.os.Handler(getMainLooper()).post(()->{stopForeground(STOP_FOREGROUND_REMOVE);cleanupComplete=true;stopSelf();});
        });
        worker.shutdown();
    }
    @Override public void onDestroy(){
        stopNetwork(state.startsWith("虚拟地址")||state.startsWith("正在")?"已断开":state);
        if(instance==this)instance=null;
        super.onDestroy();
    }
}
