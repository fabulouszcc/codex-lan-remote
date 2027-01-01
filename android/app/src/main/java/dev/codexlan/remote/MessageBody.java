package dev.codexlan.remote;

import android.content.*;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native chat typography. No WebView, automatic file requests, HTML or remote resources. */
final class MessageBody {
    private final Context context;
    private final int foreground, muted, surface, border, accent;
    private final DocumentStyle.Links links;
    private TextView prose;
    private CharSequence styled;

    static JSONArray add(Context context,LinearLayout parent,String body,int foreground,int muted,
                         JSONArray files,Consumer<JSONObject> open,ReplyAnimator reply) {
        MarkdownFiles references=new MarkdownFiles(files);
        MessageBody renderer=new MessageBody(context,foreground,muted,references,open);
        List<ReplyAnimator.Block> blocks=reply==null?null:new java.util.ArrayList<>();
        String previous="";
        for (MarkdownContent.Block block:MarkdownContent.blocks(body)) {
            int gap=previous.isEmpty()?0:block.kind.equals("heading")?18:
                previous.equals("heading")?8:block.kind.equals("list") && previous.equals("list")?5:12;
            LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,
                block.kind.equals("rule")?renderer.dp(1):-2);
            space.topMargin=renderer.dp(gap);
            renderer.prose=null;
            renderer.styled=null;
            View child=renderer.block(block);
            parent.addView(child,space);
            if(blocks!=null){
                boolean atomic=renderer.prose==null||"table".equals(block.kind);
                blocks.add(new ReplyAnimator.Block(child,atomic?null:renderer.prose,atomic?null:renderer.styled));
            }
            previous=block.kind;
        }
        if(reply!=null)reply.bind(parent,blocks);
        return references.remaining();
    }

    private MessageBody(Context c,int foreground,int muted,MarkdownFiles files,Consumer<JSONObject> open) {
        this.context=c; this.foreground=foreground; this.muted=muted;
        boolean dark=UiPalette.of(c).dark;
        surface=dark?0xff232323:0xfff7f7f8;
        border=dark?0xff393939:0xffe5e5e7;
        accent=dark?0xff9cc9ff:0xff135da5;
        links=target->{
            if (MarkdownInline.webLink(target)) return ()->webLink(context,target);
            JSONObject file=open==null?null:files.find(target);
            return file==null?null:()->open.accept(file);
        };
    }

    private int dp(int units) { return Math.round(context.getResources().getDisplayMetrics().density*units); }
    private TextView text(int size,int color) {
        TextView view=new TextView(context);view.setTypeface(TranscriptFont.body());
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(3),1.10f);
        return view;
    }
    private TextView rich(String source,int size) {
        TextView view=text(size,foreground);
        CharSequence content=DocumentStyle.render(source,accent,0x25888888,links);
        prose=view;
        styled=content;
        selectable(view,content);
        return view;
    }
    static void prompt(TextView view,String source){
        Context context=view.getContext();
        selectable(view,DocumentStyle.renderRuns(MarkdownInline.prompt(source),UiPalette.of(context).accent,
            0x25888888,target->MarkdownInline.webLink(target)?()->webLink(context,target):null));
    }
    private static void selectable(TextView view,CharSequence content){
        view.setTextIsSelectable(true);
        if (content instanceof Spanned && ((Spanned)content).getSpans(0,content.length(),ClickableSpan.class).length>0)
            view.setMovementMethod(LinkMovementMethod.getInstance());
        view.setText(content);
    }
    private View block(MarkdownContent.Block block) {
        switch (block.kind) {
            case "heading": {
                TextView title=rich(block.text,block.level==1?22:block.level==2?20:block.level==3?18:16);
                title.setTypeface(TranscriptFont.body(),Typeface.BOLD);
                title.setAccessibilityHeading(true);
                return title;
            }
            case "code": return code(block);
            case "table": return table(block);
            case "rule": {
                View rule=new View(context);
                rule.setBackgroundColor(border);
                return rule;
            }
            case "list": {
                LinearLayout row=new LinearLayout(context);
                row.setPadding(dp(block.level*14),0,0,0);
                TextView marker=text(16,foreground);
                marker.setText(block.marker);
                marker.setMinWidth(dp(21));
                marker.setGravity(Gravity.END);
                marker.setPadding(0,0,dp(8),0);
                row.addView(marker);
                row.addView(rich(block.text,16),new LinearLayout.LayoutParams(0,-2,1));
                return row;
            }
            case "quote": {
                LinearLayout row=new LinearLayout(context);
                View bar=new View(context); bar.setBackgroundColor(border);
                row.addView(bar,new LinearLayout.LayoutParams(dp(3),-1));
                TextView quote=rich(block.text,16);
                quote.setPadding(dp(12),dp(2),0,dp(2));
                quote.setTextColor(muted);
                row.addView(quote,new LinearLayout.LayoutParams(0,-2,1));
                return row;
            }
            default: return paragraph(block.text);
        }
    }

    private View paragraph(String source) {
        if (source.startsWith("![")) {
            List<MarkdownInline.Run> runs=MarkdownInline.parse(source);
            if (runs.size()==1 && runs.get(0).has(MarkdownInline.IMAGE)) {
                MarkdownInline.Run image=runs.get(0);
                Runnable action=links.action(image.link);
                if (action!=null) {
                    TextView tile=text(15,foreground);
                    tile.setMinHeight(dp(52));
                    tile.setText(image.text);
                    tile.setBackground(box());
                    tile.setGravity(Gravity.CENTER_VERTICAL);
                    tile.setPadding(dp(14),dp(8),dp(14),dp(8));
                    icon(tile,"image",20);
                    tile.setContentDescription("查看图片，"+image.text);
                    tile.setOnClickListener(v->action.run());
                    return tile;
                }
            }
        }
        return rich(source,16);
    }

    private View table(MarkdownContent.Block block) {
        HorizontalScrollView scroll=new HorizontalScrollView(context);
        scroll.setFillViewport(true);
        scroll.setContentDescription("表格，可左右滑动查看全部列");
        TableLayout table=new TableLayout(context);
        table.setStretchAllColumns(true);
        for (int r=0; r<block.rows.size(); r++) {
            TableRow row=new TableRow(context);
            for (int col=0; col<block.align.size(); col++) {
                TextView cell=rich(block.rows.get(r).get(col),14);
                cell.setMinWidth(dp(72));
                cell.setMaxWidth(dp(232));
                cell.setPadding(dp(8),dp(9),dp(12),dp(9));
                String align=block.align.get(col);
                cell.setGravity(Gravity.TOP | ("right".equals(align)?Gravity.END:
                    "center".equals(align)?Gravity.CENTER_HORIZONTAL:Gravity.START));
                if (r==0) cell.setTypeface(TranscriptFont.body(),Typeface.BOLD);
                row.addView(cell,new TableRow.LayoutParams(-2,-2));
            }
            table.addView(row);
            View divider=new View(context); divider.setBackgroundColor(border);
            table.addView(divider,new TableLayout.LayoutParams(-1,dp(1)));
        }
        scroll.addView(table);
        return scroll;
    }

    private GradientDrawable box() {
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(surface);
        shape.setStroke(dp(1),border);
        shape.setCornerRadius(dp(12));
        return shape;
    }
    private void icon(TextView view,String name,int size) {
        UiIcon icon=new UiIcon(name,muted);
        icon.setBounds(0,0,dp(size),dp(size));
        view.setCompoundDrawablesRelative(icon,null,null,null);
        view.setCompoundDrawablePadding(dp(6));
    }
    private View code(MarkdownContent.Block block) {
        LinearLayout panel=new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(box());
        panel.setPadding(dp(14),0,dp(6),dp(12));
        LinearLayout top=new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=text(12,muted);
        label.setText(block.language.isEmpty()?"代码":block.language);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        TextView copy=text(12,muted);
        copy.setText("复制");
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setContentDescription("复制代码");
        copy.setPadding(dp(8),0,dp(8),0);
        icon(copy,"copy",15);
        top.addView(copy,new LinearLayout.LayoutParams(-2,dp(44)));
        Runnable reset=()->{copy.setText("复制"); icon(copy,"copy",15);};
        copy.setOnClickListener(v->{
            copy("代码",block.text);
            copy.setText("已复制"); icon(copy,"check",15);
            copy.removeCallbacks(reset);
            copy.postDelayed(reset,1600);
        });
        panel.addView(top);
        HorizontalScrollView scroll=new HorizontalScrollView(context);
        TextView code=text(14,foreground);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        code.setText(block.text);
        code.setPadding(0,0,dp(8),dp(4));
        scroll.addView(code);
        panel.addView(scroll);
        return panel;
    }

    private void copy(String label,String value) {
        ClipboardManager clipboard=(ClipboardManager)context.getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(label,value));
    }
    static void webLink(Context context,String target) {
        WebLinkPreview link=WebLinkPreview.from(target);
        if(link==null){
            Toast.makeText(context,"无法识别链接地址",Toast.LENGTH_SHORT).show();
            return;
        }
        UiPalette colors=UiPalette.of(context);
        int unit=Math.round(context.getResources().getDisplayMetrics().density*2);
        LinearLayout card=new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(7*unit,7*unit,7*unit,7*unit);
        GradientDrawable frame=new GradientDrawable();
        frame.setColor(colors.dark?0xff303030:0xfff5f5f6);
        frame.setCornerRadius(8*unit);
        card.setBackground(frame);

        TextView host=new TextView(context);
        host.setTypeface(TranscriptFont.body(),Typeface.BOLD);
        host.setTextSize(16);
        host.setTextColor(colors.foreground);
        host.setTextDirection(View.TEXT_DIRECTION_LTR);
        host.setText(link.host);
        UiIcon globe=new UiIcon("globe",colors.muted);
        globe.setBounds(0,0,9*unit,9*unit);
        host.setCompoundDrawablesRelative(globe,null,null,null);
        host.setCompoundDrawablePadding(4*unit);
        card.addView(host);
        if(!link.reference.isEmpty()){
            TextView ref=new TextView(context);
            ref.setTypeface(TranscriptFont.body());
            ref.setText(link.reference);
            ref.setTextSize(14);
            ref.setTextColor(colors.accent);
            ref.setTextDirection(View.TEXT_DIRECTION_LTR);
            ref.setPadding(0,4*unit,0,0);
            card.addView(ref);
        }
        TextView address=new TextView(context);
        address.setTypeface(TranscriptFont.body());
        address.setTextColor(colors.muted);
        address.setTextDirection(View.TEXT_DIRECTION_LTR);
        address.setTextIsSelectable(true);
        address.setTextSize(14);
        address.setPadding(0,4*unit,0,0);
        address.setLineSpacing(unit,1.04f);
        address.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        address.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        address.setText(link.target);
        address.setMaxLines(3);
        address.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(address);
        TextView expand=new TextView(context);
        expand.setTypeface(TranscriptFont.body());
        expand.setTextColor(colors.accent);
        expand.setTextSize(14);
        expand.setText("查看完整地址");
        expand.setGravity(Gravity.CENTER_VERTICAL);
        expand.setMinHeight(24*unit);
        expand.setVisibility(View.GONE);
        expand.setFocusable(true);
        expand.setOnClickListener(v->{
            boolean more=address.getMaxLines()==3;
            address.setEllipsize(more?null:TextUtils.TruncateAt.END);
            address.setMaxLines(more?Integer.MAX_VALUE:3);
            expand.setText(more?"收起地址":"查看完整地址");
        });
        address.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            android.text.Layout layout=address.getLayout();
            if(layout==null||address.getMaxLines()!=3)return;
            int last=layout.getLineCount()-1;
            // Selectable text can retain all lines in a DynamicLayout even when the view clips them.
            boolean clipped=last>=3||(last>=0&&layout.getEllipsisCount(last)>0);
            expand.setVisibility(clipped?View.VISIBLE:View.GONE);
        });
        card.addView(expand);

        AppSheet sheet=new AppSheet(context,"打开外部链接","external").content(card);
        if(!link.https)sheet.message("此链接使用未加密的 HTTP 连接");
        sheet.validate("继续打开",()->{
                try {
                    Intent browse=new Intent(Intent.ACTION_VIEW,Uri.parse(link.target).normalizeScheme())
                            .addCategory(Intent.CATEGORY_BROWSABLE);
                    context.startActivity(browse);
                    return true;
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    Toast.makeText(context,"无法打开链接，可复制后使用浏览器查看",Toast.LENGTH_SHORT).show();
                    return false;
                }
            }).secondary("复制链接",()->{
                context.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("链接",link.target));
                if(android.os.Build.VERSION.SDK_INT<33)Toast.makeText(context,"链接已复制",Toast.LENGTH_SHORT).show();
            }).cancel("取消").show();
    }
}

/** Derive the label from the destination only, without resolving it or trusting the Markdown text. */
final class WebLinkPreview {
    private static final Pattern GITHUB=Pattern.compile(
        "^/([a-zA-Z0-9_-]+)/([a-zA-Z0-9_.-]+)/(issues|pull)/([1-9][0-9]*)/?$");
    final String target,host,reference;
    final boolean https;

    private WebLinkPreview(String target,URI uri) {
        this.target=target;
        https="https".equalsIgnoreCase(uri.getScheme());
        String name=uri.getHost().toLowerCase(Locale.ROOT);
        if(name.contains(":")&&!name.startsWith("["))name="["+name+"]";
        host=name+(uri.getPort()<0?"":":"+uri.getPort());
        Matcher match=GITHUB.matcher(uri.getRawPath());
        if(https&&"github.com".equals(name)&&(uri.getPort()<0||uri.getPort()==443)
                &&match.matches()&&!match.group(2).equals(".")&&!match.group(2).equals("..")){
            reference=match.group(1)+"/"+match.group(2)+"  ·  "+
                ("issues".equals(match.group(3))?"Issue":"PR")+" #"+match.group(4);
        }else reference="";
    }
    static WebLinkPreview from(String target){
        if(!MarkdownInline.webLink(target))return null;
        URI parsed=URI.create(target);
        if(parsed.getPort()>65535)return null;
        return new WebLinkPreview(target,parsed);
    }
}
