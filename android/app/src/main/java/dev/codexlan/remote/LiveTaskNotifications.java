package dev.codexlan.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import org.json.JSONObject;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** SessionService owns one computer at a time. OEM queries never hold its connection lock. */
final class LiveTaskNotifications {
    static final String CHANNEL = "chat_live";
    private static final int LIVE_ID = 11, SAMPLE_ID = 12;
    static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private record Publication(LiveCard card, PendingIntent tap) {}
    private static volatile Publication current = new Publication(null, null);
    private static LiveCard posted;
    private static long checkedAt;
    private static boolean focusAllowed;
    private final LiveTasks tracker = new LiveTasks();
    private final Context app;
    private final Function<String,PendingIntent> open;
    private long refreshed;

    LiveTaskNotifications(Context context, Function<String,PendingIntent> open) {
        app = context.getApplicationContext();
        this.open = open;
        worker.execute(() -> {
            try {
                ensureChannel(app);
                cancel(app, LIVE_ID);
                posted = null;
            } catch (RuntimeException ignored) { /* Other chat alerts remain independent. */ }
        });
    }

    static void ensureChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "实时任务", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("跟踪电脑任务的用时和进展，点击返回聊天");
        channel.setSound(null, null);
        channel.setShowBadge(false);
        channel.enableVibration(false);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    static LiveCard current() { return current.card(); }
    static boolean enabled(Context context) {
        return context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE).getBoolean("enabled", true);
    }

    static void enable(Context context, boolean enabled) {
        Context app = context.getApplicationContext();
        app.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply();
        worker.execute(() -> render(app, current, false));
    }

    void update(JSONObject state, String name) {
        try {
            List<LiveTasks.Task> tasks = tracker.update(state, System.currentTimeMillis());
            LiveCard next = tasks.isEmpty() ? null : new LiveCard(name, tasks);
            Publication snapshot = current;
            if (Objects.equals(next, snapshot.card())) {
                // Renew the timeout on healthy long polls, without reviving a swiped notification.
                if (next == null || !next.first().active() || SystemClock.elapsedRealtime() - refreshed < 60_000) return;
                refreshed = SystemClock.elapsedRealtime();
                worker.execute(() -> render(app, snapshot, true));
                return;
            }
            PendingIntent tap = next != null && next.first().active() ? open.apply(next.first().threadId()) : null;
            Publication publication = new Publication(next, tap);
            current = publication;
            refreshed = SystemClock.elapsedRealtime();
            worker.execute(() -> render(app, publication, false));
        } catch (RuntimeException ignored) { /* A presentation failure must not disconnect the session. */ }
    }

    private static void render(Context app, Publication publication, boolean renew) {
        if (publication != current) return;
        try {
            LiveCard card = publication.card();
            PendingIntent tap = publication.tap();
            if (!enabled(app) || card == null || !card.first().active() || tap == null) {
                // The existing result channel owns the final alert.
                cancel(app, LIVE_ID);
                posted = null;
                return;
            }
            if (renew && posted != null && active(app, LIVE_ID) == null) return;
            boolean update = posted != null;
            if (!update || SystemClock.elapsedRealtime() - checkedAt > 60_000) {
                focusAllowed = XiaomiIsland.allowed(app);
                checkedAt = SystemClock.elapsedRealtime();
            }
            if (publication != current || !enabled(app)) return;
            post(app, card, tap, false, update, focusAllowed);
            posted = card;
        } catch (RuntimeException ignored) { /* A disabled channel or OEM extension is optional. */ }
    }

    private static void cancel(Context app, int id) {
        app.getSystemService(NotificationManager.class).cancel(id);
    }

    private static Notification active(Context app, int id) {
        for (StatusBarNotification n : app.getSystemService(NotificationManager.class).getActiveNotifications())
            if (n.getId() == id && n.getTag() == null) return n.getNotification();
        return null;
    }

    static Notification sample(Context app) { return active(app, SAMPLE_ID); }
    static Notification live(Context app) { return active(app, LIVE_ID); }
    static void stopSample(Context app) { cancel(app, SAMPLE_ID); }

    static void preview(Context app, LiveCard card) {
        ensureChannel(app);
        Intent show = new Intent(app, LiveTaskActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(app, SAMPLE_ID, show, PendingIntent.FLAG_IMMUTABLE);
        post(app, card, tap, true, sample(app) != null, XiaomiIsland.allowed(app));
    }

    private static void post(Context app, LiveCard card, PendingIntent tap, boolean sample,
                             boolean update, boolean focus) {
        LiveTasks.Task first = card.first();
        String brief = card.brief();
        String source = (sample ? "示例 · " : "") + card.computerName();
        if (card.activeCount() > 1) source += " · " + card.heading();
        Notification publicView = new Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.live_bot)
            .setContentTitle(sample ? "Codex 示例" : "Codex 任务").setContentText(card.brief())
            .setShowWhen(false).build();
        Notification.Builder builder = new Notification.Builder(app, CHANNEL)
            // HyperOS can use the base title as the entire collapsed island.
            // The task name gets the full body width below the system timer.
            .setContentTitle(brief).setContentText(first.title()).setSubText(source)
            .setSmallIcon(R.drawable.live_bot).setColor(first.attention() ? 0xffdb9028 : 0xff528ee3)
            .setOnlyAlertOnce(true).setContentIntent(tap).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicView).setOngoing(first.active()).setAutoCancel(!first.active())
            .setTimeoutAfter(sample ? 30_000 : 180_000).setShowWhen(first.active())
            .setStyle(new Notification.BigTextStyle().bigText(expanded(card)));
        if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false);
        if (first.active()) {
            builder.setWhen(first.startMs()).setUsesChronometer(true);
            if (focus && System.currentTimeMillis() - first.startMs() < 12L * 3600_000) {
                XiaomiIsland.attach(app, builder, brief, first.title(),
                        brief, first.attention(), update);
            }
            // API 36 public methods. Keep ordinary notifications on older or partial framework builds.
            if (Build.VERSION.SDK_INT >= 36) try {
                Notification.Builder.class.getMethod("setRequestPromotedOngoing", boolean.class).invoke(builder, true);
                Notification.Builder.class.getMethod("setShortCriticalText", String.class).invoke(builder, brief);
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        app.getSystemService(NotificationManager.class).notify(sample ? SAMPLE_ID : LIVE_ID, builder.build());
    }

    private static CharSequence expanded(LiveCard card) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        for (LiveTasks.Task task : card.visible()) {
            if (text.length() > 0) text.append('\n');
            text.append(task.title(), new StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            // The heading carries the lead status already. Preserve action
            // instructions (especially computer-only requests) underneath.
            if (task != card.first() || task.attention() || task.summary().startsWith("等待电脑"))
                text.append(task.active() ? "\n" : " · ").append(task.summary());
        }
        if (!card.tail().isEmpty()) text.append('\n').append(card.tail());
        return text;
    }

    static boolean promoted(Notification notification) {
        // Public Notification.FLAG_PROMOTED_ONGOING (API 36), only the system sets this bit.
        return Build.VERSION.SDK_INT >= 36 && notification != null && (notification.flags & 0x00040000) != 0;
    }
}
