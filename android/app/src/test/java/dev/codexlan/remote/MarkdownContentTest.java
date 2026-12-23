package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class MarkdownContentTest {
    private static String visible(String source) {
        StringBuilder out=new StringBuilder();
        for (MarkdownInline.Run run:MarkdownInline.parse(source)) out.append(run.text);
        return out.toString();
    }

    @Test public void headingsQuotesListsAndParagraphsKeepTheirOrder() {
        List<MarkdownContent.Block> blocks=MarkdownContent.blocks(
            "## 安装 ##\n\n第一段\n第二行\n\n1. 打开应用\n  - [x] 连接\n  - [ ] 更新\n> 提示\n> 第二行\n---\n完成");
        assertEquals(8,blocks.size());
        assertEquals("heading",blocks.get(0).kind);
        assertEquals(2,blocks.get(0).level);
        assertEquals("安装",blocks.get(0).text);
        assertEquals("第一段\n第二行",blocks.get(1).text);
        assertEquals("1.",blocks.get(2).marker);
        assertEquals(1,blocks.get(3).level);
        assertEquals("☑",blocks.get(3).marker);
        assertEquals("☐",blocks.get(4).marker);
        assertEquals("提示\n第二行",blocks.get(5).text);
        assertEquals("rule",blocks.get(6).kind);
        assertEquals("完成",blocks.get(7).text);
    }

    @Test public void codeIsLiteralAndPreservesLeadingBlankLinesAndIndent() {
        MarkdownContent.Block code=MarkdownContent.blocks("~~~~sh\r\n\r\n  echo '**literal**'\r\n~~~\r\n~~~~").get(0);
        assertEquals("sh",code.language);
        assertEquals("\n  echo '**literal**'\n~~~",code.text);
        assertEquals("\ntext\n",MarkdownContent.blocks("```\n\ntext\n").get(0).text);
        assertEquals("x `**b**` y",visible("x `` `**b**` `` y"));
    }

    @Test public void emphasisAndMarkdownDelimitersStayOutOfDisplayedProse() {
        String source="**这里有 *强调* 和 `a_b_c`**，~~旧~~ [**新版**](https://example.com/guide_(a))";
        assertEquals("这里有 强调 和 a_b_c，旧 新版",visible(source));
        List<MarkdownInline.Run> runs=MarkdownInline.parse(source);
        assertTrue(runs.get(1).has(MarkdownInline.BOLD));
        assertTrue(runs.get(1).has(MarkdownInline.ITALIC));
        assertTrue(runs.get(runs.size()-1).has(MarkdownInline.BOLD));
        assertEquals("https://example.com/guide_(a)",runs.get(runs.size()-1).link);
        assertEquals("host_name_value *文本*\n第二行",visible("host_name_value \\*文本\\*<br>第二行"));
    }

    @Test public void streamedFragmentsRemainReadableAndDoNotLoseBodyText() {
        assertEquals("先 **下载",visible("先 **下载"));
        assertEquals("[文本](https://ex",visible("[文本](https://ex"));
        assertEquals("`git status",visible("`git status"));
        assertEquals("图片说明",visible("![图片说明](/tmp/a (1).png)"));
        assertEquals("文档",visible("[文档](</tmp/报告 最终版.md>)"));
        assertEquals("1 < 2 && 3 > 2",visible("1 < 2 && 3 > 2"));
    }

    @Test public void externalLinksMustBeUnambiguousWebUrls() {
        assertTrue(MarkdownInline.webLink("https://example.com/path?q=1"));
        assertTrue(MarkdownInline.webLink("http://example.com:8080"));
        assertFalse(MarkdownInline.webLink("file:///tmp/photo.png"));
        assertFalse(MarkdownInline.webLink("intent://app"));
        assertFalse(MarkdownInline.webLink("javascript:alert(1)"));
        assertFalse(MarkdownInline.webLink("https://example.com@other.example/path"));
        assertFalse(MarkdownInline.webLink("https://example.com\nother"));
        String html=MarkdownContent.html("![图片](https://example.com/private.jpg)\n[**标签**](javascript:alert(1))");
        assertTrue(html.contains("<strong>标签</strong>"));
        assertFalse(html.contains("private.jpg"));
        assertFalse(html.contains("javascript:"));
    }

    @Test public void localLinksReuseOnlyAuthorizedFileReferences() throws Exception {
        JSONObject report=new JSONObject().put("id","r").put("path","/tmp/A+B 1.md");
        JSONObject source=new JSONObject().put("id","s").put("path","C:\\project\\Main.java");
        JSONObject extra=new JSONObject().put("id","x").put("path","/tmp/extra.png");
        JSONArray raw=new JSONArray().put(report).put(source).put(extra);
        MarkdownFiles files=new MarkdownFiles(raw);
        assertNull(files.find("file://other/tmp/A+B%201.md"));
        assertNull(files.find("/other/A+B%201.md"));
        assertSame(report,files.find("/tmp/A+B%201.md"));
        assertSame(report,files.find("/tmp/A+B 1.md"));
        assertSame(source,files.find("c:/project/main.java:32:1"));
        assertEquals(1,files.remaining().length());
        assertSame(extra,files.remaining().get(0));
        assertEquals(3,raw.length());
    }
}
