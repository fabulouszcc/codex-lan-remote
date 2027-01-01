package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class ConnectionRoutesTest {
    private static final String A="a".repeat(64),B="b".repeat(64);
    private static final String LAN="https://192.0.2.1:9443", NEW="https://192.0.2.2:9443",ET="https://198.51.100.1:9443";

    private JSONObject connection(String id,String address)throws Exception{
        return new JSONObject().put("fingerprint",id).put("address",address).put("token",id.equals(A)?"c".repeat(64):"d".repeat(64));
    }
    private JSONObject hints()throws Exception{
        return new JSONObject().put("primary",ET).put("lan",NEW).put("easytier",ET);
    }

    @Test public void automaticIsExplicitPerComputerAndCanReturnToLan() throws Exception{
        ComputerProfiles profiles=ComputerProfiles.migrate(connection(A,LAN),null,"lan");
        assertTrue(ConnectionRoutes.alternatives(profiles.load(),hints(),false).isEmpty());
        assertTrue(profiles.changeAddress(A,LAN,LAN,"lan",true));
        JSONObject saved=profiles.load();
        List<ConnectionRoutes.Route> choices=ConnectionRoutes.alternatives(saved,hints(),false);
        assertEquals(2,choices.size());
        assertEquals(NEW,choices.get(0).address);
        assertEquals(ET,choices.get(1).address);
        assertEquals(LAN,profiles.load().getString("address"));
        assertTrue(profiles.acceptProbe(saved,ET,"easytier"));
        saved=profiles.load();
        assertTrue(saved.getBoolean("autoRoute"));
        assertEquals(LAN,saved.getJSONObject("addresses").getString("lan"));
        assertEquals(NEW,ConnectionRoutes.alternatives(saved,hints(),true).get(0).address);
        assertTrue(profiles.acceptProbe(saved,NEW,"lan"));
        assertEquals(ET,profiles.load().getJSONObject("addresses").getString("easytier"));
        profiles.pair(connection(B,LAN),"lan",null);
        assertFalse(profiles.load().optBoolean("autoRoute"));
        assertFalse(profiles.acceptProbe(saved,NEW,"lan"));
    }

    @Test public void oldProbeCannotOverrideAChoiceEvenWhenAddressIsUnchanged()throws Exception{
        ComputerProfiles profiles=ComputerProfiles.migrate(connection(A,LAN),null,"lan");
        profiles.changeAddress(A,LAN,LAN,"lan",true);
        JSONObject before=profiles.load();
        profiles.changeAddress(A,LAN,LAN,"lan",false);
        assertFalse(profiles.acceptProbe(before,ET,"easytier"));
        assertFalse(profiles.acceptProbe(profiles.load(),ET,"easytier"));
        profiles.changeAddress(A,LAN,ET,"easytier");
        assertTrue(ConnectionRoutes.alternatives(profiles.load(),hints(),false).isEmpty());
    }

    @Test public void legacyPrimaryIsNotGuessedAndMalformedAdvertisementsStayOut()throws Exception{
        JSONObject unknown=new JSONObject().put("primary",LAN);
        JSONObject saved=connection(A,ET).put("networkMode","easytier");
        assertEquals(1,ConnectionRoutes.candidates(saved,unknown).size());
        for(String invalid:new String[]{"127.0.0.1","http://192.0.2.3","bad.host","https://192.0.2.1:9443/path"})
            assertEquals("",ConnectionRoutes.hint(unknown.put("lan",invalid),"lan"));
        assertEquals(NEW,new ConnectionDraft(saved,hints(),"easytier",ET).address(true));
        assertEquals(ET,new ConnectionDraft(null,hints(),"lan",LAN).address(false));
    }

    @Test public void rescanReplacesOnlyTheMatchingComputersSession()throws Exception{
        ComputerProfiles profiles=ComputerProfiles.migrate(connection(A,LAN),null,"lan");
        assertFalse(profiles.pairingBody(B,"code","same phone").has("replaceToken"));
        profiles.pair(connection(B,ET),"easytier",null);
        assertEquals("c".repeat(64),profiles.pairingBody(A,"code","same phone").getString("replaceToken"));
        assertEquals("d".repeat(64),profiles.pairingBody(B,"code","same phone").getString("replaceToken"));
        assertFalse(profiles.json().toString().contains("replaceToken"));
        profiles.remove(A);
        assertFalse(profiles.pairingBody(A,"code","same phone").has("replaceToken"));
    }

    @Test public void sameEndpointInDifferentNetworksHasTwoDistinctRoutes() throws Exception {
        ComputerProfiles profiles=ComputerProfiles.migrate(connection(A,LAN),null,"lan");
        assertTrue(profiles.changeAddress(A,LAN,LAN,"easytier",true));
        JSONObject saved=profiles.load();
        JSONObject same=new JSONObject().put("lan",LAN).put("easytier",LAN);
        List<ConnectionRoutes.Route> all=ConnectionRoutes.candidates(saved,same);
        assertEquals(2,all.size());
        assertTrue(all.get(0).lan());
        assertFalse(all.get(1).lan());
        List<ConnectionRoutes.Route> preferLan=ConnectionRoutes.alternatives(saved,same,true);
        assertEquals(1,preferLan.size());
        assertTrue(preferLan.get(0).lan());
        assertTrue(profiles.acceptProbe(saved,LAN,"lan"));
        List<ConnectionRoutes.Route> fallback=ConnectionRoutes.alternatives(profiles.load(),same,false);
        assertEquals(1,fallback.size());
        assertFalse(fallback.get(0).lan());
        assertFalse(profiles.acceptProbe(saved,LAN,"easytier"));
        assertFalse(SessionTarget.matches(profiles.load(),A,LAN,saved.getString("token"),false));
        assertTrue(profiles.changeAddress(A,LAN,LAN,"lan",false));
        assertTrue(ConnectionRoutes.alternatives(profiles.load(),same,false).isEmpty());
    }

    @Test public void duplicateLanDiagnosisRequiresVerifiedEtAndSameAddress() {
        ConnectionRoutes.Route et=new ConnectionRoutes.Route("easytier",ET);
        ConnectionRoutes.Route duplicate=new ConnectionRoutes.Route("lan",ET);
        assertEquals("与 ET 地址相同，局域网直连未通过",ConnectionRoutes.unavailable(duplicate,et,true));
        assertEquals("暂时无法连接",ConnectionRoutes.unavailable(duplicate,et,false));
        assertEquals("暂时无法连接",ConnectionRoutes.unavailable(et,duplicate,true));
        assertEquals("暂时无法连接",ConnectionRoutes.unavailable(new ConnectionRoutes.Route("lan",LAN),et,true));
    }

    @Test public void onlyPauseRunningInstanceOrMissingProfileBlocksApplicationNetworkRestore() {
        assertTrue(ConnectionRoutes.mayRestore(false,false,true));
        assertFalse(ConnectionRoutes.mayRestore(true,false,true));
        assertFalse(ConnectionRoutes.mayRestore(false,true,true));
        assertFalse(ConnectionRoutes.mayRestore(false,false,false));
    }

    @Test public void onlyThisPairingAttemptCanReleaseItsNetwork() {
        assertFalse(ConnectionRoutes.sameAttempt("",""));
        assertFalse(ConnectionRoutes.sameAttempt("first","second"));
        assertTrue(ConnectionRoutes.sameAttempt("first","first"));
    }

    @Test public void diagnosisChecksLiveActionsAndPendingCards() throws Exception{
        JSONObject caps=new JSONObject().put("steer",true).put("answer",true);
        JSONObject question=new JSONObject();
        JSONObject chat=new JSONObject().put("id","t").put("ready",true).put("activeTurnId","A")
                .put("questions",new JSONArray().put(question)).put("capabilities",caps);
        JSONObject state=new JSONObject().put("desktopConnected",true).put("threads",new JSONArray().put(chat));
        String current=ConnectionRoutes.chatStatus(state,"t");
        assertTrue(current.contains("可插话"));
        assertTrue(current.contains("手机回答"));
        question.put("submitting",true);
        caps.put("steer",false);
        String waiting=ConnectionRoutes.chatStatus(state,"t");
        assertTrue(waiting.contains("暂不可插话"));
        assertFalse(waiting.contains("手机回答"));
        assertFalse(waiting.contains("当前聊天可发送"));
    }

    @Test public void diagnosisSeparatesHistoryFromLiveWritableChat() throws Exception{
        JSONObject chat=new JSONObject().put("id","t").put("ready",true).put("historyReady",true).put("writable",true);
        JSONObject state=new JSONObject().put("threads",new JSONArray().put(chat));
        assertTrue(ConnectionRoutes.chatStatus(state,"t").contains("当前聊天可发送"));
        assertFalse(ConnectionRoutes.chatStatus(state,"other").contains("可发送"));
        state.put("desktopConnected",false);
        assertTrue(ConnectionRoutes.chatStatus(state,"t").contains("历史可读"));
        assertFalse(ConnectionRoutes.chatStatus(state,"t").contains("可发送"));
        state.put("desktopConnected",true);
        chat.put("writable",false);
        assertTrue(ConnectionRoutes.chatStatus(state,"t").contains("只读"));
    }

    @Test public void manualValidationTemporarilyHoldsOnlyTheSameComputerProbe() {
        Runnable first = ConnectionRoutes.verifying(A);
        Runnable second = ConnectionRoutes.verifying(A);
        first.run();
        assertTrue(ConnectionRoutes.checkingManualRoute(A));
        assertFalse(ConnectionRoutes.checkingManualRoute(B));
        second.run();
        assertFalse(ConnectionRoutes.checkingManualRoute(A));
    }

    @Test public void verifiedManualChoiceCanOvertakeSmartProbeButNotRepairOrManualChange() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(A,LAN),null,"lan");
        assertTrue(profiles.changeAddress(A,LAN,LAN,"lan",true));
        JSONObject saved = profiles.load();
        String token = saved.getString("token");
        assertTrue(profiles.acceptProbe(saved,ET,"easytier"));
        assertFalse(profiles.acceptVerifiedRoute(A,"other",LAN,true,NEW,"lan",false));
        assertFalse(profiles.acceptVerifiedRoute(B,token,LAN,true,NEW,"lan",false));
        assertTrue(profiles.acceptVerifiedRoute(A,token,LAN,true,NEW,"lan",false));
        assertFalse(profiles.load().getBoolean("autoRoute"));
        assertEquals(ET,profiles.load().getJSONObject("addresses").getString("easytier"));
        assertFalse(profiles.acceptVerifiedRoute(A,token,LAN,true,ET,"easytier",false));
        assertFalse(profiles.acceptVerifiedRoute(A,token,LAN,false,ET,"easytier",false));
        assertEquals(NEW,profiles.load().getString("address"));
    }
}
