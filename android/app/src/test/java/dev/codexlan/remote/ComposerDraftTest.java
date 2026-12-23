package dev.codexlan.remote;

import org.json.JSONObject;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class ComposerDraftTest {
    private ComposerDraft.File item(int n,long size)throws Exception{
        return new ComposerDraft.File("content://documents/example/"+n,"报告 "+n+".pdf",size);
    }
    private ComposerDraft.Skill skill(String id)throws Exception{
        return new ComposerDraft.Skill(new JSONObject().put("name","skills-"+id).put("id",id));
    }
    @Test public void metadataIsBoundedAndNeverUsesFilesystemPaths() throws Exception{
        for(String name:new String[]{"","../report.pdf","C:\\path.jpg","a\n.txt","a\u202e.jpg","NUL.txt",".env",".env.toml","secret.key","test.exe","a.txt.","a/abc","x".repeat(201),"文".repeat(66)+".md","%2Freport.pdf","line\u2028.txt"}){
            assertThrows(name,Exception.class,()->new ComposerDraft.File("content://x/photo",name,123));
        }
        for(String uri:new String[]{"file:///private/secret.doc","https://host/a.pdf","data:image/png;base64,xxx"})
            assertThrows(Exception.class,()->new ComposerDraft.File(uri,"a.pdf",8));
        assertThrows(Exception.class,()->item(1,0));
        assertThrows(Exception.class,()->item(1,ComposerDraft.ITEM_BYTES+1));
        assertEquals(-1,item(1,-1).size);
        assertEquals(200,new ComposerDraft.File("content://demo/1","x".repeat(196)+".txt",4).name.length());
        assertEquals("é.md",new ComposerDraft.File("content://demo/1","e\u0301.md",4).name);
    }
    @Test public void duplicateUrisAndSizeErrorsAreAtomic() throws Exception{
        ComposerDraft draft=new ComposerDraft();
        draft.add(Arrays.asList(item(1,ComposerDraft.ITEM_BYTES),item(2,ComposerDraft.ITEM_BYTES),item(1,12)));
        assertEquals(2,draft.files.size());
        assertThrows(Exception.class,()->draft.add(Collections.singletonList(item(3,4))));
        assertEquals(2,draft.files.size());
        for(int i=3;i<=8;i++)draft.add(Collections.singletonList(item(i,-1)));
        assertThrows(Exception.class,()->draft.add(Collections.singletonList(item(9,-1))));
        assertEquals(8,draft.files.size());
    }
    @Test public void unknownSizesAreStreamedAndEnforcedAtReadTime()throws Exception{
        byte[] input={0,1,2,3};
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        long[] progress={0};
        assertEquals(input.length,ComposerDraft.stream(new ByteArrayInputStream(input),out,-1,input.length,n->progress[0]=n));
        assertArrayEquals(input,out.toByteArray());
        assertEquals(4,progress[0]);
        for(long advertised:new long[]{2,5})assertThrows(Exception.class,()->ComposerDraft.stream(new ByteArrayInputStream(input),out,advertised,100,n->{}));
        assertThrows(Exception.class,()->ComposerDraft.stream(new ByteArrayInputStream(input),out,-1,3,n->{}));
        assertThrows(Exception.class,()->ComposerDraft.stream(new ByteArrayInputStream(new byte[0]),out,-1,10,n->{}));
    }
    @Test public void acceptedSnapshotOnlyRemovesItsOwnAttachmentsAndSkill()throws Exception{
        ComposerDraft draft=new ComposerDraft();
        draft.add(Collections.singletonList(item(1,23)));
        draft.skill=skill("previous");
        ComposerDraft sent=draft.snapshot();
        draft.add(Collections.singletonList(item(2,42)));
        draft.skill=skill("next");
        draft.accepted(sent);
        ComposerDraft restored=ComposerDraft.restore(new JSONObject(draft.json().toString()));
        assertEquals("next",restored.skill.id);
        assertEquals(1,restored.files.size());
        assertEquals(item(2,42).uri,restored.files.get(0).uri);
        assertEquals(42,restored.files.get(0).size);
        restored.accepted(restored.snapshot());
        assertTrue(restored.empty());
    }
    @Test public void featureFlagsFailClosedAndNeverDropAnAttachmentSilently() throws Exception{
        ComposerDraft draft=new ComposerDraft();
        assertTrue(draft.blocked(null,"queue").isEmpty());
        draft.add(Collections.singletonList(item(1,3)));
        assertFalse(draft.blocked(null,"start").isEmpty());
        JSONObject caps=new JSONObject().put("attachments",true);
        JSONObject thread=new JSONObject().put("capabilities",caps);
        assertEquals("",draft.blocked(thread,"start"));
        assertFalse(draft.blocked(thread,"queue").isEmpty());
        caps.put("queueAttachments",true);
        assertEquals("",draft.blocked(thread,"queue"));
        draft.skill=skill("abc");
        assertFalse(draft.blocked(thread,"start").isEmpty());
        caps.put("skills",true);
        assertEquals("",draft.blocked(thread,"steer"));
        assertFalse(draft.blocked(thread,"queue").isEmpty());
    }
    @Test public void slashCommandsDoNotCapturePathsOrOrdinaryMessages(){
        assertTrue(SlashCommands.suggesting("/"));
        assertTrue(SlashCommands.matches("/Pr","Presentations"));
        assertTrue(SlashCommands.matches("/数据","数据分析"));
        assertEquals("status",SlashCommands.action("/STATUS "));
        assertEquals("",SlashCommands.action("/status argument"));
        assertEquals("",SlashCommands.action("/random"));
        assertFalse(SlashCommands.suggesting("/Users/name/project"));
        assertFalse(SlashCommands.suggesting("please /model"));
    }
}
