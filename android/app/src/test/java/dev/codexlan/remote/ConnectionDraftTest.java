package dev.codexlan.remote;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConnectionDraftTest {
    @Test public void draftsStayLocalAndCanBeClearedIndependently() throws Exception {
        JSONObject saved=new JSONObject().put("addresses",new JSONObject()
            .put("lan","192.168.0.11").put("easytier","10.2.0.2"));
        JSONObject hints=new JSONObject().put("lan","192.168.0.99");
        String before=saved.toString();
        ConnectionDraft draft=new ConnectionDraft(saved,hints,"lan","192.168.0.11");
        assertEquals("192.168.0.11",draft.address(true));
        draft.edit(true,"");
        assertEquals("10.2.0.2",draft.address(false));
        draft.edit(false,"10.2.0.8");
        assertEquals("",draft.address(true));
        assertEquals("10.2.0.8",draft.address(false));
        assertEquals(before,saved.toString());
    }
    @Test public void missingAddressNeverBorrowsAnotherRoute() throws Exception {
        JSONObject advertised=new JSONObject().put("lan","192.168.0.22");
        ConnectionDraft et=new ConnectionDraft(null,advertised,"easytier","10.2.0.5");
        assertEquals("192.168.0.22",et.address(true));
        assertEquals("10.2.0.5",et.address(false));
        ConnectionDraft lan=new ConnectionDraft(null,advertised,"lan","192.168.0.3");
        assertEquals("192.168.0.3",lan.address(true));
        assertEquals("",lan.address(false));
    }
    @Test public void borrowedProfileIsProtectedDuringRestore() {
        assertTrue(ConnectionDraft.inUse("mac","win","mac"));
        assertTrue(ConnectionDraft.inUse("win","win","mac"));
        assertFalse(ConnectionDraft.inUse("other","win","mac"));
        assertFalse(ConnectionDraft.inUse("","win",""));
        assertTrue(ConnectionDraft.inUse("","",""));
    }
    @Test public void reconnectOnlyReusesVerifiedProfileWithoutNewInput() {
        assertTrue(ConnectionDraft.useShared(true,false,false));
        assertFalse(ConnectionDraft.useShared(true,true,false));
        assertFalse(ConnectionDraft.useShared(true,false,true));
        assertFalse(ConnectionDraft.useShared(false,false,false));
    }
    @Test public void networkStateDoesNotClaimComputerReachability() {
        String status="虚拟地址 10.0.0.2/24 · DHCP";
        assertEquals("其他电脑使用中",ConnectionDraft.networkStatus(true,false,status));
        assertEquals("组网就绪",ConnectionDraft.networkStatus(true,true,status));
        assertEquals("连接中",ConnectionDraft.networkStatus(true,true,"正在启动"));
        assertEquals("未连接",ConnectionDraft.networkStatus(false,false,"已断开"));
        assertEquals("需检查",ConnectionDraft.networkStatus(false,false,"启动失败"));
    }
}
