package dev.codexlan.remote;

import org.json.JSONObject;

/** Local edits stay in the open form until the chosen address is verified. */
final class ConnectionDraft {
    private String lan,et;
    ConnectionDraft(JSONObject saved,JSONObject advertised,String currentMode,String currentAddress) {
        JSONObject addresses=saved==null?null:saved.optJSONObject("addresses");
        lan=addresses==null?"":addresses.optString("lan");
        et=addresses==null?"":addresses.optString("easytier");
        if(lan.isEmpty()&&"lan".equals(currentMode))lan=currentAddress;
        if(et.isEmpty()&&"easytier".equals(currentMode))et=currentAddress;
        if(lan.isEmpty()&&!ConnectionRoutes.hint(advertised,"lan").isEmpty())lan=advertised.optString("lan");
        if(et.isEmpty()&&!ConnectionRoutes.hint(advertised,"easytier").isEmpty())et=advertised.optString("easytier");
    }

    String address(boolean direct){return direct?lan:et;}
    void edit(boolean direct,String value){if(direct)lan=value;else et=value;}

    // The initiating computer and the profile it borrowed are both in use.
    static boolean inUse(String key,String initiator,String source) {
        return key!=null && (key.equals(initiator) || (!key.isEmpty() && key.equals(source)));
    }

    static boolean useShared(boolean available,boolean edited,boolean imported){
        return available && !edited && !imported;
    }

    static String networkStatus(boolean running,boolean owner,String state) {
        if(!running)return "未连接".equals(state)||"已断开".equals(state)?"未连接":"需检查";
        if(!owner)return "其他电脑使用中";
        return state.startsWith("虚拟地址")?"组网就绪":"连接中";
    }
}
