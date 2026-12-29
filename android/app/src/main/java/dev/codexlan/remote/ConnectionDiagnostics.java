package dev.codexlan.remote;

import android.app.Activity;
import android.app.Dialog;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Check each advertised route with the paired identity. No VPN, pairing, or chat mutation. */
final class ConnectionDiagnostics {
    interface Select { void accept(ConnectionRoutes.Route route,JSONObject verified); }

    private static String network(Activity host) {
        try {
            ConnectivityManager cm=host.getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps=cm.getNetworkCapabilities(cm.getActiveNetwork());
            if(caps==null)return "没有活动网络，请检查 Wi-Fi 或移动数据";
            List<String> types=new ArrayList<>();
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))types.add("Wi-Fi");
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))types.add("移动数据");
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))types.add("有线网络");
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))types.add("系统 VPN");
            return types.isEmpty()?"其他网络":String.join(" + ",types);
        } catch (RuntimeException ignored) { return "暂时无法读取"; }
    }

    static String etStatus(Activity host,String key,String etAddress){
        if(!EasyTierService.running){
            if(EasyTierService.paused(host,key))return "已手动暂停";
            return ConnectionDraft.networkStatus(false,false,EasyTierService.state);
        }
        if(!EasyTierService.ready())return "组网中";
        if(EasyTierService.belongsTo(key))return "仅此应用 · 就绪";
        if(!etAddress.isEmpty()&&EasyTierService.covers(etAddress))return "复用当前组网";
        return "其他电脑使用中";
    }

    static void show(Activity host,Executor worker,String name,String selected,RemoteApi original,
                     JSONObject saved,JSONObject hints,BooleanSupplier current,Select use) {
        TextView progress=new TextView(host);
        progress.setTextSize(15);
        progress.setTextColor(UiPalette.of(host).muted);
        progress.setText("正在检查网关、电脑身份和桌面会话…");
        final RemoteApi[] checking={null};
        final java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        Dialog pending=new AppSheet(host,"一键诊断","refresh").content(progress).cancel("取消")
                .onDismiss(()->{synchronized(checking){cancelled.set(true);if(checking[0]!=null)checking[0].cancel();}}).show();
        worker.execute(()->{
            String active=saved.optString("networkMode",ConnectionRoutes.LAN);
            String etAddress=ConnectionRoutes.ET.equals(active)?original.address:
                    new ConnectionDraft(saved,hints,active,original.address).address(false);
            String info=etStatus(host,original.fingerprint,etAddress);
            if(!EasyTierService.running&&!saved.has("easytier")&&!"已手动暂停".equals(info)){
                try{
                    info=EasyTierService.hasProfile(host,original.fingerprint)?"可复用已保存组网":"未配置";
                }catch(Exception ignored){info="请检查组网配置";}
            }
            StringBuilder details=new StringBuilder("手机网络 · ").append(network(host))
                    .append("\n内置 EasyTier · ").append(info);
            List<ConnectionRoutes.Route> routes=new ArrayList<>();
            routes.add(new ConnectionRoutes.Route(active,original.address));
            JSONObject currentState=null;
            List<ConnectionRoutes.Route> alternatives=new ArrayList<>();
            List<JSONObject> replies=new ArrayList<>();
            for(int i=0;i<routes.size();i++){
                ConnectionRoutes.Route route=routes.get(i);
                details.append("\n\n").append(route.label()).append(i==0?" · 当前":"");
                if(!route.lan())details.append(EasyTierService.covers(route.address)?" · 应用内连接":" · 系统网络");
                details.append("\n").append(route.address.replaceFirst("^https://","")).append(" · ");
                try{
                    RemoteApi client=new RemoteApi(route.address,original.fingerprint,original.token,!route.lan());
                    synchronized(checking){
                        if(cancelled.get())return;
                        checking[0]=client;
                    }
                    long before=android.os.SystemClock.elapsedRealtime();
                    JSONObject state=client.call("GET","/v1/state",null,null,1600,3500);
                    long elapsed=android.os.SystemClock.elapsedRealtime()-before;
                    details.append("身份已验证 · ").append(elapsed).append(" ms");
                    if(i==0)currentState=state;
                    else {alternatives.add(route);replies.add(state);}
                }catch(RemoteApi.ApiException e){
                    details.append(e.status==401?"授权已失效，请在电脑核对配对":"网关返回 "+e.status);
                }catch(javax.net.ssl.SSLException e){details.append("证书校验未通过，未切换");}
                catch(Exception e){details.append(ConnectionRoutes.unavailable(route,routes.get(0),currentState!=null));}
                if(i==0){
                    JSONObject hintsNow=currentState==null?null:currentState.optJSONObject("connectionAddresses");
                    for(ConnectionRoutes.Route alternate:ConnectionRoutes.candidates(saved,hintsNow==null?hints:hintsNow))
                        if(!original.address.equals(alternate.address)||!active.equals(alternate.mode))routes.add(alternate);
                }
                String status=details.toString();
                host.runOnUiThread(()->{if(pending.isShowing())progress.setText(status);});
            }
            String status=ConnectionRoutes.chatStatus(currentState,selected);
            host.runOnUiThread(()->{
                if(!pending.isShowing()||host.isDestroyed()||host.isFinishing())return;
                pending.dismiss();
                if(!current.getAsBoolean())return;
                AppSheet result=new AppSheet(host,name+" · 连接诊断","desktop").message(status).message(details.toString());
                for(int i=0;i<alternatives.size();i++){
                    ConnectionRoutes.Route route=alternatives.get(i);
                    JSONObject state=replies.get(i);
                    result.row(route.lan()?"wifi":"network","切换到"+route.label(),
                            route.address.substring(8)+" · 改为手动连接",()->{if(current.getAsBoolean())use.accept(route,state);});
                }
                result.primary("完成",()->{}).show();
            });
        });
    }
}
