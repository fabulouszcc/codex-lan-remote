package dev.codexlan.remote;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native transcript UI. Thread id and channel are captured at bind time. */
final class ConversationViews {
    private final Context context;
    private final UiPalette colors;
    private final ChatFiles files;

    ConversationViews(Context context,ChatFiles files) {
        this.context=context;
        this.files=files;
        colors=UiPalette.of(context);
    }
    private int dp(int n){return Math.round(context.getResources().getDisplayMetrics().density*n);}
    private LinearLayout column(){
        LinearLayout box=new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }
    private TextView label(String text,int size,int color) {
        TextView view=new TextView(context);view.setTypeface(TranscriptFont.body());
        view.setText(text);view.setTextSize(size);view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }
    private GradientDrawable background(int color,int radius){
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;
    }
    private ImageView glyph(String name,int color){
        ImageView image=new ImageView(context);image.setImageDrawable(new UiIcon(name,color));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return image;
    }
    private View copyButton(String content) {
        ImageView copy=glyph("copy",colors.muted);
        copy.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        copy.setContentDescription("复制回复");
        copy.setFocusable(true);copy.setPadding(0,dp(11),dp(22),dp(11));
        copy.setOnClickListener(v->{
            context.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Codex",content));
            copy.setImageDrawable(new UiIcon("check",colors.accent));
            copy.postDelayed(()->copy.setImageDrawable(new UiIcon("copy",colors.muted)),1400);
        });
        return copy;
    }
    View message(JSONObject data,boolean user,String threadId,RemoteApi api,ReplyAnimator reply){
        String raw=data.optString("text");
        String content=user&&!raw.isEmpty()?ChatRows.bubbleText(raw):ChatRows.displayText(raw);
        JSONArray attachments=data.optJSONArray("files");
        LinearLayout wrapper=column(),body=column();
        boolean question="async".equals(data.optString("delivery")) || data.optJSONArray("questions")!=null;
        if(user){
            if(attachments!=null&&attachments.length()>0&&api!=null){
                PromptAttachments sent=new PromptAttachments(attachments);
                files.promptPhotos(wrapper,sent.photos,threadId,api);
                content=sent.caption(raw,content);
                attachments=sent.files;
            }
            body.setBackground(background(colors.dark?0xff1a4075:0xffdceaff,20));
            body.setPadding(dp(15),dp(10),dp(15),dp(10));
            JSONArray quotes=data.optJSONArray("quotes");
            if(quotes!=null)for(int i=0;i<quotes.length();i++){
                TextView quote=label(quotes.optString(i),14,colors.dark?0xffc4d9f7:0xff395673);
                quote.setBackground(background(colors.dark?0x24000000:0x10ffffff,9));
                quote.setPadding(dp(10),dp(7),dp(10),dp(7));
                MessageBody.prompt(quote,quotes.optString(i));quote.setMaxLines(3);quote.setEllipsize(android.text.TextUtils.TruncateAt.END);
                quote.setOnClickListener(v->quote.setMaxLines(quote.getMaxLines()==3?Integer.MAX_VALUE:3));
                LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(7);body.addView(quote,p);
            }
            if(!content.isEmpty()){
                TextView prompt=label(content,16,colors.dark?0xfff5f8ff:0xff122b4d);
                MessageBody.prompt(prompt,content);prompt.setLineSpacing(dp(3),1.08f);
                body.addView(prompt);
            }
        } else {
            if(question){
                GradientDrawable frame=background(colors.dark?0xff202020:0xfffafafa,15);
                frame.setStroke(dp(1),colors.dark?0xff353535:0xffe4e4e4);
                body.setBackground(frame);body.setPadding(dp(14),dp(12),dp(14),dp(12));
                JSONArray questions=data.optJSONArray("questions");
                if(questions!=null&&questions.length()>0){
                    for(int i=0;i<questions.length();i++){
                        JSONObject q=questions.optJSONObject(i);
                        if(q==null)continue;
                        String title=q.optString("title");
                        TextView heading=label("",16,colors.foreground);
                        heading.setTypeface(TranscriptFont.body(),Typeface.BOLD);
                        heading.setPadding(0,i==0?0:dp(12),0,dp(3));
                        MessageBody.prompt(heading,title);body.addView(heading);
                        JSONArray options=q.optJSONArray("options");
                        JSONArray details=q.optJSONArray("optionDescriptions");
                        if(options!=null)for(int j=0;j<options.length();j++){
                            TextView choice=label("",14,colors.muted);
                            choice.setPadding(0,dp(5),0,dp(2));
                            String detail=details==null?"":details.optString(j);
                            MessageBody.prompt(choice,(j+1)+".  "+QuestionAnswers.label(options,j)
                                +(detail.isEmpty()?"":"\n    "+detail));
                            body.addView(choice);
                        }
                    }
                    if(QuestionAnswers.repeatsForm(content,questions))content="";
                }
            }
            if(!content.isEmpty())attachments=MessageBody.add(context,body,content,colors.foreground,
                colors.muted,attachments,ref->files.open(ref,threadId,api),reply);
        }
        files.add(body,attachments,threadId,api);
        if(user&&!data.optString("delivery").isEmpty()){
            TextView delivery=label(data.optString("delivery"),12,colors.dark?0xffbbd4f9:0xff365679);
            delivery.setPadding(0,dp(5),0,0);delivery.setGravity(Gravity.END);body.addView(delivery);
        }
        boolean photos=user&&wrapper.getChildCount()>0;
        if(photos)wrapper.setPadding(0,dp(13),0,dp(17));
        if(photos&&body.getChildCount()==0)return wrapper;
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(user?-2:-1,-2);
        p.gravity=user?Gravity.END:Gravity.START;
        p.setMargins(user?dp(34):0,dp(photos?6:user?13:8),0,photos?0:dp(user?17:6));
        wrapper.addView(body,p);
        if(!user&&data.optBoolean("final")&&!content.isEmpty()){
            LinearLayout actions=new LinearLayout(context);actions.setGravity(Gravity.CENTER_VERTICAL);
            actions.addView(copyButton(content),new LinearLayout.LayoutParams(dp(40),dp(40)));
            long timestamp=data.optLong("time");
            if(timestamp>0){
                String stamp=new SimpleDateFormat("HH:mm",Locale.getDefault()).format(new Date(timestamp));
                actions.addView(label(stamp,12,colors.muted));
                actions.setContentDescription("回复时间 "+stamp);
            }
            wrapper.addView(actions);
            if(reply!=null)reply.deferActions(actions);
        }
        return wrapper;
    }

    View disclosure(String icon,String title,boolean expanded,View.OnClickListener action) {
        return activityLine(glyph(icon,activityColor()),title,expanded,false,action,null);
    }
    View toolSummary(ToolSummary summary,boolean expanded,boolean running,View.OnClickListener action){
        return activityLine(glyph(summary.icon(),activityColor()),summary.title(),expanded,running,action,summary);
    }
    private int activityColor(){return colors.dark?0xff919191:0xff737373;}
    View agents(java.util.List<JSONObject> agents,String title,boolean expanded,View.OnClickListener action){
        LinearLayout badges=new LinearLayout(context);
        badges.setGravity(Gravity.CENTER_VERTICAL);
        for(int i=0;i<Math.min(3,agents.size());i++){
            int index=agents.get(i).optInt("agentAvatar",-1);
            ImageView badge=glyph("agents",activityColor());
            if(index>=0&&index<28){
                badge.setImageDrawable(new AgentAvatar(index,colors.dark));
                badge.setPadding(dp(1),dp(1),dp(1),dp(1));
            }else if(i>0)continue;
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(dp(16),dp(16));
            if(i>0)slot.leftMargin=-dp(4);
            badges.addView(badge,slot);
        }
        return activityLine(badges,title,expanded,false,action,null);
    }
    private View activityLine(View icon,String title,boolean expanded,boolean running,View.OnClickListener action,ToolSummary tools){
        LinearLayout line=new LinearLayout(context);
        boolean desktop=tools!=null&&tools.hasDesktopLabel();
        line.setGravity(Gravity.CENTER_VERTICAL);line.setMinimumHeight(dp(tools!=null&&!desktop?32:36));
        line.addView(icon,new LinearLayout.LayoutParams(icon instanceof ImageView?dp(16):-2,dp(16)));
        TextView text=running?new LiveLabel(context,title,14,activityColor()):label(title,14,activityColor());
        text.setMaxLines(1);text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(desktop)text.setAutoSizeTextTypeUniformWithConfiguration(12,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        text.setPadding(dp(8),0,action==null?0:dp(4),0);
        // Wrap short titles and let the label give up space to the chevron
        // when the available width is smaller than the two combined.
        line.addView(text,new LinearLayout.LayoutParams(-2,-2,1));
        if(action==null){
            line.setContentDescription(title);
            return line;
        }
        // Let the entire row respond to touch. The inner row wraps so the
        // arrow stays next to a short caption and retains its slot on press.
        ImageView arrow=glyph("next",activityColor());arrow.setRotation(expanded?90:0);
        line.addView(arrow,new LinearLayout.LayoutParams(dp(16),dp(16)));
        FrameLayout target=new FrameLayout(context){
            @Override protected void drawableStateChanged(){
                super.drawableStateChanged();
                if(desktop&&!expanded)arrow.setAlpha(isPressed()||isFocused()&&!isInTouchMode()?1f:0f);
            }
        };
        if(desktop&&!expanded)arrow.setAlpha(0f);
        target.addView(line,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER_VERTICAL|Gravity.START));
        target.setContentDescription((expanded?"收起":"展开")+title);
        target.setFocusable(true);target.setOnClickListener(action);
        target.setOnFocusChangeListener((v,focused)->{
            GradientDrawable outline=background(0,8);
            if(focused&&!v.isInTouchMode())outline.setStroke(dp(2),0xff008cff);
            line.setBackground(outline);
        });
        return target;
    }

    View activity(JSONObject data){
        String label=data.optString("summary").trim();
        if(label.isEmpty())label=data.optString("label","正在思考");
        if(!data.optString("summary").trim().isEmpty())
            return activityLine(glyph("book",activityColor()),label,false,true,null,null);
        boolean waiting=label.startsWith("正在等待");
        TextView text=waiting?label(label,14,activityColor()):new LiveLabel(context,label,14,activityColor());
        text.setSingleLine(true);text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setGravity(Gravity.CENTER_VERTICAL);text.setMinHeight(dp(36));
        return text;
    }
}
