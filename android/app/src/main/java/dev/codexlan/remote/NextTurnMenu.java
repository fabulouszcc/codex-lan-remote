package dev.codexlan.remote;

import android.app.Activity;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.*;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Right-aligned composer popover. All edits are local until a new turn is sent. */
final class NextTurnMenu {
    private final Activity host;
    private final UiPalette colors;
    private final Consumer<NextTurnModels.Choice> save;
    private final LinearLayout panel;
    private final JSONArray models;
    private PopupWindow popup;
    private View anchor;
    private final int[] lastAnchor={Integer.MIN_VALUE,Integer.MIN_VALUE};
    private String selected, effort;
    private final String desktopModel, desktopEffort;
    private final boolean fast;

    NextTurnMenu(Activity host,JSONArray models,String model,String level,
                 NextTurnModels.Choice draft,Consumer<NextTurnModels.Choice> save) {
        this(host,models,model,level,"default",draft,save);
    }
    NextTurnMenu(Activity host,JSONArray models,String model,String level,String tier,
                 NextTurnModels.Choice draft,Consumer<NextTurnModels.Choice> save) {
        this.host=host;this.models=models;this.save=save;colors=UiPalette.of(host);
        desktopModel=model;desktopEffort=level;fast="priority".equals(tier);
        selected=draft==null?model:draft.model;effort=draft==null?level:draft.effort;
        panel=column();
        GradientDrawable shape=rounded(colors.dark?0xff2d2b2b:0xffffffff,18);
        shape.setStroke(Math.max(1,dp(1)/2),colors.dark?0xff414041:0xffdddddd);
        panel.setBackground(shape);
    }
    private int dp(int n){return Math.round(host.getResources().getDisplayMetrics().density*n);}
    private LinearLayout column(){LinearLayout box=new LinearLayout(host);box.setOrientation(LinearLayout.VERTICAL);return box;}
    private GradientDrawable rounded(int color,int radius){
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;
    }
    private TextView label(String text,int size,int color){
        TextView v=new TextView(host);v.setTypeface(TranscriptFont.body());v.setText(text);v.setTextSize(size);
        v.setIncludeFontPadding(false);v.setTextColor(color);v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return v;
    }
    private ImageView icon(String icon,String name,int color){
        ImageView image=new ImageView(host);
        image.setImageDrawable(new UiIcon(icon,color));image.setContentDescription(name);
        image.setPadding(dp(11),dp(11),dp(11),dp(11));image.setFocusable(true);
        return image;
    }
    private JSONObject current(){
        for(int i=0;i<models.length();i++){
            JSONObject item=models.optJSONObject(i);
            if(item!=null&&selected.equals(item.optString("model")))return item;
        }
        return null;
    }
    PopupWindow show(View anchor){
        this.anchor=anchor;
        if(current()==null) modelList();else compact();
        popup=AnchoredMenu.show(host,anchor,panel,dp(256),false);
        // The next-turn hint and the keyboard can move the whole composer
        // without a local layout change on the model button itself.
        ViewTreeObserver tree=anchor.getViewTreeObserver();
        int[] point=new int[2];
        ViewTreeObserver.OnGlobalLayoutListener reposition=()->{
            if(!anchor.isAttachedToWindow())return;
            anchor.getLocationOnScreen(point);
            if(point[0]!=lastAnchor[0]||point[1]!=lastAnchor[1])place();
        };
        tree.addOnGlobalLayoutListener(reposition);
        popup.setOnDismissListener(()->{
            if(tree.isAlive())tree.removeOnGlobalLayoutListener(reposition);
        });
        place();
        return popup;
    }
    // Both panels share the same window and fixed bottom edge over the composer.
    private void place(){
        if(popup==null||!popup.isShowing())return;
        Rect frame=new Rect();host.getWindow().getDecorView().getWindowVisibleDisplayFrame(frame);
        anchor.getLocationOnScreen(lastAnchor);
        int width=popup.getWidth(),margin=dp(9),above=lastAnchor[1]-dp(6);
        int heightLimit=Math.max(dp(110),above-frame.top-margin);
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                      View.MeasureSpec.makeMeasureSpec(heightLimit,View.MeasureSpec.AT_MOST));
        int height=panel.getMeasuredHeight();
        int left=Math.max(frame.left+margin,Math.min(frame.right-margin,lastAnchor[0]+anchor.getWidth())-width);
        popup.update(left,Math.max(frame.top+margin,above-height),width,height);
        panel.setPivotX(width-dp(26));panel.setPivotY(height);
    }
    private void tip(String text){Toast.makeText(host,text,Toast.LENGTH_SHORT).show();}
    private void reset(){
        selected=desktopModel;effort=desktopEffort;save.accept(null);
        if(current()==null)popup.dismiss();else compact();
    }
    private void choose(String model,String level){
        selected=model;effort=level;
        save.accept(new NextTurnModels.Choice(model,level));
    }
    private void compact(){
        JSONObject model=current();
        if(model==null){modelList();return;}
        panel.removeAllViews();panel.setPadding(dp(4),dp(1),dp(4),dp(3));
        LinearLayout header=new LinearLayout(host);header.setGravity(Gravity.TOP);
        ImageView speed=icon(fast?"bolt-filled":"bolt",fast?"快速模式":"标准速度",fast?colors.accent:colors.muted);
        speed.setOnClickListener(v->tip("当前桌面接口不支持从手机调整速度，请在电脑上切换。"));
        header.addView(speed,new LinearLayout.LayoutParams(dp(40),dp(40)));
        LinearLayout center=column();center.setGravity(Gravity.CENTER);center.setPadding(0,dp(8),0,0);
        TextView strength=label("",14,colors.foreground);
        strength.setTypeface(TranscriptFont.body(),Typeface.BOLD);
        center.addView(strength,new LinearLayout.LayoutParams(-1,dp(22)));
        TextView name=label(ModelPresentation.modelName(model),13,colors.muted);
        UiIcon arrow=new UiIcon("next",colors.muted);arrow.setBounds(0,0,dp(12),dp(12));
        name.setCompoundDrawables(null,null,arrow,null);
        center.addView(name,new LinearLayout.LayoutParams(-2,dp(18)));
        center.setFocusable(true);center.setOnClickListener(v->modelList());
        header.addView(center,new LinearLayout.LayoutParams(0,-2,1));
        ImageView reset=icon("reset","重置为默认，跟随电脑",colors.muted);
        reset.setOnClickListener(v->reset());header.addView(reset,new LinearLayout.LayoutParams(dp(40),dp(40)));
        panel.addView(header);
        TextView reminder=label("使用额度消耗更快",12,colors.muted);
        panel.addView(reminder,new LinearLayout.LayoutParams(-1,dp(24)));
        JSONArray levels=ModelPresentation.regularEfforts(model,effort);
        boolean persistent=NextTurnModels.supports(model,"persistent");
        int initial=ModelPresentation.effortIndex(levels,effort);
        LinearLayout track=new LinearLayout(host);track.setGravity(Gravity.CENTER_VERTICAL);
        track.setPadding(dp(8),0,dp(2),0);
        ImageView infinity=icon("progress","Persistent",0xff424242);
        infinity.setPadding(dp(6),dp(6),dp(6),dp(6));
        infinity.setBackground(rounded(0xffffffff,16));
        EffortSlider slider=new EffortSlider(host,levels.length(),initial,new EffortSlider.Listener(){
            public void preview(int index){
                String value=levels.optString(index);
                if(!value.isEmpty())style(value);
            }
            public void cancel(){style(effort);}
            public void commit(int index){
                String value=levels.optString(index);
                if(NextTurnModels.supports(model,value)&&!value.equals(effort))choose(selected,value);
                style(effort);
            }
            private void style(String value){
                renderLevel(value,center,strength,reminder,infinity,(EffortSlider)track.getChildAt(0));
            }
        });
        slider.fast(fast);
        if(levels.length()==1&&!levels.optString(0).equals(effort)){
            slider.setEnabled(true);
        }
        track.addView(slider,new LinearLayout.LayoutParams(0,dp(44),1));
        FrameLayout holder=new FrameLayout(host);
        holder.setContentDescription("Persistent");holder.setFocusable(true);
        holder.addView(infinity,new FrameLayout.LayoutParams(dp(28),dp(28),Gravity.CENTER));
        infinity.setFocusable(false);infinity.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        holder.setOnClickListener(v->{
            if(!persistent){tip("当前桌面未提供 Persistent 选项，请在电脑上设置。");return;}
            if("persistent".equals(effort)&&levels.length()>0){
                choose(selected,levels.optString(slider.getProgress()));
                renderLevel(effort,center,strength,reminder,infinity,slider);
            }else tip("继续按住即可启用 Persistent");
        });
        if(persistent)holder.setOnLongClickListener(v->{
            if(!"persistent".equals(effort)){
                choose(selected,"persistent");
                renderLevel(effort,center,strength,reminder,infinity,slider);
            }
            return true;
        });
        track.addView(holder,new LinearLayout.LayoutParams(dp(40),dp(44)));
        panel.addView(track);
        renderLevel(effort,center,strength,reminder,infinity,slider);
        place();
    }
    private void renderLevel(String value,LinearLayout center,TextView strength,TextView reminder,
                             ImageView infinity,EffortSlider slider){
        boolean orbit="persistent".equals(value),extra=orbit||"ultra".equals(value);
        int tint=extra?(colors.dark?0xffb47bff:0xff7936c7):(colors.dark?0xff76b4ff:0xff1267c5);
        String title=value.isEmpty()?"选择强度":ModelPresentation.effort(value);
        strength.setText(title);strength.setTextColor(tint);
        center.setContentDescription("选择模型，"+selected+"，"+title);
        // Don't move the control under a finger when the warning appears.
        if(slider.tracking()){
            if(reminder.getVisibility()!=View.GONE)reminder.setVisibility(extra?View.VISIBLE:View.INVISIBLE);
        }else reminder.setVisibility(extra?View.VISIBLE:View.GONE);
        infinity.setColorFilter(orbit?0xff8b47df:0xff484848);
        slider.ultra(extra);slider.setContentDescription("思考强度，"+title+"，左右滑动调整");
        if(!slider.tracking())place();
    }
    private void modelList(){
        panel.removeAllViews();panel.setPadding(dp(5),dp(5),dp(5),dp(5));
        TextView title=label("选择模型",13,colors.muted);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);title.setPadding(dp(10),0,0,0);
        if(current()!=null)title.setOnClickListener(v->compact());
        panel.addView(title,new LinearLayout.LayoutParams(-1,dp(34)));
        ScrollView scroll=new ScrollView(host);
        LinearLayout rows=column();scroll.addView(rows);panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        for(int i=0;i<models.length();i++){
            JSONObject candidate=models.optJSONObject(i);if(candidate==null)continue;
            String id=candidate.optString("model");if(id.isEmpty())continue;
            boolean active=id.equals(selected);
            String name=ModelPresentation.modelName(candidate);
            TextView row=label(name,15,colors.foreground);
            row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            row.setPadding(dp(11),0,dp(11),0);row.setSelected(active);
            row.setContentDescription("选择模型 "+name+(active?"，已选":""));
            if(active){
                UiIcon check=new UiIcon("check",colors.foreground);check.setBounds(0,0,dp(17),dp(17));
                row.setCompoundDrawables(null,null,check,null);
                row.post(()->scroll.scrollTo(0,Math.max(0,row.getTop()-scroll.getHeight()/2)));
            }
            row.setFocusable(true);
            row.setOnClickListener(v->{
                if(!active){
                    String next=NextTurnModels.initial(candidate,id.equals(desktopModel)?desktopEffort:effort);
                    if(!NextTurnModels.supports(candidate,next)){tip("电脑未提供此模型可用的强度");return;}
                    choose(id,next);
                }
                compact();
            });
            rows.addView(row,new LinearLayout.LayoutParams(-1,dp(42)));
        }
        place();
    }
}
