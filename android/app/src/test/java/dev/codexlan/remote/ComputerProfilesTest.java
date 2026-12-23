package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class ComputerProfilesTest {
    private static final String WIN = "a".repeat(64), MAC = "b".repeat(64);
    private static final String LAN = "https://192.0.2.10:9443", OLD = "https://192.0.2.11:9443";
    private static final String ET = "https://198.51.100.10:9443", MAC_ET = "https://198.51.100.20:9443";

    private JSONObject connection(String id, String address) throws Exception {
        return new JSONObject().put("fingerprint", id).put("address", address).put("token", "token-" + id);
    }

    private JSONObject network(String label) throws Exception {
        return new JSONObject().put("name", label).put("secret", "test-" + label)
            .put("peers", "tcp://example.test:11010").put("dhcp", true).put("networkCidr", "198.51.100.10/24");
    }

    private ComputerProfiles reopen(ComputerProfiles profiles) throws Exception {
        return new ComputerProfiles(new JSONObject(profiles.json().toString()));
    }

    private PairingInfo macScan() throws Exception {
        return PairingInfo.parseEasyTier(new JSONObject().put("fingerprint", MAC).put("address", MAC_ET)
            .put("code", "single-use").put("networkMode", "easytier")
            .put("easytier", network("scanned").put("networkCidr", "198.51.100.20/24")).toString(), 0);
    }

    @Test public void importingEtForPairedMacOnlySavesItsNetworkAndAlternateRoute() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, ET), network("win"), "easytier");
        String win = profiles.load().toString();
        profiles.pair(connection(MAC, OLD).put("name", "Mac"), "lan", null);
        assertTrue(profiles.changeAddress(MAC, OLD, LAN, "lan"));
        profiles.saveEt("", network("draft"));
        PairingInfo source = macScan();
        JSONObject edited = new JSONObject(source.easytier.toString()).put("name", "edited");
        profiles.saveImportedEt(MAC, source, edited);
        edited.put("name", "later");
        profiles = reopen(profiles);
        JSONObject mac = profiles.load();
        assertEquals(MAC, mac.getString("fingerprint"));
        assertEquals("token-" + MAC, mac.getString("token"));
        assertEquals("Mac", mac.getString("name"));
        assertEquals("lan", mac.getString("networkMode"));
        assertEquals(LAN, mac.getString("address"));
        assertEquals(LAN, mac.getJSONObject("addresses").getString("lan"));
        assertEquals(MAC_ET, mac.getJSONObject("addresses").getString("easytier"));
        assertEquals(OLD, mac.getJSONArray("lanHistory").getString(1));
        assertEquals("edited", profiles.et(MAC).getString("name"));
        assertEquals("draft", profiles.et("").getString("name"));
        assertFalse(profiles.json().toString().contains("single-use"));
        profiles.select(WIN);
        assertEquals(win, profiles.load().toString());
    }

    @Test public void failedEtImportsLeaveComputersAndDraftIntact() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, LAN), network("win"), "lan");
        profiles.pair(connection(MAC, LAN), "lan", network("mac"));
        profiles.saveEt("", network("draft"));
        PairingInfo source = macScan();
        PairingInfo direct = PairingInfo.parse(connection(MAC, MAC_ET).put("code", "direct")
            .put("networkMode", "existing").toString(), 0);
        PairingInfo expired = PairingInfo.parseEasyTier(source.json().put("expiresAt", 1000).toString(), 0);
        String before = profiles.json().toString();
        assertThrows(Exception.class, () -> profiles.saveImportedEt("", source, source.easytier));
        assertThrows(Exception.class, () -> profiles.saveImportedEt(MAC, direct, source.easytier));
        assertThrows(Exception.class, () -> profiles.saveImportedEt(MAC, expired, source.easytier));
        assertThrows(Exception.class, () -> profiles.saveImportedEt(MAC, source, null));
        assertThrows(Exception.class, () -> profiles.saveImportedEt(MAC, source,
            network("bad").put("networkCidr", "192.0.2.20/24")));
        JSONObject duplicate = network("bad").put("dhcp", false).put("cidr", "198.51.100.20/24");
        duplicate.remove("networkCidr");
        assertThrows(Exception.class, () -> profiles.saveImportedEt(MAC, source, duplicate));
        assertEquals(before, profiles.json().toString());
        profiles.select(WIN);
        String switched = profiles.json().toString();
        assertThrows(Exception.class, () -> profiles.saveImportedEt(MAC, source, source.easytier));
        assertThrows(Exception.class, () -> profiles.saveImportedEt(WIN, source, source.easytier));
        assertEquals(switched, profiles.json().toString());
    }

    @Test public void migrationKeepsBothAddressesAndDoesNotMutateTheLegacyInputs() throws Exception {
        JSONObject legacy = connection(WIN, ET).put("addresses", new JSONObject().put("lan", LAN).put("easytier", ET))
            .put("lanHistory", new JSONArray().put(LAN).put(OLD));
        JSONObject et = network("first");
        String original = legacy.toString();
        ComputerProfiles profiles = reopen(ComputerProfiles.migrate(legacy, et, "easytier"));
        JSONObject row = profiles.load();
        assertEquals(original, legacy.toString());
        assertEquals("原有电脑", row.getString("name"));
        assertEquals("easytier", row.getString("networkMode"));
        assertEquals(ET, row.getString("address"));
        assertEquals(LAN, row.getJSONObject("addresses").getString("lan"));
        assertEquals(OLD, row.getJSONArray("lanHistory").getString(1));
        assertEquals(et.toString(), profiles.et(WIN).toString());
        assertNull(profiles.et(""));
        assertFalse(profiles.rememberLan(WIN, ET));
        assertFalse(ConnectionHistory.addresses(row).contains(ET));
    }

    @Test public void staleLegacyRadioPreferenceCannotOverwriteAnExistingVirtualAddress() throws Exception {
        JSONObject legacy = connection(WIN, LAN).put("addresses", new JSONObject().put("lan", LAN).put("easytier", ET));
        JSONObject row = ComputerProfiles.migrate(legacy, network("first"), "easytier").load();
        assertEquals("lan", row.getString("networkMode"));
        assertEquals(ET, row.getJSONObject("addresses").getString("easytier"));
    }

    @Test public void distinctPinsAtSameAddressKeepTokensModesNetworksAndHistorySeparate() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, LAN), network("win"), "lan");
        assertTrue(profiles.changeAddress(WIN, LAN, ET, "easytier"));
        profiles.pair(connection(MAC, LAN).put("deviceName", "Mac"), "lan", network("mac"));
        assertEquals("Mac", profiles.load().getString("name"));
        assertTrue(profiles.changeAddress(MAC, LAN, MAC_ET, "easytier"));
        assertTrue(profiles.changeAddress(MAC, MAC_ET, OLD, "lan"));
        profiles.select(WIN);
        profiles = reopen(profiles);
        JSONObject win = profiles.load();
        assertEquals(ET, win.getString("address"));
        assertEquals(LAN, win.getJSONObject("addresses").getString("lan"));
        assertEquals("easytier", win.getString("networkMode"));
        assertEquals("test-win", win.getJSONObject("easytier").getString("secret"));
        assertEquals("token-" + WIN, win.getString("token"));
        assertFalse(ConnectionHistory.addresses(win).contains(OLD));
        profiles.select(MAC);
        JSONObject mac = profiles.load();
        assertEquals(OLD, mac.getString("address"));
        assertEquals("lan", mac.getString("networkMode"));
        assertEquals(MAC_ET, mac.getJSONObject("addresses").getString("easytier"));
        assertEquals("token-" + MAC, mac.getString("token"));
        assertEquals("test-mac", mac.getJSONObject("easytier").getString("secret"));
        JSONArray list = profiles.list();
        assertEquals(2, list.length());
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            assertEquals(4, item.length());
            for (String key : new String[]{"name", "networkMode", "address", "fingerprint"}) assertTrue(item.has(key));
        }
    }

    @Test public void rePairUpdatesOnlyTheSelectedRouteAndRotatesItsToken() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, LAN), network("win"), "lan");
        profiles.rename(WIN, " 我的主机 ");
        profiles.changeAddress(WIN, LAN, ET, "easytier");
        profiles.pair(connection(WIN.toUpperCase(java.util.Locale.ROOT), OLD).put("name", "重命名").put("token", "new"), "lan", null);
        assertEquals(1, profiles.list().length());
        JSONObject win = profiles.load();
        assertEquals("我的主机", win.getString("name"));
        assertEquals("new", win.getString("token"));
        assertEquals(ET, win.getJSONObject("addresses").getString("easytier"));
        assertEquals(OLD, win.getJSONObject("addresses").getString("lan"));
        assertEquals(LAN, win.getJSONArray("lanHistory").getString(1));
        assertEquals("win", profiles.et(WIN).getString("name"));
    }

    @Test public void aLateAddressProbeCannotChangeTheNewComputerOrAFresherRoute() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, LAN), null, "lan");
        profiles.pair(connection(MAC, LAN), "lan", null);
        assertFalse(profiles.changeAddress(WIN, LAN, OLD, "lan"));
        assertFalse(profiles.rememberLan(WIN, LAN));
        assertTrue(profiles.rememberLan(MAC, LAN));
        assertTrue(profiles.changeAddress(MAC, LAN, MAC_ET, "easytier"));
        assertFalse(profiles.changeAddress(MAC, LAN, OLD, "lan"));
        assertFalse(profiles.rememberLan(MAC, MAC_ET));
        assertEquals(MAC_ET, profiles.load().getString("address"));
        profiles.select(WIN);
        assertEquals(LAN, profiles.load().getString("address"));
    }

    @Test public void unpairedNetworkIsAnIndependentDraftAndNeverAutomaticallyImported() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(null, network("draft"), "easytier");
        assertNull(profiles.load());
        assertEquals("draft", profiles.et("").getString("name"));
        profiles.pair(connection(WIN, LAN), "lan", null);
        assertNull(profiles.et(WIN));
        profiles.saveEt(WIN, network("win"));
        profiles.saveEt("", network("failed"));
        profiles.pair(connection(MAC, LAN), "lan", null);
        assertNull(profiles.et(MAC));
        profiles.pair(connection(WIN, LAN), "lan", null);
        assertEquals("win", profiles.et(WIN).getString("name"));
        JSONObject submitted = profiles.et("");
        profiles.saveEt("", network("edited"));
        profiles.pair(connection(MAC, MAC_ET), "easytier", submitted);
        assertEquals("edited", profiles.et("").getString("name"));
        profiles.pair(connection(MAC, MAC_ET), "easytier", profiles.et(""));
        assertEquals("edited", profiles.et(MAC).getString("name"));
        assertNull(profiles.et(""));
        profiles.saveEt("", network("discard"));
        profiles.saveEt("", null);
        assertNull(profiles.et(""));
    }

    @Test public void removingLastComputerCannotRestoreLegacyCredentialsOrLeakRetainedEt() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, LAN), network("win"), "lan");
        profiles.pair(connection(MAC, LAN), "lan", null);
        profiles.remove(MAC);
        assertEquals(WIN, profiles.load().getString("fingerprint"));
        profiles.remove(WIN);
        profiles = reopen(profiles);
        assertNull(profiles.load());
        assertEquals(0, profiles.list().length());
        assertFalse(profiles.json().toString().contains("token-"));
        profiles.pair(connection(MAC, LAN), "lan", null);
        assertNull(profiles.et(MAC));
        profiles.pair(connection(WIN, LAN), "lan", null);
        assertEquals("win", profiles.et(WIN).getString("name"));
    }

    @Test public void invalidRequestsLeaveTheExistingComputerUnchanged() throws Exception {
        ComputerProfiles profiles = ComputerProfiles.migrate(connection(WIN, LAN), network("win"), "lan");
        String before = profiles.json().toString();
        assertThrows(Exception.class, () -> profiles.pair(connection(MAC, "http://example.test"), "lan", null));
        assertThrows(Exception.class, () -> profiles.pair(connection(MAC, LAN).put("token", ""), "lan", null));
        assertThrows(Exception.class, () -> profiles.changeAddress(WIN, LAN, OLD, "other"));
        assertThrows(Exception.class, () -> profiles.rename(WIN, "  "));
        assertThrows(Exception.class, () -> profiles.select(MAC));
        assertThrows(Exception.class, () -> profiles.saveEt(MAC, network("wrong")));
        assertEquals(before, profiles.json().toString());
    }
}
