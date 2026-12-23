package dev.codexlan.remote;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.*;
import android.view.View;

/** Render parsed text as selectable spans. No automatic URL/HTML detection. */
final class DocumentStyle {
    interface Links {
        Runnable action(String location);
    }

    static CharSequence render(String value, int accent, int muted) {
        return render(value,accent,0x15888888,null);
    }

    static CharSequence render(String value, int accent, int codeColor, Links links) {
        return renderRuns(MarkdownInline.parse(value),accent,codeColor,links);
    }

    static CharSequence renderRuns(java.util.List<MarkdownInline.Run> runs,int accent,int codeColor,Links links) {
        SpannableStringBuilder out=new SpannableStringBuilder();
        boolean lastIssue=false;
        for (MarkdownInline.Run run:runs) {
            if (run.text.isEmpty()) continue;
            boolean issue=MarkdownInline.issue(run);
            if(lastIssue&&!Character.isWhitespace(run.text.charAt(0))&&(issue||Character.isLetterOrDigit(run.text.charAt(0))))out.append(issue?"  ":" ");
            lastIssue=issue;
            int start=out.length();
            out.append(run.text);
            if(issue){
                span(out,start,new BackgroundColorSpan((accent&0x00ffffff)|0x19000000));
                span(out,start,new StyleSpan(Typeface.BOLD));
            }
            if (run.has(MarkdownInline.BOLD)) span(out,start,new StyleSpan(Typeface.BOLD));
            if (run.has(MarkdownInline.ITALIC)) span(out,start,new StyleSpan(Typeface.ITALIC));
            if (run.has(MarkdownInline.STRIKE)) span(out,start,new StrikethroughSpan());
            if (run.has(MarkdownInline.CODE)) {
                span(out,start,new TypefaceSpan("monospace"));
                span(out,start,new RelativeSizeSpan(.90f));
                span(out,start,new BackgroundColorSpan(codeColor));
            }
            if (run.link!=null) {
                Runnable action=links==null?null:links.action(run.link);
                if (action!=null) {
                    span(out,start,new ClickableSpan() {
                        @Override public void onClick(View view) { action.run(); }
                        @Override public void updateDrawState(TextPaint paint) {
                            paint.setColor(accent);
                            paint.setUnderlineText(!issue);
                        }
                    });
                } else if (links==null) span(out,start,new ForegroundColorSpan(accent));
            }
        }
        return out;
    }

    private static void span(SpannableStringBuilder value,int start,Object span) {
        value.setSpan(span,start,value.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
