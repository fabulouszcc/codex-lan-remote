package dev.codexlan.remote;

import android.content.Context;
import android.content.Intent;
import org.json.JSONObject;

/** Pairing survives Activity recreation; approved requests are encrypted locally. */
final class PairingCoordinator {
    static final String UPDATE="dev.codexlan.remote.PAIRING_CHANGED";
    private static final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicBoolean busy=new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile String message="";
    private static volatile boolean failed;
    static boolean busy(){return busy.get();}
    static JSONObject pending(Context context) throws Exception {return new SecureSession(context,"pending-pairing").load();}
    static String message(){return message;}
    static boolean failed(){return failed;}
    static void prepare(Context context,PairingInfo info) throws Exception {
        if(busy())throw new Exception("正在完成配对，请稍候");
        new SecureSession(context,"pending-pairing").save(new JSONObject().put("request",info.json()).put("phase","permission"));failed=false;
    }
    static void discard(Context context){if(!busy()){new SecureSession(context,"pending-pairing").clear();message="";failed=false;}}
    private static void announce(Context context,String value){message=value;context.sendBroadcast(new Intent(UPDATE).setPackage(context.getPackageName()));}
    static void permissionDenied(Context context){failed=true;announce(context,"未授予 VPN 权限，点击继续配对可重试；组网配置尚未导入");}
    private static JSONObject connection(RemoteApi target, JSONObject result) throws Exception {
        return new JSONObject().put("address",target.address).put("fingerprint",target.fingerprint)
            .put("token",result.getString("token")).put("name",result.optString("deviceName","Codex 电脑"));
    }

    // The form can be recreated while the gateway is accepting the one-time code.
    // The worker owns the single submission and only activates a verified computer.
    static void direct(Context activity, RemoteApi target, String code, String mode, boolean useDraft) throws Exception {
        Context context = activity.getApplicationContext();
        discard(context);
        if (!busy.compareAndSet(false,true)) throw new Exception("配对正在进行");
        failed = false;
        announce(context,"正在验证电脑并配对…");
        worker.execute(() -> {
            try {
                ComputerStore store = new ComputerStore(context);
                JSONObject et = useDraft ? store.et("") : null;
                JSONObject result = target.call("POST","/v1/pair",
                    new JSONObject().put("code",code).put("name",android.os.Build.MODEL),null);
                store.pair(connection(target,result),mode,et);
                if (et != null) EasyTierVpnService.bindDraft(target.fingerprint);
                announce(context,"配对成功，正在进入对话…");
            } catch (RemoteApi.ApiException e) {
                failed=true; announce(context,"配对失败，请检查地址、配对码和有效期");
            } catch (Exception e) {
                failed=true; announce(context,"配对未确认，请检查网络和配对信息。不会重复提交。");
            } finally {
                target.cancel();
                busy.set(false);
                context.sendBroadcast(new Intent(UPDATE).setPackage(context.getPackageName()));
            }
        });
    }
    static void start(Context activity){
        Context context=activity.getApplicationContext();if(!busy.compareAndSet(false,true))return;
        try {
            JSONObject pending=pending(context);if(pending==null)throw new Exception("请重新扫描电脑配对码");
            if("submitting".equals(pending.optString("phase")))throw new Exception("上次配对结果未确认，请重新扫码；不会自动重复提交");
            PairingInfo info=PairingInfo.parse(pending.getJSONObject("request").toString(),System.currentTimeMillis());
            if(info.easytier==null)throw new Exception("二维码缺少组网参数，请重新扫码");
            if (EasyTierVpnService.running && !EasyTierVpnService.matches(info.easytier))
                throw new Exception("当前 EasyTier 使用另一套配置，请先在组网设置中断开");
            if (!EasyTierVpnService.running) EasyTierVpnService.startPairing(context,info.fingerprint);
            pending.put("phase","waiting");new SecureSession(context,"pending-pairing").save(pending);
            failed=false;announce(context,"正在加入 EasyTier 网络…");
            worker.execute(()->{
                try {
                    long until=android.os.SystemClock.uptimeMillis()+65000;
                    while(!(EasyTierVpnService.matches(info.easytier)&&EasyTierVpnService.state.startsWith("虚拟接口"))&&android.os.SystemClock.uptimeMillis()<until)Thread.sleep(200);
                    if(!(EasyTierVpnService.matches(info.easytier)&&EasyTierVpnService.state.startsWith("虚拟接口")))throw new Exception("组网未就绪，请在设置中检查节点和网络参数");
                    announce(context,"已建立组网，正在等待电脑连接…");
                    RemoteApi candidate=new RemoteApi(info.address,info.fingerprint,null);
                    JSONObject result=PairingHandshake.run((method,path,body)->candidate.call(method,path,body,null,"GET".equals(method)?2500:8000,"GET".equals(method)?2500:30000),
                        new JSONObject().put("code",info.code).put("name",android.os.Build.MODEL),android.os.SystemClock::uptimeMillis,Thread::sleep,()->{
                            pending.put("phase","submitting");new SecureSession(context,"pending-pairing").save(pending);announce(context,"正在验证电脑并完成配对…");
                        });
                    String token=result.getString("token");if(token.isEmpty())throw new Exception("电脑未返回有效配对凭据");
                    new ComputerStore(context).pair(connection(candidate,result),"easytier",info.easytier);
                    new SecureSession(context,"pending-pairing").clear();failed=false;announce(context,"配对成功，正在进入对话…");
                }catch(Exception error){failed=true;announce(context,error.getMessage()==null?"配对未完成，请重试或重新扫码":error.getMessage());}
                finally{busy.set(false);context.sendBroadcast(new Intent(UPDATE).setPackage(context.getPackageName()));}
            });
        }catch(Exception error){busy.set(false);failed=true;announce(context,error.getMessage()==null?"配对未完成，请重新扫码":error.getMessage());}
    }
}
