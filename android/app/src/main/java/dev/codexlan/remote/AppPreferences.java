package dev.codexlan.remote;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.math.BigDecimal;

/** Appearance and Android notification preferences opened from Settings. */
final class AppPreferences {
    private final Activity host;
    private final UiPalette colors;
    private final SharedPreferences display;

    private AppPreferences(Activity host) {
        this.host=host;
        colors=UiPalette.of(host);
        display=host.getSharedPreferences("display",Context.MODE_PRIVATE);
    }

    static void appearance(Activity host,Runnable themeChanged) {
        new AppPreferences(host).showAppearance(themeChanged);
    }

    static void notifications(Activity host) {
        new AppPreferences(host).showNotifications();
    }

    static String appearanceLabel(Context context) {
        SharedPreferences p=context.getSharedPreferences("display",Context.MODE_PRIVATE);
        return PreferenceValues.appearance(p.getString("mode","dark"),p.getBoolean("solar",false),
            p.contains("latitude")&&p.contains("longitude"));
    }

    static String notificationLabel(Context context) {
        NotificationManager manager=context.getSystemService(NotificationManager.class);
        return manager==null?"前往设置":manager.areNotificationsEnabled()?"已开启":"已关闭";
    }

    private int dp(int value){return Math.round(value*host.getResources().getDisplayMetrics().density);}

    private LinearLayout column(){
        LinearLayout layout=new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String text,int size,int color){
        TextView view=new TextView(host);
        view.setText(text);
        view.setTypeface(TranscriptFont.body());
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    private void section(LinearLayout body,String title) {
        TextView heading=label(title,13,colors.muted);
        heading.setAccessibilityHeading(true);
        heading.setPadding(0,dp(15),0,dp(3));
        body.addView(heading);
    }

    private void line(LinearLayout body) {
        View line=new View(host);
        line.setBackgroundColor(colors.dark?0x16ffffff:0x15000000);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,1);
        p.setMarginStart(dp(34));
        body.addView(line,p);
    }

    private void row(LinearLayout body,String icon,String title,String value,String trailing,Runnable action) {
        LinearLayout row=new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(54));
        row.setPadding(0,dp(9),0,dp(9));
        GradientDrawable mask=new GradientDrawable();
        mask.setColor(0xffffffff);
        mask.setCornerRadius(dp(14));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(colors.dark?0x33ffffff:0x24000000),null,mask));
        boolean selected="check".equals(trailing);
        row.setSelected(selected);
        row.setFocusable(true);
        row.setOnClickListener(v->action.run());
        ImageView leading=new ImageView(host);
        leading.setImageDrawable(new UiIcon(icon,selected?colors.accent:colors.foreground));
        row.addView(leading,new LinearLayout.LayoutParams(dp(21),dp(21)));
        TextView text=label(title,16,selected?colors.accent:colors.foreground);
        text.setPaddingRelative(dp(13),0,dp(8),0);
        row.addView(text,new LinearLayout.LayoutParams(0,-2,1));
        if(!value.isEmpty()) {
            TextView status=label(value,13,colors.muted);
            status.setMaxWidth(Math.min(dp(120),host.getResources().getDisplayMetrics().widthPixels/3));
            status.setSingleLine(true);
            status.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(status);
        }
        if(trailing!=null) {
            ImageView end=new ImageView(host);
            end.setImageDrawable(new UiIcon(trailing,selected?colors.accent:colors.muted));
            int size=dp(selected?21:16);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(size,size);
            p.setMarginStart(dp(8));
            row.addView(end,p);
        }
        body.addView(row);
    }

    private void showAppearance(Runnable changed) {
        String current=appearanceLabel(host);
        boolean automatic="日出日落".equals(current);
        boolean hasCity=display.contains("latitude")&&display.contains("longitude");
        String city=display.getString("city","自定义位置");
        AppSheet sheet=new AppSheet(host,"外观","palette");
        LinearLayout body=column();
        String[] modes={"深色","浅色","日出日落"};
        String[] icons={"moon","sun","clock"};
        for(int i=0;i<modes.length;i++){
            final int mode=i;
            boolean selected=modes[i].equals(current);
            if(i!=0)line(body);
            String detail=mode==2&&hasCity&&!automatic?city:"";
            row(body,icons[i],modes[i],detail,selected?"check":null,()->{
                if(mode==2&&!hasCity){
                    selectCity(sheet,changed);
                    return;
                }
                sheet.dismiss();
                if(selected)return;
                SharedPreferences.Editor edit=display.edit().putBoolean("solar",mode==2);
                if(mode!=2)edit.putString("mode",mode==0?"dark":"light");
                edit.apply();
                changed.run();
            });
        }
        if(automatic) {
            line(body);
            row(body,"globe","所在城市",city,"chevron",()->selectCity(sheet,changed));
        }
        TextView note=label("按所选城市的日出和日落时间切换浅色与深色，无需定位权限。",13,colors.muted);
        note.setPadding(0,dp(8),0,dp(6));
        body.addView(note);
        sheet.content(body).show();
    }

    private void selectCity(AppSheet parent,Runnable changed) {
        String[] cities={"北京","上海","广州","深圳","成都","杭州","武汉","西安","乌鲁木齐"};
        double[][] points={{39.90,116.40},{31.23,121.47},{23.13,113.26},{22.54,114.06},{30.57,104.07},
            {30.27,120.15},{30.59,114.31},{34.34,108.94},{43.83,87.62}};
        AppSheet sheet=new AppSheet(host,"选择城市","globe");
        boolean preset=false;
        for(int i=0;i<cities.length;i++) {
            String city=cities[i];
            double[] point=points[i];
            boolean selected=city.equals(display.getString("city",""))
                &&display.getLong("latitude",0)==Double.doubleToLongBits(point[0])
                &&display.getLong("longitude",0)==Double.doubleToLongBits(point[1]);
            if(selected)preset=true;
            sheet.row(selected?"check":"",city,"",()->{
                if(selected&&display.getBoolean("solar",false)){parent.dismiss();return;}
                saveCity(parent,changed,city,point[0],point[1]);
            });
        }
        boolean custom=!preset&&display.contains("latitude")&&display.contains("longitude");
        sheet.row("edit","自定义经纬度",custom?display.getString("city",""):"",()->customCity(parent,changed,custom));
        sheet.show();
    }

    private void saveCity(AppSheet parent,Runnable changed,String city,double latitude,double longitude) {
        // Save the coordinates and switch mode atomically. Cancelling a picker
        // leaves both the previous theme and the user's selected city intact.
        display.edit().putString("city",city).putLong("latitude",Double.doubleToLongBits(latitude))
            .putLong("longitude",Double.doubleToLongBits(longitude)).putBoolean("solar",true).apply();
        parent.dismiss();
        changed.run();
    }

    private EditText field(LinearLayout parent,String title,String hint,boolean numeric) {
        TextView caption=label(title,13,colors.muted);
        parent.addView(caption);
        EditText input=new EditText(host);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setSingleLine(true);
        if(numeric)input.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setTypeface(TranscriptFont.body());
        input.setHint(hint);
        input.setTextSize(16);
        input.setMinHeight(dp(50));
        input.setTextColor(colors.foreground);
        input.setHintTextColor(colors.muted);
        GradientDrawable background=new GradientDrawable();
        background.setColor(colors.dark?0xff363636:0xfff0f0f2);
        background.setCornerRadius(dp(14));
        input.setBackgroundTintList(null);
        input.setBackground(background);
        input.setPadding(dp(14),dp(10),dp(14),dp(10));
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(5);
        p.bottomMargin=dp(12);
        parent.addView(input,p);
        return input;
    }

    private String savedCoordinate(String key) {
        double value=Double.longBitsToDouble(display.getLong(key,0));
        return Double.isFinite(value)?BigDecimal.valueOf(value).stripTrailingZeros().toPlainString():"";
    }

    private void customCity(AppSheet parent,Runnable changed,boolean restore) {
        LinearLayout body=column();
        EditText city=field(body,"城市名称","可选",false);
        EditText lat=field(body,"纬度","例如 31.23",true);
        EditText lon=field(body,"经度","例如 121.47",true);
        if(restore){
            city.setText(display.getString("city",""));
            lat.setText(savedCoordinate("latitude"));
            lon.setText(savedCoordinate("longitude"));
        }
        TextView error=label("",13,colors.dark?0xffff9c98:0xffb3261e);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(View.GONE);
        body.addView(error);
        new AppSheet(host,"自定义位置","globe").content(body).validate("保存并启用",()->{
            double latitude=PreferenceValues.coordinate(lat.getText().toString(),90);
            double longitude=PreferenceValues.coordinate(lon.getText().toString(),180);
            if(!Double.isFinite(latitude)||!Double.isFinite(longitude)) {
                boolean invalidLatitude=!Double.isFinite(latitude);
                error.setVisibility(View.VISIBLE);
                error.setText(invalidLatitude?"请输入 -90 至 90 之间的纬度":"请输入 -180 至 180 之间的经度");
                (invalidLatitude?lat:lon).requestFocus();
                return false;
            }
            String name=city.getText().toString().trim();
            saveCity(parent,changed,name.isEmpty()?"自定义位置":name,latitude,longitude);
            return true;
        }).cancel("取消").show();
    }

    private void showNotifications() {
        LinearLayout body=new LinearLayout(host) {
            private boolean returning;
            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if(focused&&returning)notificationRows(this);
                returning=!focused;
            }
        };
        body.setOrientation(LinearLayout.VERTICAL);
        notificationRows(body);
        new AppSheet(host,"通知与后台运行","bell").content(body).show();
    }

    private void notificationRows(LinearLayout body) {
        body.removeAllViews();
        NotificationManager manager=host.getSystemService(NotificationManager.class);
        row(body,"settings","应用通知",notificationLabel(host),"external",this::openAppNotifications);
        if(manager!=null){
            line(body);
            row(body,"clock","实时任务与超级岛",LiveTaskNotifications.enabled(host)?"已开启":"已关闭","chevron",
                ()->launch(new Intent(host,LiveTaskActivity.class)));
            section(body,"聊天提醒");
            channel(body,manager,"check","任务完成或失败",ChatNotifications.resultChannel(host));
            line(body);
            channel(body,manager,"shield","需要审批","chat_approval");
            line(body);
            channel(body,manager,"edit","等待输入或授权","chat_attention");
            line(body);
            channel(body,manager,"desktop","连接成功","chat_connected");
            TextView tip=label("在系统通知设置中管理横幅和锁屏提醒。",13,colors.muted);
            tip.setPadding(0,dp(3),0,dp(5));
            body.addView(tip);
            section(body,"常驻提示");
            channel(body,manager,"refresh","后台同步","chat_connection");
            line(body);
            channel(body,manager,"network","EasyTier 运行提示","easytier");
            body.addView(label("关闭提示后，同步和组网仍会继续运行。",13,colors.muted));
        }
        section(body,"后台运行");
        PowerManager power=host.getSystemService(PowerManager.class);
        String state=power==null?"":power.isIgnoringBatteryOptimizations(host.getPackageName())?"不优化":"系统管理";
        row(body,"bolt","电池优化",state,"external",()->{
            if(!launch(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)))openAppDetails();
        });
    }

    private void channel(LinearLayout body,NotificationManager manager,String icon,String label,String id) {
        NotificationChannel channel=manager.getNotificationChannel(id);
        boolean enabled=manager.areNotificationsEnabled();
        String status=PreferenceValues.channelStatus(enabled,channel==null?null:channel.getImportance());
        row(body,icon,label,status,"external",()->{
            if(!enabled||channel==null||!launch(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,host.getPackageName()).putExtra(Settings.EXTRA_CHANNEL_ID,id))){
                openAppNotifications();
            }
        });
    }

    private void openAppNotifications() {
        if(!launch(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,host.getPackageName())))
            openAppDetails();
    }

    private void openAppDetails() {
        if(!launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+host.getPackageName()))))
            Toast.makeText(host,"请在系统设置中查找 Codex LAN",Toast.LENGTH_SHORT).show();
    }

    private boolean launch(Intent intent) {
        try {host.startActivity(intent);return true;}
        catch(ActivityNotFoundException|SecurityException unavailable){return false;}
    }
}

final class PreferenceValues {
    private PreferenceValues(){}

    static String appearance(String mode,boolean solar,boolean hasLocation) {
        return solar&&hasLocation?"日出日落":"light".equals(mode)?"浅色":"深色";
    }

    static double coordinate(String text,int limit) {
        String input=text.trim().replace(',','.');
        if(!input.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)"))return Double.NaN;
        try {
            double value=Double.parseDouble(input);
            return Double.isFinite(value)&&Math.abs(value)<=limit?value:Double.NaN;
        } catch(NumberFormatException invalid){return Double.NaN;}
    }

    static String channelStatus(boolean enabled,Integer importance) {
        if(!enabled)return "总开关已关";
        if(importance==null)return "尚未使用";
        return importance==NotificationManager.IMPORTANCE_NONE?"已关闭":"已开启";
    }
}
