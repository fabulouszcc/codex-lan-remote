package dev.codexlan.remote;

import java.util.*;
import java.util.regex.*;

/** Shared block structure for native chat rendering and offline file previews. */
final class MarkdownContent {
    static final class Block {
        final String kind, text, language, marker;
        final List<List<String>> rows;
        final List<String> align;
        final int level;
        Block(String kind, String text, String language, List<List<String>> rows, List<String> align) {
            this(kind,text,language,rows,align,"",0);
        }
        Block(String kind, String text, String marker, int level) {
            this(kind,text,"",null,null,marker,level);
        }
        private Block(String kind, String text, String language, List<List<String>> rows,
                      List<String> align, String marker, int level) {
            this.kind=kind; this.text=text; this.language=language; this.rows=rows;
            this.align=align; this.marker=marker; this.level=level;
        }
    }
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.+)$");
    private static final Pattern LIST = Pattern.compile("^([ \\t]*)([-*+]|[0-9]{1,9}[.)])[ \\t]+(.+)$");
    private static final Pattern QUOTE = Pattern.compile("^ {0,3}>[ \\t]?(.*)$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private static final Pattern ALIGNMENT = Pattern.compile(":?-{1,}:?");
    static List<String> cells(String line){
        String value=line.trim();if(value.startsWith("|"))value=value.substring(1);if(value.endsWith("|")&&!value.endsWith("\\|"))value=value.substring(0,value.length()-1);
        List<String> out=new ArrayList<>();StringBuilder cell=new StringBuilder();int code=0;
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c=='\\'&&i+1<value.length()&&value.charAt(i+1)=='|'){cell.append('|');i++;continue;}
            if(c=='`'){int n=1;while(i+n<value.length()&&value.charAt(i+n)=='`')n++;if(code==0)code=n;else if(code==n)code=0;for(int j=0;j<n;j++)cell.append('`');i+=n-1;continue;}
            if(c=='|'&&code==0){out.add(cell.toString().trim());cell.setLength(0);}else cell.append(c);
        }out.add(cell.toString().trim());return out;
    }
    private static List<String> alignment(String line) {
        if (line.indexOf('|')<0 || line.indexOf('-')<0) return Collections.emptyList();
        List<String> result=new ArrayList<>();
        for (String cell:cells(line)) {
            if (!ALIGNMENT.matcher(cell).matches()) return Collections.emptyList();
            result.add(cell.startsWith(":")&&cell.endsWith(":")?"center":cell.endsWith(":")?"right":"left");
        }
        return result;
    }

    static List<Block> blocks(String source) {
        String[] lines=source.replace("\r\n","\n").replace('\r','\n').split("\n",-1);
        List<Block> out=new ArrayList<>();
        StringBuilder prose=new StringBuilder();
        for (int i=0; i<lines.length; i++) {
            String line=lines[i];
            if (line.trim().isEmpty()) { flush(out,prose); continue; }
            Matcher fence=FENCE.matcher(line);
            if (fence.matches()) {
                flush(out,prose);
                String mark=fence.group(1), language=fence.group(2).trim();
                int first=i+1;
                StringBuilder code=new StringBuilder();
                for (i++; i<lines.length; i++) {
                    String end=lines[i].trim();
                    if (end.startsWith(mark) && all(end,mark.charAt(0))) break;
                    if (i>first) code.append('\n');
                    code.append(lines[i]);
                }
                out.add(new Block("code",code.toString(),language,null,null)); continue;
            }
            if (line.indexOf('|')>=0 && i+1<lines.length) {
                List<String> align=alignment(lines[i+1]);
                if (!align.isEmpty()) {
                    List<String> header=cells(line);
                    if (header.size()==align.size()) {
                        flush(out,prose);
                        List<List<String>> rows=new ArrayList<>();
                        rows.add(header); i++;
                        while (i+1<lines.length && lines[i+1].contains("|") && !FENCE.matcher(lines[i+1]).matches()) {
                            List<String> row=cells(lines[i+1]);
                            if (row.size()>header.size()) break;
                            while (row.size()<header.size()) row.add("");
                            rows.add(row); i++;
                        }
                        out.add(new Block("table","","",rows,align)); continue;
                    }
                }
            }
            Matcher heading=HEADING.matcher(line), quote=QUOTE.matcher(line), list=LIST.matcher(line);
            if (heading.matches()) {
                flush(out,prose);
                out.add(new Block("heading",heading.group(2).replaceFirst("[ \\t]+#+[ \\t]*$",""),"",heading.group(1).length()));
            } else if (quote.matches()) {
                flush(out,prose);
                StringBuilder body=new StringBuilder(quote.group(1));
                while (i+1<lines.length && (quote=QUOTE.matcher(lines[i+1])).matches()) {
                    body.append('\n').append(quote.group(1)); i++;
                }
                out.add(new Block("quote",body.toString(),"",0));
            } else if (rule(line)) {
                flush(out,prose);
                out.add(new Block("rule","","",0));
            } else if (list.matches()) {
                flush(out,prose);
                int indent=list.group(1).replace("\t","    ").length();
                String marker=list.group(2), body=list.group(3);
                if (marker.length()==1) marker="•";
                if (body.startsWith("[ ] ") || body.startsWith("[x] ") || body.startsWith("[X] ")) {
                    marker=body.charAt(1)==' '?"☐":"☑"; body=body.substring(4);
                }
                out.add(new Block("list",body,marker,Math.min(6,indent/2)));
            } else {
                if (prose.length()>0) prose.append('\n');
                prose.append(line);
            }
        }
        flush(out,prose);
        return out;
    }

    private static boolean all(String text,char mark) {
        for (int i=0; i<text.length(); i++) if(text.charAt(i)!=mark) return false;
        return true;
    }
    private static boolean rule(String line) {
        String marks=line.replace(" ","").replace("\t","");
        return marks.length()>=3 && "-*_".indexOf(marks.charAt(0))>=0 && all(marks,marks.charAt(0));
    }
    private static void flush(List<Block> out,StringBuilder value) {
        if (value.length()>0) out.add(new Block("text",value.toString(),"",0));
        value.setLength(0);
    }

    // The offline document preview shares exactly the same plain text and formatting.
    // All markup here is chosen by the renderer. Destinations are never inserted in HTML.
    static String inline(String source) {
        StringBuilder html=new StringBuilder();
        for (MarkdownInline.Run run:MarkdownInline.parse(source)) {
            if (run.link!=null) html.append("<span class='link'>");
            if (run.has(MarkdownInline.BOLD)) html.append("<strong>");
            if (run.has(MarkdownInline.ITALIC)) html.append("<em>");
            if (run.has(MarkdownInline.STRIKE)) html.append("<del>");
            if (run.has(MarkdownInline.CODE)) html.append("<code>");
            html.append(OfficeContent.escape(run.text).replace("\n","<br>"));
            if (run.has(MarkdownInline.CODE)) html.append("</code>");
            if (run.has(MarkdownInline.STRIKE)) html.append("</del>");
            if (run.has(MarkdownInline.ITALIC)) html.append("</em>");
            if (run.has(MarkdownInline.BOLD)) html.append("</strong>");
            if (run.link!=null) html.append("</span>");
        }
        return html.toString();
    }
    static String html(String text) {
        StringBuilder out=new StringBuilder();
        for (Block block:blocks(text)) {
            switch (block.kind) {
                case "table":
                    out.append("<div class='wide'><table>");
                    for (int r=0; r<block.rows.size(); r++) {
                        out.append("<tr>");
                        List<String> row=block.rows.get(r);
                        String tag=r==0?"th":"td";
                        for (int c=0; c<block.align.size(); c++)
                            out.append('<').append(tag).append(" style='text-align:").append(block.align.get(c))
                                .append("'>").append(inline(row.get(c))).append("</").append(tag).append('>');
                        out.append("</tr>");
                    }
                    out.append("</table></div>"); break;
                case "code": out.append("<pre><code>").append(OfficeContent.escape(block.text)).append("</code></pre>"); break;
                case "quote": out.append("<blockquote>").append(inline(block.text)).append("</blockquote>"); break;
                case "rule": out.append("<hr>"); break;
                case "list": out.append("<p class='list'>").append(block.marker).append(" ").append(inline(block.text)).append("</p>"); break;
                case "heading":
                    out.append("<h").append(block.level).append('>').append(inline(block.text))
                        .append("</h").append(block.level).append('>'); break;
                default: out.append("<p>").append(inline(block.text)).append("</p>");
            }
        }
        return out.toString();
    }
}
