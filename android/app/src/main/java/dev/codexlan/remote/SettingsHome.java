package dev.codexlan.remote;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;

/** Keep rows stable while the session service publishes snapshots. */
final class SettingsHome extends LinearLayout {
    enum Action { COMPUTERS, SCAN, SYNC, ADDRESS, NETWORK, DIAGNOSE, APPEARANCE, NOTIFICATIONS, VOICE, UPDATES }
    private final UiPalette palette;
    private final Consumer<Action> selected;
    private final TextView computer, connection, mode, network, appearance, notifications, voice;
    private final View indicator;
    private final int divider;
    private final Runnable refresh;

    SettingsHome(Context context,String version,Consumer<Action> selected,Runnable refresh) {
        super(context);
        this.selected=selected;
        this.refresh=refresh;
        palette=UiPalette.of(context);
        divider=palette.dark?0xff393939:0xffdfdfe3;
        setOrientation(VERTICAL);
        setPadding(0,dp(8),0,dp(16));

        LinearLayout devices=group(null);
        LinearLayout header=horizontal();
        header.setPadding(dp(16),dp(18),dp(14),dp(18));
        ImageView desktop=icon("desktop",palette.accent);
        desktop.setPadding(dp(11),dp(11),dp(11),dp(11));
        desktop.setBackground(round(palette.dark?0xff29364c:0xffe1eaff,16));
        header.addView(desktop,new LayoutParams(dp(48),dp(48)));
        LinearLayout details=new LinearLayout(context);
        details.setOrientation(VERTICAL);
        details.setPadding(dp(13),0,dp(8),0);
        computer=label("",19,palette.foreground);
        computer.setTypeface(TranscriptFont.body(),Typeface.BOLD);
        computer.setSingleLine(true);
        computer.setEllipsize(TextUtils.TruncateAt.END);
        details.addView(computer);
        LinearLayout subtitle=horizontal();
        subtitle.setPadding(0,dp(4),0,0);
        indicator=new View(context);
        subtitle.addView(indicator,new LayoutParams(dp(7),dp(7)));
        connection=label("",13,palette.muted);
        connection.setPadding(dp(6),0,0,0);
        subtitle.addView(connection);
        details.addView(subtitle);
        header.addView(details,new LayoutParams(0,-2,1));
        header.addView(label("管理",14,palette.muted));
        chevron(header);
        click(header,Action.COMPUTERS);
        devices.addView(header);
        separator(devices,16);
        LinearLayout actions=horizontal();
        shortcut(actions,"scan","扫码添加",Action.SCAN);
        View border=new View(context);
        border.setBackgroundColor(divider);
        actions.addView(border,new LayoutParams(1,dp(20)));
        shortcut(actions,"refresh","重新同步",Action.SYNC);
        devices.addView(actions);

        LinearLayout connectivity=group("网络连接");
        mode=row(connectivity,"wifi","连接方式",Action.ADDRESS);
        network=row(connectivity,"network","EasyTier 组网",Action.NETWORK);
        row(connectivity,"refresh","一键诊断",Action.DIAGNOSE).setText("网络与桌面");
        LinearLayout general=group("偏好设置");
        appearance=row(general,"palette","外观",Action.APPEARANCE);
        notifications=row(general,"bell","通知与后台运行",Action.NOTIFICATIONS);
        voice=row(general,"mic","离线语音",Action.VOICE);
        row(group("关于"),"download","检查更新",Action.UPDATES).setText(version);
        TextView footer=label("Codex LAN · 非官方客户端",12,palette.muted);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0,dp(22),0,0);
        addView(footer);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if(!focused)return;
        refresh.run();
        appearance.setText(AppPreferences.appearanceLabel(getContext()));
        notifications.setText(AppPreferences.notificationLabel(getContext()));
        voice.setText(VoiceModels.ready(getContext())?"已下载":"未下载");
    }

    void update(String name,boolean pending,boolean online,String route,String networkState) {
        bind(computer,name);
        String text=pending?"正在连接":online?"已连接":"未连接";
        if(!text.contentEquals(connection.getText())){
            connection.setText(text);
            indicator.setBackground(round(online?(palette.dark?0xff60cd99:0xff19845b):
                    pending?palette.muted:(palette.dark?0xffedb364:0xffb56612),4));
        }
        bind(mode,route);
        bind(network,networkState);
    }
    private void bind(TextView view,String value){
        if(!value.contentEquals(view.getText()))view.setText(value);
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private GradientDrawable round(int color,int radius) {
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }
    private LinearLayout horizontal(){
        LinearLayout line=new LinearLayout(getContext());
        line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }
    private TextView label(String text,int size,int color){
        TextView view=new TextView(getContext());
        view.setTypeface(TranscriptFont.body());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }
    private ImageView icon(String name,int tint){
        ImageView image=new ImageView(getContext());
        image.setImageDrawable(new UiIcon(name,tint));
        image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }
    private void chevron(LinearLayout parent){
        LayoutParams params=new LayoutParams(dp(17),dp(17));
        params.setMarginStart(dp(5));
        parent.addView(icon("chevron",palette.muted),params);
    }
    private LinearLayout group(String title){
        if(title!=null){
            TextView section=label(title,13,palette.muted);
            section.setPadding(dp(12),dp(22),0,dp(9));
            section.setAccessibilityHeading(true);
            addView(section);
        }
        LinearLayout card=new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setBackground(round(palette.dark?0xff252525:0xfff5f5f7,19));
        card.setClipToOutline(true);
        addView(card,new LayoutParams(-1,-2));
        return card;
    }
    private void click(View view,Action action){
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.dark?0x28ffffff:0x19000000),
                null,round(0xffffffff,0)));
        view.setFocusable(true);
        view.setOnClickListener(v->{
            if(action==Action.SYNC){
                v.setEnabled(false);
                v.setAlpha(.6f);
                v.postDelayed(()->{v.setEnabled(true);v.setAlpha(1f);},1200);
            }
            selected.accept(action);
        });
    }
    private void separator(LinearLayout parent,int inset){
        View line=new View(getContext());
        line.setBackgroundColor(divider);
        LayoutParams lp=new LayoutParams(-1,1);
        lp.setMarginStart(dp(inset));
        lp.setMarginEnd(dp(16));
        parent.addView(line,lp);
    }
    private void shortcut(LinearLayout parent,String name,String title,Action action){
        LinearLayout line=horizontal();
        line.setGravity(Gravity.CENTER);
        line.setMinimumHeight(dp(54));
        line.setPadding(dp(6),dp(10),dp(6),dp(10));
        line.addView(icon(name,palette.foreground),new LayoutParams(dp(19),dp(19)));
        TextView text=label(title,15,palette.foreground);
        text.setPadding(dp(9),0,0,0);
        line.addView(text);
        click(line,action);
        parent.addView(line,new LayoutParams(0,-2,1));
    }
    private TextView row(LinearLayout parent,String name,String title,Action action){
        if(parent.getChildCount()>0)separator(parent,51);
        LinearLayout line=horizontal();
        line.setMinimumHeight(dp(57));
        line.setPadding(dp(16),dp(12),dp(14),dp(12));
        line.addView(icon(name,palette.foreground),new LayoutParams(dp(21),dp(21)));
        TextView text=label(title,16,palette.foreground);
        text.setPadding(dp(14),0,dp(6),0);
        line.addView(text,new LayoutParams(0,-2,1));
        TextView value=label("",14,palette.muted);
        value.setMaxWidth(dp(132));
        value.setGravity(Gravity.END);
        value.setMaxLines(2);
        value.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(value,new LayoutParams(-2,-2));
        chevron(line);
        click(line,action);
        parent.addView(line,new LayoutParams(-1,-2));
        return value;
    }
}
