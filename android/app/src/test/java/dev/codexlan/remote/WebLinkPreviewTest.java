package dev.codexlan.remote;

import org.junit.Test;
import static org.junit.Assert.*;

public final class WebLinkPreviewTest {
    @Test public void githubIssueAndPullRequestUseActualDestination() {
        String target="https://GITHUB.com/fabulouszcc/codex-lan-remote/issues/2?view=all#issuecomment-123";
        WebLinkPreview issue=WebLinkPreview.from(target);
        assertEquals("github.com",issue.host);
        assertEquals(target,issue.target);
        assertEquals("fabulouszcc/codex-lan-remote  ·  Issue #2",issue.reference);
        assertTrue(issue.https);
        WebLinkPreview pr=WebLinkPreview.from("https://github.com/Example/Example.Repo/pull/19/");
        assertEquals("Example/Example.Repo  ·  PR #19",pr.reference);
    }

    @Test public void doNotAdvertiseGitHubFromLookalikeOrRewrittenPaths() {
        for(String url:new String[]{"https://github.com.example.org/team/repo/issues/2",
                "https://example.org/?go=https://github.com/team/repo/issues/2",
                "https://github.com:8080/team/repo/issues/2",
                "https://github.com/team/../issues/2",
                "https://github.com/team/repo/issues/%32",
                "https://github.com/team/repo/issues/2/new",
                "http://github.com/team/repo/issues/2"}){
            assertEquals("",WebLinkPreview.from(url).reference);
        }
    }

    @Test public void keepPortsAndOriginalAddressIncludingEscapes() {
        String raw="http://[::1]:9876/中文?a=1&ref=a%20b#fragment";
        WebLinkPreview link=WebLinkPreview.from(raw);
        assertEquals("[::1]:9876",link.host);
        assertEquals(raw,link.target);
        assertFalse(link.https);
        assertEquals("example.org",WebLinkPreview.from("https://example.org").host);
    }

    @Test public void invalidOrUnsupportedDestinationsStayOutOfSheet() {
        for(String url:new String[]{null,"","javascript:alert(1)","file:///tmp/x","intent://example.org",
                "https://github.com@invalid.test/org/repo/issues/9","https://example.org:65536/",
                "https://example.org/a b","https:///foo","https://example.org/"+"x".repeat(4100)})
            assertNull(WebLinkPreview.from(url));
    }
}
