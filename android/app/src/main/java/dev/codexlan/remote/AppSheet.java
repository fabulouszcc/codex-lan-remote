package dev.codexlan.remote;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.BooleanSupplier;

/** Shared modal surface. Content, including actions, can scroll above the keyboard. */
final class AppSheet {
    private final Context context;
    private final UiPalette colors;
    private final Dialog dialog;
    private final LinearLayout body;
    private final int surface,subtle,divider,danger;
    private Button primary,cancel;
    private boolean previousRow;

    AppSheet(Context context,String title,String icon) {
        this.context=context;
        colors=UiPalette.of(context);
        surface=colors.dark?0xff242424:0xffffffff;
        subtle=colors.dark?0xff363636:0xfff0f0f2;
        divider=colors.dark?0xff3c3c3c:0xffe6e6e8;
        danger=colors.dark?0xffff9c96:0xffb32420;

        dialog=new Dialog(context,colors.dark?android.R.style.Theme_Material_NoActionBar:
                android.R.style.Theme_Material_Light_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        Window window=dialog.getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(colors.dark?.56f:.35f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=29){
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        if(Build.VERSION.SDK_INT>=30)window.setDecorFitsSystemWindows(false);

        FrameLayout backdrop=new FrameLayout(context);
        backdrop.setOnClickListener(v->dialog.cancel());
        backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        backdrop.setPadding(dp(10),dp(24),dp(10),dp(10));
        if(Build.VERSION.SDK_INT>=30)backdrop.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|
                    WindowInsets.Type.displayCutout()|WindowInsets.Type.mandatorySystemGestures()|WindowInsets.Type.ime());
            v.setPadding(dp(10)+bars.left,dp(20)+bars.top,dp(10)+bars.right,dp(10)+bars.bottom);
            return insets;
        });

        ScrollView scroll=new ScrollView(context){
            @Override protected void onMeasure(int width,int height){
                int cap=Math.min(MeasureSpec.getSize(width),dp(540));
                super.onMeasure(MeasureSpec.makeMeasureSpec(cap,MeasureSpec.EXACTLY),height);
            }
        };
        scroll.setBackground(round(surface,26));
        scroll.setClipToOutline(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setElevation(dp(4));
        body=column();
        body.setPadding(dp(20),dp(12),dp(20),dp(18));
        // A tap in the margins of a form must not discard its input.
        body.setClickable(true);
        body.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scroll.addView(body,new ScrollView.LayoutParams(-1,-2));
        backdrop.addView(scroll,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        dialog.setContentView(backdrop);

        LinearLayout head=new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        if(icon!=null&&!icon.isEmpty()){
            ImageView glyph=glyph(icon,colors.foreground);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(dp(23),dp(23));
            size.setMarginEnd(dp(10));
            head.addView(glyph,size);
        }
        TextView name=text(title,19,colors.foreground);
        name.setAccessibilityHeading(true);
        name.setTypeface(TranscriptFont.body(),Typeface.BOLD);
        head.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton close=new ImageButton(context);
        close.setContentDescription("关闭");
        close.setImageDrawable(new UiIcon("close",colors.muted));
        close.setBackground(press(Color.TRANSPARENT,24));
        close.setPadding(dp(14),dp(14),dp(14),dp(14));
        close.setOnClickListener(v->dialog.cancel());
        head.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout.LayoutParams header=new LinearLayout.LayoutParams(-1,-2);
        header.setMarginEnd(-dp(10));
        body.addView(head,header);
    }

    private int dp(int n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
    private LinearLayout column(){
        LinearLayout layout=new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private ImageView glyph(String icon,int color){
        ImageView view=new ImageView(context);
        view.setImageDrawable(new UiIcon(icon,color));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }
    private TextView text(String value,int size,int color){
        TextView view=new TextView(context);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setTypeface(TranscriptFont.body());
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(2),1.04f);
        return view;
    }
    private GradientDrawable round(int color,int radius){
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }
    private RippleDrawable press(int fill,int radius){
        ColorStateList tint=ColorStateList.valueOf(colors.dark?0x33ffffff:0x24000000);
        return new RippleDrawable(tint,round(fill,radius),round(Color.WHITE,radius));
    }
    private void append(View view,int gap){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(gap);
        body.addView(view,p);
        previousRow=false;
    }
    AppSheet message(String message){
        if(message!=null&&!message.isEmpty()){
            TextView detail=text(message,15,colors.muted);
            detail.setLineSpacing(dp(4),1.08f);
            append(detail,6);
        }
        return this;
    }
    AppSheet content(View view){append(view,12);return this;}
    AppSheet row(String icon,String title,String subtitle,Runnable action){
        return option(icon,title,subtitle,action,false);
    }
    AppSheet destructiveRow(String icon,String title,String subtitle,Runnable action){
        return option(icon,title,subtitle,action,true);
    }
    private AppSheet option(String icon,String title,String subtitle,Runnable action,boolean destructive){
        // Empty icons reserve the checkmark column in single-choice lists.
        boolean hasIcon=icon!=null;
        if(previousRow){
            View line=new View(context);
            line.setBackgroundColor(divider);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,1);
            p.setMarginStart(hasIcon?dp(34):0);
            body.addView(line,p);
        }
        LinearLayout row=new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10),dp(11),dp(10),dp(11));
        row.setMinimumHeight(dp(54));
        row.setFocusable(true);
        row.setBackground(press(Color.TRANSPARENT,14));
        int tint=destructive?danger:colors.foreground;
        if(hasIcon){
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(21),dp(21));
            p.setMarginEnd(dp(13));
            row.addView(icon.isEmpty()?new View(context):glyph(icon,tint),p);
        }
        LinearLayout labels=column();
        labels.addView(text(title,16,tint));
        if(subtitle!=null&&!subtitle.isEmpty()){
            TextView description=text(subtitle,13,colors.muted);
            description.setPadding(0,dp(4),0,0);
            labels.addView(description);
        }
        row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        row.setOnClickListener(v->run(action));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.leftMargin=p.rightMargin=-dp(10);
        p.topMargin=previousRow?0:dp(6);
        body.addView(row,p);
        previousRow=true;
        return this;
    }
    private void run(Runnable action){
        if(!dialog.isShowing())return;
        dismiss();
        if(action!=null)action.run();
    }
    private Button button(String title,int fill,int ink,int gap){
        Button view=new Button(context);
        view.setAllCaps(false);
        view.setStateListAnimator(null);
        view.setBackgroundTintList(null);
        view.setBackground(press(fill,24));
        view.setTextColor(ink);
        view.setTextSize(16);
        view.setTypeface(TranscriptFont.body(),Typeface.BOLD);
        view.setText(title);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(14),dp(10),dp(14),dp(10));
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        append(view,gap);
        return view;
    }
    AppSheet primary(String title,Runnable action){
        primary=button(title,colors.foreground,colors.background,18);
        primary.setOnClickListener(v->run(action));
        return this;
    }
    AppSheet secondary(String title,Runnable action){
        button(title,subtle,colors.foreground,10).setOnClickListener(v->run(action));
        return this;
    }
    AppSheet danger(String title,Runnable action){
        primary=button(title,0xffb72724,Color.WHITE,18);
        primary.setOnClickListener(v->run(action));
        return this;
    }
    AppSheet cancel(String title){
        cancel=button(title,Color.TRANSPARENT,colors.muted,4);
        cancel.setTypeface(TranscriptFont.body());
        cancel.setOnClickListener(v->dialog.cancel());
        return this;
    }
    AppSheet validate(String title,BooleanSupplier action){
        primary=button(title,colors.foreground,colors.background,18);
        primary.setOnClickListener(v->{if(dialog.isShowing()&&action.getAsBoolean())dismiss();});
        return this;
    }
    AppSheet setPrimaryState(String text,boolean enabled){
        primary.setText(text);
        primary.setEnabled(enabled);
        primary.setAlpha(enabled?1f:.55f);
        return this;
    }
    AppSheet setCancelText(String title){cancel.setText(title);return this;}
    AppSheet onDismiss(Runnable callback){
        dialog.setOnDismissListener(ignored->callback.run());
        return this;
    }
    Dialog show(){
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
        dialog.getWindow().getDecorView().requestApplyInsets();
        return dialog;
    }
    void dismiss(){dialog.dismiss();}
}
