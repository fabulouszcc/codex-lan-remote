package dev.codexlan.remote;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class PairingInfoTest {
    private static JSONObject base() throws Exception {
        return new JSONObject().put("address","https://10.80.0.1:9443")
            .put("fingerprint","b".repeat(64)).put("code","test_token")
            .put("expiresAt","2100-01-01T00:00:00Z");
    }

    private static JSONObject network() throws Exception {
        JSONObject et=new JSONObject().put("name","测试网络").put("secret"," 示例密钥 ")
            .put("dhcp",true).put("networkCidr","10.80.0.1/24")
            .put("peers","tcp://relay.example:11010\nudp://192.0.2.2:11010");
        return base().put("networkMode","easytier").put("easytier",et);
    }

    @Test public void networkImportDistinguishesPairOnlyFromAnActualProfile() throws Exception {
        for(String mode:new String[]{"existing","lan",null}){
            String payload=base().put("networkMode",mode).toString();
            assertNull(PairingInfo.parse(payload,0).easytier);
            Exception error=assertThrows(Exception.class,()->PairingInfo.parseEasyTier(payload,0));
            assertTrue(error.getMessage().contains("仅配对码"));
            assertTrue(error.getMessage().contains("入网并配对"));
        }
    }

    @Test public void validatedNetworkRoundTripPreservesOnlyImportFieldsAndRechecksExpiry() throws Exception {
        JSONObject payload=network();
        payload.getJSONObject("easytier").put("ignored","private");
        PairingInfo info=PairingInfo.parseEasyTier(payload.toString(),0);
        String result=info.json().toString();
        PairingInfo returned=PairingInfo.parseEasyTier(result,info.expiresAt-1);
        assertEquals(" 示例密钥 ",returned.easytier.getString("secret"));
        assertEquals("10.80.0.1/24",returned.easytier.getString("networkCidr"));
        assertTrue(returned.easytier.getBoolean("dhcp"));
        assertFalse(returned.easytier.has("ignored"));
        assertFalse(returned.easytier.has("cidr"));
        assertTrue(assertThrows(Exception.class,()->PairingInfo.parseEasyTier(result,info.expiresAt))
            .getMessage().contains("过期"));
    }

    @Test public void importSupportsBundledStaticAddressesAndRejectsMissingOrMismatchedProfiles() throws Exception {
        JSONObject payload=network();
        JSONObject et=payload.getJSONObject("easytier");
        et.remove("dhcp");et.remove("networkCidr");et.put("cidr","10.80.0.2/24");
        assertEquals("10.80.0.2/24",PairingInfo.parseEasyTier(payload.toString(),0).easytier.getString("cidr"));
        payload.put("networkMode","existing");
        assertThrows(Exception.class,()->PairingInfo.parseEasyTier(payload.toString(),0));
        payload.put("networkMode","easytier").remove("easytier");
        assertThrows(Exception.class,()->PairingInfo.parseEasyTier(payload.toString(),0));
    }

    @Test public void invalidUrlsDoNotEchoPrivateInputInCameraHints() throws Exception {
        JSONObject payload=network();
        payload.getJSONObject("easytier").put("peers","tcp://private node:11010");
        Exception peer=assertThrows(Exception.class,()->PairingInfo.parseEasyTier(payload.toString(),0));
        assertFalse(peer.getMessage().contains("private"));
        payload.put("address","https://private host:9443");
        Exception address=assertThrows(Exception.class,()->PairingInfo.parseEasyTier(payload.toString(),0));
        assertFalse(address.getMessage().contains("private"));
    }

    @Test public void denseDesktopUtf8CodeWorksForCameraAndImageSelection() throws Exception {
        JSONObject payload=network();
        StringBuilder peers=new StringBuilder();
        for(int i=0;i<16;i++){
            if(i>0)peers.append('\n');
            peers.append("tcp://relay-").append(i).append(".example:11010");
        }
        payload.getJSONObject("easytier").put("peers",peers.toString()).put("secret","示例".repeat(140));
        // Match the desktop's UTF-8 byte-mode QR without an ECI header.
        byte[] utf8=payload.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(utf8.length>1500&&utf8.length<=1800);
        int size=960;
        BitMatrix bits=new QRCodeWriter().encode(new String(utf8,StandardCharsets.ISO_8859_1),
            BarcodeFormat.QR_CODE,size,size,Collections.singletonMap(EncodeHintType.ERROR_CORRECTION,ErrorCorrectionLevel.M));
        byte[] gray=new byte[size*size];
        int[] rgb=new int[size*size];
        for(int y=0;y<size;y++)for(int x=0;x<size;x++){
            boolean black=bits.get(x,y);
            gray[y*size+x]=(byte)(black?0:255);
            rgb[y*size+x]=black?0xff000000:0xffffffff;
        }
        for(String decoded:new String[]{PairingQr.grayscale(gray,size,size),PairingQr.pixels(rgb,size,size)}){
            PairingInfo info=PairingInfo.parseEasyTier(decoded,0);
            assertEquals("测试网络",info.easytier.getString("name"));
            assertEquals(peers.toString(),info.easytier.getString("peers"));
            assertEquals("示例".repeat(140),info.easytier.getString("secret"));
        }
    }
}
