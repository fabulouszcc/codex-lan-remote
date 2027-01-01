package dev.codexlan.remote;

import org.json.JSONObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** A typed hint is only a candidate. A route is saved after a pinned, authenticated read. */
final class ConnectionRoutes {
    static final String LAN="lan", ET="easytier", AUTO="auto";

    // Both the connection editor and automatic route commits run on the main
    // looper. Hold only the commit while the user verifies a manual route.
    private static final java.util.Map<String,Object> verifying = new java.util.HashMap<>();
    static Runnable verifying(String computer) {
        Object ticket = new Object();
        verifying.put(computer, ticket);
        return () -> verifying.remove(computer, ticket);
    }
    static boolean checkingManualRoute(String computer) { return verifying.containsKey(computer); }

    static final class Route {
        final String mode,address;
        Route(String mode,String address) { this.mode=mode; this.address=address; }
        boolean lan(){return LAN.equals(mode);}
        String label(){return lan()?"局域网":"EasyTier";}
    }

    static String hint(JSONObject advertised,String mode) {
        if(advertised==null||!(advertised.opt(mode) instanceof String))return "";
        // Old gateways also send "primary", which can be either network.
        // Do not infer a route type or accept a hostname from an advertisement.
        try {
            String url=MobileState.connectionAddress(advertised.getString(mode));
            String host=new URI(url).getHost();
            if(host==null||!host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))return "";
            int first=Integer.parseInt(host.substring(0,host.indexOf('.')));
            return first>0 && first<224 && first!=127 ? url : "";
        } catch (Exception invalid) {return "";}
    }

    static List<Route> candidates(JSONObject saved,JSONObject advertised) {
        List<Route> routes=new ArrayList<>();
        JSONObject entries=saved.optJSONObject("addresses");
        for(String mode:new String[]{LAN,ET}) {
            add(routes,mode,hint(advertised,mode));
            if(entries!=null)add(routes,mode,entries.optString(mode));
            if(mode.equals(saved.optString("networkMode")))add(routes,mode,saved.optString("address"));
        }
        return routes;
    }

    static List<Route> alternatives(JSONObject saved,JSONObject advertised,boolean preferLan) {
        boolean automatic=saved.optBoolean("autoRoute");
        List<Route> choices=new ArrayList<>();
        if(automatic) {
            for(Route candidate:candidates(saved,advertised)){
                if(preferLan && !candidate.lan())continue;
                // A LAN and an application-only ET peer can share an IPv4:port.
                // Skip only the actual route, not the same URL on another network.
                if(!candidate.mode.equals(saved.optString("networkMode",LAN))
                        || !candidate.address.equals(saved.optString("address")))choices.add(candidate);
            }
        }
        if(!preferLan && LAN.equals(saved.optString("networkMode"))) {
            for(String old:ConnectionHistory.addresses(saved))
                if(!old.equals(saved.optString("address")))add(choices,LAN,old);
        }
        return choices;
    }

    private static void add(List<Route> list,String mode,String raw){
        if(raw==null||raw.isEmpty())return;
        try {
            String url=MobileState.connectionAddress(raw);
            for(Route entry:list)if(entry.mode.equals(mode)&&entry.address.equals(url))return;
            list.add(new Route(mode,url));
        } catch(Exception ignored){ /* Ignore malformed legacy hints. */ }
    }

    static boolean mayRestore(boolean paused,boolean serviceRunning,boolean hasProfile) {
        return !paused && !serviceRunning && hasProfile;
    }

    static String unavailable(Route route, Route active, boolean verified) {
        if (verified && route.lan() && ET.equals(active.mode) && route.address.equals(active.address))
            return "与 ET 地址相同，局域网直连未通过";
        return "暂时无法连接";
    }

    static boolean sameAttempt(String active,String expected) {
        return active!=null && !active.isEmpty() && active.equals(expected);
    }

    static String chatStatus(JSONObject state,String selected) {
        if(state==null)return "未连接网关，暂时无法检查桌面。";
        boolean disconnected=Boolean.FALSE.equals(state.opt("desktopConnected"));
        JSONObject chat=SessionTarget.findThread(state,selected);
        String runtime=disconnected?"桌面未连接":Boolean.TRUE.equals(state.opt("desktopConnected"))?
                "桌面已连接":"旧版网关未报告桌面连接状态";
        if(chat==null)return runtime+" · "+(selected.isEmpty()?"请选择聊天":"未返回当前聊天，请重新同步");
        boolean live=!disconnected && chat.optBoolean("ready") && !"offline".equals(chat.optString("connectionMode"));
        String history=chat.optBoolean("historyReady")?"历史可读":"历史未就绪";
        String summary=runtime+"\n"+history+" · ";
        if(!live)return summary+"当前聊天尚未就绪";
        if(!chat.optBoolean("writable",true))return summary+"当前聊天只读";
        boolean running=!MobileState.activeTurnId(chat).isEmpty();
        if(running)summary+=MobileState.supports(chat,"steer")?"当前可插话":"任务正在运行，暂不可插话";
        else summary+=MobileState.supports(chat,"start")?"当前聊天可发送":"暂不可发送";
        if(chat.optJSONArray("questions")!=null && chat.optJSONArray("questions").length()>0) {
            boolean writable=false;
            for(int i=0;i<chat.optJSONArray("questions").length();i++){
                JSONObject question=chat.optJSONArray("questions").optJSONObject(i);
                if(question!=null&&!question.optBoolean("readOnly")&&!question.optBoolean("submitting"))writable=true;
            }
            summary+="\n"+(writable&&MobileState.supports(chat,"answer")?"有问题可在手机回答":"有待确认的问题，请核对电脑");
        }
        return summary;
    }
}
