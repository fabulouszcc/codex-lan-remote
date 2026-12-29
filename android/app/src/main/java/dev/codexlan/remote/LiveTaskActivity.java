package dev.codexlan.remote;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import java.util.Arrays;
import java.util.List;
import static dev.codexlan.remote.LiveTasks.State.*;

/** The sample is local. It never sends a chat, resolves a request or changes the active computer. */
public final class LiveTaskActivity extends Activity {
    private static final int WHITE = 0xfffbfbfc, GREY = 0xffb9bcc4, AMBER = 0xffffbd68;
    private static final String[] MODES = {"单任务", "多任务", "待审批", "待回复", "已结束"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private UiPalette colors;
    private LinearLayout stage, tabs;
    private TextView heading, toggle, system, focus, sampleButton, feedback;
    private boolean showCurrent, sampling;
    private int mode = 2;
    private long epoch;
    private LiveCard display;
    private int surface;
    private final Runnable watch = new Runnable() {
        @Override public void run() {
            LiveCard latest = LiveTaskNotifications.current();
            if (showCurrent && latest != display) {
                if (latest == null) showCurrent = false;
                drawCard();
            }
            toggle.setVisibility(latest == null ? View.GONE : View.VISIBLE);
            main.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        colors = UiPalette.of(this);
        if (!colors.dark) setTheme(R.style.AppThemeLight);
        super.onCreate(state);
        if (state != null) {
            mode = state.getInt("mode", 2);
            showCurrent = state.getBoolean("current") && LiveTaskNotifications.current() != null;
        }
        epoch = state == null ? System.currentTimeMillis() : state.getLong("epoch");
        surface = colors.dark ? 0xff262626 : 0xfff3f4f6;
        LinearLayout root = column();
        root.setBackgroundColor(colors.background);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        LinearLayout bar = row();
        ImageButton back = new ImageButton(this);
        back.setBackground(press(0, 24));
        back.setImageDrawable(new UiIcon("back", colors.foreground));
        back.setPadding(dp(12), dp(12), dp(12), dp(12));
        back.setContentDescription("返回");
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = label("实时任务与超级岛", 18, colors.foreground, true);
        title.setGravity(Gravity.CENTER);
        title.setAccessibilityHeading(true);
        bar.addView(title, weighted());
        bar.addView(new View(this), new LinearLayout.LayoutParams(dp(48), 1));
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));
        root.addView(bar);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = column();
        body.setPadding(dp(18), 0, dp(18), dp(28));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout preview = row();
        heading = label("", 14, colors.muted, false);
        preview.addView(heading, weighted());
        preview.setMinimumHeight(dp(44));
        toggle = label("", 14, colors.accent, false);
        toggle.setGravity(Gravity.CENTER);
        toggle.setMinHeight(dp(44));
        toggle.setOnClickListener(v -> { showCurrent = !showCurrent; drawCard(); });
        preview.addView(toggle);
        body.addView(preview);
        stage = column();
        stage.setGravity(Gravity.CENTER);
        stage.setPadding(dp(12), dp(18), dp(12), dp(14));
        GradientDrawable sky = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            colors.dark ? new int[]{0xff536783,0xff35425b,0xff685966} : new int[]{0xffadc3e1,0xff93adce,0xffe4c6c0});
        sky.setCornerRadius(dp(28));
        stage.setBackground(sky);
        tabs = row();
        tabs.setPadding(dp(3),dp(3),dp(3),dp(3));
        tabs.setBackground(round(surface, 16));
        for (int i=0; i<MODES.length; i++) {
            int choice = i;
            TextView tab = label(MODES[i], 13, colors.muted, false);
            tab.setGravity(Gravity.CENTER);
            tab.setMinimumHeight(dp(42));
            tab.setPadding(dp(7),0,dp(7),0);
            tab.setSingleLine();
            tab.setOnClickListener(v -> { mode=choice; showCurrent=false; epoch=System.currentTimeMillis(); drawCard(); });
            tabs.addView(tab, new LinearLayout.LayoutParams(-2,-2,1));
        }
        // Keep the controls stable as the card grows. At large system font
        // sizes the row can scroll instead of clipping the last character.
        HorizontalScrollView modes = new HorizontalScrollView(this);
        modes.setFillViewport(true);
        modes.setHorizontalScrollBarEnabled(false);
        modes.addView(tabs);
        body.addView(modes);
        add(body,stage,12);

        LinearLayout controls = column();
        controls.setPadding(dp(16),dp(8),dp(16),dp(14));
        controls.setBackground(round(surface, 20));
        LinearLayout option = row();
        option.setMinimumHeight(dp(48));
        TextView toggleTitle = label("显示实时任务", 16, colors.foreground, true);
        option.addView(toggleTitle, weighted());
        Switch enabled = new Switch(this);
        enabled.setContentDescription("显示实时任务");
        enabled.setChecked(LiveTaskNotifications.enabled(this));
        enabled.setOnCheckedChangeListener((v, checked) -> LiveTaskNotifications.enable(this, checked));
        option.setOnClickListener(v -> enabled.toggle());
        option.addView(enabled);
        controls.addView(option);
        TextView note = label("按电脑合并，待处理任务优先。点通知回到聊天。", 13, colors.muted, false);
        controls.addView(note);
        View line = new View(this);
        line.setBackgroundColor(colors.dark ? 0x22ffffff : 0x16000000);
        LinearLayout.LayoutParams rule = new LinearLayout.LayoutParams(-1,1);
        rule.setMargins(0,dp(14),0,dp(8));
        controls.addView(line,rule);
        system = status(controls,"Android 实时更新");
        focus = status(controls,"小米超级岛");
        add(body,controls,20);
        sampleButton = label("发送示例通知", 16, colors.background, true);
        sampleButton.setMinimumHeight(dp(50));
        sampleButton.setGravity(Gravity.CENTER);
        sampleButton.setBackground(press(colors.foreground, 26));
        sampleButton.setOnClickListener(v -> test());
        add(body,sampleButton,18);
        feedback = label("",13,colors.muted,false);
        feedback.setGravity(Gravity.CENTER);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(body,feedback,10);
        TextView settings = label("系统通知设置",14,colors.accent,false);
        settings.setMinimumHeight(dp(44));
        settings.setGravity(Gravity.CENTER);
        settings.setOnClickListener(v -> openSettings());
        add(body,settings,4);
        setContentView(root);
        drawCard();
    }

    private TextView status(LinearLayout parent, String name) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(34));
        row.addView(label(name,14,colors.foreground,false),weighted());
        TextView value = label("检测中…",13,colors.muted,false);
        value.setGravity(Gravity.END);
        row.addView(value,weighted());
        parent.addView(row);
        return value;
    }

    private void drawCard() {
        display = showCurrent ? LiveTaskNotifications.current() : null;
        if (display == null) {
            showCurrent = false;
            display = example(mode,epoch);
        }
        toggle.setVisibility(LiveTaskNotifications.current() == null ? View.GONE : View.VISIBLE);
        heading.setText(showCurrent ? "当前任务" : "示例预览");
        toggle.setText(showCurrent ? "查看示例" : "查看当前任务");
        for (int i=0;i<tabs.getChildCount();i++) {
            TextView tab = (TextView) tabs.getChildAt(i);
            boolean selected = !showCurrent && mode == i;
            tab.setSelected(selected);
            tab.setTextColor(selected ? colors.foreground : colors.muted);
            tab.setBackground(press(selected ? (colors.dark ? 0xff494949 : WHITE) : 0, 13));
        }
        stage.removeAllViews();
        LiveTasks.Task lead = display.first();
        LinearLayout chip = row();
        chip.setBackground(round(Color.BLACK, 28));
        chip.setPadding(dp(11),dp(6),dp(12),dp(6));
        chip.addView(bot(22));
        chip.addView(new View(this),new LinearLayout.LayoutParams(dp(34),1));
        chip.addView(label(display.brief(),14,lead.attention()?AMBER:WHITE,true));
        stage.addView(chip,new LinearLayout.LayoutParams(-2,-2));

        LinearLayout card = column();
        card.setBackground(round(0xff0a0b0e,24));
        card.setPadding(dp(16),dp(14),dp(16),dp(15));
        LinearLayout header = row();
        header.addView(bot(19));
        TextView name = label(display.computerName(),14,GREY,false);
        name.setPadding(dp(6),0,dp(8),0);
        header.addView(name,weighted());
        header.addView(label(display.heading(),13,GREY,false));
        card.addView(header);
        for (LiveTasks.Task task : display.visible()) {
            LinearLayout line = row();
            line.setGravity(Gravity.TOP);
            if (!task.active()) {
                boolean done = task.state() == DONE;
                line.addView(label(done ? "✓  " : "!  ",15,done ? GREY : AMBER,true));
            }
            TextView title = label(task.title(),task.active()?16:15,task.active()?WHITE:GREY,task.active());
            title.setPadding(0,0,dp(8),0);
            line.addView(title,weighted());
            if (task.active()) line.addView(timer(task,GREY));
            else if (task.state() != DONE) line.addView(label(task.summary(),12,AMBER,false));
            add(card,line,task.active()?10:7);
            if (task.active()) {
                TextView detail = label(task.summary(),14,task.attention()?AMBER:GREY,false);
                add(card,detail,3);
            }
        }
        if (!display.tail().isEmpty()) add(card,label(display.tail(),13,GREY,false),10);
        add(stage,card,14);
        updateButton();
    }

    private void updateButton() {
        sampleButton.setText(sampling ? "收起示例通知" : "发送示例通知");
        sampleButton.setVisibility(showCurrent ? View.GONE : View.VISIBLE);
        if (!sampling) feedback.setText(showCurrent ? "任务结束后，系统将收起实时通知。" : "仅在本机显示 30 秒，实际样式由系统决定。");
    }

    private Chronometer timer(LiveTasks.Task task, int color) {
        Chronometer timer = new Chronometer(this);
        timer.setBase(SystemClock.elapsedRealtime()-Math.max(0,System.currentTimeMillis()-task.startMs()));
        timer.setTypeface(TranscriptFont.body());
        timer.setTextColor(color);
        timer.setIncludeFontPadding(false);
        timer.setFontFeatureSettings("tnum");
        timer.setTextSize(14);
        timer.setPadding(0,dp(1),0,0);
        timer.setSingleLine();
        timer.start();
        return timer;
    }

    private static LiveCard example(int mode, long epoch) {
        LiveTasks.Task fix = new LiveTasks.Task("", "修复 Windows 与 Mac 切换后聊天消息重复的问题", "正在编辑文件",epoch-85000,RUNNING);
        LiveTasks.Task models = new LiveTasks.Task("", "更新模型选择器", "正在检查界面截图",epoch-42000,RUNNING);
        LiveTasks.Task done = new LiveTasks.Task("", "补充重连测试", "任务已完成",epoch-122000,DONE);
        List<LiveTasks.Task> tasks = switch (mode) {
            case 0 -> Arrays.asList(fix);
            case 1 -> Arrays.asList(models,fix);
            case 2 -> Arrays.asList(new LiveTasks.Task("","推送重连修复","待审批 · 推送到远端仓库",epoch-18000,APPROVAL),models,done);
            case 3 -> Arrays.asList(new LiveTasks.Task("","处理会话过期","退出登录时保留草稿吗？",epoch-64000,INPUT),fix);
            default -> Arrays.asList(new LiveTasks.Task("",fix.title(),"任务已完成",fix.startMs(),DONE),
                new LiveTasks.Task("",models.title(),"任务已完成",models.startMs(),DONE),done);
        };
        return new LiveCard("我的 Mac", tasks);
    }

    private final Runnable recheck = this::inspect;
    private void test() {
        if (showCurrent) return;
        boolean stop = sampling;
        LiveCard sample = display;
        sampleButton.setEnabled(false);
        LiveTaskNotifications.worker.execute(() -> {
            try {
                if (stop) LiveTaskNotifications.stopSample(this);
                else LiveTaskNotifications.preview(this,sample);
                main.postDelayed(recheck, 650);
            } catch (RuntimeException e) {
                main.post(() -> {
                    sampleButton.setEnabled(true);
                    feedback.setText("未能发送示例，请检查系统通知设置。");
                });
            }
        });
    }

    private void inspect() {
        if (isFinishing() || isDestroyed()) return;
        LiveTaskNotifications.worker.execute(() -> {
            try {
                NotificationManager nm = getSystemService(NotificationManager.class);
                LiveTaskNotifications.ensureChannel(this);
                NotificationChannel channel = nm.getNotificationChannel(LiveTaskNotifications.CHANNEL);
                boolean blocked = !nm.areNotificationsEnabled() || channel == null || channel.getImportance()==NotificationManager.IMPORTANCE_NONE;
                Notification sample = LiveTaskNotifications.sample(this);
                boolean promoted = LiveTaskNotifications.promoted(sample);
                String live = Build.VERSION.SDK_INT >= 36 ? "由系统决定" : "普通通知";
                if (Build.VERSION.SDK_INT >= 36) try {
                    boolean allowed = Boolean.TRUE.equals(NotificationManager.class.getMethod("canPostPromotedNotifications").invoke(nm));
                    live = allowed ? "允许" : "未获允许";
                } catch (ReflectiveOperationException | RuntimeException ignored) {}
                String status = blocked ? "通知已关闭" : promoted ? "示例已提升" :
                        LiveTaskNotifications.promoted(LiveTaskNotifications.live(this)) ? "当前任务已提升" : live;
                String island = XiaomiIsland.protocol(this) < 3 ? "未检测到支持" :
                    XiaomiIsland.allowed(this) ? "允许焦点通知" : "未获焦点通知权限";
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    system.setText(status);
                    focus.setText(island);
                    sampling = sample != null;
                    updateButton();
                    sampleButton.setEnabled(!blocked);
                    sampleButton.setAlpha(blocked ? .45f : 1f);
                    if (blocked) feedback.setText("请在系统设置中开启应用通知和实时任务。");
                    else if (sampling) feedback.setText(promoted ? "示例已获 Android 实时更新标记。请查看状态栏。" :
                        "示例已在通知栏显示。是否上岛以状态栏为准。");
                    main.removeCallbacks(recheck);
                    if (sampling && hasWindowFocus()) main.postDelayed(recheck,3000);
                });
            } catch (RuntimeException unavailable) {
                main.post(() -> {
                    sampleButton.setEnabled(true);
                    system.setText("无法检测");
                    focus.setText("无法检测");
                });
            }
        });
    }

    private void openSettings() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean channel = nm.areNotificationsEnabled() && nm.getNotificationChannel(LiveTaskNotifications.CHANNEL) != null;
        Intent intent = new Intent(channel ? Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS : Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName());
        if (channel) intent.putExtra(Settings.EXTRA_CHANNEL_ID,LiveTaskNotifications.CHANNEL);
        try { startActivity(intent); }
        catch (RuntimeException e) { Toast.makeText(this,"请在系统设置中查找 Codex LAN", Toast.LENGTH_SHORT).show(); }
    }

    @Override protected void onResume() {
        super.onResume();
        inspect();
        main.post(watch);
    }
    @Override protected void onPause() {
        main.removeCallbacks(watch);
        main.removeCallbacks(recheck);
        super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("mode",mode);
        out.putLong("epoch",epoch);
        out.putBoolean("current",showCurrent);
        super.onSaveInstanceState(out);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0,-2,1); }
    private LinearLayout column() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        return box;
    }
    private LinearLayout row() {
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }
    private void add(LinearLayout box,View view,int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(gap);
        box.addView(view,params);
    }
    private GradientDrawable round(int color,int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }
    private RippleDrawable press(int fill,int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x30888888),round(fill,radius),round(WHITE,radius));
    }
    private TextView label(String text,int size,int color,boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setIncludeFontPadding(false);
        view.setTypeface(TranscriptFont.body(),bold?Typeface.BOLD:Typeface.NORMAL);
        view.setLineSpacing(dp(2),1.04f);
        return view;
    }
    private ImageView bot(int size) {
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.live_bot);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }
}
