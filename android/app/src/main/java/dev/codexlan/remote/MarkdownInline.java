package dev.codexlan.remote;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** Text and styling only. Rendering a link never grants file access or fetches a URL. */
final class MarkdownInline {
    private static final java.util.regex.Pattern ISSUE=java.util.regex.Pattern.compile(
        "https?://github\\.com/[\\w.-]+/[\\w.-]+/(?:issues|pull)/([1-9][0-9]*)/?(?:#(?:issuecomment|discussion_r|issue)-?[0-9]+)?(?![\\w/#?%-])",
        java.util.regex.Pattern.CASE_INSENSITIVE);
    static boolean issue(Run run) {
        if(run.link==null||!run.text.startsWith("#"))return false;
        java.util.regex.Matcher match=ISSUE.matcher(run.link);
        return match.matches()&&run.text.equals("#"+match.group(1));
    }

    // Prompts are literal text except explicit web links and GitHub references.
    // Preserve backticks, code examples, local paths and all other formatting.
    static List<Run> prompt(String s) {
        List<Run> runs=new ArrayList<>();
        StringBuilder plain=new StringBuilder();
        int end=s.length();
        for(int i=0;i<end;){
            char c=s.charAt(i);
            if(c=='`'){
                int n=count(s,i,end,c), close=codeEnd(s,i+n,end,n);
                int next=close<0?(n>=3?end:i+n):close+n;
                plain.append(s,i,next);i=next;continue;
            }
            if(c=='['){
                int middle=closing(s,i+1,end,'[',']');
                if(middle>i+1&&middle+1<end&&s.charAt(middle+1)=='('){
                    int close=closing(s,middle+2,end,'(',')');
                    if(close>=0){
                        String target=destination(s.substring(middle+2,close));
                        if((i==0||s.charAt(i-1)!='!'&&s.charAt(i-1)!='\\')&&webLink(target)){
                            flush(plain,0,null,runs);
                            runs.add(new Run(s.substring(i+1,middle),0,target));
                        }else plain.append(s,i,close+1);
                        i=close+1;continue;
                    }
                }
            }
            int next=rawIssue(s,i,end,0,plain,runs);
            if(next>i){i=next;continue;}
            plain.append(c);i++;
        }
        flush(plain,0,null,runs);
        return runs;
    }
    private static int rawIssue(String s,int i,int end,int style,StringBuilder plain,List<Run> runs){
        if(s.charAt(i)!='h'&&s.charAt(i)!='H')return i;
        if(i>0&&"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_./=@?%-".indexOf(s.charAt(i-1))>=0)return i;
        java.util.regex.Matcher match=ISSUE.matcher(s).region(i,end);
        if(!match.lookingAt())return i;
        flush(plain,style,null,runs);
        runs.add(new Run("#"+match.group(1),style,match.group()));
        return match.end();
    }
    static final int BOLD = 1, ITALIC = 2, STRIKE = 4, CODE = 8, IMAGE = 16;
    static final class Run {
        final String text, link;
        final int style;
        Run(String text, int style, String link) { this.text=text; this.style=style; this.link=link; }
        boolean has(int flag) { return (style & flag) != 0; }
    }

    static List<Run> parse(String source) {
        List<Run> runs = new ArrayList<>();
        parse(source, 0, source.length(), 0, null, 0, runs);
        return runs;
    }

    private static void flush(StringBuilder plain, int style, String link, List<Run> runs) {
        if (plain.length() == 0) return;
        runs.add(new Run(plain.toString(), style, link));
        plain.setLength(0);
    }

    private static void parse(String s, int start, int end, int style, String link, int depth, List<Run> runs) {
        if (depth >= 8) { runs.add(new Run(s.substring(start, end), style, link)); return; }
        StringBuilder plain = new StringBuilder();
        for (int i=start; i<end;) {
            char c=s.charAt(i);
            if(link==null){
                int next=rawIssue(s,i,end,style,plain,runs);
                if(next>i){i=next;continue;}
            }
            if (c=='\\' && i+1<end && punctuation(s.charAt(i+1))) {
                plain.append(s.charAt(i+1)); i+=2; continue;
            }
            if (c=='`') {
                int length=count(s,i,end,c), close=codeEnd(s,i+length,end,length);
                if (close<0) { plain.append(s,i,i+length); i+=length; continue; }
                String body=s.substring(i+length,close).replace('\n',' ');
                if (body.startsWith(" ") && body.endsWith(" ") && !body.trim().isEmpty())
                    body=body.substring(1,body.length()-1);
                flush(plain,style,link,runs);
                runs.add(new Run(body,style|CODE,link));
                i=close+length; continue;
            }
            boolean image=c=='!' && i+1<end && s.charAt(i+1)=='[';
            if (link==null && (image || c=='[')) {
                int label=i+(image?2:1);
                int middle=closing(s,label,end,'[',']');
                if (middle>=0 && middle+1<end && s.charAt(middle+1)=='(') {
                    int close=closing(s,middle+2,end,'(',')');
                    if (close>=0) {
                        String target=destination(s.substring(middle+2, close));
                        flush(plain,style,link,runs);
                        int flags=style | (image?IMAGE:0);
                        if (middle==label) runs.add(new Run(image?"图片":target,flags,target));
                        else parse(s,label,middle,flags,target,depth+1,runs);
                        i=close+1; continue;
                    }
                }
            }
            if (c=='<' && link==null && (s.regionMatches(true,i+1,"https://",0,8) || s.regionMatches(true,i+1,"http://",0,7))) {
                int close=closing(s,i+1,end,'<','>');
                if (close>0) {
                    String url=s.substring(i+1,close);
                    if (webLink(url)) {
                        flush(plain,style,link,runs);
                        runs.add(new Run(url,style,url));
                        i=close+1; continue;
                    }
                }
            }
            if (c=='*' || c=='_' || c=='~') {
                int length=count(s,i,end,c);
                boolean open=i+length<end && !Character.isWhitespace(s.charAt(i+length))
                    && (c!='_' || i==start || !Character.isLetterOrDigit(s.charAt(i-1)));
                if (open && (c=='~'?length==2:length<=3)) {
                    int close=emphasisEnd(s,i+length,end,c,length);
                    if (close>=0) {
                        flush(plain,style,link,runs);
                        int flag=c=='~'?STRIKE:length==3?BOLD|ITALIC:length==2?BOLD:ITALIC;
                        parse(s,i+length,close,style|flag,link,depth+1,runs);
                        i=close+length; continue;
                    }
                }
                plain.append(s,i,i+length); i+=length; continue;
            }
            if (c=='<' && (s.startsWith("<br>",i) || s.startsWith("<br/>",i) || s.startsWith("<br />",i))) {
                plain.append('\n'); i=s.indexOf('>',i)+1; continue;
            }
            plain.append(c); i++;
        }
        flush(plain,style,link,runs);
    }

    private static boolean punctuation(char c) {
        return c>='!'&&c<='/' || c>=':'&&c<='@' || c>='['&&c<='`' || c>='{'&&c<='~';
    }
    private static int count(String text, int index, int end, char marker) {
        int after=index+1;
        while (after<end && text.charAt(after)==marker) after++;
        return after-index;
    }
    private static int codeEnd(String text,int start,int end,int width) {
        for (int i=start; i<end;) {
            if (text.charAt(i)!='`') { i++; continue; }
            int size=count(text,i,end,'`');
            if (size==width) return i;
            i+=size;
        }
        return -1;
    }
    private static int emphasisEnd(String s, int start, int end, char marker, int width) {
        for (int i=start; i<end;) {
            char c=s.charAt(i);
            if (c=='\\') { i+=2; continue; }
            if (c=='`') {
                int n=count(s,i,end,c), close=codeEnd(s,i+n,end,n);
                i=close<0?i+n:close+n; continue;
            }
            if (c!=marker) { i++; continue; }
            int n=count(s,i,end,c);
            if ((n==width || n==3 && marker!='~') && !Character.isWhitespace(s.charAt(i-1))
                    && (marker!='_' || i+n==end || !Character.isLetterOrDigit(s.charAt(i+n)))) return i+n-width;
            i+=n;
        }
        return -1;
    }
    // Bound unmatched, possibly streamed link fragments. Nested (), [] and escaped
    // punctuation occur frequently in project filenames and stack traces.
    private static int closing(String text,int start,int end,char open,char close) {
        int level=0;
        for (int i=start; i<Math.min(end,start+4097); i++) {
            char c=text.charAt(i);
            if (c=='\n') return -1;
            if (c=='\\') { i++; continue; }
            if (c==open) level++;
            if (c==close && level--==0) return i;
        }
        return -1;
    }
    private static String destination(String raw) {
        String value=raw.trim();
        if (value.startsWith("<") && value.indexOf('>')>0) value=value.substring(1,value.indexOf('>'));
        else if (value.endsWith("\"") && value.indexOf(" \"")>0) value=value.substring(0,value.lastIndexOf(" \""));
        return value.replace("\\(", "(").replace("\\)", ")");
    }

    /** Explicitly exclude local/intent URIs, credentials, and ambiguous browser hosts. */
    static boolean webLink(String target) {
        if (target==null || target.length()>4096) return false;
        try {
            URI uri=new URI(target);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && uri.getHost()!=null && uri.getUserInfo()==null;
        } catch (java.net.URISyntaxException invalid) { return false; }
    }
}
