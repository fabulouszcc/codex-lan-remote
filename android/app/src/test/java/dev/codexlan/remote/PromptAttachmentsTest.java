package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class PromptAttachmentsTest {
    private JSONObject ref(String id,String kind)throws Exception {
        return new JSONObject().put("id",id).put("kind",kind).put("name","same.png");
    }
    @Test public void photosAndCardsKeepTheirOwnOrderAndDistinctIds()throws Exception{
        JSONObject first=ref("a","image"),second=ref("b","image"),card=ref("c","document");
        JSONArray refs=new JSONArray().put(first).put(card).put(ref("a","image")).put(second).put(card);
        PromptAttachments prompt=new PromptAttachments(refs);
        assertEquals(2,prompt.photos.length());
        assertSame(first,prompt.photos.get(0));
        assertSame(second,prompt.photos.get(1));
        assertEquals(1,prompt.files.length());
        assertSame(card,prompt.files.get(0));
        assertEquals(5,refs.length());
    }
    @Test public void onlyExplicitUsableImageRefsAutoload()throws Exception{
        PromptAttachments prompt=new PromptAttachments(new JSONArray().put(JSONObject.NULL)
            .put(ref("","image")).put(ref("a","text")).put(ref("b","document")));
        assertEquals(0,prompt.photos.length());
        assertEquals(3,prompt.files.length());
        assertEquals("附件",prompt.caption("","附件"));
    }
    @Test public void photoOnlySuppressesSyntheticCaptionButKeepsActualText()throws Exception{
        PromptAttachments p=new PromptAttachments(new JSONArray().put(ref("a","image")));
        String header="# Files mentioned by the user:\n\n## same.png: /tmp/same.png\nImage attachment: true\n\n## My request:\n";
        String marker="<image name=\"Image #1\" path=\"/tmp/same.png\"></image>";
        for(String raw:new String[]{"",header,header+marker,marker,"  \n"}){
            assertEquals("",p.caption(raw,ChatRows.bubbleText(raw)));
        }
        for(String text:new String[]{"附件","测试手机图片发送","第一行\n\n第二行"}){
            String raw=header+text+"\n"+marker;
            assertEquals(text,p.caption(raw,ChatRows.bubbleText(raw)));
            assertEquals(text,p.caption(text,ChatRows.bubbleText(text)));
        }
    }
}
