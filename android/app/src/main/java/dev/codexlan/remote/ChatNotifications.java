package dev.codexlan.remote;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashSet;
import java.util.Set;

final class ChatNotifications {
    static String resultChannel(Context context) {
        NotificationChannel old = context.getSystemService(NotificationManager.class).getNotificationChannel("chat_result");
        // Preserve an explicit user choice; only migrate the former default.
        if (old != null && (old.getImportance() == NotificationManager.IMPORTANCE_NONE
            || (Build.VERSION.SDK_INT >= 29 && old.hasUserSetImportance()))) return "chat_result";
        return "chat_result_alerts";
    }
    private final Context context;
    private final NotificationManager manager;
    static final int BACKGROUND_ID = 8;
    private final String computer;
    private final LiveTaskNotifications live;
    private volatile String name;
    private final Set<String> posted = new HashSet<>(), pendingTags = new HashSet<>();
    ChatNotifications(Context context, String fingerprint, String name) {
        this.context = context; computer = fingerprint; this.name = name;
        manager = context.getSystemService(NotificationManager.class);
        live = new LiveTaskNotifications(context, this::open);
        NotificationChannel background = new NotificationChannel("chat_connection", "后台同步运行提示（可关闭）", NotificationManager.IMPORTANCE_LOW);
        background.setDescription("可单独关闭此类别，保留连接成功、审批和任务完成提醒。");
        background.setShowBadge(false);
        background.setSound(null, null);
        background.enableVibration(false);
        manager.createNotificationChannel(background);
        NotificationChannel connected = new NotificationChannel("chat_connected", "连接成功（短暂显示）", NotificationManager.IMPORTANCE_LOW);
        connected.setShowBadge(false);
        manager.createNotificationChannel(connected);
        manager.createNotificationChannel(new NotificationChannel("chat_approval", "需要审批", NotificationManager.IMPORTANCE_HIGH));
        manager.createNotificationChannel(new NotificationChannel("chat_attention", "等待输入、选择或电脑授权", NotificationManager.IMPORTANCE_HIGH));
        NotificationChannel results = new NotificationChannel(resultChannel(context), "任务完成或失败（横幅提醒）", NotificationManager.IMPORTANCE_HIGH);
        results.setDescription("任务结束时提醒。小米手机请同时开启应用和此类别的悬浮通知、锁屏通知。");
        manager.createNotificationChannel(results);
        for (android.service.notification.StatusBarNotification notification : manager.getActiveNotifications()) {
            String tag = notification.getTag();
            if (tag != null && (tag.startsWith("approval:" + computer + ":") || tag.startsWith("question:" + computer + ":")
                || tag.startsWith("attention:" + computer + ":"))) manager.cancel(tag, 1);
        }
    }
    private PendingIntent open(String threadId) {
        Intent intent = new Intent(context, MainActivity.class).putExtra("computer", computer).putExtra("threadId", threadId)
            .setData(Uri.parse("codexlan://chat/" + computer + "/" + threadId)).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
    void rename(String label) {
        if (label == null || label.isEmpty() || label.equals(name)) return;
        name = label;
        // Keep pending request tags intact so a rename never repeats an alert.
        try { manager.notify(BACKGROUND_ID, background()); }
        catch (SecurityException denied) { /* Notifications may be disabled. */ }
    }
    Notification background() {
        Intent action = new Intent(context, SessionService.class).setAction("stop").putExtra("computer", computer)
            .setData(Uri.parse("codexlan://stop/" + computer));
        PendingIntent stop = PendingIntent.getService(context, 0, action, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(context, "chat_connection").setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(name + " · 后台同步").setContentText("接收任务、审批和等待回复提醒，可在 App 的通知设置中隐藏此提示")
            .setOngoing(false).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(open(""))
            .addAction(new Notification.Action.Builder(null, "停止同步", stop).build()).build();
    }
    void connected() {
        manager.notify("connected:" + computer, 1, new Notification.Builder(context, "chat_connected")
            .setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("已连接 " + name)
            .setContentText("可以继续聊天，并接收任务、审批和等待回复提醒").setContentIntent(open(""))
            .setAutoCancel(true).setTimeoutAfter(4000).setOnlyAlertOnce(true).setShowWhen(false).build());
    }
    void disconnected() {
        live.update(null, name);
        manager.cancel("connected:" + computer, 1);
        for (String tag : pendingTags) { manager.cancel(tag, 1); posted.remove(tag); } pendingTags.clear();
    }
    // Pending requests remain in every snapshot. Flush the history cache
    // immediately on transitions, not on every streamed token while waiting.
    boolean update(JSONObject previous, JSONObject current) throws Exception {
        if (!computer.equals(current.optString("computer"))) return false;
        if (!manager.areNotificationsEnabled()) { disconnected(); return false; }
        live.update(current, name);
        boolean changed = false;
        JSONArray alerts = MobileState.alerts(previous, current); Set<String> active = new HashSet<>();
        for (int i = 0; i < alerts.length(); i++) {
            JSONObject alert = alerts.getJSONObject(i); String thread = alert.getString("threadId");
            if (alert.getString("kind").equals("result")) {
                String tag = "result:" + computer + ":" + thread + ":" + alert.getString("turnId"); if (!posted.add(tag)) continue;
                changed = true;
                manager.notify(tag, 1, new Notification.Builder(context, resultChannel(context)).setSubText(name).setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("quota".equals(alert.optString("failureReason"))?"Codex 额度不足，任务已中断":"rateLimit".equals(alert.optString("failureReason"))?"Codex 请求受限，任务已中断":"contextLimit".equals(alert.optString("failureReason"))?"Codex 上下文已满，任务已中断":alert.getString("status").equals("completed") ? "Codex 任务已完成" : "Codex 任务失败")
                    .setContentText(name + ("quota".equals(alert.optString("failureReason"))?" · 请检查账号额度，点击查看聊天":" · 点击查看对应聊天")).setContentIntent(open(thread)).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build());
            } else if ("question".equals(alert.optString("kind")) || "attention".equals(alert.optString("kind"))) {
                JSONObject request = alert.getJSONObject("request");
                String kind = alert.getString("kind");
                String tag = kind + ":" + computer + ":" + thread + ":" + request.optString("turnId") + ":"
                    + request.optString("kind") + ":" + request.get("id");
                active.add(tag);
                if (!posted.add(tag)) continue;
                String title = "Codex 等待您回复", details = "请在电脑 Codex 中查看并处理此请求。";
                if ("attention".equals(kind)) {
                    title = request.optString("title", "Codex 需要您处理");
                    details = request.optString("message", details);
                } else if (!request.optBoolean("readOnly")) {
                    JSONObject first = request.getJSONArray("questions").optJSONObject(0);
                    details = "点击打开聊天并回复问题";
                    if (first != null && !first.optBoolean("isSecret")) details = first.optString("title", details);
                }
                if (details.length() > 500) details = details.substring(0,500) + "…";
                Notification.Builder builder = new Notification.Builder(context, "chat_attention")
                    .setSubText(name).setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title).setContentText(details).setStyle(new Notification.BigTextStyle().bigText(details))
                    .setContentIntent(open(thread)).setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).setAutoCancel(true);
                if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false);
                manager.notify(tag, 1, builder.build());
            } else {
                JSONObject request = alert.getJSONObject("request"); String tag = "approval:" + computer + ":" + thread + ":" + request.optString("turnId") + ":" + request.get("id"); active.add(tag);
                if (!posted.add(tag)) continue;
                String details = SessionTarget.approvalDetails(request);
                boolean canQuickApprove = MobileState.canQuickApprove(request, details);
                Notification.Builder builder = new Notification.Builder(context, "chat_approval").setSubText(name).setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("Codex 需要审批 · " + (request.optString("kind").equals("file") ? "文件修改" : "命令执行"))
                    .setContentText(details.length() > 140 ? details.substring(0, 140) + "…" : details)
                    .setStyle(new Notification.BigTextStyle().bigText(details.length() > 1800 ? details.substring(0, 1800) + "…请进入聊天查看完整内容" : details))
                    .setContentIntent(open(thread)).setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true);
                if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false);
                JSONArray decisions = request.getJSONArray("decisions");
                for (int j = 0; j < decisions.length(); j++) {
                    String decision = decisions.getString(j);
                    if (decision.equals("accept") && !canQuickApprove) continue;
                    String label = decision.equals("accept") ? "允许一次" : decision.equals("cancel") ? "取消任务" : "拒绝";
                    JSONObject payload = new JSONObject().put("op", "approve").put("threadId", thread).put("requestId", request.get("id"))
                        .put("decision", decision).put("turnId", request.optString("turnId"));
                    Intent action = new Intent(context, SessionService.class).setAction("approval").putExtra("computer", computer)
                        .putExtra("command", payload.toString()).setData(new Uri.Builder().scheme("codexlan").authority("approval")
                            .appendPath(computer).appendPath(thread).appendPath(request.optString("turnId"))
                            .appendPath(request.get("id").toString()).appendPath(decision).build());
                    PendingIntent pending = PendingIntent.getForegroundService(context, 0, action, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    Notification.Action.Builder button = new Notification.Action.Builder(null, label, pending);
                    if (Build.VERSION.SDK_INT >= 31) button.setAuthenticationRequired(true);
                    builder.addAction(button.build());
                }
                manager.notify(tag, 1, builder.build());
            }
        }
        for (String tag : pendingTags) if (!active.contains(tag)) {
            manager.cancel(tag, 1);
            posted.remove(tag);
        }
        changed |= !pendingTags.equals(active);
        pendingTags.clear(); pendingTags.addAll(active);
        if (posted.size() > 2000) { posted.clear(); posted.addAll(pendingTags); }
        return changed;
    }
}
