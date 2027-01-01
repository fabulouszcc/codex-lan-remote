package dev.codexlan.remote;

import android.app.Activity;
import android.app.Dialog;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newFixedThreadPool(3);
    private final ChatFiles chatFiles=new ChatFiles(this);
    private AppUpdates appUpdates;
    private Dialog settingsDialog;
    private SettingsHome settingsHome;
    private int background,foreground,muted,accent;
    private UiPalette palette;
    private int surface(int r,int g,int b){return UiPalette.color(this,Color.rgb(r,g,b));}
    private ComputerStore storage;
    private String computerName = "", modeForComputer = "lan", pendingEtTarget = "";
    private boolean switchingComputer, draftEtSelected, automaticRoute;
    private String currentKey() { return api == null ? "" : api.fingerprint; }
    private String etTarget() { return connectionGuideVisible ? "" : currentKey(); }
    private String computerLabel() { return computerName.isEmpty() ? "当前电脑" : computerName; }
    private String notificationThread(android.content.Intent intent) {
        String computer = intent.getStringExtra("computer");
        android.net.Uri uri = intent.getData();
        if (computer == null && uri != null && "codexlan".equals(uri.getScheme()) && !uri.getPathSegments().isEmpty())
            computer = uri.getPathSegments().get(0);
        if (computer != null && !computer.equals(currentKey())) return "";
        return intent.getStringExtra("threadId");
    }
    private void offerNotificationSwitch(android.content.Intent intent){
        if(api==null||intent==null||switchingComputer)return;
        String computer=intent.getStringExtra("computer"),chat=intent.getStringExtra("threadId");
        if(computer==null||computer.equals(currentKey())||chat==null||chat.isEmpty())return;
        // Consume this launch intent once. A canceled offer must not return on rotation.
        setIntent(new android.content.Intent(this,MainActivity.class));
        try{
            NotificationTarget target=NotificationTarget.offer(currentKey(),computer,chat,storage.list());
            if(target==null){toast("原电脑已移除，无法定位聊天");return;}
            new AppSheet(this,"切换到「"+target.name()+"」查看？","desktop")
                .message("这条通知来自另一台电脑。当前聊天草稿会为「"+computerLabel()+"」单独保留。")
                .validate("切换并打开聊天",()->{
                    if(deviceActionsBlocked()||!saveDrafts())return false;
                    try{
                        storage.select(target.computer());
                        reopenComputer(target);
                        return true;
                    }catch(Exception error){toast("无法切换，请检查原电脑配对");return false;}
                }).cancel("留在当前电脑").show();
        }catch(Exception e){toast("无法读取原电脑配对");}
    }
    private void reopenComputer() { reopenComputer(null); }
    private void reopenComputer(NotificationTarget target) {
        if (switchingComputer) return;
        switchingComputer = true;
        closeSettings();
        generation++;
        renderRevision++;
        if (api != null) api.cancel();
        android.content.Intent next=new android.content.Intent(this,MainActivity.class);
        if(target!=null){
            next.putExtra("computer",target.computer()).putExtra("threadId",target.chat());
            getPreferences(MODE_PRIVATE).edit().putString("selected:"+target.computer(),target.chat()).apply();
        }
        setIntent(next);
        recreate();
    }
    private boolean pairingChanged(JSONObject saved) {
        return saved != null && (api == null || !api.fingerprint.equals(saved.optString("fingerprint"))
                || !api.token.equals(saved.optString("token")));
    }
    private void loadComputer(JSONObject saved) throws Exception {
        if (saved == null) return;
        api = new RemoteApi(saved.getString("address"),saved.getString("fingerprint"),saved.getString("token"),
                ConnectionRoutes.ET.equals(saved.optString("networkMode")));
        computerName = saved.optString("name");
        modeForComputer = saved.optString("networkMode","lan");
        automaticRoute = saved.optBoolean("autoRoute");
    }
    private RemoteApi api;
    private volatile int generation;
    private boolean visible;
    private boolean chatVisible;
    private long observedProfiles = -1;
    private void chatVisible(boolean value) {
        if (value == chatVisible) return;
        chatVisible = value;
        SessionService.statePoll.visibility(value);
    }
    private long stoppedAt;
    private boolean connectionGuideVisible;
    private LinearLayout pairingProgressCard;
    private TextView pairingProgressText;
    private ProgressBar pairingSpinner;
    private Button pairingContinue,pairingRescan,pairingDisconnect;
    private Runnable pairingRefreshControls;
    private LaunchAnimationView launchAnimation;
    private LinearLayout root;
    private TextView status, sendStatus;
    private UsageRingsView usageRings;
    private android.graphics.drawable.GradientDrawable connectionDot;
    private PopupWindow usagePopup;
    private TextView usagePrimary,usageSecondary,usageUpdated;
    private EditText composer;
    private final PromptSuggestions suggestions=new PromptSuggestions();
    private PromptSuggestionView promptView;
    private ComposerTools tools;
    private String composeKey(){return api==null?"":modelCacheKey(api,selectedThreadId);}
    private void updateComposer(){setButtons(currentThread!=null&&currentThread.optBoolean("ready"));}
    private Button send;
    private ImageButton microphone;
    private final ChatDrafts book=new ChatDrafts();
    private final NextTurnModels nextModels=book.models;
    private SpeechInput speechInput;
    private VoiceModels voiceModels;
    private boolean voiceUpdating;
    private String voiceStatus="";
    private String voiceChat="",voiceComputer="";
    private void beginVoiceInput(){
        if(composer==null||!composer.getText().toString().trim().isEmpty()||isSending())return;
        voiceChat=selectedThreadId;voiceComputer=api==null?"":api.fingerprint;
        if(!VoiceModels.ready(this)){openVoiceModels(true);return;}
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            if(getPreferences(MODE_PRIVATE).getBoolean("microphoneAsked",false)&&!shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO)){microphoneSettings();return;}
            getPreferences(MODE_PRIVATE).edit().putBoolean("microphoneAsked",true).apply();requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},207);return;
        }
        openVoiceInput();
    }
    private void openVoiceModels(boolean useAfter){
        cancelVoice();if(voiceModels==null)voiceModels=new VoiceModels(this);voiceModels.open(useAfter?()->{if(visible&&!isFinishing())beginVoiceInput();}:null);
    }
    private void microphoneSettings(){
        new AppSheet(this,"麦克风权限","mic")
            .message("在系统设置中允许 Codex LAN 使用麦克风，返回后再点麦克风开始输入。\n\n如果已授权，请检查系统麦克风开关，或关闭正在录音的其他应用。")
            .primary("打开系统设置",()->{
                try{startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:"+getPackageName())));}
                catch(Exception e){toast("请在系统设置 → 应用 → Codex LAN → 权限中开启麦克风");}
            }).cancel("暂不开启").show();
    }
    private void cancelVoice(){if(speechInput!=null)speechInput.cancel();voiceStatus="";}
    private void openVoiceInput(){
        if(api==null||!voiceComputer.equals(api.fingerprint)||!voiceChat.equals(selectedThreadId)||composer==null||!composer.getText().toString().trim().isEmpty())return;
        final String chat=voiceChat,computer=voiceComputer;cancelVoice();
        if(speechInput==null)speechInput=new SpeechInput(this);
        speechInput.start(new SpeechInput.Listener(){
            public void text(String value){if(isDestroyed()||api==null||!computer.equals(api.fingerprint))return;drafts.put(chat,value);if(chat.equals(selectedThreadId)&&composer!=null){voiceUpdating=true;try{composer.setText(value);composer.setSelection(composer.length());}finally{voiceUpdating=false;}setButtons(currentThread!=null&&currentThread.optBoolean("ready"));}}
            public void status(String value){voiceStatus=value;if(!isDestroyed())setButtons(currentThread!=null&&currentThread.optBoolean("ready"));}
            public void ended(){voiceStatus="";if(!isDestroyed())setButtons(currentThread!=null&&currentThread.optBoolean("ready"));}
            public void error(String value){if(!isDestroyed())toast(value);}
        });
    }
    private TextView modelChoice,latestJump;
    private ConversationRail jumpRail;
    private PopupWindow railPreview,modelPopup;
    private final java.util.Map<String,JSONObject> modelCache=new java.util.LinkedHashMap<>();
    private final java.util.Map<String,Long> modelCacheAt=new java.util.HashMap<>();
    private static final class ModelLoad {final RemoteApi client;final int epoch;ModelLoad(RemoteApi client,int epoch){this.client=client;this.epoch=epoch;}}
    private final java.util.Map<String,ModelLoad> modelLoading=new java.util.HashMap<>();
    private String modelOpenWanted="";
    private TextView railPreviewTitle,railPreviewPrompt,railPreviewReply;
    private String railChat="",railPreviewContent="";
    private final java.util.Map<String,QuestionAnswers> questionDrafts=new java.util.LinkedHashMap<>();
    private final java.util.Set<String> expandedTools = new java.util.HashSet<>();
    private final java.util.Map<String, String> drafts = book.text;
    private final SentMessages sentMessages=new SentMessages();
    private JSONObject currentThread;
    private TranscriptListView scroll;
    private InlineQuestionsView questionArea;
    private LinearLayout questionContent;
    private String questionSignature="",questionChat="";
    private ChatAdapter chatAdapter;
    private ConversationViews conversation;
    private RunClock runClock;
    private final java.util.Set<String> collapsedImages=new java.util.HashSet<>();
    private final java.util.Set<String> expandedWork = new java.util.HashSet<>();
    private java.util.List<ChatRows.Row> fullTranscript=java.util.Collections.emptyList();
    private final ExecutorService renderWorker = Executors.newSingleThreadExecutor();
    private final android.os.Handler renderHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private int renderRevision;
    private final RenderGate renderGate=new RenderGate();
    private boolean listScrolling;
    private java.util.List<ChatRows.Row> deferredRows;
    private int deferredFirst,deferredTop;
    private final Runnable flushRows=this::flushRowsWhenStill;
    private String displayedChat = "";
    private final Runnable prepareRows = () -> {
        final JSONObject thread=currentThread; final int revision=renderRevision;
        if(thread==null||isDestroyed()||!renderGate.begin(android.os.SystemClock.uptimeMillis()))return;
        final ChatAdapter page=chatAdapter;final String chat=thread.optString("id");
        renderWorker.execute(()->{try{
            java.util.List<ChatRows.Row> rows=ChatRows.build(sentMessages.project(thread));
            runOnUiThread(()->{
                boolean samePage=!isDestroyed()&&page==chatAdapter&&currentThread!=null&&chat.equals(currentThread.optString("id"));
                // Apply a completed same-chat result even if a newer snapshot is
                // pending. Otherwise a busy stream can starve the UI forever.
                if(renderGate.complete(revision,samePage)){
                    if(listScrolling&&chat.equals(displayedChat))deferRows(rows);
                    else{listScrolling=false;deferredRows=null;renderHandler.removeCallbacks(flushRows);applyRows(rows);}
                }
                if(renderRevision>revision)scheduleRows();
            });
        }catch(Exception e){runOnUiThread(()->{renderGate.failed();if(isDestroyed())return;if(revision==renderRevision)toast("聊天显示失败："+error(e));else scheduleRows();});}});
    };
    private final CommandTracker commands=new CommandTracker();
    private final java.util.Map<String,RemoteApi> commandChannels=new java.util.HashMap<>();
    private boolean isSending(){return commands.pending(selectedThreadId);}
    private final Runnable themeClock=new Runnable(){public void run(){if(!visible)return;if(palette!=null&&new UiPalette(MainActivity.this).dark!=palette.dark){recreate();return;}renderHandler.postDelayed(this,60000);}};
    private boolean networkRestoreAttempted;
    private void restoreSavedNetwork(){
        if(api==null||EasyTierService.running||networkRestoreAttempted||!"easytier".equals(modeForComputer))return;
        try{
            if(!EasyTierService.canRestore(this,currentKey())||!EasyTierService.hasProfile(this,currentKey()))return;
            networkRestoreAttempted=true;
            EasyTierService.restore(this,currentKey());
        }catch(Exception ignored){toast("自动组网未启动，请在设置中检查 EasyTier");}
    }
    private void scheduleRows() {
        if (isDestroyed() || currentThread == null || renderHandler.hasCallbacks(prepareRows)) return;
        long delay = currentThread.optString("id").equals(displayedChat)
                ? renderGate.delay(android.os.SystemClock.uptimeMillis()) : 0;
        renderHandler.postDelayed(prepareRows, delay);
    }
    private int firstRowTop(){View first=scroll.getChildAt(0);return first==null?0:first.getTop();}
    private void deferRows(java.util.List<ChatRows.Row> rows){
        deferredRows=rows;
        if(!renderHandler.hasCallbacks(flushRows)){deferredFirst=scroll.getFirstVisiblePosition();deferredTop=firstRowTop();renderHandler.postDelayed(flushRows,250);}
    }
    private void flushRowsWhenStill(){
        if(isDestroyed()||deferredRows==null||!visible)return;
        int first=scroll.getFirstVisiblePosition(),top=firstRowTop();
        // Native lists can miss IDLE when a fling is interrupted by selection
        // or layout. Observe actual movement instead of waiting indefinitely.
        if(listScrolling&&(first!=deferredFirst||top!=deferredTop)){deferredFirst=first;deferredTop=top;renderHandler.postDelayed(flushRows,250);return;}
        listScrolling=false;java.util.List<ChatRows.Row> rows=deferredRows;deferredRows=null;applyRows(rows);
    }
    private JSONObject currentState;
    private String selectedThreadId = "";
    private Button selectChat;
    private TextView queueChip;
    private TextView sendModeChoice;
    private String sendMode(){return getPreferences(MODE_PRIVATE).getString("sendMode:"+(api==null?"":api.fingerprint),"queue");}
    private String composerAction(){
        String text=composer.getText().toString();
        if(book.receipts.containsKey(selectedThreadId)||MobileState.isMissing(currentState,selectedThreadId)||tools.reading(composeKey()))return "none";
        if(!isSending()&&!SlashCommands.action(text).isEmpty())return "slash";
        if(currentThread==null||!selectedThreadId.equals(currentThread.optString("id")))return "none";
        if(text.trim().isEmpty()&&tools.has(composeKey()))text="attachment";
        return MobileState.composerAction(currentState,currentThread,isSending(),text,sendMode());
    }
    private void chooseSendMode(){
        LinearLayout choices=vertical();choices.setPadding(dp(8),dp(8),dp(8),dp(8));choices.setBackground(rounded(surface(43,43,43),18));final PopupWindow[] menu={null};
        String[] modes={"queue","steer"},titles={"排队发送","立即插话"},details={"当前任务完成后，按顺序执行","将消息立即补充到正在执行的任务"};
        for(int i=0;i<modes.length;i++){
            String mode=modes[i];boolean supported=MobileState.supports(currentThread,mode);
            LinearLayout row=vertical();row.setPadding(dp(12),dp(10),dp(12),dp(10));
            row.setBackground(rounded(mode.equals(sendMode())&&supported?surface(58,58,58):Color.TRANSPARENT,12));
            TextView title=text(titles[i]+(mode.equals(sendMode())&&supported?"  ✓":""),15,foreground);
            title.setTextIsSelectable(false);row.addView(title);
            TextView detail=text(supported?details[i]:"当前连接不支持",12,muted);
            detail.setTextIsSelectable(false);row.addView(detail);choices.addView(row);
            if(!supported){row.setEnabled(false);row.setAlpha(.55f);continue;}
            row.setOnClickListener(v->{
                menu[0].dismiss();
                if(!MobileState.supports(currentThread,mode)){toast("连接状态已改变，请重新选择");return;}
                getPreferences(MODE_PRIVATE).edit().putString("sendMode:"+(api==null?"":api.fingerprint),mode).apply();
                setButtons(currentThread!=null&&currentThread.optBoolean("ready"));
            });
        }
        menu[0]=AnchoredMenu.show(this,sendModeChoice,choices,dp(290),false);
    }
    private final android.content.BroadcastReceiver updates = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, android.content.Intent intent) {
            if(PairingCoordinator.UPDATE.equals(intent.getAction())){refreshPairingUi();return;}
            if(SessionService.USAGE_UPDATE.equals(intent.getAction())){updateUsageIndicator();return;}
            if(connectionGuideVisible || switchingComputer)return;
            if (api == null || SessionService.latest == null || !api.fingerprint.equals(SessionService.latest.optString("computer"))) return;
            try {
                long revision = ComputerStore.revision();
                if (observedProfiles != revision && !isSending()) {
                    JSONObject saved = storage.load();
                    if (saved != null && api.fingerprint.equals(saved.optString("fingerprint"))
                            && (!api.address.equals(saved.optString("address"))
                            || !modeForComputer.equals(saved.optString("networkMode","lan"))
                            || automaticRoute != saved.optBoolean("autoRoute"))) {
                        api.cancel();
                        loadComputer(saved);
                        generation++;
                    }
                    observedProfiles = revision;
                }
                render(SessionService.latest);
            } catch (Exception error) { status.setText("同步显示失败：" + error.getMessage()); }
        }
    };

    @Override public void onCreate(Bundle state) {
        palette=UiPalette.of(this);setTheme(palette.dark?R.style.AppTheme:R.style.AppThemeLight);
        super.onCreate(state);background=palette.background;foreground=palette.foreground;muted=palette.muted;accent=palette.accent;
        appUpdates=new AppUpdates(this,()->api);
        fullWindow(getWindow());
        storage = new ComputerStore(this);
        tools=new ComposerTools(this,worker,this::updateComposer,this::slashCommand,book);
        try { loadComputer(storage.load()); }
        catch (Exception e) { toast("暂时无法读取已保存的电脑，请检查手机密钥存储后重试"); }
        loadDrafts();
        String requested = notificationThread(getIntent());
        selectedThreadId = requested == null || requested.isEmpty() ? getPreferences(MODE_PRIVATE).getString("selected:" + currentKey(), "") : requested;
        boolean restorePage = state != null && !state.getBoolean("switchingComputer") && currentKey().equals(state.getString("computer"));
        if (restorePage) {
            selectedThreadId = state.getString("selectedChat", selectedThreadId);
            scanningForEt=state.getString("scanningForEt");
            tools.restore(state);

        }
        if (api == null || restorePage && state.getBoolean("connectionGuideVisible",false)) connectionPage(); else chatPage();
        if(restorePage&&api!=null&&!connectionGuideVisible&&state.getBoolean("settingsVisible"))settingsPage();
        if(state==null){showLaunchAnimation();appUpdates.launch();}
        offerNotificationSwitch(getIntent());
    }
    private void fullWindow(android.view.Window window) {
        window.setStatusBarColor(background);
        window.setNavigationBarColor(background);
        window.getDecorView().setSystemUiVisibility(palette.dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if(android.os.Build.VERSION.SDK_INT>=29){
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        if(android.os.Build.VERSION.SDK_INT>=30){
            window.setDecorFitsSystemWindows(false);
            android.view.WindowManager.LayoutParams params=window.getAttributes();
            params.layoutInDisplayCutoutMode=android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(params);
        }
        window.getDecorView().requestApplyInsets();
    }
    private int dp(int value) { return (int) (getResources().getDisplayMetrics().density * value + .5f); }
    private LinearLayout vertical() { LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); return layout; }
    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this); view.setTypeface(TranscriptFont.body()); view.setText(value); view.setTextSize(size); view.setTextColor(color); view.setPadding(0, dp(7), 0, dp(7)); view.setTextIsSelectable(true); return view;
    }
    private void base(String title, String subtitle) {
        root = vertical(); root.setBackgroundColor(background); root.setPadding(dp(20), dp(14), dp(20), dp(10));
        root.setFocusableInTouchMode(true);root.requestFocus();
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.ime()|android.view.WindowInsets.Type.displayCutout());
                view.setPadding(dp(20) + bars.left, dp(10) + bars.top, dp(20) + bars.right, dp(10) + bars.bottom);
            }
            return insets;
        });
        setContentView(root); root.addView(text(title, 26, foreground)); root.addView(text(subtitle, 12, muted));
    }
    private EditText field(String hint) {
        EditText input = new EditText(this); input.setTypeface(TranscriptFont.body()); input.setHint(hint); input.setTextColor(foreground); input.setHintTextColor(muted); input.setTextSize(15); input.setSingleLine(true);
        input.setPadding(dp(10), dp(12), dp(10), dp(12)); input.setBackgroundColor(surface(38, 42, 45));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.topMargin = dp(8); input.setLayoutParams(params);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO); return input;
    }
    private Button button(String label) {
        Button button = new Button(this); button.setTypeface(TranscriptFont.body()); button.setText(label); button.setTextColor(background); button.setTextSize(14); button.setAllCaps(false);
        GradientDrawable shape = new GradientDrawable(); shape.setColor(accent); shape.setCornerRadius(dp(16)); button.setBackground(shape);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(46)); params.topMargin = dp(10); button.setLayoutParams(params); return button;
    }
    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable(); shape.setColor(color); shape.setCornerRadius(dp(radius)); return shape;
    }
    private Button icon(String name, String description, boolean primary) {
        Button view = new Button(this); view.setText(""); view.setContentDescription(description); view.setMinWidth(0); view.setMinimumWidth(0); view.setMinHeight(0); view.setMinimumHeight(0); view.setPadding(dp(12),dp(12),dp(12),dp(12));
        UiIcon image = new UiIcon(name, primary ? background : foreground); image.setBounds(0,0,dp(22),dp(22)); view.setCompoundDrawables(image,null,null,null);
        view.setBackground(rounded(primary ? foreground : Color.TRANSPARENT,24)); return view;
    }
    private LinearLayout toolbar(String title, Runnable back) {
        LinearLayout bar = new LinearLayout(this); bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button close = icon("back", "返回", false); bar.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48))); close.setOnClickListener(v -> back.run());
        TextView heading = text(title,20,foreground); heading.setTypeface(TranscriptFont.body(),Typeface.BOLD); heading.setTextIsSelectable(false);
        heading.setGravity(android.view.Gravity.CENTER_VERTICAL);
        heading.setAccessibilityHeading(true);heading.setMinHeight(dp(52));
        heading.setMaxLines(2);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(heading,new LinearLayout.LayoutParams(0,-2,1)); return bar;
    }
    private java.util.function.Consumer<String> pairingInput, etImportInput;
    private String scanningForEt;
    private static final int SCAN_NETWORK = 210;
    private Button scanButton(String title) {
        Button scan=button(title);
        UiIcon icon=new UiIcon("scan",background);
        icon.setBounds(0,0,dp(20),dp(20));
        android.text.SpannableString label=new android.text.SpannableString("\uFFFC  "+title);
        label.setSpan(new android.text.style.ImageSpan(icon,android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM),0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        scan.setText(label);
        scan.setGravity(android.view.Gravity.CENTER);
        scan.setContentDescription(title);
        return scan;
    }
    private void scanForComputer() {
        if (connectionGuideVisible && !PairingCoordinator.busy())
            startActivityForResult(new android.content.Intent(this,PairingScanActivity.class),204);
    }
    private void scanForNetwork(String target,boolean imageOnly) {
        scanningForEt=target;
        startActivityForResult(new android.content.Intent(this,PairingScanActivity.class)
            .putExtra(PairingScanActivity.EXTRA_EASYTIER,true)
            .putExtra(PairingScanActivity.EXTRA_IMAGE_ONLY,imageOnly),SCAN_NETWORK);
    }
    private String clipboardPairing() {
        android.content.ClipboardManager manager=getSystemService(android.content.ClipboardManager.class);
        android.content.ClipData clip=manager.getPrimaryClip();
        if(clip==null||clip.getItemCount()==0||clip.getItemAt(0).getText()==null) {
            toast("请先复制电脑端的完整配对信息");
            return null;
        }
        return clip.getItemAt(0).getText().toString();
    }
    private void connectionPage() {
        if (isSending() || !commandChannels.isEmpty() || creatingChat) { toast("请等待当前提交完成"); return; }
        if (composer != null && !selectedThreadId.isEmpty()) drafts.put(selectedThreadId,composer.getText().toString());
        connectionGuideVisible=true;
        if(chatAdapter!=null)chatAdapter.reply.stop();
        chatVisible(false);
        draftEtSelected=false;
        base(api == null ? "连接你的电脑" : "添加电脑", api == null ? "在电脑端生成二维码，用手机扫码连接。" : "已保存 " + computerLabel() + "，添加新电脑不会覆盖它。");
        ScrollView formScroll=new ScrollView(this);formScroll.setFillViewport(true);LinearLayout form=vertical();formScroll.addView(form);root.addView(formScroll,new LinearLayout.LayoutParams(-1,0,1));
        pairingProgressCard=vertical();pairingProgressCard.setPadding(dp(18),dp(14),dp(18),dp(18));pairingProgressCard.setBackground(rounded(surface(31,39,35),20));form.addView(pairingProgressCard);pairingProgressCard.setVisibility(View.GONE);
        pairingProgressText=text("正在完成配对…",15,accent);pairingProgressCard.addView(pairingProgressText);pairingSpinner=new ProgressBar(this);pairingProgressCard.addView(pairingSpinner,new LinearLayout.LayoutParams(dp(28),dp(28)));
        pairingContinue=button("继续配对");pairingProgressCard.addView(pairingContinue);pairingContinue.setOnClickListener(v->continuePendingPairing());
        pairingDisconnect=easyTierSecondary("断开本次组网");
        pairingProgressCard.addView(pairingDisconnect);
        pairingDisconnect.setOnClickListener(v->{PairingCoordinator.discard(this);refreshPairingUi();});
        pairingRescan=button("重新扫码");pairingRescan.setBackground(rounded(surface(46,46,46),16));pairingRescan.setTextColor(foreground);pairingProgressCard.addView(pairingRescan);pairingRescan.setOnClickListener(v->{PairingCoordinator.discard(this);refreshPairingUi();scanForComputer();});
        LinearLayout network=vertical();network.setPadding(dp(16),dp(8),dp(16),dp(12));network.setBackground(rounded(surface(28,28,28),20));network.addView(text("连接方式",12,muted));
        RadioGroup modes=new RadioGroup(this);modes.setOrientation(LinearLayout.HORIZONTAL);RadioButton lan=new RadioButton(this),et=new RadioButton(this);lan.setText("局域网直连");et.setText("EasyTier 网络");lan.setTextSize(14);et.setTextSize(14);lan.setTextColor(foreground);et.setTextColor(foreground);lan.setId(View.generateViewId());et.setId(View.generateViewId());modes.addView(lan,new LinearLayout.LayoutParams(0,dp(46),1));modes.addView(et,new LinearLayout.LayoutParams(0,dp(46),1));network.addView(modes);
        TextView networkHint=text("",12,muted);network.addView(networkHint);Button easytier=button("设置 EasyTier 组网");easytier.setBackground(rounded(surface(46,46,46),14));easytier.setTextColor(foreground);network.addView(easytier);easytier.setOnClickListener(v->easyTierDialog());
        LinearLayout card=vertical();card.setPadding(dp(16),dp(12),dp(16),dp(16));card.setBackground(rounded(surface(28,28,28),22));LinearLayout.LayoutParams cardSpace=new LinearLayout.LayoutParams(-1,-2);cardSpace.bottomMargin=dp(14);form.addView(card,cardSpace);
        Button scan=scanButton("扫码添加电脑");
        card.addView(scan);
        scan.setOnClickListener(v->scanForComputer());
        Button paste=button("粘贴配对信息");paste.setBackground(rounded(surface(46,46,46),16));paste.setTextColor(foreground);card.addView(paste);
        TextView manual=text("手动输入配对信息  ›",13,muted);manual.setTextIsSelectable(false);manual.setGravity(android.view.Gravity.CENTER);manual.setPadding(0,dp(16),0,dp(10));card.addView(manual);
        LinearLayout fields=vertical();fields.setVisibility(View.GONE);card.addView(fields);
        EditText address=field("电脑地址，例如 IP:9443"),fingerprint=field("电脑证书指纹"),code=field("配对码");
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);fingerprint.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);code.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        for(EditText input:new EditText[]{address,fingerprint,code}){input.setBackground(rounded(surface(42,42,42),14));fields.addView(input);}
        TextView feedback=text("扫描电脑端的配对码。首次加入 EasyTier 时，请选择「入网并配对」。",13,muted);
        feedback.setTextIsSelectable(false);
        card.addView(feedback);
        Button saveNetwork=easyTierSecondary("查看并保存组网配置");
        saveNetwork.setVisibility(View.GONE);
        card.addView(saveNetwork);
        form.addView(network);
        Button pair=button("配对并连接");pair.setVisibility(View.GONE);card.addView(pair);
        modes.setOnCheckedChangeListener((group,id)->{boolean direct=id==lan.getId();easytier.setVisibility(direct?View.GONE:View.VISIBLE);networkHint.setText(direct?"手机和电脑连接同一 Wi-Fi，即可直接配对。":"已入网可直接配对。使用内置组网时，仅此应用连接，不占用系统 VPN。");});
        modes.check(lan.getId());
        pairingRefreshControls=()->{boolean idle=!PairingCoordinator.busy();scan.setEnabled(idle);paste.setEnabled(idle);pair.setEnabled(idle);saveNetwork.setEnabled(idle);};
        final PairingInfo[] scanned={null};
        saveNetwork.setOnClickListener(v->{
            PairingInfo info=scanned[0];
            if(info==null || !info.fingerprint.equals(currentKey()))return;
            easyTierDialog(currentKey(),info,ignored->leaveConnectionGuide());
        });
        pairingInput=value->{
            try {
                PairingInfo info=PairingInfo.parse(value,System.currentTimeMillis());
                PairingCoordinator.discard(this);
                refreshPairingUi();
                scanned[0]=info;
                address.setText(info.address);
                fingerprint.setText(info.fingerprint);
                code.setText(info.code);
                fields.setVisibility(View.GONE);
                manual.setText("查看配对信息  ›");
                pair.setVisibility(View.VISIBLE);
                boolean linked=info.easytier!=null && info.fingerprint.equals(currentKey());
                saveNetwork.setVisibility(linked?View.VISIBLE:View.GONE);
                if(linked)saveNetwork.setText("查看并保存到「"+computerLabel()+"」");
                network.setVisibility(info.easytier==null?View.VISIBLE:View.GONE);
                feedback.setTextColor(foreground);
                feedback.setText(PairingPreview.describe(info)+(linked?"\n已配对这台电脑，可只保存配置，不重新配对。":""));
                pair.setText(info.easytier==null?"配对并连接":linked?"重新入网并配对":"加入 EasyTier 并配对");
                modes.check("lan".equals(info.networkMode)?lan.getId():et.getId());
                formScroll.post(()->formScroll.scrollTo(0,0));
            }catch(Exception e){
                scanned[0]=null;
                address.setText("");fingerprint.setText("");code.setText("");
                pair.setVisibility(View.GONE);saveNetwork.setVisibility(View.GONE);
                network.setVisibility(View.VISIBLE);
                fields.setVisibility(View.GONE);manual.setText("手动输入配对信息  ›");
                feedback.setTextColor(foreground);feedback.setText(error(e));
            }
        };
        manual.setOnClickListener(v->{
            boolean show=fields.getVisibility()!=View.VISIBLE;
            fields.setVisibility(show?View.VISIBLE:View.GONE);
            pair.setVisibility(show||scanned[0]!=null?View.VISIBLE:View.GONE);
            manual.setText(show?"收起配对信息  ⌃":scanned[0]==null?"手动输入配对信息  ›":"查看配对信息  ›");
        });
        paste.setOnClickListener(v->{String value=clipboardPairing();if(value!=null)pairingInput.accept(value);});
        View.OnClickListener pairAction=v->{try{
            String mode=modes.getCheckedRadioButtonId()==et.getId()?ConnectionRoutes.ET:ConnectionRoutes.LAN;
            RemoteApi candidate=new RemoteApi(MobileState.connectionAddress(address.getText().toString()),
                    fingerprint.getText().toString(),null,ConnectionRoutes.ET.equals(mode));
            String pairCode=code.getText().toString().trim();if(pairCode.isEmpty())throw new Exception("请输入配对码");pair.setEnabled(false);scan.setEnabled(false);paste.setEnabled(false);feedback.setText("正在验证电脑并配对…");
            java.util.function.Consumer<String> failed=message->{if(isDestroyed())return;pair.setEnabled(true);scan.setEnabled(true);paste.setEnabled(true);feedback.setText("连接失败："+message);};
            PairingInfo info=scanned[0];
            if(info!=null && info.expiresAt<=System.currentTimeMillis()){failed.accept("配对码已过期，请在电脑端重新生成");return;}
            if(info!=null&&info.easytier!=null){
                if(!candidate.address.equals(info.address)||!candidate.fingerprint.equals(info.fingerprint)||!pairCode.equals(info.code)){failed.accept("配对信息已修改，请重新扫码确认");return;}
                feedback.setText("请确认导入 EasyTier 组网配置…");
                boolean[] confirmed={false};
                new AppSheet(this,"加入 EasyTier 网络？","network")
                    .message("网络："+info.easytier.getString("name")+"\n手机虚拟地址："+(info.easytier.optBoolean("dhcp")?"自动分配（DHCP）":info.easytier.getString("cidr")))
                    .message("导入组网配置，连接后验证电脑身份并配对。仅此应用使用，不占用系统 VPN。")
                    .validate("加入并配对",()->{confirmed[0]=true;joinPairingNetwork(info,failed);return true;})
                    .cancel("取消").onDismiss(()->{if(!confirmed[0])failed.accept("已取消导入");}).show();
            }else {
                PairingCoordinator.direct(this,candidate,pairCode,mode,"easytier".equals(mode)&&draftEtSelected);
            }
        }catch(Exception e){pair.setEnabled(true);scan.setEnabled(true);paste.setEnabled(true);feedback.setText(error(e));}};
        pair.setOnClickListener(pairAction);
        TextView footer=text("连接后可继续对话、查看进度和处理审批。",12,muted);footer.setGravity(android.view.Gravity.CENTER);footer.setPadding(0,dp(18),0,dp(10));form.addView(footer);
        refreshPairingUi();
        if(api!=null){footer.setText("可以随时从「电脑」切换已配对设备。");Button back=button("返回当前对话");back.setBackground(rounded(surface(42,42,42),16));back.setTextColor(foreground);form.addView(back);back.setOnClickListener(v->leaveConnectionGuide());}
    }
    private void leaveConnectionGuide(){
        if(PairingCoordinator.busy()){toast("配对正在进行，请稍候");return;}
        PairingCoordinator.discard(this);
        connectionGuideVisible=false;
        pairingInput=null;
        chatPage();
        beginPolling();
    }
    private void joinPairingNetwork(PairingInfo info,java.util.function.Consumer<String> failed){
        try{PairingCoordinator.prepare(this,info);continuePendingPairing();}catch(Exception error){failed.accept(error(error));}
    }
    private void continuePendingPairing(){
        try{
            PairingCoordinator.start(this);
            refreshPairingUi();
        }
        catch(Exception error){toast(error(error));}
    }
    private void refreshPairingUi(){
        if(!connectionGuideVisible || switchingComputer)return;
        try{
            JSONObject saved=storage.load();
            if (pairingChanged(saved)) { reopenComputer(); return; }
            JSONObject pending=PairingCoordinator.pending(this);if(pairingProgressCard==null)return;
            boolean busy=PairingCoordinator.busy();
            boolean show=busy || pending!=null || PairingCoordinator.failed();
            pairingProgressCard.setVisibility(show?View.VISIBLE:View.GONE);
            pairingDisconnect.setVisibility(!busy&&pending!=null&&EasyTierService.pairingOwns(pending.optString("attempt"))?View.VISIBLE:View.GONE);
            pairingContinue.setText(PairingCoordinator.failed()?"重试配对":"继续配对");
            if(pending==null && show){
                pairingProgressText.setText(PairingCoordinator.message());
                pairingProgressText.setTextColor(PairingCoordinator.failed()?surface(241,175,157):accent);
                pairingSpinner.setVisibility(busy?View.VISIBLE:View.GONE);
                pairingContinue.setVisibility(View.GONE);
                pairingRescan.setVisibility(busy?View.GONE:View.VISIBLE);
            }
            if(pending!=null){boolean uncertain="submitting".equals(pending.optString("phase"));String message=PairingCoordinator.message();pairingProgressText.setText(message.isEmpty()?(uncertain?"上次配对结果未确认，请重新扫码":"入网流程尚未完成，点击继续配对"):message);pairingProgressText.setTextColor(PairingCoordinator.failed()?surface(241,175,157):accent);pairingSpinner.setVisibility(busy?View.VISIBLE:View.GONE);pairingContinue.setVisibility(!busy&&!uncertain?View.VISIBLE:View.GONE);pairingRescan.setVisibility(busy?View.GONE:View.VISIBLE);}
            if(pairingRefreshControls!=null)pairingRefreshControls.run();
        }catch(Exception error){toast("无法恢复配对流程，请重新扫码");}
    }
    private void showLaunchAnimation(){
        // Returning to an existing pairing should expose the chat immediately.
        if(api!=null||isFinishing()||isDestroyed()||!android.animation.ValueAnimator.areAnimatorsEnabled())return;
        android.view.ViewGroup decor=(android.view.ViewGroup)getWindow().getDecorView();if(launchAnimation!=null&&launchAnimation.getParent()!=null)return;
        launchAnimation=new LaunchAnimationView(this);decor.addView(launchAnimation,new android.view.ViewGroup.LayoutParams(-1,-1));LaunchAnimationView current=launchAnimation;
        current.play(()->{if(current.getParent() instanceof android.view.ViewGroup)((android.view.ViewGroup)current.getParent()).removeView(current);if(launchAnimation==current)launchAnimation=null;});
    }
    @Override public void onBackPressed(){if(connectionGuideVisible&&api!=null){leaveConnectionGuide();return;}super.onBackPressed();}
    private String networkModeLabel(){return (automaticRoute?"智能 · ":"")+("lan".equals(modeForComputer)?"局域网直连":"EasyTier 网络");}
    private String routePreference(){return automaticRoute?ConnectionRoutes.AUTO:modeForComputer;}
    private void connectionModeDialog(){connectionModeDialog(status!=null&&status.isAttachedToWindow()?status:root);}
    private void connectionModeDialog(View anchor){
        if(api==null){connectionPage();return;}if(isSending())return;
        final RemoteApi original=api;final int epoch=generation;
        try{
            JSONObject saved=storage.load(),profiles=saved.optJSONObject("addresses");if(profiles==null)profiles=new JSONObject();final JSONObject addresses=profiles;
            JSONObject advertised=currentState==null?null:currentState.optJSONObject("connectionAddresses");final JSONObject hints=advertised==null?new JSONObject():advertised;
            String previous=modeForComputer;
            LinearLayout card=vertical();card.setPadding(dp(10),dp(8),dp(10),dp(8));card.setBackground(rounded(surface(40,40,40),22));
            TextView title=text(computerLabel()+" · 连接方式",12,muted);title.setPadding(dp(10),dp(4),dp(10),dp(6));card.addView(title);
            final PopupWindow[] menu={null};final boolean[] busy={false},startedEt={false};
            final Runnable[] release={null};
            Runnable cleanup=()->{
                if(release[0]!=null){release[0].run();release[0]=null;}
                if(startedEt[0])releaseSwitchNetwork(original);
                startedEt[0]=false;
            };
            TextView feedback=text("",12,muted);feedback.setPadding(dp(10),dp(4),dp(10),dp(6));feedback.setVisibility(View.GONE);
            TextView smart=text("智能连接"+(automaticRoute?"    ✓":""),15,foreground);
            smart.setTextIsSelectable(false);smart.setPadding(dp(12),dp(12),dp(12),dp(12));
            smart.setOnClickListener(v->{if(!busy[0]){menu[0].dismiss();connectionSettingsDialog(ConnectionRoutes.AUTO);}});
            card.addView(smart,new LinearLayout.LayoutParams(-1,dp(48)));
            for(String mode:new String[]{"lan","easytier"}){
                boolean direct="lan".equals(mode);TextView row=text((direct?"局域网直连":"EasyTier 网络")+(!automaticRoute&&previous.equals(mode)?"    ✓":""),15,foreground);row.setTextIsSelectable(false);row.setPadding(dp(12),dp(12),dp(12),dp(12));row.setBackground(rounded(previous.equals(mode)?surface(52,52,52):Color.TRANSPARENT,12));card.addView(row,new LinearLayout.LayoutParams(-1,dp(48)));
                row.setOnClickListener(v->{if(busy[0])return;
                    String hint=ConnectionRoutes.hint(hints,mode);
                    String savedAddress=addresses.optString(mode,previous.equals(mode)?original.address:"");
                    if(!hint.isEmpty()&&!savedAddress.isEmpty()&&!hint.equals(savedAddress)){
                        menu[0].dismiss();diagnoseConnection();return;
                    }
                    String address=savedAddress.isEmpty()?hint:savedAddress;
                    if(previous.equals(mode)||address.isEmpty()){menu[0].dismiss();connectionSettingsDialog(mode);return;}
                    final RemoteApi candidate;try{candidate=new RemoteApi(MobileState.connectionAddress(address),original.fingerprint,original.token,!direct);}catch(Exception e){toast("请在设置中检查电脑地址");return;}
                    busy[0]=true;feedback.setVisibility(View.VISIBLE);feedback.setText("正在验证连接…");AnchoredMenu.resize(this,anchor,card,menu[0]);
                    try{
                        startedEt[0]=!direct&&startSwitchNetwork(original);
                    }catch(Exception e){busy[0]=false;feedback.setText("无法启动组网，请在设置中检查 EasyTier");return;}
                    release[0]=ConnectionRoutes.verifying(original.fingerprint);
                    worker.execute(()->{
                        try{
                            if(startedEt[0])awaitEtReady();
                            JSONObject verified=candidate.call("GET","/v1/state",null,null);
                            runOnUiThread(()->{
                                if(isDestroyed()||api!=original||generation!=epoch||!menu[0].isShowing()){
                                    cleanup.run();return;
                                }
                                try{
                                    applyAddress(original,candidate,mode,verified);
                                    menu[0].dismiss();
                                }catch(Exception e){cleanup.run();busy[0]=false;feedback.setText("切换未确认，请重试");}
                            });
                        }catch(Exception e){runOnUiThread(()->{
                            cleanup.run();
                            if(menu[0].isShowing()){busy[0]=false;feedback.setText("连接未确认，请在设置中检查网络和地址");}
                        });}
                    });
                });
            }
            TextView change=text("切换或添加电脑  ›",15,accent);
            change.setTextIsSelectable(false); change.setPadding(dp(12),dp(10),dp(10),dp(10));
            change.setOnClickListener(v->{if(!busy[0]){ menu[0].dismiss(); computersDialog(); }});
            card.addView(change);
            card.addView(feedback);menu[0]=AnchoredMenu.show(this,anchor,card,dp(260),false);menu[0].setOnDismissListener(cleanup::run);
        }catch(Exception e){toast("无法读取连接方式");}
    }
    private void applyAddress(RemoteApi original, RemoteApi candidate, String mode, JSONObject verified) throws Exception {
        applyAddress(original,candidate,mode,verified,false);
    }
    private void applyAddress(RemoteApi original, RemoteApi candidate, String mode, JSONObject verified, boolean automatic) throws Exception {
        if (!storage.acceptVerifiedRoute(original.fingerprint,original.token,original.address,automaticRoute,
                candidate.address,mode,automatic))
            throw new Exception("电脑或网络已切换，请刷新后重试");
        original.cancel();
        api=candidate;
        generation++;
        modeForComputer=mode;
        automaticRoute=automatic;
        verified.put("computer",api.fingerprint).put("online",true);
        try{
            render(verified);
            android.content.Intent intent=new android.content.Intent(this,SessionService.class).setAction("switch-address")
                .putExtra("computer",original.fingerprint).putExtra("networkMode",mode);
            if(!selectedThreadId.isEmpty())intent.putExtra("threadId",selectedThreadId);
            startForegroundService(intent);
        }catch(Exception e){toast("连接已保存，请重新同步以刷新会话");}
    }
    private void diagnoseConnection(){
        if(api==null||switchingComputer)return;
        RemoteApi original=api; int epoch=generation;
        try{
            JSONObject saved=storage.load();
            JSONObject hints=currentState==null?null:currentState.optJSONObject("connectionAddresses");
            if(saved==null||!original.fingerprint.equals(saved.optString("fingerprint")))return;
            ConnectionDiagnostics.show(this,worker,computerLabel(),selectedThreadId,original,saved,hints,
                ()->original==api&&generation==epoch&&!isDestroyed()&&!switchingComputer,
                (route,state)->{
                    if(deviceActionsBlocked())return;
                    try{
                        RemoteApi candidate=new RemoteApi(route.address,original.fingerprint,original.token,!route.lan());
                        applyAddress(original,candidate,route.mode,state);
                        toast("已切换到"+route.label());
                    }catch(Exception error){toast("切换未确认，请重新检查连接");}
                });
        }catch(Exception error){toast("无法读取电脑信息，请稍后重试");}
    }
    private void connectionSettingsDialog(String initialMode){
        if(api==null){connectionPage();return;}
        if(deviceActionsBlocked())return;
        try{
            RemoteApi original=api;
            JSONObject saved=storage.load();
            JSONObject advertised=currentState==null?null:currentState.optJSONObject("connectionAddresses");
            ConnectionDraft draft=new ConnectionDraft(saved,advertised,modeForComputer,original.address);
            new ConnectionEditor(this,computerLabel(),draft,ConnectionHistory.addresses(saved),initialMode,
                callback->{if(api==original)easyTierDialog(currentKey(),null,callback);else toast("电脑已切换，请重新打开连接方式");},
                (editor,mode,address)->verifyAddress(editor,original,mode,address));
        }catch(Exception e){toast("无法读取连接配置："+error(e));}
    }
    private boolean startSwitchNetwork(RemoteApi original)throws Exception{
        if(!EasyTierService.canRestore(this,original.fingerprint)||
                !EasyTierService.hasProfile(this,original.fingerprint))return false;
        EasyTierService.startForSwitch(this,original.fingerprint);
        return true;
    }
    // A failed validation from LAN must not stop a pre-existing or shared ET connection.
    private void releaseSwitchNetwork(RemoteApi original){
        if(api==original&&ConnectionRoutes.LAN.equals(modeForComputer)&&EasyTierService.belongsTo(original.fingerprint))
            EasyTierService.disconnect(this);
    }
    private static void awaitEtReady()throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+20000;
        while(!EasyTierService.ready()&&android.os.SystemClock.elapsedRealtime()<deadline)Thread.sleep(200);
        if(!EasyTierService.ready())throw new Exception("EasyTier 未就绪，请在设置中检查组网");
    }
    private void verifyAddress(ConnectionEditor editor,RemoteApi original,String mode,String address)throws Exception{
        if(api!=original||switchingComputer){editor.failure("电脑已切换，请重新打开连接方式");return;}
        if(ConnectionRoutes.AUTO.equals(mode)){
            verifyAutomatic(editor,original);
            return;
        }
        boolean et=ConnectionRoutes.ET.equals(mode);
        RemoteApi candidate=new RemoteApi(address,original.fingerprint,original.token,et);
        boolean starting=et&&startSwitchNetwork(original);
        Runnable release=ConnectionRoutes.verifying(original.fingerprint);
        int epoch=generation;
        java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        Runnable cleanup=()->{
            if(!cancelled.compareAndSet(false,true))return;
            release.run();
            candidate.cancel();
            if(starting)releaseSwitchNetwork(original);
            else if(et)EasyTierService.refreshTargets();
        };
        editor.onCancel(cleanup);
        worker.execute(()->{
            try{
                if(starting)awaitEtReady();
                if(cancelled.get())return;
                candidate.prepareAddress();
                JSONObject verified=candidate.call("GET","/v1/state",null,null);
                runOnUiThread(()->{
                    if(!editor.showing()){cleanup.run();return;}
                    if(api!=original||generation!=epoch||switchingComputer){
                        cleanup.run();editor.failure("连接状态已变化，请重新验证");return;
                    }
                    try{
                        applyAddress(original,candidate,mode,verified);
                        release.run();
                        editor.complete();
                    }catch(Exception e){cleanup.run();editor.failure(error(e));}
                });
            }catch(Exception e){
                runOnUiThread(()->{
                    if(cancelled.get())return;
                    cleanup.run();
                    editor.failure("连接未确认，请检查"+(et?"EasyTier 组网和电脑虚拟地址":"局域网和电脑地址"));
                });
            }
        });
    }
    private void verifyAutomatic(ConnectionEditor editor,RemoteApi original)throws Exception{
        JSONObject saved=storage.load();
        JSONObject advertised=currentState==null?null:currentState.optJSONObject("connectionAddresses");
        java.util.List<ConnectionRoutes.Route> choices=ConnectionRoutes.candidates(saved,advertised);
        java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<RemoteApi> checking=new java.util.concurrent.atomic.AtomicReference<>();
        editor.onCancel(()->{cancelled.set(true);RemoteApi client=checking.get();if(client!=null)client.cancel();});
        int epoch=generation;
        worker.execute(()->{
            boolean requestedEt=false;
            for(ConnectionRoutes.Route choice:choices){
                if(cancelled.get()||epoch!=generation)break;
                try{
                    if(!choice.lan()&&!requestedEt&&startSwitchNetwork(original)){
                        requestedEt=true;
                        long deadline=android.os.SystemClock.elapsedRealtime()+12000;
                        while(!cancelled.get()&&epoch==generation&&android.os.SystemClock.elapsedRealtime()<deadline
                                &&!EasyTierService.ready())Thread.sleep(200);
                    }
                    if(cancelled.get()||epoch!=generation)break;
                    RemoteApi candidate=new RemoteApi(choice.address,original.fingerprint,original.token,!choice.lan());
                    checking.set(candidate);
                    JSONObject verified=candidate.call("GET","/v1/state",null,null,1600,3500);
                    runOnUiThread(()->{
                        if(!editor.showing())return;
                        if(api!=original||generation!=epoch||switchingComputer){editor.failure("连接已变化，请再试一次");return;}
                        try{
                            applyAddress(original,candidate,choice.mode,verified,true);
                            editor.complete();
                            toast("智能连接已开启 · "+choice.label());
                        }catch(Exception e){editor.failure("保存失败，请重新验证");}
                    });
                    return;
                }catch(InterruptedException stopped){Thread.currentThread().interrupt();return;}
                catch(Exception ignored){ /* Try the next address pinned to this computer. */ }
            }
            runOnUiThread(()->editor.failure("没有可用地址，请检查局域网或连接 EasyTier 后重试。"));
        });
    }
    private void chatPage() {
        if(chatAdapter!=null)chatAdapter.reply.stop();
        connectionGuideVisible=false;
        chatVisible(visible && api != null && !switchingComputer);
        currentThread = null;
        base("", ""); root.removeAllViews();
        conversation=new ConversationViews(this,chatFiles);
        root.setPadding(dp(10),dp(4),dp(10),dp(9));
        root.setOnApplyWindowInsetsListener((view,insets)->{
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.ime()|android.view.WindowInsets.Type.displayCutout());
                int margin=dp(10)+Math.max(0,(getResources().getDisplayMetrics().widthPixels-bars.left-bars.right-dp(790))/2);
                view.setPadding(margin+bars.left,dp(3)+bars.top,margin+bars.right,dp(9)+bars.bottom);
            }
            return insets;
        });
        LinearLayout header=new LinearLayout(this);header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button menu=icon("panel","会话列表",false);menu.setOnClickListener(v->chooseChat());
        header.addView(menu,new LinearLayout.LayoutParams(dp(46),dp(46)));
        LinearLayout heading=vertical();heading.setGravity(android.view.Gravity.CENTER_VERTICAL);
        selectChat=new Button(this);selectChat.setText("Codex");selectChat.setTextColor(foreground);
        selectChat.setTextSize(17);selectChat.setLetterSpacing(0);selectChat.setAllCaps(false);
        selectChat.setTypeface(TranscriptFont.body(),Typeface.BOLD);
        selectChat.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
        selectChat.setBackground(null);selectChat.setPadding(dp(5),0,0,0);selectChat.setSingleLine(true);
        selectChat.setEllipsize(android.text.TextUtils.TruncateAt.END);selectChat.setIncludeFontPadding(false);
        selectChat.setOnClickListener(v->chooseChat());heading.addView(selectChat,new LinearLayout.LayoutParams(-1,dp(27)));
        LinearLayout statusLine=new LinearLayout(this);statusLine.setGravity(android.view.Gravity.CENTER_VERTICAL);
        statusLine.setPadding(dp(6),0,0,0);
        View dot=new View(this);connectionDot=new GradientDrawable();connectionDot.setShape(GradientDrawable.OVAL);
        connectionDot.setColor(0xffff9f0a);dot.setBackground(connectionDot);
        LinearLayout.LayoutParams dotSpace=new LinearLayout.LayoutParams(dp(6),dp(6));dotSpace.rightMargin=dp(6);statusLine.addView(dot,dotSpace);
        status=text("正在连接电脑…",12,muted);status.setTextIsSelectable(false);status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);status.setPadding(0,0,0,0);
        statusLine.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        heading.addView(statusLine,new LinearLayout.LayoutParams(-1,dp(21)));
        statusLine.setContentDescription("切换连接方式");statusLine.setOnClickListener(v->connectionModeDialog(status));
        header.addView(heading,new LinearLayout.LayoutParams(0,dp(56),1));
        usageRings=new UsageRingsView(this);header.addView(usageRings,new LinearLayout.LayoutParams(dp(44),dp(44)));
        usageRings.setOnClickListener(v->usageDialog());updateUsageIndicator();
        Button more=icon("more","会话选项",false);more.setOnClickListener(this::conversationMenu);
        header.addView(more,new LinearLayout.LayoutParams(dp(46),dp(46)));root.addView(header);
        renderRevision++;deferredRows=null;displayedChat="";listScrolling=false;
        scroll=new TranscriptListView(this);scroll.setItemsCanFocus(true);scroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);scroll.onViewportSettled=this::updateLatestJump;scroll.setDivider(null);scroll.setDividerHeight(0);scroll.setCacheColorHint(Color.TRANSPARENT);scroll.setSelector(android.R.color.transparent);scroll.setClipToPadding(false);scroll.setPadding(dp(9),dp(6),dp(9),dp(14));scroll.setVerticalScrollBarEnabled(false);
        chatAdapter=new ChatAdapter();scroll.setAdapter(chatAdapter);
        FrameLayout transcript=new FrameLayout(this);transcript.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        latestJump=text("",12,foreground);latestJump.setContentDescription("回到最新");latestJump.setTextIsSelectable(false);
        latestJump.setGravity(android.view.Gravity.CENTER);latestJump.setPadding(dp(9),0,dp(9),0);
        UiIcon down=new UiIcon("down",foreground);down.setBounds(0,0,dp(20),dp(20));
        latestJump.setCompoundDrawables(down,null,null,null);
        GradientDrawable jump=rounded(palette.dark?0xff303030:0xffffffff,24);
        jump.setStroke(dp(1),palette.dark?0xff444444:0xffe2e2e2);latestJump.setBackground(jump);latestJump.setElevation(dp(3));
        latestJump.setOnClickListener(v->{
            TranscriptListView page=scroll;
            if(page.endTextSelection())page.postOnAnimation(page::toBottom);
            else page.toBottom();
        });
        FrameLayout.LayoutParams jumpParams=new FrameLayout.LayoutParams(dp(38),dp(38),android.view.Gravity.BOTTOM|android.view.Gravity.CENTER_HORIZONTAL);
        jumpParams.bottomMargin=dp(8);transcript.addView(latestJump,jumpParams);latestJump.setVisibility(View.GONE);
        jumpRail=new ConversationRail(this,new ConversationRail.Listener(){public void preview(ConversationRail.Entry entry,int index,int count,float y){showRailPreview(entry,index,count,y);}public void commit(ConversationRail.Entry entry){jumpTo(entry.key);}public void end(){dismissRailPreview();}});
        jumpRail.setOnClickListener(v->jumpDialog());
        FrameLayout.LayoutParams rail=new FrameLayout.LayoutParams(dp(ConversationRail.TOUCH_WIDTH),-1,android.view.Gravity.RIGHT);
        rail.rightMargin=-dp(9);transcript.addView(jumpRail,rail);railChat="";
        root.addView(transcript,new LinearLayout.LayoutParams(-1,0,1));
        scroll.setOnScrollListener(new AbsListView.OnScrollListener(){public void onScroll(AbsListView v,int first,int count,int total){highlightJumpRail(first);updateLatestJump();}public void onScrollStateChanged(AbsListView v,int state){listScrolling=state!=SCROLL_STATE_IDLE;if(listScrolling)chatAdapter.reply.stop();if(!listScrolling&&deferredRows!=null){renderHandler.removeCallbacks(flushRows);java.util.List<ChatRows.Row> rows=deferredRows;deferredRows=null;applyRows(rows);}}});
        questionArea=new InlineQuestionsView(this,()->root.getHeight()-root.getPaddingTop()-root.getPaddingBottom());questionContent=vertical();questionArea.addView(questionContent);questionArea.setVisibility(View.GONE);questionSignature="";questionChat="";root.addView(questionArea,new LinearLayout.LayoutParams(-1,-2));
        runClock=new RunClock(this);
        LinearLayout.LayoutParams clockParams=new LinearLayout.LayoutParams(-2,-2);
        clockParams.gravity=android.view.Gravity.CENTER_HORIZONTAL;clockParams.bottomMargin=dp(5);
        root.addView(runClock,clockParams);
        LinearLayout dock=vertical();dock.setPadding(dp(5),dp(4),dp(8),dp(5));
        GradientDrawable tray=rounded(palette.dark?0xff333333:0xffffffff,19);
        tray.setStroke(dp(1),palette.dark?0xff3b3b3b:0xffdcdcdc);dock.setBackground(tray);
        if(!palette.dark)dock.setElevation(dp(2));
        queueChip=text("",12,accent);queueChip.setPadding(dp(10),dp(6),dp(10),dp(3));
        queueChip.setTextIsSelectable(false);queueChip.setVisibility(View.GONE);queueChip.setOnClickListener(v->queueDialog());dock.addView(queueChip);
        tools.attach(dock);
        composer=field("和 Codex 一起工作");composer.setBackground(null);composer.setTextSize(16);
        composer.setSingleLine(false);composer.setMaxLines(6);composer.setMinLines(1);
        composer.setPadding(dp(10),dp(10),dp(9),dp(12));composer.setMinHeight(dp(46));
        composer.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
        composer.setLineSpacing(dp(2),1.05f);
        composer.setText(drafts.containsKey(selectedThreadId)?drafts.get(selectedThreadId):"");
        promptView=new PromptSuggestionView(composer,this::fillSuggestion);
        dock.addView(promptView,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout controls=new LinearLayout(this);controls.setGravity(android.view.Gravity.CENTER_VERTICAL);
        ImageButton plus=toolbarIcon("plus","添加内容");
        plus.setOnClickListener(this::insertMenu);controls.addView(plus,new LinearLayout.LayoutParams(dp(40),dp(44)));
        sendModeChoice=text("",12,muted);sendModeChoice.setTextIsSelectable(false);
        sendModeChoice.setGravity(android.view.Gravity.CENTER_VERTICAL);sendModeChoice.setPadding(dp(2),0,dp(6),0);
        sendModeChoice.setOnClickListener(v->chooseSendMode());controls.addView(sendModeChoice,new LinearLayout.LayoutParams(-2,dp(44)));
        modelChoice=text("Codex",13,foreground);modelChoice.setTextIsSelectable(false);modelChoice.setSingleLine(true);
        modelChoice.setGravity(android.view.Gravity.END|android.view.Gravity.CENTER_VERTICAL);
        modelChoice.setEllipsize(android.text.TextUtils.TruncateAt.END);modelChoice.setPadding(dp(2),0,0,0);
        modelChoice.setContentDescription("选择模型与思考强度");
        modelChoice.setOnClickListener(v->modelDialog());controls.addView(modelChoice,new LinearLayout.LayoutParams(0,dp(44),1));
        microphone=toolbarIcon("mic","语音输入");
        microphone.setOnClickListener(v->{if(speechInput!=null&&speechInput.running())speechInput.stop();else beginVoiceInput();});
        controls.addView(microphone,new LinearLayout.LayoutParams(dp(40),dp(44)));
        send=icon("send","发送消息",true);send.setPadding(dp(10),0,dp(10),0);send.setStateListAnimator(null);
        controls.addView(send,new LinearLayout.LayoutParams(dp(38),dp(38)));dock.addView(controls);root.addView(dock);
        sendStatus = text("正在同步聊天状态…", 11, muted); sendStatus.setGravity(android.view.Gravity.CENTER); sendStatus.setTextIsSelectable(false); root.addView(sendStatus);
        sendStatus.setOnClickListener(view -> {
            ChatDrafts.Receipt receipt=book.receipts.get(selectedThreadId);
            if(receipt!=null){inspectReceipt(receipt);return;}
            if (MobileState.isMissing(currentState,selectedThreadId)) { chooseChat(); return; }
            toast("正在重新同步所选聊天"); beginPolling(true);
        });
        send.setOnClickListener(view -> {
            if(speechInput!=null&&speechInput.running()){speechInput.stop();return;}
            String action=composerAction();
            if("interrupt".equals(action)){try{command(new JSONObject().put("op","interrupt").put("turnId",MobileState.activeTurnId(currentThread)),false);}catch(Exception e){toast(error(e));}}
            else if(!"none".equals(action))submit(action);

        });
        composer.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int start,int before,int count){if(!voiceUpdating&&speechInput!=null&&speechInput.running())cancelVoice();setButtons(currentThread!=null&&currentThread.optBoolean("ready"));}public void afterTextChanged(android.text.Editable e){}});
        setButtons(false);
        // The service restores the encrypted snapshot once and publishes
        // it through the same receiver as subsequent live updates.
    }
    private ImageButton toolbarIcon(String name,String description){
        ImageButton view=new ImageButton(this);view.setContentDescription(description);
        view.setImageDrawable(new UiIcon(name,foreground));view.setBackground(null);
        view.setPadding(dp(10),dp(12),dp(10),dp(12));view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return view;
    }
    private void insertMenu(View anchor){
        LinearLayout panel=vertical();panel.setBackground(rounded(surface(43,43,43),18));
        panel.setPadding(dp(8),dp(8),dp(8),dp(8));PopupWindow[] menu={null};
        String[] labels={"粘贴文本","插入代码块","引用上一条回复","选择图片","添加文件"};
        String[] icons={"copy","terminal","back","image","file"};
        String reply="";
        for(int i=chatAdapter.getCount()-1;i>=0;i--){
            ChatRows.Row row=chatAdapter.getItem(i);
            if("message".equals(row.type)&&row.data.optBoolean("final")){
                reply=ChatRows.displayText(row.data.optString("text"));break;
            }
        }
        String previous=reply,chat=selectedThreadId;
        for(int pos=0;pos<labels.length;pos++){
            int i=(pos+3)%labels.length;
            if(i==2&&previous.isEmpty())continue;
            TextView item=text(labels[i],15,foreground);item.setTextIsSelectable(false);
            item.setGravity(android.view.Gravity.CENTER_VERTICAL);item.setPadding(dp(10),0,dp(10),0);
            UiIcon glyph=new UiIcon(icons[i],muted);glyph.setBounds(0,0,dp(18),dp(18));
            item.setCompoundDrawables(glyph,null,null,null);item.setCompoundDrawablePadding(dp(12));
            int action=i;
            item.setOnClickListener(v->{
                menu[0].dismiss();if(!chat.equals(selectedThreadId))return;composer.requestFocus();
                if(action==3||action==4){
                    if(api==null||chat.isEmpty()){toast("请先选择聊天");return;}
                    tools.pick(composeKey(),action==3);return;
                }
                if(action==0){
                    if(!composer.onTextContextMenuItem(android.R.id.pasteAsPlainText))toast("剪贴板中没有文本");
                    return;
                }
                int start=Math.max(0,Math.min(composer.getSelectionStart(),composer.getSelectionEnd()));
                int end=Math.max(start,Math.max(composer.getSelectionStart(),composer.getSelectionEnd()));
                String line=start==0||composer.getText().charAt(start-1)=='\n'?"":"\n";
                String block=action==1?"```\n"+composer.getText().subSequence(start,end)+"\n```\n":
                        "> "+previous.trim().replace("\n","\n> ")+"\n\n";
                composer.getText().replace(start,end,line+block);
                composer.setSelection(start+line.length()+block.length()-(action==1?5:0));
            });
            panel.addView(item,new LinearLayout.LayoutParams(-1,dp(46)));
        }
        menu[0]=AnchoredMenu.show(this,anchor,panel,dp(218),false);
    }
    private void slashCommand(String name){
        if(composer==null||isSending())return;
        if("skills".equals(name)){
            composer.setText("/");composer.setSelection(1);tools.skillsOnly();return;
        }
        if("compact".equals(name)&&(!MobileState.supports(currentThread,"compact")||currentThread==null||
                currentThread.optJSONObject("capabilities")==null||!MobileState.activeTurnId(currentThread).isEmpty())){
            toast("当前聊天无法压缩，请确认电脑支持且任务已结束");return;
        }
        if("model".equals(name)&&!modelChoice.isEnabled()){toast("当前连接无法选择模型");return;}
        if("new".equals(name)&&!MobileState.canCreateThreads(currentState)){toast("当前连接不支持新建聊天");return;}
        composer.setText("");
        switch(name){
            case "":composer.requestFocus();break;
            case "model":modelDialog();break;
            case "new":createProjectChat(selectedThreadId);break;
            case "queue":queueDialog();break;
            case "search":jumpDialog();break;
            case "settings":settingsPage();break;
            case "sync":beginPolling(true);toast("正在重新同步");break;
            case "usage":usageDialog();break;
            case "status":
                new AppSheet(this,"会话状态","info")
                    .message((status.getText().toString().startsWith(computerLabel())?"":computerLabel()+"\n")
                        +status.getText()+"\n"+selectChat.getText()+"\n"+modelChoice.getText())
                    .primary("知道了",null).show();break;
            case "compact":
                String key=composeKey();
                new AppSheet(this,"压缩当前会话？","file")
                    .message("电脑将生成上下文摘要，会消耗模型用量。")
                    .primary("压缩",()->{
                        if(!key.equals(composeKey())||currentThread==null||!selectedThreadId.equals(currentThread.optString("id")))return;
                        try{command(new JSONObject().put("op","compact"),false);}catch(Exception e){toast(error(e));}
                    }).cancel("取消").show();break;
            case "help":
                new AppSheet(this,"斜杠命令","help")
                    .message("输入 / 筛选命令，点击即可执行。")
                    .message("输入 /skills 查看电脑上的技能，选择后随下一条消息提交。")
                    .message("点 ＋ 添加图片或文件，发送时才会上传。")
                    .primary("知道了",null).show();break;
        }
    }
    // Keep drafts and unresolved operation IDs outside Activity bundles. The per-computer
    // document uses the same encrypted local store as the saved phone connection.
    private final java.util.Set<String> checkingReceipts=new java.util.HashSet<>();
    private final java.util.Set<String> checkedReceipts=new java.util.HashSet<>();
    private final Runnable checkCurrentReceipt=()->checkReceipt(false);
    private boolean draftLoadFailed,forgetDrafts;
    private SecureSession draftStore(String computer){return new SecureSession(this,"chat-drafts-"+computer);}
    private void loadDrafts(){
        if(api==null)return;
        try{
            int missing=book.restore(currentKey(),draftStore(currentKey()).load(),uri->{
                try{return checkUriPermission(android.net.Uri.parse(uri),android.os.Process.myPid(),android.os.Process.myUid(),
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)==android.content.pm.PackageManager.PERMISSION_GRANTED;}
                catch(RuntimeException revoked){return false;}
            });
            if(missing>0)toast(missing+" 个附件的访问权限已失效，请重新选择");
        }catch(Exception unavailable){
            draftLoadFailed=true;
            toast("暂时无法读取草稿和发送记录，请重新打开应用");
        }
    }
    private boolean saveDrafts(){
        if(api==null||forgetDrafts)return true;
        if(draftLoadFailed)return false;
        if(composer!=null&&!selectedThreadId.isEmpty()&&!connectionGuideVisible)
            drafts.put(selectedThreadId,composer.getText().toString());
        try{
            draftStore(currentKey()).save(book.snapshot(currentKey()));
            return true;
        }catch(Exception unavailable){
            toast("无法保存草稿和发送记录，请检查本机存储");
            return false;
        }
    }
    private void settleReceipt(ChatDrafts.Receipt receipt){
        if(book.receipts.get(receipt.chat)!=receipt)return;
        boolean selected=receipt.chat.equals(selectedThreadId);
        if(selected&&composer!=null)drafts.put(receipt.chat,composer.getText().toString());
        try{
            if(!book.settle(currentKey(),receipt))return;
            boolean accepted=receipt.status==ChatDrafts.Status.ACCEPTED;
            suggestions.acknowledged(currentKey(),receipt);
            if(selected&&accepted&&receipt.isMessage()&&composer!=null){
                if(composer.getText().toString().equals(receipt.submitted))composer.setText("");
                tools.redrawDraft();
                refreshModelLabel();
            }
            saveDrafts();
            if(selected){
                updateComposer();
                toast(accepted?("queue".equals(receipt.op)?"消息已排队":"桌面已接收"):"未发出，核对内容后可重新提交");
                if(accepted)beginPolling(true);
            }
        }catch(Exception invalid){toast("无法核对草稿，请查看原聊天");}
    }
    private void checkReceipt(boolean explicit){
        if(!visible||api==null||connectionGuideVisible||switchingComputer||isSending())return;
        ChatDrafts.Receipt receipt=book.receipts.get(selectedThreadId);
        if(receipt==null)return;
        if(receipt.status==ChatDrafts.Status.ACCEPTED||receipt.status==ChatDrafts.Status.FAILED){
            settleReceipt(receipt);return;
        }
        if(!explicit&&(checkedReceipts.contains(receipt.id)||currentState==null||!currentState.optBoolean("online")))return;
        if(!checkingReceipts.add(receipt.id))return;
        checkedReceipts.add(receipt.id);
        int epoch=generation;
        RemoteApi owner=api, channel=owner.readChannel();
        updateComposer();
        worker.execute(()->{
            JSONObject result=null;
            try{result=channel.call("GET","/v1/receipt?id="+receipt.id,null,null,4500,7000);}
            catch(Exception ignored){/* Older gateways have no receipt endpoint. Never repeat a POST. */}
            finally{channel.cancel();}
            JSONObject outcome=result;
            runOnUiThread(()->{
                if(epoch!=generation||owner!=api||isDestroyed())return;
                checkingReceipts.remove(receipt.id);
                if(book.receipts.get(receipt.chat)!=receipt)return;
                receipt.reconcile(outcome);
                if(receipt.status==ChatDrafts.Status.ACCEPTED||receipt.status==ChatDrafts.Status.FAILED){
                    settleReceipt(receipt);
                    return;
                }
                if(receipt.status==ChatDrafts.Status.PENDING){
                    renderHandler.postDelayed(()->{
                        if(epoch!=generation||isDestroyed())return;
                        checkedReceipts.remove(receipt.id);
                        if(receipt.chat.equals(selectedThreadId))checkReceipt(false);
                    },3500);
                }
                updateComposer();
            });
        });
    }
    private void inspectReceipt(ChatDrafts.Receipt receipt){
        if(checkingReceipts.contains(receipt.id)||isSending())return;
        if(receipt.status!=ChatDrafts.Status.UNKNOWN){checkReceipt(true);return;}
        AppSheet notice=new AppSheet(this,"提交结果待核对","chat")
            .message("电脑可能已经收到这次操作。请先查看原聊天，避免重复提交。旧版电脑插件无法查询回执。")
            .row("reset","重新查询回执","只检查这次操作，不会重新发送",()->checkReceipt(true))
            .row("chat","核对原聊天","重新同步当前会话",()->beginPolling(true));
        notice.primary("已核对，解除发送保护",()->{
            if(receipt.status!=ChatDrafts.Status.UNKNOWN||checkingReceipts.contains(receipt.id))return;
            if(book.receipts.remove(receipt.chat,receipt)){saveDrafts();updateComposer();}
        }).cancel("稍后核对").show();
    }

    private void submit(String operation) {
        if("slash".equals(operation)){slashCommand(SlashCommands.action(composer.getText().toString()));return;}

        String blocked = MobileState.unavailableReason(currentState, currentThread, isSending());
        if (!blocked.isEmpty()) { toast(blocked); return; }
        String value = composer.getText().toString();
        if (value.trim().isEmpty()&&!tools.has(composeKey())) { toast("请先输入消息"); return; }
        try {
            String key=modelCacheKey(api,selectedThreadId);
            JSONObject payload=ChatDrafts.message(operation,value,currentThread);
            NextTurnModels.Choice sent=nextModels.attach(key,currentThread,payload);
            command(payload,true,()->{
                nextModels.accepted(key,sent);
                if(currentThread!=null&&api!=null&&key.equals(modelCacheKey(api,selectedThreadId)))refreshModelLabel();
            });
        } catch (Exception e) { toast(error(e)); }
    }
    private void command(JSONObject payload, boolean clearComposer){command(payload,clearComposer,null);}
    private void command(JSONObject payload, boolean clearComposer,Runnable confirmed){command(payload,clearComposer,confirmed,null);}
    private void command(JSONObject payload, boolean clearComposer,Runnable confirmed,Runnable failed) {
        if (currentThread == null || api == null || isSending()) return;
        try { if (!payload.has("threadId")) payload.put("threadId", currentThread.getString("id")); } catch (Exception e) { return; }
        RemoteApi client = api; int epoch = generation; String textBefore = composer.getText().toString();
        String id=UUID.randomUUID().toString(),chat=payload.optString("threadId");
        if(book.receipts.containsKey(chat)){
            if(failed!=null)failed.run();
            toast("上一次提交尚待确认，请点输入框下方核对");return;
        }
        String blocked=MobileState.unavailableReason(currentState,currentThread,false);
        if(!chat.equals(currentThread.optString("id"))||!MobileState.supports(currentThread,payload.optString("op"))||!blocked.isEmpty()){
            if(failed!=null)failed.run();
            toast(blocked.isEmpty()?"当前聊天不支持该操作，请在电脑处理":blocked);return;
        }
        final java.util.Set<String> before;try{before=new java.util.HashSet<>(SentMessages.users(currentThread).keySet());}catch(Exception e){if(failed!=null)failed.run();return;}
        String scope=modelCacheKey(client,chat);
        ComposerDraft extra=clearComposer&&tools.has(scope)?tools.snapshot(scope):null;
        if(extra!=null){
            String reason=extra.blocked(currentThread,payload.optString("op"));
            if(!reason.isEmpty()){toast(reason);return;}
        }
        final ChatDrafts.Receipt receipt;
        try{receipt=new ChatDrafts.Receipt(id,payload,extra,"start".equals(payload.opt("op"))
                ?PromptSuggestions.completed(currentKey(),currentThread):null);}
        catch(Exception invalid){if(failed!=null)failed.run();toast("操作信息不完整");return;}
        if(!commands.begin(chat,id)){if(failed!=null)failed.run();return;}
        book.receipts.put(chat,receipt);
        if(!saveDrafts()){
            book.receipts.remove(chat,receipt);commands.finish(chat,id);
            if(failed!=null)failed.run();
            toast("无法保存操作编号，本次未提交");return;
        }
        setButtons(false);RemoteApi channel=client.readChannel();commandChannels.put(id,channel);
        worker.execute(() -> {
            try {
                if(extra!=null){
                    tools.upload(scope,channel,chat,payload,extra,()->epoch==generation);
                    if(epoch!=generation)return;
                }
                if("steer".equals(payload.optString("op"))){
                    JSONObject latest=SessionService.latest;
                    if(latest==null||!client.fingerprint.equals(latest.optString("computer"))
                            ||!ChatDrafts.sameTurn(payload,SessionTarget.findThread(latest,chat)))
                        throw new Exception("原任务已变化，草稿已保留，请核对后再发送");
                }
                if(epoch!=generation||!receipt.dispatch())return;
                channel.call("POST", "/v1/command", payload, id);
                receipt.finish(ChatDrafts.Status.ACCEPTED);
                runOnUiThread(() -> { if (epoch == generation && client == api) {
                    book.receipts.remove(chat,receipt);
                    suggestions.acknowledged(client.fingerprint,receipt);
                    if(extra!=null)tools.accepted(scope,extra);
                    if(extra==null&&clearComposer&&("start".equals(payload.optString("op"))||"steer".equals(payload.optString("op")))){sentMessages.accepted(chat,id,payload.optString("text"),before);if(chat.equals(selectedThreadId)){renderRevision++;scheduleRows();}}
                    if (clearComposer && payload.optString("threadId").equals(selectedThreadId) && composer.getText().toString().equals(textBefore)) { composer.setText(""); drafts.remove(selectedThreadId); }
                    if(clearComposer&&!chat.equals(selectedThreadId))drafts.remove(chat,textBefore);
                    if("model".equals(payload.optString("op"))){JSONObject cached=modelCache.get(modelCacheKey(client,payload.optString("threadId")));if(cached!=null)try{cached.put("current",new JSONObject().put("model",payload.optString("model")).put("effort",payload.optString("effort")).put("serviceTier",payload.optString("serviceTier",cached.optJSONObject("current")==null?"default":cached.optJSONObject("current").optString("serviceTier","default"))));}catch(Exception ignored){}}
                    if(confirmed!=null)confirmed.run();
                    saveDrafts();
                    if(receipt.isMessage()&&chat.equals(selectedThreadId))deliveryNotice(chat,"queue".equals(receipt.op)?"消息已排队":"桌面已接收");
                } });
            } catch (Exception e) {
                receipt.stopPreparing();
                receipt.finish(e instanceof RemoteApi.ApiException apiError&&apiError.notDelivered
                    ? ChatDrafts.Status.FAILED:ChatDrafts.Status.UNKNOWN);
                runOnUiThread(()->{
                    if(epoch!=generation||client!=api)return;
                    if(failed!=null)failed.run();
                    if(receipt.status==ChatDrafts.Status.FAILED){
                        book.receipts.remove(chat,receipt);
                        toast("未发出，"+error(e));
                    }else toast("提交结果待核对，请勿重复发送");
                    saveDrafts();
                });
            } finally {
                channel.cancel();
                runOnUiThread(()->{
                    commandChannels.remove(id);commands.finish(chat,id);
                    if(extra!=null&&epoch==generation)tools.progress(scope,"");
                    if(epoch==generation&&client==api)updateComposer();
                    if(!isDestroyed()&&visible&&book.receipts.get(chat)==receipt)checkReceipt(false);
                });
            }
        });
    }
    private String deliveryChat="",deliveryLabel="";
    private final Runnable clearDelivery=()->{deliveryLabel="";if(!isDestroyed())updateComposer();};
    private void deliveryNotice(String chat,String text){
        deliveryChat=chat;deliveryLabel=text;
        renderHandler.removeCallbacks(clearDelivery);
        renderHandler.postDelayed(clearDelivery,2400);
    }
    private boolean suggestionBlocked(){
        return !visible||switchingComputer||connectionGuideVisible||draftLoadFailed
                ||isSending()||book.receipts.containsKey(selectedThreadId)
                ||(speechInput!=null&&speechInput.running())||tools.has(composeKey())||tools.reading(composeKey());
    }
    private PromptSuggestions.Offer currentSuggestion(){
        return suggestions.forDisplay(currentState,currentThread,SessionService.latest,
                currentKey(),selectedThreadId,composer.getText(),suggestionBlocked());
    }
    private void fillSuggestion(PromptSuggestions.Offer offer){
        // The service may have received another turn while the preview was open.
        PromptSuggestions.Offer latest=currentSuggestion();
        String draft=offer.draftIfCurrent(latest);
        if(draft==null){promptView.bind(latest);return;}
        EditText input=composer;
        input.setText(draft);
        input.setSelection(input.length());
        input.requestFocus();
        input.post(()->{
            if(visible&&input==composer&&input.hasFocus()&&input.isAttachedToWindow())
                getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .showSoftInput(input,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
    }
    private void setButtons(boolean ready) {
        if (send == null) return;
        tools.bind(api,selectedThreadId,currentThread,composer.getText().toString(),isSending());
        if(promptView!=null)promptView.bind(ready?currentSuggestion():null);
        String reason = MobileState.unavailableReason(currentState, currentThread, isSending());
        ready = ready && reason.isEmpty();
        String action=composerAction();
        if(sendModeChoice!=null){
            boolean available=MobileState.supports(currentThread,"queue")||MobileState.supports(currentThread,"steer");
            String mode=sendMode(),label=!MobileState.supports(currentThread,mode)?"模式":"steer".equals(mode)?"插话":"排队";
            sendModeChoice.setVisibility(available&&(!MobileState.activeTurnId(currentThread).isEmpty()||MobileState.supports(currentThread,"queue"))?View.VISIBLE:View.GONE);
            sendModeChoice.setEnabled(ready);sendModeChoice.setAlpha(ready?1f:.5f);
            sendModeChoice.setText(label+"  ⌄");
            sendModeChoice.setContentDescription("模式".equals(label)?"选择可用的发送模式":"发送模式："+label+"，点击切换");
        }
        boolean dictating=speechInput!=null&&speechInput.running(),empty=composer.getText().toString().trim().isEmpty();
        boolean stop="interrupt".equals(action);
        microphone.setEnabled(dictating||empty&&!isSending());
        microphone.setAlpha(microphone.isEnabled()?1f:.4f);
        microphone.setContentDescription(dictating?"停止语音输入":"语音输入");
        microphone.setImageDrawable(new UiIcon(dictating?"stop":"mic",dictating?0xfffc625d:foreground));
        send.setEnabled(!dictating&&(ready&&!"none".equals(action)||"slash".equals(action)));send.setAlpha(send.isEnabled()?1f:.35f);
        send.setBackground(rounded(foreground,20));
        UiIcon image=new UiIcon(stop?"stop":"send",background);image.setBounds(0,0,dp(18),dp(18));send.setCompoundDrawables(image,null,null,null);
        send.setContentDescription(isSending()?"正在提交":stop?"停止当前回复":"queue".equals(action)?"排队发送":"steer".equals(action)?"插话发送":"发送消息");
        JSONArray queued=currentThread==null?null:currentThread.optJSONArray("queuedMessages");if(queueChip!=null){int count=queued==null?0:queued.length();queueChip.setVisibility(count==0?View.GONE:View.VISIBLE);queueChip.setText("已排队 "+count+" 条 · 点击查看");}
        if(sendStatus!=null){
            String hint=dictating?voiceStatus:!reason.isEmpty()?reason+(isSending()||MobileState.connecting(currentState)?"":" · 点此重新同步"):
                    !empty&&("none".equals(action)||"steer".equals(action)||"queue".equals(action))
                    ? MobileState.composerHint(currentThread,action,sendMode(),false):"";
            if(!tools.hint(composeKey()).isEmpty())hint=tools.hint(composeKey());
            if(hint.isEmpty()&&api!=null&&nextModels.get(modelCacheKey(api,selectedThreadId))!=null)
                hint="模型选择将在下一轮发送时生效";
            if("steer".equals(action)&&!dictating&&!isSending()&&tools.hint(composeKey()).isEmpty()){
                String turn=MobileState.activeTurnId(currentThread);
                hint="插话至当前任务 · "+turn.substring(Math.max(0,turn.length()-6));
            }
            if(hint.isEmpty()&&deliveryChat.equals(selectedThreadId))hint=deliveryLabel;
            ChatDrafts.Receipt receipt=book.receipts.get(selectedThreadId);
            if(receipt!=null&&!isSending())hint=checkingReceipts.contains(receipt.id)?"正在核对桌面回执…":
                receipt.status==ChatDrafts.Status.PENDING?"正在等待桌面确认 · 点此查询":"提交结果待确认 · 点此核对聊天";
            if(receipt==null&&MobileState.isMissing(currentState,selectedThreadId))hint="此会话已不在电脑列表中，点此选择其他会话";
            sendStatus.setText(hint);sendStatus.setVisibility(hint.isEmpty()?View.GONE:View.VISIBLE);
        }
    }
    private void conversationMenu(View anchor){
        LinearLayout choices=vertical();choices.setPadding(dp(7),dp(8),dp(7),dp(8));
        choices.setBackground(rounded(surface(43,43,43),18));
        PopupWindow[] menu={null};
        String[] names={"定位对话","重新同步","切换电脑","扫码添加电脑","连接方式","设置"};
        String[] icons={"search","reset","desktop","scan","bolt","settings"};
        Runnable[] actions={this::jumpDialog,()->beginPolling(true),this::computersDialog,()->addComputer(true),this::connectionModeDialog,this::settingsPage};
        for(int i=0;i<names.length;i++){
            TextView option=text(names[i],15,foreground);option.setTextIsSelectable(false);
            option.setGravity(android.view.Gravity.CENTER_VERTICAL);option.setPadding(dp(12),0,dp(12),0);
            UiIcon icon=new UiIcon(icons[i],foreground);icon.setBounds(0,0,dp(18),dp(18));
            option.setCompoundDrawables(icon,null,null,null);option.setCompoundDrawablePadding(dp(12));
            Runnable action=actions[i];option.setOnClickListener(v->{menu[0].dismiss();action.run();});
            choices.addView(option,new LinearLayout.LayoutParams(-1,dp(46)));
        }
        String notice=currentThread==null?"":currentThread.optString("connectionNotice");
        if(!notice.isEmpty()){TextView info=text(notice,12,muted);info.setTextIsSelectable(false);
            info.setPadding(dp(12),dp(6),dp(12),dp(8));choices.addView(info);}
        menu[0]=AnchoredMenu.show(this,anchor,choices,dp(246),false);
    }
    private Runnable refreshQueuePanel;
    private void queueDialog(){
        if(currentThread==null)return;
        JSONArray initial=currentThread.optJSONArray("queuedMessages");
        if(initial==null||initial.length()==0){toast("暂无排队消息");return;}
        String chat=currentThread.optString("id");
        android.app.Dialog dialog=new android.app.Dialog(this);
        LinearLayout page=panel(dialog,"排队消息"),items=vertical();
        ScrollView body=new ScrollView(this);body.addView(items);
        page.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        String[] signature={""};
        Runnable refresh=()->{
            if(currentThread==null||!chat.equals(currentThread.optString("id"))){dialog.dismiss();return;}
            JSONArray messages=currentThread.optJSONArray("queuedMessages");
            if(messages==null||messages.length()==0){dialog.dismiss();return;}
            boolean canRemove=MobileState.supports(currentThread,"queue-remove")
                &&MobileState.unavailableReason(currentState,currentThread,false).isEmpty();
            String next=canRemove+messages.toString();
            if(next.equals(signature[0]))return;
            signature[0]=next;
            items.removeAllViews();
            for(int i=0;i<messages.length();i++){
                JSONObject message=messages.optJSONObject(i);
                if(message==null)continue;
                LinearLayout card=vertical();
                card.setPadding(dp(14),dp(10),dp(14),dp(12));
                card.setBackground(rounded(surface(38,38,38),18));
                String state=message.optString("status"),id=message.optString("id");
                boolean pending="sending".equals(state)||"outcome-unknown".equals(state);
                boolean removable=canRemove&&message.optBoolean("removable",true)&&!pending&&!id.isEmpty();
                String detail="sending".equals(state)?"正在发送":"outcome-unknown".equals(state)?"发送状态待确认":removable?"等待执行":"请在电脑管理";
                card.addView(text("第 "+(i+1)+" 条 · "+detail,12,muted));
                card.addView(text(message.optString("text"),15,foreground));
                if(removable){
                    Button remove=easyTierSecondary("移出队列");
                    remove.setOnClickListener(v->{
                        if(!chat.equals(selectedThreadId)||isSending())return;
                        try{command(new JSONObject().put("op","queue-remove").put("messageId",id),false,dialog::dismiss);}
                        catch(Exception e){toast(error(e));}
                    });
                    card.addView(remove);
                }
                LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,-2);
                space.bottomMargin=dp(10);items.addView(card,space);
            }
        };
        refreshQueuePanel=refresh;
        dialog.setOnDismissListener(d->{if(refreshQueuePanel==refresh)refreshQueuePanel=null;});
        dialog.show();
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setLayout(Math.min(dp(420),getResources().getDisplayMetrics().widthPixels-dp(24)),(int)(getResources().getDisplayMetrics().heightPixels*.72f));
        refresh.run();
    }
    private void render(JSONObject state) throws Exception {
        if (switchingComputer || api == null || state == null || !api.fingerprint.equals(state.optString("computer", api.fingerprint))) return;
        if(connectionGuideVisible){currentState=state;return;}
        currentState = state;
        refreshSettings();
        if(appUpdates!=null&&api!=null&&state.optBoolean("online"))appUpdates.desktop(state.optString("desktopVersion"),api.fingerprint);
        if (selectedThreadId.isEmpty()) selectedThreadId = state.optString("selectedThreadId");
        boolean missing = MobileState.isMissing(state, selectedThreadId);
        currentThread = missing ? null : SessionTarget.findThread(state,selectedThreadId);
        if(currentThread!=null){
            JSONObject visibleThread=new JSONObject();
            java.util.Iterator<String> fields=currentThread.keys();
            while(fields.hasNext()){String key=fields.next();visibleThread.put(key,currentThread.get(key));}
            currentThread=visibleThread;
            if(!MobileState.supports(currentThread,"approve"))currentThread.put("approvals",new JSONArray());
            currentThread.put("questions",MobileState.visibleQuestions(currentThread,request->{
                QuestionAnswers saved=questionDrafts.get(questionDismissalKey(request));
                return saved!=null&&saved.accepted&&saved.questions.toString().equals(request.optJSONArray("questions").toString());
            }));
        }
        if(currentThread==null||!displayedChat.equals(currentThread.optString("id")))chatAdapter.reply.stop();
        updateConnectionDot();updateUsageIndicator();
        if(book.receipts.containsKey(selectedThreadId)&&!isSending()&&!renderHandler.hasCallbacks(checkCurrentReceipt))
            renderHandler.post(checkCurrentReceipt);
        runClock.bind(state.optBoolean("online")?currentThread:null);
        updateQuestionCards();
        if(refreshQueuePanel!=null)refreshQueuePanel.run();
        boolean modelEnabled=MobileState.unavailableReason(state,currentThread,false).isEmpty()&&MobileState.supports(currentThread,"model");
        modelChoice.setEnabled(modelEnabled);
        if(!modelEnabled){dismissModelPopup();modelOpenWanted="";if(currentThread==null)modelChoice.setText("Codex");modelChoice.setAlpha(.9f);}
        else if(modelOpenWanted.isEmpty())modelChoice.setAlpha(1);
        if (currentThread == null) {
            selectChat.setText(missing ? "选择其他会话" : "Codex");
            fullTranscript=java.util.Collections.emptyList();
            status.setText(missing ? "会话不可用 · "+computerLabel()
                : MobileState.connecting(state) ? "正在连接电脑…"
                : state.optBoolean("online") ? "正在加载所选聊天历史…" : "离线 · 暂无该聊天的本地记录");
            status.setContentDescription(status.getText()+"，切换连接方式");
            latestJump.setVisibility(View.GONE);
            renderRevision++;renderHandler.removeCallbacks(prepareRows);deferredRows=null;chatAdapter.replace(java.util.Collections.emptyList());jumpRail.entries(java.util.Collections.emptyList());jumpRail.cancel();railChat="";setButtons(false);displayedChat="";return;
        }
        selectChat.setText(currentThread.optString("name", "Codex"));
        MobileState.QuestionState questionState=MobileState.questionState(currentThread);
        status.setText(MobileState.connecting(state) ? "正在连接电脑 · 显示本地记录"
            : !state.optBoolean("online") ? "离线 · 显示本地保存记录 · " + SessionService.message
            : currentThread.optBoolean("ready")&&!"offline".equals(currentThread.optString("connectionMode")) ? (currentThread.optJSONArray("approvals")!=null&&currentThread.optJSONArray("approvals").length()>0?"等待审批":questionState!=MobileState.QuestionState.NONE?questionState.status:currentThread.optJSONArray("attentionRequests")!=null&&currentThread.optJSONArray("attentionRequests").length()>0?"等待电脑处理":!MobileState.activeTurnId(currentThread).isEmpty()?"正在处理":"已连接电脑")
            : currentThread.optBoolean("historyReady")?"历史可读 · 桌面聊天尚未就绪":"正在加载桌面聊天…");
        if (SessionService.message.contains("保存失败")) status.append(" · " + SessionService.message);
        if("已连接电脑".contentEquals(status.getText()))status.setText(computerLabel()+" · "+networkModeLabel()+"  ›");
        else status.append(" · "+computerLabel());
        status.setContentDescription(status.getText()+"，切换连接方式");
        refreshModelLabel();
        setButtons(currentThread.optBoolean("ready"));if(modelEnabled)loadModels(false);
        renderRevision++;
        if (!currentThread.optString("id").equals(displayedChat)) deferredRows = null;
        scheduleRows();
    }
    private void updateConnectionDot(){
        if(connectionDot==null)return;String state=UsagePresentation.connection(currentState,currentThread,SessionService.message);int color;
        switch(state){case "connected":color=surface(48,209,88);break;case "busy":color=surface(10,132,255);break;case "error":color=surface(255,69,58);break;case "offline":color=surface(142,142,147);break;default:color=surface(255,159,10);}
        connectionDot.setColor(color);
    }
    private void updateQuestionCards(){
        if(questionArea==null)return;JSONArray questions=currentThread==null?null:currentThread.optJSONArray("questions");
        boolean active=currentThread!=null&&currentThread.optBoolean("ready")&&!MobileState.activeTurnId(currentThread).isEmpty();
        if(!active||questions==null)questions=new JSONArray();
        String signature=questions.toString()+MobileState.supports(currentThread,"answer"),chat=currentKey()+":"+selectedThreadId;
        if(signature.equals(questionSignature)&&chat.equals(questionChat))return;
        questionSignature=signature;questionChat=chat;
        if(questionContent.hasFocus()){
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(questionArea.getWindowToken(),0);
            root.requestFocus();
        }
        for(QuestionAnswers model:questionDrafts.values())model.clearSecrets();
        questionContent.removeAllViews();questionArea.scrollTo(0,0);
        for(int i=0;i<questions.length();i++){JSONObject request=questions.optJSONObject(i);if(request!=null){View card=questionCard(request);LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,-2);space.bottomMargin=dp(8);questionContent.addView(card,space);}}
        questionArea.setVisibility(questionContent.getChildCount()==0?View.GONE:View.VISIBLE);
    }
    private JSONObject visibleUsage(){return api!=null&&api.fingerprint.equals(SessionService.usageComputer)?SessionService.usage:null;}
    private void updateUsageIndicator(){
        JSONObject value=visibleUsage();boolean online=currentState!=null&&currentState.optBoolean("online");
        if(usageRings!=null)usageRings.quota(value,online);
        if(usagePrimary!=null&&usagePopup!=null&&usagePopup.isShowing())fillUsageDetails(value,online);
    }
    private String usageLine(JSONObject window,String fallback){
        String label=UsagePresentation.period(window,fallback)+" · "+UsagePresentation.percent(window);long reset=window==null?0:window.optLong("resetsAt");
        if(reset>0)label+="\n"+(reset*1000L<=System.currentTimeMillis()?"等待额度刷新":"重置于 "+new java.text.SimpleDateFormat("M月d日 HH:mm",java.util.Locale.CHINA).format(new java.util.Date(reset*1000L)));
        return label;
    }
    private void fillUsageDetails(JSONObject value,boolean online){
        usagePrimary.setText("外环 · "+usageLine(value==null?null:value.optJSONObject("primary"),"短周期"));
        usageSecondary.setText("内环 · "+usageLine(value==null?null:value.optJSONObject("secondary"),"长周期"));
        long at=value==null?0:value.optLong("updatedAt");
        usageUpdated.setText(value==null||!value.optBoolean("available")?"暂未取得额度，请保持电脑连接。":(!online?"离线 · ":value.optBoolean("stale")?"上次读取 · ":"更新于 ")+(at>0?new java.text.SimpleDateFormat("HH:mm",java.util.Locale.CHINA).format(new java.util.Date(at)):"未知时间"));
    }
    private void usageDialog(){
        if(usagePopup!=null)usagePopup.dismiss();LinearLayout card=vertical();card.setPadding(dp(20),dp(18),dp(20),dp(18));card.setBackground(rounded(surface(37,37,39),24));
        TextView title=text("剩余额度",17,foreground);title.setTypeface(null,Typeface.BOLD);card.addView(title);
        usagePrimary=text("",14,UsageRingsView.OUTER);usagePrimary.setPadding(0,dp(16),0,dp(12));card.addView(usagePrimary);
        usageSecondary=text("",14,UsageRingsView.INNER);usageSecondary.setPadding(0,0,0,dp(14));card.addView(usageSecondary);
        usageUpdated=text("",12,muted);card.addView(usageUpdated);card.addView(text("额度按账号共享，每分钟自动更新。",12,muted));
        fillUsageDetails(visibleUsage(),currentState!=null&&currentState.optBoolean("online"));
        usagePopup=AnchoredMenu.show(this,usageRings,card,dp(292),false);usagePopup.setOnDismissListener(()->{usagePopup=null;usagePrimary=null;usageSecondary=null;usageUpdated=null;});
    }
    private View toolCard(JSONObject tool,String key) {
        LinearLayout card=vertical();card.setPadding(dp(12),0,dp(6),0);
        LinearLayout header=new LinearLayout(this);header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(32));
        ImageView arrow=new ImageView(this);arrow.setImageDrawable(new UiIcon("next",muted));
        header.addView(arrow,new LinearLayout.LayoutParams(dp(13),dp(13)));
        String state=tool.optString("status");
        String label="inProgress".equals(state)?"进行中":ToolSummary.failureLabel(tool);
        String action=tool.optString("title","工具调用"),subject=tool.optString("actionLabel");
        if(!subject.isEmpty())action+=" "+subject;
        TextView title=text(action+(label.isEmpty()?"":" · "+label),13,muted);
        title.setTextIsSelectable(false);title.setIncludeFontPadding(false);
        title.setSingleLine(true);title.setEllipsize(android.text.TextUtils.TruncateAt.END);title.setPadding(dp(7),dp(2),0,dp(2));
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));card.addView(header);
        LinearLayout details=vertical();
        boolean expanded=expandedTools.contains(key);if(expanded)fillToolDetails(details,tool);details.setVisibility(expanded?View.VISIBLE:View.GONE);arrow.setRotation(expanded?90:0);card.addView(details);
        header.setContentDescription((expanded?"收起工具：":"展开工具：")+title.getText());header.setOnClickListener(v->{boolean open=details.getVisibility()!=View.VISIBLE;if(open){expandedTools.add(key);if(details.getChildCount()==0)fillToolDetails(details,tool);}else expandedTools.remove(key);details.setVisibility(open?View.VISIBLE:View.GONE);arrow.setRotation(open?90:0);header.setContentDescription((open?"收起工具：":"展开工具：")+title.getText());});
        return card;
    }
    private void fillToolDetails(LinearLayout details,JSONObject tool){
        String input=tool.optString("input"),output=tool.optString("output");
        if(!input.isEmpty())toolText(details,"输入",input);
        if(!output.isEmpty())toolText(details,"输出",output);
        if(tool.has("exitCode"))details.addView(text("退出码 "+tool.optInt("exitCode"),12,muted));
        if(tool.optBoolean("truncated"))details.addView(text("内容较长，完整记录请在电脑查看。",12,muted));
        chatFiles.add(details,tool.optJSONArray("files"),currentThread.optString("id"),api);
        if(details.getChildCount()==0)details.addView(text("当前工具未提供更多详情。",12,muted));
    }
    private View toolGroup(ChatRows.Row row){
        JSONArray tools=row.data.optJSONArray("items");
        LinearLayout card=vertical();ToolSummary activity=new ToolSummary(tools);
        boolean open=expandedTools.contains(row.key);
        View.OnClickListener toggle=v->{
            if(!expandedTools.add(row.key))expandedTools.remove(row.key);
            chatAdapter.notifyDataSetChanged();
        };
        if(activity.isAgents()){
            java.util.List<JSONObject> agents=activity.agentRows();
            boolean group=agents.size()>1;
            card.addView(conversation.agents(agents,activity.title(),group&&open,group?toggle:null));
            if(group&&open){
                LinearLayout list=vertical();list.setPadding(dp(24),0,0,0);
                for(JSONObject agent:agents)list.addView(conversation.agents(
                    java.util.Collections.singletonList(agent),ToolSummary.agentTitle(agent),false,null));
                card.addView(list);
            }
            return card;
        }
        card.addView(conversation.toolSummary(activity,open,row.data.optBoolean("running"),toggle));
        if(open)for(int i=0;i<tools.length();i++){
            JSONObject tool=tools.optJSONObject(i);
            if(tools.length()==1){
                LinearLayout details=vertical();details.setPadding(dp(12),dp(5),dp(12),dp(8));
                details.setBackground(rounded(palette.dark?0xff232323:0xfff6f6f6,12));
                String failure=ToolSummary.failureLabel(tool);
                if(!failure.isEmpty())details.addView(text(tool.optString("title","工具调用")+" · "+failure,13,muted));
                fillToolDetails(details,tool);card.addView(details);
            }else card.addView(toolCard(tool,row.key+":"+tool.optString("id","tool-"+i)));
        }
        return card;
    }
    private View gallery(ChatRows.Row row){
        LinearLayout card=vertical();
        JSONArray refs=row.data.optJSONArray("files");
        boolean generated="generated".equals(row.type);
        boolean available=ChatRows.canShowImages(refs);
        boolean visible=generated||available&&!collapsedImages.contains(row.key);
        if(!generated){
            String label="已查看 "+(refs==null?0:refs.length())+" 张图像";
            card.addView(conversation.disclosure("images",label,visible,!available?null:v->{
                if(!collapsedImages.add(row.key))collapsedImages.remove(row.key);
                chatAdapter.notifyDataSetChanged();
            }));
        }else if(refs==null||refs.length()==0){
            String status=row.data.optString("status");
            card.addView(text("inProgress".equals(status)?"正在生成图像":"failed".equals(status)?"生成图像失败":"已生成图像",14,muted));
        }
        if(visible&&refs!=null&&refs.length()>0)
            chatFiles.gallery(card,refs,currentThread.optString("id"),api,generated);
        return card;
    }
    private void toggleWork(ChatRows.Row row,View header) {
        int[] y=new int[2],list=new int[2];header.getLocationInWindow(y);scroll.getLocationInWindow(list);
        if(!expandedWork.add(row.key))expandedWork.remove(row.key);
        java.util.List<ChatRows.Row> next=ChatRows.visible(fullTranscript,expandedWork);
        chatAdapter.replace(next);updateJumpRail();
        for(int i=0;i<next.size();i++)if(next.get(i).key.equals(row.key)){
            scroll.anchorAt(i,y[1]-list[1]-scroll.getPaddingTop());break;
        }
    }
    private void applyRows(java.util.List<ChatRows.Row> rows){
        if(chatAdapter==null||currentThread==null)return;
        // Leave the selected text in place while new snapshots arrive. Only
        // the newest deferred snapshot is needed once the user is done.
        if(displayedChat.equals(currentThread.optString("id"))&&scroll.selectingText()){
            deferRows(rows);return;
        }
        // Retain an explicitly expanded action when a streaming turn completes.
        for(ChatRows.Row row:rows)if(!row.children.isEmpty()&&!expandedWork.contains(row.key)){
            for(ChatRows.Row child:row.children)if(expandedTools.contains(child.key)&&fullTranscript.stream().anyMatch(old->old.key.equals(child.key))){
                expandedWork.add(row.key);break;
            }
        }
        fullTranscript=rows;
        rows=ChatRows.visible(fullTranscript,expandedWork);
        String chat=currentThread.optString("id");boolean switched=!chat.equals(displayedChat);
        int first=scroll.getFirstVisiblePosition();View firstView=scroll.getChildAt(0);int top=firstView==null?scroll.getPaddingTop():firstView.getTop();
        String anchor=first<chatAdapter.getCount()?chatAdapter.getItem(first).key:"";
        View last=scroll.getChildAt(scroll.getChildCount()-1);
        boolean bottom=switched||scroll.followingResize()||chatAdapter.getCount()==0||(scroll.getLastVisiblePosition()>=chatAdapter.getCount()-1&&(last==null||last.getBottom()<=scroll.getHeight()-scroll.getPaddingBottom()+dp(80)));
        // Capture the reading position before flushing any pending text.
        // Completion can add several lines even if the message key is unchanged.
        boolean pending=bottom&&chatAdapter.reply.hasHiddenText();
        if(bottom&&visible&&hasWindowFocus()&&!connectionGuideVisible&&!listScrolling&&api!=null&&
            currentState!=null&&currentState.optBoolean("online")&&selectedThreadId.equals(chat)){
            if(switched||"full".equals(currentState.optString("sync")))chatAdapter.reply.stop();
            chatAdapter.reply.observe(api.fingerprint,currentThread,rows);
        }else chatAdapter.reply.stop();
        if(!switched&&chatAdapter.matches(rows)){
            if(pending&&!chatAdapter.reply.hasHiddenText())scroll.followReply();
            return;
        }
        displayedChat=chat;chatAdapter.replace(rows);updateJumpRail();
        if(bottom){if(!rows.isEmpty())scroll.toBottom();}
        else{
            int position=-1;
            for(int i=0;i<rows.size();i++)if(rows.get(i).key.equals(anchor)){position=i;break;}
            // A streaming item may just have moved into a completed work group.
            if(position<0)for(int i=0;i<rows.size();i++)for(ChatRows.Row child:rows.get(i).children)
                if(child.key.equals(anchor)){position=i;top=scroll.getPaddingTop();break;}
            if(!rows.isEmpty())scroll.setSelectionFromTop(position>=0?position:Math.min(first,rows.size()-1),top-scroll.getPaddingTop());
        }
    }
    private void updateLatestJump(){
        if(latestJump==null||scroll==null||chatAdapter==null)return;View last=scroll.getChildAt(scroll.getChildCount()-1);
        boolean bottom=scroll.followingResize()||chatAdapter.getCount()==0||(scroll.getLastVisiblePosition()>=chatAdapter.getCount()-1&&(last==null||last.getBottom()<=scroll.getHeight()-scroll.getPaddingBottom()+dp(48)));
        latestJump.setVisibility(bottom?View.GONE:View.VISIBLE);
    }
    private void jumpTo(String key){
        dismissRailPreview();
        TranscriptListView page=scroll;String chat=displayedChat;
        if(page.endTextSelection()){
            page.postOnAnimation(()->{if(page==scroll&&chat.equals(displayedChat))jumpToRow(key);});
        }else jumpToRow(key);
    }
    private void jumpToRow(String key){
        chatAdapter.reply.stop();
        for(int i=0;i<chatAdapter.getCount();i++)if(chatAdapter.getItem(i).key.equals(key)){scroll.anchorAt(i,0);return;}
        toast("这条记录已更新，请重新选择");
    }
    private void updateJumpRail(){
        if(!displayedChat.equals(railChat)){jumpRail.cancel();dismissModelPopup();railChat=displayedChat;}
        java.util.List<ConversationRail.Entry> entries=new java.util.ArrayList<>();
        for(int i=0;i<chatAdapter.getCount();i++){
            ChatRows.Row row=chatAdapter.getItem(i);if(!"user".equals(row.type))continue;
            String reply="";for(int j=i+1;j<chatAdapter.getCount();j++){ChatRows.Row next=chatAdapter.getItem(j);if("user".equals(next.type))break;if("message".equals(next.type)){reply=ChatRows.displayText(next.data.optString("text"));if(next.data.optBoolean("final"))break;}}
            entries.add(new ConversationRail.Entry(row.key,ChatRows.navigationText(row.data),reply,i));
        }
        jumpRail.setVisibility(entries.size()<3?View.GONE:View.VISIBLE);
        jumpRail.entries(java.util.Collections.unmodifiableList(entries));highlightJumpRail(scroll.getFirstVisiblePosition());
    }
    private void highlightJumpRail(int first){if(jumpRail!=null){View child=scroll.getChildAt(0);float fraction=child==null||child.getHeight()==0?0:Math.max(0,Math.min(1,(scroll.getPaddingTop()-child.getTop())/(float)child.getHeight()));jumpRail.activePosition(first+fraction);}}
    private void dismissRailPreview(){if(railPreview!=null){railPreview.dismiss();railPreview=null;railPreviewContent="";}}
    private void showRailPreview(ConversationRail.Entry entry,int index,int count,float y){
        if(railPreview==null){
            LinearLayout preview=vertical();preview.setPadding(dp(14),dp(12),dp(14),dp(12));preview.setBackground(rounded(surface(43,43,43),16));
            railPreviewTitle=text("",12,muted);railPreviewTitle.setTextIsSelectable(false);preview.addView(railPreviewTitle);
            railPreviewPrompt=text("",14,foreground);railPreviewPrompt.setMaxLines(3);railPreviewPrompt.setEllipsize(android.text.TextUtils.TruncateAt.END);railPreviewPrompt.setTextIsSelectable(false);preview.addView(railPreviewPrompt);
            railPreviewReply=text("",12,muted);railPreviewReply.setMaxLines(3);railPreviewReply.setEllipsize(android.text.TextUtils.TruncateAt.END);railPreviewReply.setTextIsSelectable(false);preview.addView(railPreviewReply);
            railPreview=new PopupWindow(preview,Math.min(dp(330),getResources().getDisplayMetrics().widthPixels-dp(64)),-2,false);railPreview.setTouchable(false);railPreview.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);railPreview.setBackgroundDrawable(rounded(surface(43,43,43),16));railPreview.setElevation(dp(8));
        }
        View panel=railPreview.getContentView();String content=entry.key+":"+index+":"+count+":"+entry.prompt+":"+entry.response;
        if(!content.equals(railPreviewContent)){
            railPreviewContent=content;railPreviewTitle.setText((index+1)+" / "+count+" 条提问 · 松手定位 · 左滑取消快速定位");
            railPreviewPrompt.setText(entry.prompt.substring(0,Math.min(500,entry.prompt.length())));
            railPreviewReply.setText(entry.response.substring(0,Math.min(500,entry.response.length())));railPreviewReply.setVisibility(entry.response.isEmpty()?View.GONE:View.VISIBLE);
            panel.measure(View.MeasureSpec.makeMeasureSpec(railPreview.getWidth(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(getResources().getDisplayMetrics().heightPixels,View.MeasureSpec.AT_MOST));
        }
        int[] railLocation=new int[2];jumpRail.getLocationInWindow(railLocation);int height=panel.getMeasuredHeight();
        int left=Math.max(dp(8),railLocation[0]+jumpRail.visualLeft()-railPreview.getWidth()-dp(8));int top=Math.max(railLocation[1],Math.min(railLocation[1]+jumpRail.getHeight()-height,(int)(railLocation[1]+y-height/2f)));
        if(!railPreview.isShowing()){railPreview.setAnimationStyle(0);railPreview.showAtLocation(root,android.view.Gravity.TOP|android.view.Gravity.LEFT,left,top);panel.setAlpha(0);panel.animate().alpha(1).setDuration(100).start();}else railPreview.update(left,top,railPreview.getWidth(),height);
    }
    private void jumpDialog(){
        java.util.List<ChatRows.Row> users=new java.util.ArrayList<>();java.util.List<String> labels=new java.util.ArrayList<>();
        for(int i=0;i<chatAdapter.getCount();i++){ChatRows.Row row=chatAdapter.getItem(i);if("user".equals(row.type)){users.add(row);labels.add(users.size()+". "+ChatRows.navigationText(row.data));}}
        android.app.Dialog drawer=new android.app.Dialog(this);LinearLayout panel=vertical();panel.setPadding(dp(14),dp(12),dp(14),dp(12));panel.setBackgroundColor(background);panel.addView(toolbar("快捷定位 · 已加载记录",drawer::dismiss));
        ListView list=new ListView(this);list.setDividerHeight(0);list.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,labels){public View getView(int position,View reused,android.view.ViewGroup parent){TextView view=(TextView)super.getView(position,reused,parent);view.setTypeface(TranscriptFont.body());view.setTextColor(foreground);view.setTextSize(14);view.setMaxLines(2);view.setEllipsize(android.text.TextUtils.TruncateAt.END);view.setPadding(dp(12),dp(14),dp(12),dp(14));return view;}});panel.addView(list,new LinearLayout.LayoutParams(-1,0,1));list.setOnItemClickListener((parent,view,position,id)->{jumpTo(users.get(position).key);drawer.dismiss();});drawer.setContentView(panel);android.view.Window window=drawer.getWindow();if(window!=null){window.setBackgroundDrawableResource(android.R.color.transparent);window.setGravity(android.view.Gravity.RIGHT);window.setLayout((int)(getResources().getDisplayMetrics().widthPixels*.86),-1);}drawer.show();int active=0;for(int i=0;i<users.size();i++){for(int j=0;j<=scroll.getFirstVisiblePosition()&&j<chatAdapter.getCount();j++)if(chatAdapter.getItem(j).key.equals(users.get(i).key))active=i;}list.setSelection(active);if(window!=null)window.setLayout((int)(getResources().getDisplayMetrics().widthPixels*.86),-1);
    }
    private void refreshModelLabel(){
        if(currentThread==null||api==null||modelChoice==null)return;
        NextTurnModels.Choice choice=NextTurnModels.onStart(currentThread)?nextModels.get(modelCacheKey(api,selectedThreadId)):null;
        String id=choice!=null?choice.model:currentThread.optString("model");
        String level=choice!=null?choice.effort:currentThread.optString("reasoningEffort");
        boolean enabled=modelChoice.isEnabled();
        String name=id.isEmpty()?(enabled?"选择模型":"Codex"):ModelPresentation.name(id);
        android.text.SpannableStringBuilder label=new android.text.SpannableStringBuilder();
        if("priority".equals(currentThread.optString("serviceTier")))label.append("⚡ ");
        label.append(name);
        if(!level.isEmpty()){
            int from=label.length();
            label.append(" ").append(effortLabel(level));
            int color="ultra".equals(level)||"persistent".equals(level)?(palette.dark?0xffcaa7ff:0xff7642bd):muted;
            label.setSpan(new android.text.style.ForegroundColorSpan(color),from,label.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if(enabled){
            UiIcon arrow=new UiIcon("expand",muted);arrow.setBounds(0,0,dp(14),dp(14));
            modelChoice.setCompoundDrawables(null,null,arrow,null);modelChoice.setCompoundDrawablePadding(dp(3));
        }else modelChoice.setCompoundDrawables(null,null,null,null);
        modelChoice.setText(label);
        modelChoice.setContentDescription(enabled?"选择模型与思考强度":name+"，请在电脑上切换");
    }
    private String modelCacheKey(RemoteApi client,String threadId){return client.fingerprint+":"+threadId;}
    private void loadModels(boolean open){
        if(api==null||!MobileState.unavailableReason(currentState,currentThread,false).isEmpty()||!MobileState.supports(currentThread,"model")){if(open)toast("当前无法切换模型，请在电脑上操作");return;}
        RemoteApi client=api;String threadId=currentThread.optString("id"),key=modelCacheKey(client,threadId);int epoch=generation;
        JSONObject cached=modelCache.get(key);if(cached!=null&&!currentThread.optString("model").isEmpty())try{cached.put("current",new JSONObject().put("model",currentThread.optString("model")).put("effort",currentThread.optString("reasoningEffort")).put("serviceTier",currentThread.optString("serviceTier","default")));}catch(Exception ignored){}
        if(cached!=null&&NextTurnModels.onStart(currentThread)!=NextTurnModels.onStart(cached)){
            modelCache.remove(key);modelCacheAt.remove(key);cached=null;
        }
        if(open&&cached!=null){modelOpenWanted="";modelChoice.setAlpha(1);showModelMenu(cached.optJSONArray("models"),cached.optJSONObject("current"),threadId,client,epoch);open=false;}
        if(open){modelOpenWanted=key;modelChoice.setAlpha(.6f);}
        ModelLoad prior=modelLoading.get(key);if(prior!=null&&prior.client==client&&prior.epoch==epoch)return;
        long age=android.os.SystemClock.uptimeMillis()-modelCacheAt.getOrDefault(key,0L);
        if(!open&&modelCacheAt.containsKey(key)&&age<(cached==null?15000:60000))return;
        ModelLoad request=new ModelLoad(client,epoch);modelLoading.put(key,request);
        worker.execute(()->{try{
            JSONObject result=client.call("GET","/v1/models?threadId="+java.net.URLEncoder.encode(threadId,"UTF-8"),null,null);
            runOnUiThread(()->{
                if(modelLoading.get(key)==request)modelLoading.remove(key);if(isDestroyed()||client!=api||epoch!=generation)return;
                JSONArray models=result.optJSONArray("models");if(models==null||models.length()==0){modelCacheAt.put(key,android.os.SystemClock.uptimeMillis());if(key.equals(modelOpenWanted)){modelOpenWanted="";modelChoice.setAlpha(1);toast("电脑未提供可选模型");}return;}
                if(modelCache.size()>=24&&!modelCache.containsKey(key)){String oldest=modelCache.keySet().iterator().next();modelCache.remove(oldest);modelCacheAt.remove(oldest);}
                modelCache.put(key,result);modelCacheAt.put(key,android.os.SystemClock.uptimeMillis());
                if(key.equals(modelOpenWanted)){modelOpenWanted="";modelChoice.setAlpha(1);if(threadId.equals(selectedThreadId))showModelMenu(models,result.optJSONObject("current"),threadId,client,epoch);}
            });
        }catch(Exception e){runOnUiThread(()->{if(modelLoading.get(key)==request)modelLoading.remove(key);if(isDestroyed()||client!=api||epoch!=generation)return;modelCacheAt.put(key,android.os.SystemClock.uptimeMillis());if(key.equals(modelOpenWanted)){modelOpenWanted="";modelChoice.setAlpha(1);toast("读取模型失败："+error(e));}});}});
    }
    private void modelDialog(){if(!isSending())loadModels(true);}
    private String effortLabel(String value){return ModelPresentation.effort(value);}
    private boolean modelContextValid(String threadId,RemoteApi client,int epoch){return !isDestroyed()&&client==api&&epoch==generation&&threadId.equals(selectedThreadId)&&MobileState.unavailableReason(currentState,currentThread,false).isEmpty()&&MobileState.supports(currentThread,"model");}
    private void applyModel(JSONObject model,String effort,String threadId,RemoteApi client,int epoch){
        if(!modelContextValid(threadId,client,epoch)){toast("聊天或连接已变化，请重新打开模型设置");return;}if(isSending()){toast("正在提交，请稍候");return;}
        try{command(new JSONObject().put("op","model").put("model",model.getString("model")).put("effort",effort),false);}catch(Exception e){toast(error(e));}
    }
    private void dismissModelPopup(){if(modelPopup!=null){modelPopup.dismiss();modelPopup=null;}}
    private void showModelMenu(JSONArray models,JSONObject supplied,String threadId,RemoteApi client,int epoch){
        if(!modelContextValid(threadId,client,epoch))return;
        if(models==null||models.length()==0){toast("电脑未提供可选模型");return;}
        if(NextTurnModels.onStart(currentThread)){
            String key=modelCacheKey(client,threadId);
            dismissModelPopup();
            modelPopup=new NextTurnMenu(this,models,currentThread.optString("model"),
                currentThread.optString("reasoningEffort"),currentThread.optString("serviceTier","default"),nextModels.get(key),choice->{
                    if(!modelContextValid(threadId,client,epoch)||!NextTurnModels.onStart(currentThread)||isSending()){
                        toast("聊天状态已变化，请重新选择");return;
                    }
                    nextModels.select(key,choice);refreshModelLabel();setButtons(currentThread.optBoolean("ready"));
                }).show(modelChoice);
            return;
        }
        JSONObject selected=models.optJSONObject(0);for(int i=0;i<models.length();i++){JSONObject candidate=models.optJSONObject(i);if(supplied!=null&&candidate.optString("model").equals(supplied.optString("model")))selected=candidate;}
        final JSONObject model=selected;final JSONObject current=supplied==null?new JSONObject():supplied;
        JSONArray available=model.optJSONArray("efforts");if(available==null||available.length()==0){toast("此模型未提供思考强度");return;}
        final JSONArray efforts=ModelPresentation.sliderEfforts(available,current.optString("effort"));
        String effort=current.optString("effort",model.optString("defaultEffort"));int initial=0;for(int i=0;i<efforts.length();i++)if(efforts.optString(i).equals(effort))initial=i;
        dismissModelPopup();LinearLayout panel=vertical();panel.setPadding(dp(12),dp(4),dp(12),dp(6));GradientDrawable background=rounded(surface(42,42,42),22);background.setStroke(dp(1),surface(65,65,65));panel.setBackground(background);
        LinearLayout heading=new LinearLayout(this);heading.setGravity(android.view.Gravity.CENTER_VERTICAL);
        JSONObject fastOption=null;JSONArray tiers=model.optJSONArray("serviceTiers");if(tiers!=null)for(int i=0;i<tiers.length();i++)if("priority".equals(tiers.optJSONObject(i).optString("id")))fastOption=tiers.optJSONObject(i);final JSONObject fastTier=fastOption;
        final boolean[] fast={"priority".equals(current.optString("serviceTier"))},pending={false};final int[] confirmed={initial};
        ImageView lightning=new ImageView(this);lightning.setPadding(dp(8),dp(8),dp(8),dp(8));heading.addView(lightning,new LinearLayout.LayoutParams(dp(34),dp(34)));lightning.setEnabled(fastTier!=null);
        TextView strength=text(effortLabel(efforts.optString(initial)),16,surface(65,137,251));strength.setGravity(android.view.Gravity.CENTER);strength.setTextIsSelectable(false);strength.setPadding(0,0,0,0);heading.addView(strength,new LinearLayout.LayoutParams(0,dp(34),1));
        ImageView reset=new ImageView(this);reset.setImageDrawable(new UiIcon("reset",muted));reset.setPadding(dp(8),dp(8),dp(8),dp(8));reset.setContentDescription("恢复默认推理强度");heading.addView(reset,new LinearLayout.LayoutParams(dp(34),dp(34)));panel.addView(heading);
        TextView modelName=text(ModelPresentation.name(model.optString("displayName",model.optString("model")))+" ›",13,surface(191,191,191));modelName.setGravity(android.view.Gravity.CENTER);modelName.setPadding(0,0,0,0);modelName.setTextIsSelectable(false);modelName.setSingleLine(true);modelName.setEllipsize(android.text.TextUtils.TruncateAt.END);modelName.setContentDescription("选择模型");panel.addView(modelName,new LinearLayout.LayoutParams(-1,dp(22)));
        final EffortSlider[] sliderView={null};
        Runnable style=()->{
            boolean ultra="ultra".equals(efforts.optString(sliderView[0]==null?confirmed[0]:sliderView[0].getProgress()));
            strength.setTextColor(ultra?surface(176,121,255):surface(65,137,251));
            lightning.setImageDrawable(new UiIcon(fast[0]?"bolt-filled":"bolt",fast[0]?(ultra?surface(174,116,255):surface(85,155,255)):muted));lightning.setBackground(rounded(fast[0]?surface(59,59,59):Color.TRANSPARENT,10));lightning.setAlpha(fastTier==null?.35f:pending[0]?.55f:1f);lightning.setContentDescription(fastTier==null?"此模型未提供快速模式":fast[0]?"快速模式已开启，点按切换标准模式，用量更多":"标准模式，点按启用快速模式，用量更多");
            if(sliderView[0]!=null){sliderView[0].ultra(ultra);sliderView[0].fast(fast[0]);}
        };
        java.util.function.BiConsumer<Integer,String> submit=(index,tier)->{
            if(pending[0]||isSending()||!modelContextValid(threadId,client,epoch))return;
            try{JSONObject payload=new JSONObject().put("op","model").put("threadId",threadId).put("model",model.getString("model")).put("effort",efforts.optString(index));if(tier!=null)payload.put("serviceTier",tier);
                pending[0]=true;sliderView[0].setEnabled(false);lightning.setEnabled(false);reset.setEnabled(false);modelName.setEnabled(false);style.run();
                Runnable enable=()->{pending[0]=false;sliderView[0].setEnabled(efforts.length()>1);lightning.setEnabled(fastTier!=null);reset.setEnabled(true);modelName.setEnabled(true);style.run();};
                command(payload,false,()->{confirmed[0]=index;if(tier!=null)fast[0]="priority".equals(tier);try{current.put("model",model.getString("model")).put("effort",efforts.optString(index)).put("serviceTier",fast[0]?"priority":"default");}catch(Exception ignored){}enable.run();},()->{sliderView[0].setProgress(confirmed[0]);strength.setText(effortLabel(efforts.optString(confirmed[0])));enable.run();});
            }catch(Exception e){toast(error(e));}
        };
        EffortSlider slider=new EffortSlider(this,efforts.length(),initial,new EffortSlider.Listener(){
            public void preview(int index){strength.setText(effortLabel(efforts.optString(index)));style.run();}
            public void commit(int index){if(index!=confirmed[0])submit.accept(index,null);}
        });sliderView[0]=slider;panel.addView(slider,new LinearLayout.LayoutParams(-1,dp(46)));style.run();
        lightning.setOnClickListener(v->{if(fastTier!=null)submit.accept(confirmed[0],fast[0]?"default":"priority");});
        reset.setOnClickListener(v->{String defaultEffort=model.optString("defaultEffort");for(int i=0;i<efforts.length();i++)if(efforts.optString(i).equals(defaultEffort)){slider.setProgress(i);if(i!=confirmed[0])submit.accept(i,null);return;}});
        modelName.setOnClickListener(v->{dismissModelPopup();showModelPicker(models,current,threadId,client,epoch);});
        modelPopup=AnchoredMenu.show(this,modelChoice,panel,dp(320),false);
    }
    private void showModelPicker(JSONArray models,JSONObject current,String threadId,RemoteApi client,int epoch){
        final PopupWindow[] menu={null};LinearLayout panel=vertical();panel.setPadding(dp(14),dp(10),dp(14),dp(12));panel.setBackground(rounded(surface(42,42,42),22));TextView title=text("选择模型",13,muted);title.setTextIsSelectable(false);panel.addView(title);
        TextView group=text("默认",15,foreground);group.setTextIsSelectable(false);group.setPadding(0,dp(6),0,0);panel.addView(group);TextView subtitle=text("推荐模型集",13,muted);subtitle.setTextIsSelectable(false);subtitle.setPadding(0,dp(2),0,dp(8));panel.addView(subtitle);
        ScrollView options=new ScrollView(this);LinearLayout rows=vertical();options.addView(rows);
        for(int i=0;i<models.length();i++){
            JSONObject model=models.optJSONObject(i);boolean selected=current!=null&&model.optString("model").equals(current.optString("model"));LinearLayout row=new LinearLayout(this);row.setGravity(android.view.Gravity.CENTER_VERTICAL);row.setPadding(0,0,0,0);
            TextView name=text(ModelPresentation.name(model.optString("displayName",model.optString("model"))),15,foreground);name.setTextIsSelectable(false);row.addView(name,new LinearLayout.LayoutParams(0,dp(36),1));TextView check=text(selected?"✓":"",17,foreground);check.setTextIsSelectable(false);check.setGravity(android.view.Gravity.CENTER);row.addView(check,new LinearLayout.LayoutParams(dp(24),dp(36)));row.setContentDescription("选择模型 "+name.getText()+(selected?"，当前模型":""));
            row.setOnClickListener(v->{menu[0].dismiss();if(selected)showModelMenu(models,current,threadId,client,epoch);else applyModel(model,model.optString("defaultEffort"),threadId,client,epoch);});rows.addView(row);
        }
        panel.addView(options,new LinearLayout.LayoutParams(-1,Math.min(dp(models.length()*36),(int)(getResources().getDisplayMetrics().heightPixels*.55))));menu[0]=AnchoredMenu.show(this,modelChoice,panel,dp(320),false);modelPopup=menu[0];
    }
    private View questionCard(JSONObject request){
        String scope=questionDismissalKey(request);
        JSONArray fields=request.optJSONArray("questions");
        QuestionAnswers saved=questionDrafts.get(scope);
        if(saved==null||!saved.questions.toString().equals(fields.toString())){
            saved=new QuestionAnswers(fields);
            questionDrafts.put(scope,saved);
            while(questionDrafts.size()>24)questionDrafts.remove(questionDrafts.keySet().iterator().next());
        }
        // A transient server-side submission may still fail. Only a confirmed
        // local command may mark the retained draft as accepted.
        if(request.optBoolean("submitting")&&!saved.accepted){
            saved.clearSecrets();
            saved=new QuestionAnswers(fields);
            saved.accepted=true;
        }
        QuestionAnswers answers=saved;
        boolean readOnly=!QuestionAnswers.canAnswer(currentThread,request);
        android.content.SharedPreferences prefs=getSharedPreferences("dismissedQuestions",MODE_PRIVATE);
        answers.collapsed=prefs.getStringSet("keys",java.util.Collections.emptySet()).contains(scope);
        Runnable toggle="async".equals(request.optString("kind"))?()->{
            if(!scope.equals(questionDismissalKey(request)))return;
            java.util.Set<String> keys=new java.util.LinkedHashSet<>(prefs.getStringSet("keys",java.util.Collections.emptySet()));
            if(answers.collapsed)keys.add(scope);else keys.remove(scope);
            while(keys.size()>300)keys.remove(keys.iterator().next());
            prefs.edit().putStringSet("keys",keys).apply();
        }:null;
        return new QuestionForm(this,answers,readOnly,toggle,card->{
            if(isSending()){toast("正在提交，请稍候");return;}
            if(answers.accepted||api==null||!scope.equals(questionDismissalKey(request))
                ||!QuestionAnswers.canAnswer(currentThread,request)){toast("问题已变化，请检查聊天状态");return;}
            try{
                JSONObject payload=answers.payload(request);
                card.submitting(true);
                command(payload,false,()->{
                    answers.accepted=true;answers.clearSecrets();card.submitting(false);
                    if(scope.equals(questionDismissalKey(request))&&questionDrafts.get(scope)==answers){
                        try{render(currentState);}catch(Exception e){toast(error(e));}
                    }
                },()->{answers.accepted=false;card.submitting(false);});
            }catch(Exception e){card.submitting(false);toast(error(e));}
        });
    }
    private String questionDismissalKey(JSONObject request){
        String key=(api==null?"":api.fingerprint)+":"+selectedThreadId+":"+request.optString("turnId")+":"+request.optString("id");
        try{byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));StringBuilder hex=new StringBuilder();for(byte value:digest)hex.append(String.format(java.util.Locale.ROOT,"%02x",value&255));return hex.toString();}catch(Exception ignored){throw new IllegalStateException("SHA-256 unavailable");}
    }
    private final class ChatAdapter extends BaseAdapter {
        private final ReplyAnimator reply=new ReplyAnimator(scroll);
        private java.util.List<ChatRows.Row> rows=java.util.Collections.emptyList();
        private final java.util.Map<String,Long> ids=new java.util.HashMap<>();private long nextId;
        boolean matches(java.util.List<ChatRows.Row> value){if(value.size()!=rows.size())return false;for(int i=0;i<value.size();i++)if(!value.get(i).key.equals(rows.get(i).key)||!value.get(i).signature.equals(rows.get(i).signature))return false;return true;}
        void replace(java.util.List<ChatRows.Row> value){rows=value;notifyDataSetChanged();}
        public int getCount(){return rows.size();}public ChatRows.Row getItem(int position){return rows.get(position);}
        public long getItemId(int position){String key=getItem(position).key;Long id=ids.get(key);if(id==null){id=++nextId;ids.put(key,id);}return id;}
        public boolean hasStableIds(){return true;}public boolean areAllItemsEnabled(){return false;}public boolean isEnabled(int position){return "question".equals(getItem(position).type);}
        public int getViewTypeCount(){return 2;}public int getItemViewType(int position){return "question".equals(getItem(position).type)?1:0;}
        public View getView(int position,View recycled,android.view.ViewGroup parent){
            ChatRows.Row row=getItem(position);LinearLayout wrapper=recycled instanceof LinearLayout?(LinearLayout)recycled:vertical();
            String bound=row.key+":"+row.signature+":"+expandedTools.contains(row.key)+":"+expandedWork.contains(row.key)+":"+collapsedImages.contains(row.key);
            if(bound.equals(wrapper.getTag()))return wrapper;
            wrapper.removeAllViews();wrapper.setTag(bound);wrapper.setPadding(0,0,0,0);
            if("work".equals(row.type)){
                wrapper.addView(conversation.disclosure("clock",ChatRows.workLabel(row.data),expandedWork.contains(row.key),v->toggleWork(row,v)));
            }else if("tools".equals(row.type))wrapper.addView(toolGroup(row));
            else if("gallery".equals(row.type)||"generated".equals(row.type))wrapper.addView(gallery(row));
            else if("user".equals(row.type)||"message".equals(row.type)){
                wrapper.addView(conversation.message(row.data,"user".equals(row.type),currentThread.optString("id"),api,reply.forRow(row)));
            }
            else if("activity".equals(row.type))wrapper.addView(conversation.activity(row.data));
            else if("outcome".equals(row.type))wrapper.addView(text(row.data.optString("label"),14,muted));
            else if("attention".equals(row.type)){
                LinearLayout card=vertical();
                card.setBackground(rounded(surface(35,35,35),16));
                card.setPadding(dp(14),dp(8),dp(14),dp(8));
                card.addView(text(row.data.optString("title","需要在电脑处理"),15,foreground));
                card.addView(text(row.data.optString("message","请在电脑处理此请求"),13,muted));
                wrapper.addView(card);
            }
            else if("approval".equals(row.type)){
                JSONObject approval=row.data;String threadId=currentThread.optString("id");
                Button reviewButton=button(approval.optBoolean("submitting")?"审批已提交 · 等待确认":"查看并处理"+("file".equals(approval.optString("kind"))?"文件审批":"命令审批"));reviewButton.setEnabled(!approval.optBoolean("submitting"));reviewButton.setOnClickListener(v->review(approval,threadId));wrapper.addView(reviewButton);
            }else {TextView welcome=text(row.data.optBoolean("historyReady")?"今天想做什么？":"正在同步对话…",21,foreground);welcome.setGravity(android.view.Gravity.CENTER);welcome.setPadding(dp(8),dp(90),dp(8),dp(32));wrapper.addView(welcome);}
            return wrapper;
        }
    }
    private void toolText(LinearLayout parent,String label,String value){parent.addView(text(label,11,muted));TextView body=text(value,12,foreground);body.setTypeface(Typeface.MONOSPACE);body.setHorizontallyScrolling(true);HorizontalScrollView horizontal=new HorizontalScrollView(this);horizontal.addView(body);parent.addView(horizontal);}
    private void review(JSONObject approval, String threadId) {
        try {
            String details = "命令：\n" + approval.optString("command", "") + "\n\n目录：" + approval.optString("cwd", "") + "\n\n原因：" + approval.optString("reason", "");
            if ("file".equals(approval.optString("kind"))) details = "文件变更：\n" + approval.getJSONArray("changes").toString(2);
            TextView content=text(details,14,foreground);
            content.setTypeface(Typeface.MONOSPACE);
            content.setPadding(dp(14),dp(12),dp(14),dp(12));
            content.setBackground(rounded(surface(50,50,50),14));
            AppSheet dialog=new AppSheet(this,"桌面请求审批","shield").content(content);
            RemoteApi origin=api;
            JSONArray decisions=approval.getJSONArray("decisions");
            for(int i=0;i<decisions.length();i++){
                String decision=decisions.getString(i);
                Runnable action=()->{
                    if(api!=origin||!threadId.equals(selectedThreadId)||!pendingApproval(approval)){
                        toast("这项审批已变化，请返回会话查看");return;
                    }
                    try{command(new JSONObject().put("op","approve").put("threadId",threadId)
                        .put("turnId",approval.optString("turnId")).put("requestId",approval.get("id"))
                        .put("decision",decision),false);}
                    catch(Exception e){toast(error(e));}
                };
                if("accept".equals(decision))dialog.primary("允许一次",action);
                else if("decline".equals(decision))dialog.secondary("拒绝",action);
                else if("cancel".equals(decision))dialog.destructiveRow("stop","取消任务",null,action);
            }
            dialog.cancel("稍后处理").show();
        }catch(Exception e){toast(error(e));}
    }
    private boolean pendingApproval(JSONObject request){
        JSONArray approvals=currentThread==null?null:currentThread.optJSONArray("approvals");
        if(approvals==null||!selectedThreadId.equals(currentThread.optString("id")))return false;
        for(int i=0;i<approvals.length();i++){
            JSONObject pending=approvals.optJSONObject(i);
            if(pending!=null&&!pending.optBoolean("submitting")&&request.has("id")
                    &&request.optString("id").equals(pending.optString("id"))
                    &&request.optString("turnId").equals(pending.optString("turnId")))return true;
        }
        return false;
    }
    private void easyTierDialog() { easyTierDialog(etTarget(),null,null); }

    private void easyTierDialog(String target,PairingInfo initial,java.util.function.Consumer<String> afterSave) {
        try {
            if(initial!=null)PairingPreview.checkTarget(initial,target);
            JSONObject stored=storage.et(target);
            boolean configured=stored!=null;
            boolean reusable=!configured&&!target.isEmpty()&&EasyTierService.hasProfile(this,target);
            JSONObject saved=configured?stored:new JSONObject();
            Dialog dialog=new Dialog(this);
            LinearLayout page=panel(dialog,"EasyTier 组网");
            Button help=icon("help","组网帮助与许可",false);
            help.setOnClickListener(v->easyTierHelp());
            ((LinearLayout)page.getChildAt(0)).addView(help,new LinearLayout.LayoutParams(dp(48),dp(48)));
            page.setFocusableInTouchMode(true);
            page.requestFocus();
            fullWindow(dialog.getWindow());
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            ScrollView settingsScroll=new ScrollView(this);
            settingsScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            settingsScroll.setPadding(0,0,0,dp(12));
            settingsScroll.setClipToPadding(false);
            LinearLayout form=vertical();
            settingsScroll.addView(form);
            page.addView(settingsScroll,new LinearLayout.LayoutParams(-1,0,1));

            LinearLayout status=easyTierCard(form);
            status.setOrientation(LinearLayout.HORIZONTAL);
            status.setGravity(android.view.Gravity.CENTER_VERTICAL);
            ImageView desktop=new ImageView(this);
            desktop.setImageDrawable(new UiIcon("desktop",accent));
            desktop.setPadding(dp(11),dp(11),dp(11),dp(11));
            desktop.setBackground(rounded(palette.dark?0xff29364c:0xffe1eaff,16));
            status.addView(desktop,new LinearLayout.LayoutParams(dp(48),dp(48)));
            LinearLayout details=vertical();
            details.setPadding(dp(13),0,0,0);
            TextView computer=text(target.isEmpty()?"新电脑":computerLabel(),18,foreground);
            computer.setTextIsSelectable(false);
            computer.setTypeface(TranscriptFont.body(),Typeface.BOLD);
            computer.setPadding(0,0,0,dp(4));
            computer.setMaxLines(2);
            computer.setEllipsize(android.text.TextUtils.TruncateAt.END);
            details.addView(computer);
            TextView appOnly=text("仅此应用 · 不占用系统 VPN",13,muted);
            appOnly.setTextIsSelectable(false);
            appOnly.setPadding(0,0,0,dp(4));
            details.addView(appOnly);
            TextView networkStatus=text("",13,muted);
            networkStatus.setTextIsSelectable(false);
            networkStatus.setPadding(0,0,0,0);
            details.addView(networkStatus);
            status.addView(details,new LinearLayout.LayoutParams(0,-2,1));

            LinearLayout imports=easyTierCard(form);
            String scanHint="在电脑端选择「已有 EasyTier」→「入网并配对」生成二维码。"
                +(target.isEmpty()?"扫码后回到配对页确认。":"");
            TextView importHint=text(scanHint,13,muted);
            importHint.setTextIsSelectable(false);
            importHint.setPadding(0,0,0,dp(12));
            imports.addView(importHint);
            Button scan=easyTierAction("扫码导入组网配置","scan",!configured);
            imports.addView(scan);
            LinearLayout alternatives=new LinearLayout(this);
            alternatives.setPadding(0,dp(8),0,0);
            imports.addView(alternatives);
            Button picture=easyTierAction("从图片识别","image",false);
            Button paste=easyTierAction("粘贴配对信息","copy",false);
            alternatives.addView(picture,new LinearLayout.LayoutParams(0,-2,1));
            LinearLayout.LayoutParams right=new LinearLayout.LayoutParams(0,-2,1);
            right.setMarginStart(dp(8));
            alternatives.addView(paste,right);

            LinearLayout editor=easyTierCard(form);
            editor.setPadding(dp(16),dp(5),dp(16),dp(5));
            TextView preview=text("",14,foreground);
            preview.setTextIsSelectable(false);
            preview.setPadding(0,dp(12),0,dp(6));
            editor.addView(preview);
            LinearLayout disclosure=new LinearLayout(this);
            disclosure.setGravity(android.view.Gravity.CENTER_VERTICAL);
            disclosure.setMinimumHeight(dp(50));
            disclosure.setFocusable(true);
            ImageView edit=new ImageView(this);
            edit.setImageDrawable(new UiIcon("settings",foreground));
            disclosure.addView(edit,new LinearLayout.LayoutParams(dp(21),dp(21)));
            TextView manual=text("",16,foreground);
            manual.setTextIsSelectable(false);
            manual.setPadding(dp(12),dp(8),dp(8),dp(8));
            disclosure.addView(manual,new LinearLayout.LayoutParams(0,-2,1));
            ImageView arrow=new ImageView(this);
            arrow.setImageDrawable(new UiIcon("expand",muted));
            disclosure.addView(arrow,new LinearLayout.LayoutParams(dp(18),dp(18)));
            editor.addView(disclosure);
            LinearLayout fields=vertical();
            fields.setPadding(0,0,0,dp(12));
            editor.addView(fields);
            EditText name=field("与电脑一致"),secret=field("与电脑一致"),cidr=field("例如 10.90.0.2/24"),peers=field("每行一个，例如 tcp://节点IP:11010");
            name.setText(saved.optString("name"));
            secret.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            secret.setTypeface(TranscriptFont.body());
            secret.setText(saved.optString("secret"));
            cidr.setText(saved.optString(saved.optBoolean("dhcp")?"networkCidr":"cidr"));
            peers.setSingleLine(false);
            peers.setMinLines(2);
            peers.setMaxLines(4);
            peers.setText(saved.optString("peers"));
            easyTierField(fields,"网络名称",name);
            easyTierField(fields,"网络密钥",secret);
            android.widget.Switch dhcp=new android.widget.Switch(this);
            dhcp.setText("自动分配手机地址（DHCP）");
            dhcp.setTypeface(TranscriptFont.body());
            dhcp.setTextColor(foreground);
            dhcp.setTextSize(14);
            dhcp.setMinHeight(dp(52));
            dhcp.setChecked(saved.optBoolean("dhcp"));
            fields.addView(dhcp);
            TextView addressLabel=easyTierField(fields,"",cidr);
            easyTierField(fields,"组网节点",peers);
            Button official=easyTierAction("添加官方公共节点","plus",false);
            LinearLayout.LayoutParams nodeParams=new LinearLayout.LayoutParams(-1,-2);
            nodeParams.topMargin=dp(12);
            fields.addView(official,nodeParams);

            // A single action bar stays reachable while reviewing or editing a long profile.
            LinearLayout controls=new LinearLayout(this);
            controls.setPadding(0,dp(8),0,0);
            page.addView(controls);
            Button saveOnly=easyTierAction("仅保存",null,false);
            Button connect=easyTierAction("连接 EasyTier",null,true);
            Button disconnect=easyTierAction("断开 EasyTier",null,false);
            disconnect.setTextColor(palette.dark?0xffffa39e:0xffb3261e);
            LinearLayout.LayoutParams left=new LinearLayout.LayoutParams(0,-2,1);
            controls.addView(saveOnly,left);
            controls.addView(connect,new LinearLayout.LayoutParams(0,-2,1.5f));
            controls.addView(disconnect,new LinearLayout.LayoutParams(0,-2,1));
            android.os.Handler updater=new android.os.Handler(getMainLooper());
            class NetworkPage implements Runnable,android.text.TextWatcher {
                PairingInfo imported;
                boolean expanded,edited,locked;
                void refresh(){
                    boolean owner=EasyTierService.belongsTo(target);
                    boolean running=EasyTierService.running;
                    if(locked!=owner){
                        locked=owner;
                        importHint.setTextColor(muted);
                        importHint.setText(owner?"断开 EasyTier 后可导入或修改配置。":scanHint);
                        for(View input:new View[]{name,secret,cidr,dhcp,peers,official,scan,picture,paste}){
                            input.setEnabled(!owner);
                            input.setAlpha(owner?.5f:1f);
                        }
                    }
                    boolean draft=imported!=null||edited;
                    boolean borrow=ConnectionDraft.useShared(reusable,edited,imported!=null);
                    String state=EasyTierService.statusFor(target);
                    if(!running&&EasyTierService.paused(MainActivity.this,target))state="已手动暂停 · 点击连接恢复";
                    String address=currentEtAddress();
                    boolean shared=running&&!owner&&!target.isEmpty()&&target.equals(currentKey())
                            &&EasyTierService.ready()&&!address.isEmpty()&&EasyTierService.covers(address);
                    if(shared||(owner&&borrow))state="复用当前组网 · "+EasyTierService.state;
                    else if(running&&!owner)state+="，如需切换，请先在原电脑的组网页断开。";
                    if(!running&&("未连接".equals(state)||"已断开".equals(state)))
                        state=draft?"待确认 · 尚未保存":configured?"已保存配置 · 未连接":borrow?"可复用已验证的组网":"尚未配置";
                    if(!state.contentEquals(networkStatus.getText()))networkStatus.setText(state);
                    networkStatus.setTextColor((owner||shared)&&EasyTierService.ready()?
                        (palette.dark?0xff72d5a9:0xff177b54):muted);
                    preview.setVisibility(imported==null?View.GONE:View.VISIBLE);
                    String title=expanded?"收起组网参数":owner?"查看组网参数":imported!=null?"核对组网参数":
                        configured?"查看或修改配置":"手动配置";
                    if(!title.contentEquals(manual.getText()))manual.setText(title);
                    editor.setVisibility(owner&&borrow?View.GONE:View.VISIBLE);
                    fields.setVisibility(expanded?View.VISIBLE:View.GONE);
                    arrow.setRotation(expanded?180:0);
                    boolean ready=configured||draft||expanded||borrow;
                    boolean canConnect=ready&&!running&&initial==null;
                    boolean canSave=!owner&&!borrow&&ready&&(draft||!configured||target.isEmpty());
                    disconnect.setVisibility(owner?View.VISIBLE:View.GONE);
                    connect.setVisibility(canConnect?View.VISIBLE:View.GONE);
                    saveOnly.setVisibility(canSave?View.VISIBLE:View.GONE);
                    controls.setVisibility(owner||canConnect||canSave?View.VISIBLE:View.GONE);
                    int gap=canConnect?dp(10):0;
                    if(left.getMarginEnd()!=gap){left.setMarginEnd(gap);saveOnly.requestLayout();}
                    String action=borrow?"复用组网并连接":draft||!configured?"保存并连接":"连接 EasyTier";
                    if(!action.contentEquals(connect.getText()))connect.setText(action);
                    String saveLabel=canConnect?"仅保存":"保存组网配置";
                    if(!saveLabel.contentEquals(saveOnly.getText()))saveOnly.setText(saveLabel);
                }
                @Override public void run(){
                    refresh();
                    if(dialog.isShowing())updater.postDelayed(this,1000);
                }
                void changed(){
                    if(edited)return;
                    edited=true;
                    if(imported!=null)preview.setText("已修改导入的配置，保存前请核对参数。");
                    refresh();
                }
                @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                @Override public void onTextChanged(CharSequence s,int start,int before,int count){}
                @Override public void afterTextChanged(android.text.Editable value){changed();}
            }
            NetworkPage ui=new NetworkPage();
            disclosure.setOnClickListener(v->{
                ui.expanded=!ui.expanded;
                if(!ui.expanded){
                    page.requestFocus();
                    getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .hideSoftInputFromWindow(page.getWindowToken(),0);
                }
                ui.refresh();
            });
            for(EditText input:new EditText[]{name,secret,cidr,peers})input.addTextChangedListener(ui);
            Runnable updateLabel=()->addressLabel.setText(dhcp.isChecked()?"电脑虚拟 IPv4 / 前缀（校验子网）":"手机虚拟 IPv4 / 前缀（请勿与电脑重复）");
            updateLabel.run();
            dhcp.setOnCheckedChangeListener((control,checked)->{updateLabel.run();ui.changed();});
            // The scan populates an editable preview only. The current computer,
            // its pinned session and the active network stay untouched until Save.
            java.util.function.Consumer<PairingInfo> fill=info->{
                try {
                    PairingPreview.checkTarget(info,target);
                    if(!target.equals(currentKey()))throw new Exception("电脑已切换，请重新扫码");
                    JSONObject et=info.easytier;
                    name.setText(et.getString("name"));
                    secret.setText(et.getString("secret"));
                    dhcp.setChecked(et.optBoolean("dhcp"));
                    cidr.setText(et.getString(dhcp.isChecked()?"networkCidr":"cidr"));
                    peers.setText(et.getString("peers"));
                    ui.imported=info;
                    ui.edited=false;
                    ui.expanded=false;
                    importHint.setTextColor(muted);
                    importHint.setText(scanHint);
                    preview.setText(PairingPreview.describe(info)+"\n尚未保存。仅保存不会切换当前连接。");
                    ui.refresh();
                    settingsScroll.post(()->settingsScroll.scrollTo(0,0));
                }catch(Exception e){toast(error(e));}
            };
            java.util.function.Consumer<String> receive=value->{
                if(!dialog.isShowing())return;
                try{
                    PairingInfo info=PairingInfo.parseEasyTier(value,System.currentTimeMillis());
                    PairingPreview.checkTarget(info,target);
                    if(target.isEmpty()){
                        if(!connectionGuideVisible||pairingInput==null)throw new Exception("请从添加电脑页重新扫码");
                        dialog.dismiss();
                        pairingInput.accept(value);
                    }else fill.accept(info);
                }catch(Exception e){
                    // Keep the previous unsaved draft and its label together.
                    if(ui.imported==null){importHint.setTextColor(foreground);importHint.setText(error(e));}
                    else new AppSheet(this,"未替换已有预览","warning").message(error(e)).primary("知道了",null).show();
                }
            };
            etImportInput=receive;
            scan.setOnClickListener(v->scanForNetwork(target,false));
            picture.setOnClickListener(v->scanForNetwork(target,true));
            paste.setOnClickListener(v->{String value=clipboardPairing();if(value!=null)receive.accept(value);});
            if(initial!=null)fill.accept(initial);
            official.setOnClickListener(v -> {
                String node = "tcp://public.easytier.cn:11010", current = peers.getText().toString().trim();
                for (String entry : current.split("\\r?\\n")) if (node.equals(entry.trim())) { toast("已包含官方公共节点"); return; }
                peers.setText(current.isEmpty() ? node : current + "\n" + node); toast("已填入，保存后生效");
            });
            View.OnClickListener save = view -> {
                try {
                    if (EasyTierService.belongsTo(target) || (view==connect && EasyTierService.running)) throw new Exception("请先断开正在使用的 EasyTier");
                    if(!target.isEmpty()&&!target.equals(currentKey()))throw new Exception("当前电脑已变更，请重新打开组网设置");
                    boolean shouldConnect=view==connect;
                    PairingInfo source=ui.imported;
                    if(!ConnectionDraft.useShared(reusable,ui.edited,source!=null)){
                        EasyTierProfile profile=new EasyTierProfile(name.getText().toString(),secret.getText().toString(),cidr.getText().toString(),peers.getText().toString(),dhcp.isChecked());
                        JSONObject network=new JSONObject().put("name",profile.name).put("secret",profile.secret)
                            .put(profile.dhcp?"networkCidr":"cidr",profile.address+"/"+profile.prefix)
                            .put("dhcp",profile.dhcp).put("peers",profile.peers);
                        if(source!=null)storage.saveImportedEt(target,source,network);
                        else if(!configured||ui.edited)storage.saveEt(target,network);
                    }
                    if(target.isEmpty())draftEtSelected=true;
                    if(shouldConnect)pendingEtTarget=target;
                    dialog.dismiss();
                    if(afterSave!=null)afterSave.accept(source==null?null:source.address);
                    if (shouldConnect) {
                        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 201);
                        else startEasyTier();
                    } else toast(source==null?"组网配置已加密保存":"已保存组网配置和电脑虚拟地址，当前连接未切换");
                } catch (java.net.URISyntaxException e) {
                    ui.expanded=true;ui.refresh();toast("请检查 EasyTier 节点地址格式");
                } catch (Exception e) { toast(error(e)); }
            };
            connect.setOnClickListener(save);
            saveOnly.setOnClickListener(save);
            disconnect.setOnClickListener(v->{
                if(EasyTierService.belongsTo(target))EasyTierService.pause(target);
                if(ui.imported==null&&!ui.edited)dialog.dismiss();
                else ui.refresh();
            });
            dialog.setOnDismissListener(ignored->{
                updater.removeCallbacks(ui);
                if(etImportInput==receive)etImportInput=null;
            });
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.show();
            dialog.getWindow().setLayout(-1,-1);
            ui.run();
        } catch (Exception e) { toast("无法读取组网配置，请重装或检查手机密钥存储"); }
    }
    private LinearLayout easyTierCard(LinearLayout parent) {
        LinearLayout card=vertical();
        card.setPadding(dp(16),dp(16),dp(16),dp(16));
        card.setBackground(rounded(palette.dark?0xff252525:0xfff5f5f7,19));
        LinearLayout.LayoutParams spacing=new LinearLayout.LayoutParams(-1,-2);
        spacing.topMargin=dp(12);
        parent.addView(card,spacing);
        return card;
    }
    private TextView easyTierField(LinearLayout parent,String label,EditText input) {
        TextView heading=text(label,13,muted);
        heading.setTextIsSelectable(false);
        heading.setPadding(0,dp(10),0,0);
        input.setId(View.generateViewId());
        heading.setLabelFor(input.getId());
        parent.addView(heading);
        input.setBackgroundTintList(null);
        input.setBackground(rounded(palette.dark?0xff353535:0xffffffff,14));
        input.setPadding(dp(14),dp(12),dp(14),dp(12));
        input.setMinHeight(dp(48));
        parent.addView(input);
        return heading;
    }
    private Button easyTierAction(String title,String glyph,boolean primary){
        Button action=button(title);
        int ink=primary?background:foreground;
        int fill=primary?foreground:palette.dark?0xff373737:0xffe6e6ea;
        action.setBackgroundTintList(null);
        action.setStateListAnimator(null);
        action.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(palette.dark?0x33ffffff:0x24000000),
            rounded(fill,24),rounded(Color.WHITE,24)));
        action.setTextColor(ink);
        action.setTextSize(15);
        action.setTypeface(TranscriptFont.body(),primary?Typeface.BOLD:Typeface.NORMAL);
        action.setPadding(dp(8),dp(11),dp(8),dp(11));
        action.setMinHeight(dp(48));
        action.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        if(glyph!=null){
            UiIcon image=new UiIcon(glyph,ink);
            image.setBounds(0,0,dp(18),dp(18));
            android.text.SpannableString label=new android.text.SpannableString("\uFFFC  "+title);
            label.setSpan(new android.text.style.ImageSpan(image,android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM),0,1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            action.setText(label);
            action.setContentDescription(title);
        }
        return action;
    }
    private void easyTierHelp(){
        new AppSheet(this,"EasyTier 组网帮助","help")
            .message("在电脑端生成「入网并配对」二维码，手机扫码后核对配置。仅保存不会切换当前连接。")
            .message("内置组网仅供本应用使用，不占用系统 VPN。手机已通过其他客户端入网时，直接在「连接方式」中验证电脑的 EasyTier 地址即可。")
            .message("手动配置时，网络名称和密钥应与电脑一致。推荐自动分配手机地址。公共节点用于发现和中转。")
            .row("external","快速组网指南",null,()->openEasyTierHelp("https://www.easytier.cn/guide/network/quick-networking.html"))
            .row("external","官方节点说明",null,()->openEasyTierHelp("https://doc.easytier.cn/guide/network/fast-networking.html"))
            .row("info","来源与开源许可",null,this::easyTierLicenses).show();
    }
    private void easyTierLicenses(){
        try (java.io.InputStream stream = getAssets().open("easytier-NOTICES.txt")) {
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream(); byte[] bytes = new byte[8192]; int read;
            while ((read = stream.read(bytes)) != -1) buffer.write(bytes, 0, read);
            TextView content = text("本应用使用 Moonlight V+ 仓库固定提交中的 EasyTier ARM64 原生库，未修改其二进制。\nhttps://github.com/qiin2333/moonlight-vplus/tree/799f50d6e7bd288cd69fe6df2081c9d9502c45b4\n\nEasyTier 上游：https://github.com/EasyTier/EasyTier\n\n" + buffer.toString("UTF-8"), 12, foreground);
            android.app.Dialog licenseDialog = new android.app.Dialog(this); LinearLayout licensePage = panel(licenseDialog, "来源与开源许可");
            ScrollView notice = new ScrollView(this); notice.addView(content); licensePage.addView(notice, new LinearLayout.LayoutParams(-1, 0, 1));
            fullWindow(licenseDialog.getWindow());
            licenseDialog.show(); licenseDialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent); licenseDialog.getWindow().setLayout(-1, -1);
        } catch (Exception e) { toast("无法读取许可文件"); }
    }
    private Button easyTierSecondary(String label) {
        Button control = button(label); control.setBackground(rounded(surface(46,46,46), 16)); control.setTextColor(foreground); return control;
    }
    private void openEasyTierHelp(String url){MessageBody.webLink(this,url);}
    private void startEasyTier() {
        try { if(!pendingEtTarget.equals(etTarget()))return; EasyTierService.start(this,pendingEtTarget); toast("正在启动，请在 EasyTier 设置中查看状态"); }
        catch (Exception e) { toast("启动组网失败，请保持应用在前台重试"); }
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if(request==207){if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)openVoiceInput();else if(!shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO))microphoneSettings();else toast("未开启麦克风权限，可继续键盘输入，点麦克风可重试");return;}
        if (request == 201) startEasyTier();
    }
    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if(request==ComposerTools.REQUEST){tools.result(currentKey(),result==RESULT_OK?data:null);return;}
        if(chatFiles.saveResult(request,result,data))return;
        if(appUpdates!=null&&appUpdates.activityResult(request))return;
        if(request==SCAN_NETWORK){
            String target=scanningForEt;scanningForEt=null;
            if(result!=RESULT_OK || data==null || target==null)return;
            String value=data.getStringExtra("pairing");
            if(etImportInput!=null)etImportInput.accept(value);
            else try{
                // Android may recreate the calling activity during scanning.
                PairingInfo info=PairingInfo.parseEasyTier(value,System.currentTimeMillis());
                PairingPreview.checkTarget(info,target);
                if(target.isEmpty()&&connectionGuideVisible&&pairingInput!=null)pairingInput.accept(value);
                else if(!target.isEmpty()&&target.equals(currentKey()))easyTierDialog(target,info,null);
                else toast("当前电脑已变更，请重新扫码");
            }catch(Exception e){toast(error(e));}
            return;
        }
        if(request==204){if(result==RESULT_OK&&data!=null&&pairingInput!=null)pairingInput.accept(data.getStringExtra("pairing"));return;}
    }
    private void beginPolling() { beginPolling(false); }
    private void beginPolling(boolean refresh) {
        if (api == null || switchingComputer || connectionGuideVisible) return;
        try {
            android.content.Intent intent = new android.content.Intent(this, SessionService.class).putExtra("computer",api.fingerprint);
            if (refresh) intent.setAction("refresh");
            if (!selectedThreadId.isEmpty()) intent.putExtra("threadId", selectedThreadId);
            startForegroundService(intent);
            if (SessionService.latest != null && api.fingerprint.equals(SessionService.latest.optString("computer"))) render(SessionService.latest);
            if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED && !getPreferences(MODE_PRIVATE).getBoolean("notificationAsked", false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("notificationAsked", true).apply();
                requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 202);
            }
        } catch (Exception error) { status.setText("后台同步启动失败，请重新打开 App：" + error.getMessage()); }
    }
    private void chooseChat() {
        if (currentState == null) { computersDialog(); return; }
        try {
            java.util.List<JSONObject> rows=ChatCatalog.rows(currentState);
            android.app.Dialog drawer = new android.app.Dialog(this); LinearLayout panel = panel(drawer,"Codex");
            panel.setBackgroundColor(palette.dark?0xff202020:0xfffafafa);
            LinearLayout searchBar=new LinearLayout(this);searchBar.setGravity(android.view.Gravity.CENTER_VERTICAL);searchBar.setPadding(dp(14),0,dp(14),0);searchBar.setBackground(rounded(palette.dark?0xff2d2d2d:0xffededed,13));
            ImageView searchIcon=new ImageView(this);searchIcon.setImageDrawable(new UiIcon("search",muted));searchBar.addView(searchIcon,new LinearLayout.LayoutParams(dp(20),dp(20)));searchIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            EditText search = field("搜索会话");search.setBackgroundColor(Color.TRANSPARENT);search.setPadding(dp(10),dp(12),0,dp(12));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);searchBar.addView(search,new LinearLayout.LayoutParams(0,dp(48),1));
            LinearLayout.LayoutParams searchSpacing=new LinearLayout.LayoutParams(-1,dp(48));searchSpacing.topMargin=dp(8);searchSpacing.bottomMargin=dp(12);panel.addView(searchBar,searchSpacing);
            ChatFolders folders=new ChatFolders(this,rows,api==null?"":api.fingerprint,selectedThreadId,id->{
                // A directory refresh can finish between binding and tapping a row.
                JSONObject latest=SessionService.latest;
                if(latest==null||!currentKey().equals(latest.optString("computer")))latest=currentState;
                if(!ChatCatalog.canOpen(latest,id)){toast("此会话已不在电脑列表中");return;}
                drafts.put(selectedThreadId,composer.getText().toString());selectedThreadId=id;composer.setText(drafts.containsKey(id)?drafts.get(id):"");
                try{render(currentState);}catch(Exception ignored){}beginPolling();drawer.dismiss();
            },id->{drawer.dismiss();createProjectChat(id);});panel.addView(folders,new LinearLayout.LayoutParams(-1,0,1));
            search.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int start,int before,int count){folders.query(s.toString());}public void afterTextChanged(android.text.Editable e){}});
            View rule=new View(this);rule.setBackgroundColor(palette.dark?0xff353535:0xffe5e5e5);panel.addView(rule,new LinearLayout.LayoutParams(-1,dp(1)));
            LinearLayout footer=new LinearLayout(this);footer.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView pc=text(computerLabel(),15,foreground);pc.setTextIsSelectable(false);pc.setGravity(android.view.Gravity.CENTER_VERTICAL);
            pc.setContentDescription("电脑，切换或添加电脑");pc.setSingleLine(true);pc.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pc.setPadding(dp(10),0,dp(8),0);
            UiIcon desktop=new UiIcon("desktop",muted);desktop.setBounds(0,0,dp(20),dp(20));
            pc.setCompoundDrawables(desktop,null,null,null);pc.setCompoundDrawablePadding(dp(12));
            pc.setOnClickListener(v->{drawer.dismiss();computersDialog();});footer.addView(pc,new LinearLayout.LayoutParams(0,dp(56),1));
            Button settings=icon("settings","设置",false);settings.setOnClickListener(v->{drawer.dismiss();settingsPage();});
            footer.addView(settings,new LinearLayout.LayoutParams(dp(46),dp(46)));panel.addView(footer);
            drawer.show();
            android.view.Window window=drawer.getWindow();
            window.setBackgroundDrawableResource(android.R.color.transparent);
            int width=android.os.Build.VERSION.SDK_INT>=30
                ?getWindowManager().getCurrentWindowMetrics().getBounds().width()
                :getResources().getDisplayMetrics().widthPixels;
            boolean compact=width<dp(600);
            if(compact){fullWindow(window);window.setDimAmount(0);}
            window.setLayout(compact?-1:dp(400),-1);
            window.setGravity(android.view.Gravity.START);
        } catch (Exception error) { toast("聊天列表读取失败"); }
    }
    private LinearLayout panel(android.app.Dialog dialog,String title) {
        LinearLayout page=vertical();page.setPadding(dp(16),dp(16),dp(16),dp(12));page.setBackgroundColor(background); page.setFitsSystemWindows(true);
        page.setOnApplyWindowInsetsListener((v,insets)->{if(android.os.Build.VERSION.SDK_INT>=30){android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.ime()|android.view.WindowInsets.Type.displayCutout());v.setPadding(dp(16)+bars.left,dp(8)+bars.top,dp(16)+bars.right,dp(12)+bars.bottom);}return insets;});
        page.addView(toolbar(title,dialog::dismiss));dialog.setContentView(page);dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);return page;
    }
    private boolean creatingChat;
    private void createProjectChat(String base){
        if(creatingChat)return;if(api==null||currentState==null||!currentState.optBoolean("online")){toast("请先连接电脑");return;}
        if(!MobileState.canCreateThreads(currentState)){toast("当前连接不支持新建聊天，请在电脑上创建");return;}
        creatingChat=true;RemoteApi original=api;String operation=UUID.randomUUID().toString();toast("正在创建新聊天…");
        worker.execute(()->{RemoteApi channel=original.readChannel();try{JSONObject response=channel.call("POST","/v1/threads/new",new JSONObject().put("baseThreadId",base),operation);
            runOnUiThread(()->{if(api!=original||isDestroyed())return;drafts.put(selectedThreadId,composer==null?"":composer.getText().toString());selectedThreadId=response.optString("id");if(composer!=null)composer.setText("");beginPolling(true);});
        }catch(Exception e){runOnUiThread(()->{if(api==original&&!isDestroyed())toast("创建未确认，请先检查会话列表，避免重复创建："+error(e));});}finally{channel.cancel();runOnUiThread(()->creatingChat=false);}});
    }
    private TextView settingRow(LinearLayout parent,String title,String subtitle,Runnable action) {
        LinearLayout row=new LinearLayout(this);row.setGravity(android.view.Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(8),dp(12),dp(8));row.setMinimumHeight(dp(76));
        LinearLayout labels=vertical();TextView label=text(title,16,foreground);label.setTextIsSelectable(false);labels.addView(label);TextView description=text(subtitle,12,muted);description.setTextIsSelectable(false);description.setPadding(0,0,0,dp(6));labels.addView(description);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        ImageView arrow=new ImageView(this);arrow.setImageDrawable(new UiIcon("next",muted));row.addView(arrow,new LinearLayout.LayoutParams(dp(20),dp(20)));row.setBackground(rounded(surface(31,31,31),14));LinearLayout.LayoutParams spacing=new LinearLayout.LayoutParams(-1,-2);spacing.topMargin=dp(8);parent.addView(row,spacing);row.setOnClickListener(v->action.run());return description;
    }
    private boolean deviceActionsBlocked(){
        if(!isSending()&&commandChannels.isEmpty()&&!creatingChat&&!PairingCoordinator.busy()&&!switchingComputer&&!tools.readingFiles())return false;
        toast("请等待当前操作完成");
        return true;
    }
    private void addComputer(boolean scan){
        if(deviceActionsBlocked())return;
        closeSettings();
        connectionPage();
        if(scan)scanForComputer();
    }
    private void computersDialog() {
        if(deviceActionsBlocked())return;
        try {
            JSONArray computers=storage.list();
            AppSheet list=new AppSheet(this,"我的电脑","desktop");
            for(int i=0;i<computers.length();i++){
                JSONObject item=computers.getJSONObject(i);
                String id=item.getString("fingerprint"),name=item.getString("name");
                boolean active=id.equals(currentKey());
                String route="easytier".equals(item.optString("networkMode"))?"EasyTier":"局域网";
                LinearLayout card=new LinearLayout(this);
                card.setGravity(android.view.Gravity.CENTER_VERTICAL);
                card.setPadding(dp(14),dp(8),dp(4),dp(8));
                card.setBackground(rounded(active?(palette.dark?0xff273447:0xffe8efff):surface(50,50,50),16));
                LinearLayout info=vertical();
                TextView title=text(name,16,active?accent:foreground);
                title.setTypeface(TranscriptFont.body(),Typeface.BOLD);
                title.setSingleLine(true);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                title.setPadding(0,dp(4),0,0);
                title.setTextIsSelectable(false);
                info.addView(title);
                TextView detail=text((active?"当前电脑 · ":"")+route,13,muted);
                detail.setTextIsSelectable(false);
                detail.setPadding(0,dp(3),0,dp(4));
                info.addView(detail);
                card.addView(info,new LinearLayout.LayoutParams(0,-2,1));
                card.setContentDescription((active?"当前电脑，":"切换到，")+name+"，"+route);
                card.setOnClickListener(v->{
                    if(active){manageComputer(list,id,name,true);return;}
                    if(deviceActionsBlocked())return;
                    try{
                        if(!saveDrafts())return;
                        storage.select(id);
                        list.dismiss();
                        reopenComputer();
                    }catch(Exception e){toast(error(e));}
                });
                Button manage=icon("more","管理，"+name,false);
                manage.setOnClickListener(v->manageComputer(list,id,name,active));
                card.addView(manage,new LinearLayout.LayoutParams(dp(48),dp(48)));
                list.content(card);
            }
            list.message("点选电脑即可切换。每台电脑分别保存局域网地址和 EasyTier 配置。")
                .primary("添加电脑",()->addComputer(false)).show();
        }catch(Exception e){toast("无法读取电脑列表，请稍后再试");}
    }
    private void manageComputer(AppSheet parent,String id,String name,boolean active){
        AppSheet actions=new AppSheet(this,name,"desktop");
        actions.row("edit","重命名",null,()->{
            EditText value=field("电脑名称");
            value.setBackground(rounded(surface(52,52,52),14));
            value.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(60)});
            value.setText(name);value.selectAll();
            new AppSheet(this,"重命名电脑","edit").content(value).validate("保存",()->{
                String label=value.getText().toString().trim();
                if(label.isEmpty()){value.setError("请输入电脑名称");return false;}
                if(name.equals(label))return true;
                try{
                    storage.rename(id,label);
                    if(active&&id.equals(currentKey())){
                        computerName=label;
                        try{
                            startService(new android.content.Intent(this,SessionService.class).setAction("rename")
                                .putExtra("computer",id).putExtra("name",label));
                        }catch(RuntimeException unavailable){toast("已重命名，通知将在下次同步时更新");}
                        refreshSettings();
                        if(currentState!=null)render(currentState);
                    }
                    parent.dismiss();computersDialog();
                    return true;
                }catch(Exception error){value.setError(error(error));return false;}
            }).cancel("取消").show();
        });
        if(active){
            actions.row("wifi","连接方式",networkModeLabel(),()->{parent.dismiss();connectionSettingsDialog(routePreference());});
            actions.row("network","EasyTier 组网",networkStatus(),()->{parent.dismiss();easyTierDialog();});
        }
        actions.destructiveRow("trash","移除此电脑",null,()->{
            if(removalBlockedByEt(id,name))return;
            new AppSheet(this,"移除「"+name+"」？","trash")
                .message("将从手机移除这台电脑的配对。其他电脑不受影响，重新配对时可恢复原来的组网设置。")
                .danger("移除配对",()->{
                    if(deviceActionsBlocked()||removalBlockedByEt(id,name))return;
                    try{
                        storage.remove(id);
                        draftStore(id).clear();
                        if(active)forgetDrafts=true;
                        parent.dismiss();
                        if(active){
                            if(storage.load()==null)stopService(new android.content.Intent(this,SessionService.class));
                            reopenComputer();
                        }else computersDialog();
                    }catch(Exception error){toast(error(error));}
                }).cancel("取消").show();
        }).show();
    }
    private boolean removalBlockedByEt(String id,String name){
        if(!EasyTierService.belongsTo(id))return false;
        AppSheet notice=new AppSheet(this,"请先断开 EasyTier","network");
        if(id.equals(currentKey())){
            notice.message("手机正在使用「"+name+"」的组网配置。请手动断开 EasyTier 后再移除配对。")
                .primary("前往组网设置",this::easyTierDialog).cancel("取消");
        }else{
            notice.message("手机正在使用「"+name+"」的组网配置。请先切换到这台电脑，在「EasyTier 组网」中断开后再移除配对。")
                .primary("知道了",null);
        }
        notice.show();
        return true;
    }

    private void closeSettings(){
        if(settingsDialog!=null)settingsDialog.dismiss();
    }
    private String currentEtAddress(){
        if(api==null)return "";
        if(ConnectionRoutes.ET.equals(modeForComputer))return api.address;
        return ConnectionRoutes.hint(currentState==null?null:currentState.optJSONObject("connectionAddresses"),ConnectionRoutes.ET);
    }
    private String networkStatus(){
        return ConnectionDiagnostics.etStatus(this,currentKey(),currentEtAddress());
    }
    private void refreshSettings(){
        if(settingsHome==null)return;
        settingsHome.update(computerLabel(),currentState==null,currentState!=null&&currentState.optBoolean("online"),
                networkModeLabel(),networkStatus());
    }
    private void settingsPage(){
        if(isFinishing()||isDestroyed()||settingsDialog!=null&&settingsDialog.isShowing())return;
        Dialog dialog=new Dialog(this);
        settingsDialog=dialog;
        LinearLayout page=panel(dialog,"设置");
        ScrollView scroll=new ScrollView(this);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        settingsHome=new SettingsHome(this,appVersion(),this::openSetting,this::refreshSettings);
        scroll.addView(settingsHome,new ScrollView.LayoutParams(-1,-2));
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        refreshSettings();
        dialog.setOnDismissListener(d->{if(settingsDialog==dialog){settingsHome=null;settingsDialog=null;}});
        fullWindow(dialog.getWindow());
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
    }
    private void openSetting(SettingsHome.Action action){
        switch(action){
            case COMPUTERS:computersDialog();break;
            case SCAN:addComputer(true);break;
            case SYNC:beginPolling(true);toast("正在重新同步");break;
            case ADDRESS:connectionSettingsDialog(routePreference());break;
            case DIAGNOSE:diagnoseConnection();break;
            case NETWORK:easyTierDialog();break;
            case APPEARANCE:AppPreferences.appearance(this,this::recreate);break;
            case NOTIFICATIONS:AppPreferences.notifications(this);break;
            case VOICE:openVoiceModels(false);break;
            case UPDATES:appUpdates.open();break;
        }
    }
    private String appVersion(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception ignored){return "Preview";}}

    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        if(android.content.Intent.ACTION_MAIN.equals(intent.getAction())&&intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER)){showLaunchAnimation();appUpdates.launch();}
        refreshPairingUi();
        offerNotificationSwitch(intent);
        String id = notificationThread(intent);
        if(id!=null&&!id.isEmpty())closeSettings();
        if (id != null && !id.isEmpty() && !id.equals(selectedThreadId)) {
            if(composer != null)drafts.put(selectedThreadId,composer.getText().toString()); selectedThreadId = id;
            if(composer != null)composer.setText(drafts.containsKey(id)?drafts.get(id):"");
        }
        if (api != null) beginPolling();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        tools.save(out);
        out.putBoolean("settingsVisible",settingsDialog!=null&&settingsDialog.isShowing());
        if(scanningForEt!=null)out.putString("scanningForEt",scanningForEt);
        out.putBoolean("switchingComputer",switchingComputer);out.putString("computer",currentKey());out.putBoolean("connectionGuideVisible",connectionGuideVisible);out.putBoolean("pairingInProgress",PairingCoordinator.busy()||pairingProgressCard!=null&&pairingProgressCard.getVisibility()==View.VISIBLE);
        saveDrafts();
        out.putString("selectedChat",selectedThreadId);super.onSaveInstanceState(out);
    }
    private String error(Exception error) { String value = error.getMessage(); return value == null ? "连接失败，请检查地址、配对信息和网络" : value; }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    @Override protected void onStart() {
        super.onStart(); visible = true;
        chatVisible(api != null && !connectionGuideVisible && !switchingComputer);
        if(appUpdates!=null)appUpdates.resume();
        android.content.IntentFilter filter = new android.content.IntentFilter(SessionService.UPDATE);filter.addAction(PairingCoordinator.UPDATE);filter.addAction(SessionService.USAGE_UPDATE);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(updates, filter, RECEIVER_NOT_EXPORTED); else registerReceiver(updates, filter);
        refreshPairingUi();
        if(connectionGuideVisible&&!PairingCoordinator.busy()&&!PairingCoordinator.failed())try{JSONObject pending=PairingCoordinator.pending(this);if(pending!=null&&"waiting".equals(pending.optString("phase")))PairingCoordinator.start(this);}catch(Exception ignored){}
        long awayMs=stoppedAt==0?0:android.os.SystemClock.elapsedRealtime()-stoppedAt;
        stoppedAt=0;
        if (api != null && !connectionGuideVisible && !switchingComputer) {
            if(scanningForEt==null&&etImportInput==null)restoreSavedNetwork();
            JSONObject latest=SessionService.latest;
            boolean refresh=awayMs>0&&composer!=null&&settingsDialog==null&&scanningForEt==null&&etImportInput==null
                    &&suggestions.refreshOnReturn(awayMs,latest,SessionTarget.findThread(latest,selectedThreadId),
                            currentKey(),selectedThreadId,composer.getText(),suggestionBlocked());
            beginPolling(refresh);
        }
        renderHandler.post(themeClock);
        renderHandler.post(checkCurrentReceipt);
    }
    @Override protected void onPause(){
        if(chatAdapter!=null)chatAdapter.reply.stop();
        cancelVoice();
        View focused=getCurrentFocus();if(focused!=null){((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focused.getWindowToken(),0);focused.clearFocus();}
        if(root!=null)root.requestFocus();super.onPause();
    }
    @Override protected void onPostResume(){super.onPostResume();getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);if(root!=null)root.requestFocus();}
    @Override protected void onStop() {
        visible=false;
        chatVisible(false);
        stoppedAt=android.os.SystemClock.elapsedRealtime();
        if(promptView!=null)promptView.bind(null);
        renderHandler.removeCallbacks(checkCurrentReceipt);
        renderHandler.removeCallbacks(clearDelivery);deliveryLabel="";
        checkingReceipts.clear();checkedReceipts.clear();
        for(ChatDrafts.Receipt receipt:book.receipts.values())receipt.stopPreparing();
        saveDrafts();
        for(QuestionAnswers answers:questionDrafts.values())answers.clearSecrets();
        questionSignature="";
        if(questionContent!=null)questionContent.removeAllViews();
        if(tools!=null)tools.clearProgress();cancelVoice();renderHandler.removeCallbacks(themeClock);networkRestoreAttempted=false;generation++;modelOpenWanted="";modelLoading.clear(); unregisterReceiver(updates); if (api != null) { getPreferences(MODE_PRIVATE).edit().putString("selected:" + api.fingerprint,selectedThreadId).apply(); api.cancel(); } commands.clear();for(RemoteApi channel:commandChannels.values())channel.cancel();commandChannels.clear(); dismissRailPreview();dismissModelPopup();if(usagePopup!=null)usagePopup.dismiss();if(jumpRail!=null)jumpRail.cancel();super.onStop(); }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused&&chatAdapter!=null)chatAdapter.reply.stop();
        if(focused&&appUpdates!=null)appUpdates.focus();
        if(focused&&visible&&promptView!=null&&composer!=null)promptView.bind(currentSuggestion());
    }
    @Override public void startActivityForResult(android.content.Intent intent,int request,Bundle options){if(appUpdates!=null)appUpdates.external();try{super.startActivityForResult(intent,request,options);}catch(RuntimeException e){if(appUpdates!=null)appUpdates.navigationFailed();throw e;}}
    @Override protected void onDestroy() { closeSettings();if(tools!=null)tools.resetSkills();cancelVoice();if(speechInput!=null)speechInput.destroy();if(voiceModels!=null)voiceModels.close();generation++;renderRevision++;renderHandler.removeCallbacks(prepareRows);renderHandler.removeCallbacks(flushRows);renderWorker.shutdownNow();chatFiles.close();if(appUpdates!=null)appUpdates.close(); if (api != null) api.cancel(); worker.shutdownNow(); super.onDestroy(); }
}
