package dev.codexlan.remote;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class PairingPreviewTest {
    private final String pin = "a".repeat(64);
    private JSONObject code() throws Exception {
        return new JSONObject().put("address", "https://10.3.0.1:9443")
            .put("fingerprint", pin).put("code", "dont-display-code").put("networkMode", "existing");
    }
    @Test public void publicPreviewDistinguishesAddressOnlyCodes() throws Exception {
        PairingInfo info=PairingInfo.parse(code().toString(),0);
        assertTrue(PairingPreview.describe(info).contains("仅配对"));
        assertTrue(PairingPreview.describe(info).contains("入网并配对"));
        assertThrows(Exception.class,()->PairingPreview.checkTarget(info,pin));
        assertTrue(PairingPreview.describe(PairingInfo.parse(code().put("networkMode","lan").toString(),0)).contains("局域网"));
    }
    @Test public void previewOmitsCredentialsAndRejectsDifferentComputer() throws Exception {
        JSONObject et=new JSONObject().put("name","实验网").put("secret","dont-display-secret")
            .put("peers","tcp://example.test:1234\n\nudp://example.test:1234")
            .put("dhcp",true).put("networkCidr","10.3.0.1/24");
        PairingInfo info=PairingInfo.parse(code().put("networkMode","easytier").put("easytier",et).toString(),0);
        PairingPreview.checkTarget(info,"");
        PairingPreview.checkTarget(info,pin);
        assertThrows(Exception.class,()->PairingPreview.checkTarget(info,"b".repeat(64)));
        String summary=PairingPreview.describe(info);
        assertTrue(summary.contains("实验网 · 2 个节点"));
        assertTrue(summary.contains("DHCP"));
        assertFalse(summary.contains("dont-display"));
        assertFalse(summary.contains("example.test"));
        assertFalse(summary.contains(pin));
    }
}
