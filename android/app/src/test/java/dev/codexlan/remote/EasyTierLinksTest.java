package dev.codexlan.remote;

import org.junit.Test;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Map;
import static org.junit.Assert.*;

public final class EasyTierLinksTest {
    private static final String MAC="a".repeat(64),WIN="b".repeat(64);
    private static final String A="https://192.168.90.1:9443", B="https://192.168.90.20:9543";
    private EasyTierProfile profile() throws Exception {
        return new EasyTierProfile("unit","fake","192.168.90.12/24","tcp://example.invalid:11010");
    }
    @Test public void configurationHasOnlyFixedLoopbackTcpAndNoSystemInterface()throws Exception{
        EasyTierProfile p=profile();
        EasyTierLinks table=new EasyTierLinks(p,Map.of(MAC,A,WIN,B),null,null);
        String toml=p.toml(table);
        assertTrue(toml.contains("[flags]\nno_tun = true\nuse_smoltcp = true\n"));
        assertFalse(toml.contains("socks5"));
        assertFalse(toml.contains("0.0.0.0"));
        assertFalse(toml.contains(MAC));
        assertFalse(toml.contains("rpc_portal"));
        assertEquals(2,toml.split("\\[\\[port_forward\\]\\]").length-1);
        assertTrue(toml.indexOf("[[port_forward]]")<toml.indexOf("[network_identity]"));
        int a=table.port(MAC,"192.168.90.1:9443"),b=table.port(WIN,"192.168.90.20:9543");
        assertTrue(a>1023 && b>1023);
        assertNotEquals(a,b);
        assertTrue(toml.contains("bind_addr = \"127.0.0.1:"+a+"\"\ndst_addr = \"192.168.90.1:9443\"\nproto = \"tcp\""));
        assertEquals(0,table.port(WIN,"192.168.90.1:9443"));
        assertEquals(0,table.port(MAC,"192.168.90.1:1234"));
    }
    @Test public void rejectsOtherNetworksSelfAndNonLiteralTargets()throws Exception{
        EasyTierProfile p=profile();
        assertEquals("192.168.90.1:9443",EasyTierLinks.target(p,A+"/"));
        for(String s:new String[]{"https://192.168.90.12:9443","https://192.168.90.255:9443","https://192.168.90.0",
            "https://192.168.91.1:9443","https://127.0.0.1:9443","http://192.168.90.1:9443",
            "https://192.168.90.1.evil.test","https://token@192.168.90.1",A+"/x",A+"?foo",A+"#x",
            "https://192.168.90.1:99999","https://192.168.90.1:0","https://192.168.90.1:","https://[::1]/"})
            assertNull(s,EasyTierLinks.target(p,s));
    }
    @Test public void pendingPairAndNewGatewayCanCoexistWithExistingEntries()throws Exception{
        EasyTierProfile p=profile();
        EasyTierLinks links=new EasyTierLinks(p,Map.of(MAC,A),MAC,B);
        assertTrue(links.port(MAC,"192.168.90.1:9443")>0);
        assertTrue(links.port(MAC,"192.168.90.20:9543")>0);
        assertEquals(0,links.port(WIN,"192.168.90.20:9543"));
    }
    @Test public void refreshDropsStalePinsAndAbandonedCandidatesButIgnoresUnrelatedSubnets()throws Exception{
        EasyTierProfile p=profile();
        EasyTierLinks saved=new EasyTierLinks(p,Map.of(MAC,A,WIN,B),null,null);
        assertTrue(saved.matches(Map.of(WIN,B,MAC,A)));
        assertFalse(saved.matches(Map.of(MAC,A)));
        assertFalse(saved.matches(Map.of(MAC,B,WIN,A)));
        assertFalse(saved.matches(Map.of(MAC,A,WIN,A)));
        EasyTierLinks one=new EasyTierLinks(p,Map.of(MAC,A),null,null);
        assertTrue(one.matches(Map.of(MAC,A,WIN,"https://192.168.91.1:9443")));
        assertFalse(new EasyTierLinks(p,Map.of(MAC,A),MAC,B).matches(Map.of(MAC,A)));
    }

    @Test public void dhcpNetworkAddressIsNotThePhoneAndRoutesMustBeRealPeerAddresses()throws Exception{
        EasyTierProfile dhcp=new EasyTierProfile("unit","fake","192.168.90.1/24","tcp://example.invalid:11010",true);
        assertNotNull(EasyTierLinks.target(dhcp,A));
        JSONArray list=new JSONArray();
        for(String h:new String[]{"192.168.90.12","192.168.90.1","192.168.90.255","192.168.100.1"}){
            list.put(new JSONObject().put("ipv4_addr",new JSONObject().put("address",new JSONObject().put("addr",EasyTierProfile.ipv4(h)))));
        }
        list.put(new JSONObject().put("ipv4_addr","192.168.90.2"));
        assertEquals(java.util.Set.of("192.168.90.1"),EasyTierLinks.peers(profile(),list));
        assertTrue(EasyTierLinks.peers(profile(),null).isEmpty());
    }
    @Test public void pairedDestinationsStayAvailableWhenUserSelectsLan()throws Exception{
        JSONObject saved=new JSONObject().put("fingerprint",MAC).put("address",A).put("name","test").put("token","fake");
        ComputerProfiles profiles=ComputerProfiles.migrate(saved,null,"easytier");
        assertTrue(profiles.changeAddress(MAC,A,"https://10.11.12.1:9443","lan"));
        String before=profiles.json().toString();
        assertEquals(Map.of(MAC,A),profiles.etTargets());
        assertEquals(before,profiles.json().toString());
        profiles.remove(MAC);
        assertTrue(profiles.etTargets().isEmpty());
    }
}
