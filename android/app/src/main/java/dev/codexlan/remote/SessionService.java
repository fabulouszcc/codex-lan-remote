package dev.codexlan.remote;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.Build;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** The Activity renders only the active computer's published snapshot. */
public final class SessionService extends Service {
    static final String UPDATE = "dev.codexlan.remote.STATE_CHANGED";
    static final String USAGE_UPDATE = "dev.codexlan.remote.USAGE_CHANGED";
    static volatile JSONObject usage;
    static volatile String usageComputer = "";
    static volatile JSONObject latest;
    static volatile String message = "尚未连接";
    // Preserve write-before-reopen ordering even on a quick A -> B -> A
    // switch, without making the main looper wait for encrypted disk I/O.
    private static final ExecutorService cacheLifecycle = Executors.newSingleThreadExecutor();
    static final StatePoll statePoll = new StatePoll();
    private volatile Connection active;
    private ComputerStore store;

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onCreate() {
        super.onCreate();
        store = new ComputerStore(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) { stopSelfResult(id); return START_NOT_STICKY; }
        String action = intent.getAction(), computer = intent.getStringExtra("computer");
        // A display name change must not start a connection or interrupt a poll.
        if ("rename".equals(action)) {
            if (active == null) stopSelfResult(id);
            else if (active.api.fingerprint.equals(computer)) active.notifications.rename(intent.getStringExtra("name"));
            return START_NOT_STICKY;
        }
        try {
            JSONObject saved = store.load();
            if (saved == null) { stopSelfResult(id); return START_NOT_STICKY; }
            if ("stop".equals(action) || "approval".equals(action)) {
                // A stale notification must never start a new session, change
                // the selected computer, or act on a replacement connection.
                if (active == null) stopSelfResult(id);
                else if (active.matches(saved) && active.api.fingerprint.equals(computer)) {
                    if ("stop".equals(action)) stopSelfResult(id);
                    else active.approve(intent.getStringExtra("command"));
                }
                return START_NOT_STICKY;
            }
            if (computer != null && !computer.equals(saved.optString("fingerprint"))) {
                if (active == null) stopSelfResult(id);
                return START_NOT_STICKY;
            }
            String thread = intent.getStringExtra("threadId");
            if (active == null || !active.matches(saved)) {
                startConnection(saved, thread);
            } else {
                active.select(thread, "refresh".equals(action) || "switch-address".equals(action));
            }
        } catch (Exception error) {
            message = "无法启动后台同步，请打开 App 重新连接";
            stopSelfResult(id);
        }
        return START_NOT_STICKY;
    }

    // Service commands and connection replacement run on the main thread.
    private void startConnection(JSONObject saved, String thread) throws Exception {
        Connection previous = active;
        if (previous != null) previous.close();
        // Switching transport does not invalidate the transcript. close() has
        // already removed all live controls. Never transfer across a re-pair.
        boolean reuse = previous != null && previous.restored && latest != null
                && previous.api.fingerprint.equals(saved.optString("fingerprint"))
                && previous.api.token.equals(saved.optString("token"));
        JSONObject retained = reuse ? latest : null;
        latest = null;
        usage = null;
        usageComputer = "";
        message = "正在连接电脑";
        active = new Connection(saved, thread, retained);
        active.start();
    }

    @Override public void onDestroy() {
        if (active != null) active.close();
        stopForeground(STOP_FOREGROUND_REMOVE);
        message = "后台同步已停止";
        sendBroadcast(new Intent(UPDATE).setPackage(getPackageName()));
        super.onDestroy();
    }

    // A connection owns its client, cache and workers for their entire lifetime.
    // Closing it revokes publication before any new connection can start, even
    // when switching A -> B -> A while a request from the first A is in flight.
    private final class Connection {
        final RemoteApi api;
        final boolean lan,automatic;
        final ExecutorService routeWorker = Executors.newSingleThreadExecutor();
        final AtomicBoolean probing = new AtomicBoolean();
        volatile RemoteApi routeApi;
        final HistoryCache cache;
        final PendingSave pendingSave = new PendingSave(cacheLifecycle, this::saveLatest);
        final ChatNotifications notifications;
        final ExecutorService worker = Executors.newFixedThreadPool(2);
        final ExecutorService catalogWorker = Executors.newSingleThreadExecutor();
        final ExecutorService usageWorker = Executors.newSingleThreadExecutor();
        final AtomicBoolean catalogLoading = new AtomicBoolean(), usageLoading = new AtomicBoolean();
        volatile RemoteApi pollApi, catalogApi, usageApi;
        volatile boolean closed;
        boolean rememberedLan, connectionAnnounced, restored, received, pollingStarted;
        final java.util.concurrent.CountDownLatch historyLoaded = new java.util.concurrent.CountDownLatch(1);
        volatile long catalogFetchedAt, usageFetchedAt;
        long lastFailureProbe, lastLanProbe;
        volatile long refreshVersion;
        volatile String selection;
        boolean missing;
        volatile JSONObject state;
        long foregroundSyncedEpoch = -1;
        String foregroundSyncedSelection = "";

        Connection(JSONObject saved, String thread, JSONObject retained) throws Exception {
            lan = !ConnectionRoutes.ET.equals(saved.optString("networkMode"));
            api = new RemoteApi(saved.getString("address"), saved.getString("fingerprint"), saved.getString("token"), !lan);
            automatic = saved.optBoolean("autoRoute");
            String name = saved.optString("name", "Codex 电脑");
            cache = new HistoryCache(SessionService.this, api.fingerprint);
            selection = thread == null ? "" : thread;
            state = new JSONObject().put("computer",api.fingerprint).put("online",false)
                    .put("connecting",true).put("selectedThreadId",selection);
            if (retained != null && api.fingerprint.equals(retained.optString("computer"))) {
                if (selection.isEmpty()) selection = retained.optString("selectedThreadId");
                state = MobileState.restoreHistory(state, retained, selection, false);
                restored = true;
                historyLoaded.countDown();
            }
            notifications = new ChatNotifications(SessionService.this, api.fingerprint, name);
        }

        boolean matches(JSONObject saved) {
            return SessionTarget.matches(saved, api.fingerprint, api.address, api.token, lan)
                    && automatic == saved.optBoolean("autoRoute");
        }

        void start() {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ChatNotifications.BACKGROUND_ID, notifications.background(), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
            else startForeground(ChatNotifications.BACKGROUND_ID, notifications.background());
            usageComputer = api.fingerprint;
            // Enqueue restoration before any background save. The socket does
            // not need to wait for the old connection's encrypted file writes.
            synchronized (this) {
                if (!restored) cacheLifecycle.execute(this::restoreHistory);
                if (restored) publish();
                startPolling();
            }
        }

        // Called under the connection lock. With no explicit selection, only
        // the saved history can identify the last chat; do not guess another.
        private void startPolling() {
            if (pollingStarted || (!restored && selection.isEmpty())) return;
            pollingStarted = true;
            worker.execute(this::poll);
        }

        private void restoreHistory() {
            if (!current()) return;
            JSONObject cached = null;
            try { cached = SessionTarget.offlineCache(cache.load(), api.fingerprint); }
            catch (Exception damaged) { /* A damaged cache cannot block live access. */ }
            synchronized (this) {
                if (!current()) return;
                try {
                    if (cached != null) {
                        if (selection.isEmpty() && refreshVersion == 0 && !received)
                            selection = cached.optString("selectedThreadId");
                        JSONObject next = MobileState.restoreHistory(state, cached, selection, received);
                        if (next != state) {
                            state = next;
                            publish();
                        }
                    }
                } catch (Exception ignored) {
                    // Discard a malformed history without disturbing a live reply.
                } finally {
                    restored = true;
                    historyLoaded.countDown();
                    startPolling();
                }
            }
        }

        private boolean current() { return !closed && active == this; }
        private boolean obsolete(long epoch, String requested) {
            return MobileState.pollObsolete(epoch, refreshVersion, requested, selection, current());
        }

        private synchronized void publish() {
            if (!current()) return;
            latest = state;
            sendBroadcast(new Intent(UPDATE).setPackage(getPackageName()).putExtra("computer", api.fingerprint));
        }

        private void saveLatest() {
            // Snapshots are immutable. Save the newest one when this connection's
            // turn arrives on the same serial executor as close and restore.
            if (!current()) return;
            try { cache.save(state); }
            catch (Exception cacheError) {
                synchronized (this) {
                    if (!current() || !state.optBoolean("online")) return;
                    message = "已连接，但本地历史保存失败";
                    publish();
                }
            }
        }

        void close() {
            synchronized (this) {
                if (!current()) return;
                closed = true;
                active = null;
                notifications.disconnected();
                usage = null;
                usageComputer = "";
                try {
                    JSONObject snapshot = MobileState.offline(state);
                    snapshot.remove("connecting");
                    latest = snapshot;
                } catch (Exception ignored) { latest = null; }
            }
            cancelPoll();
            api.cancel();
            RemoteApi catalog = catalogApi, usageRead = usageApi;
            if (catalog != null) catalog.cancel();
            if (usageRead != null) usageRead.cancel();
            RemoteApi probe=routeApi;
            if(probe!=null)probe.cancel();
            routeWorker.shutdownNow();
            worker.shutdownNow();
            catalogWorker.shutdownNow();
            usageWorker.shutdownNow();
            // Closing during startup must never replace existing history with
            // the empty placeholder. Capture this connection's own snapshot.
            JSONObject last = latest;
            if (restored && last != null) cacheLifecycle.execute(() -> {
                try { cache.save(last); } catch (Exception ignored) {}
            });
        }

        void select(String thread, boolean refresh) {
            synchronized (this) {
                if (thread != null && !thread.equals(selection)) {
                    selection = thread;
                    refresh = true;
                }
                if (!refresh) return;
                missing = false;
                refreshVersion++;
                catalogFetchedAt = 0;
                if (!pollingStarted) { startPolling(); return; }
            }
            cancelPoll();
        }

        private void cancelPoll() {
            RemoteApi poll = pollApi;
            if (poll != null) poll.retireRead();
        }

        void approve(String payload) {
            worker.execute(() -> {
                String result;
                try {
                    JSONObject command = new JSONObject(payload);
                    if (!matches(store.load()) || !current()) return;
                    if (!SessionTarget.canApprove(state, api.fingerprint, command))
                        throw new Exception("请求已变化，请打开对应电脑的聊天确认");
                    String key = UUID.nameUUIDFromBytes((api.fingerprint + payload).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                    if (!current()) return;
                    api.call("POST", "/v1/command", command, key);
                    result = "审批已提交，等待电脑状态确认";
                } catch (Exception error) { result = "审批未确认，请打开聊天查看：" + error.getMessage(); }
                synchronized (this) {
                    if (!current()) return;
                    message = result;
                    publish();
                }
            });
        }

        private void rememberConnectedLan() {
            if (rememberedLan || !lan || !current()) return;
            try { rememberedLan = store.rememberLan(api.fingerprint, api.address); }
            catch (Exception ignored) {}
        }

        // Check a better route off the long-poll and notification executors.
        // Manual mode never crosses networks. Smart mode can also return to
        // the LAN once Wi-Fi is back, even when ET is still healthy.
        private void checkRoutes(long epoch,String requested,boolean online) {
            if (obsolete(epoch,requested) || (!automatic && !lan) || (online && (!automatic || lan)))return;
            long now=android.os.SystemClock.elapsedRealtime();
            if(online){
                if(lastLanProbe!=0 && now-lastLanProbe<30000)return;
                android.net.ConnectivityManager cm=getSystemService(android.net.ConnectivityManager.class);
                android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(cm.getActiveNetwork());
                if(caps==null || (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                        && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)))return;
            }else if(lastFailureProbe!=0 && now-lastFailureProbe<10000)return;
            if(!probing.compareAndSet(false,true))return;
            if(online)lastLanProbe=now;else lastFailureProbe=now;
            try{
                routeWorker.execute(()->{
                    try{probeRoutes(epoch,requested,online);}
                    catch(Exception ignored){ /* Keep polling the current endpoint. */ }
                    finally{routeApi=null;probing.set(false);}
                });
            }catch(java.util.concurrent.RejectedExecutionException closed){probing.set(false);}
        }

        private void probeRoutes(long epoch,String requested,boolean online)throws Exception{
            JSONObject saved=store.load();
            if(!matches(saved)||obsolete(epoch,requested))return;
            JSONObject advertised=state.optJSONObject("connectionAddresses");
            for(ConnectionRoutes.Route route:ConnectionRoutes.alternatives(saved,advertised,online)){
                if(obsolete(epoch,requested)||online!=state.optBoolean("online"))return;
                if(!route.lan() && EasyTierService.canRestore(SessionService.this,api.fingerprint)
                        && EasyTierService.hasProfile(SessionService.this,api.fingerprint)){
                    try{
                        EasyTierService.restore(SessionService.this,api.fingerprint);
                        // Wait on the dedicated probe worker, not the poll loop. Never
                        // commit a delayed result after the LAN recovered or user switched.
                        long until=android.os.SystemClock.elapsedRealtime()+10000;
                        while(!EasyTierService.ready() && android.os.SystemClock.elapsedRealtime()<until){
                            if(obsolete(epoch,requested)||online!=state.optBoolean("online"))return;
                            Thread.sleep(200);
                        }
                    }catch(RuntimeException ignored){ /* The system may defer a background service. */ }
                }
                if(obsolete(epoch,requested)||online!=state.optBoolean("online"))return;
                RemoteApi candidate=new RemoteApi(route.address,api.fingerprint,api.token,!route.lan());
                routeApi=candidate;
                try{
                    candidate.call("GET","/v1/state",null,null,1400,3000);
                }catch(Exception unavailable){continue;}
                finally{candidate.cancel();}
                getMainExecutor().execute(()->{
                    if(obsolete(epoch,requested)||online!=state.optBoolean("online"))return;
                    try{
                        if(ConnectionRoutes.checkingManualRoute(api.fingerprint)
                                || !store.acceptProbe(saved,route.address,route.mode))return;
                        JSONObject next=store.load();
                        if(SessionTarget.matches(next,api.fingerprint,route.address,api.token,route.lan()))
                            startConnection(next,requested);
                    }catch(Exception ignored){if(active==null)stopSelf();}
                });
                return;
            }
        }

        private synchronized boolean selectedSynchronized(long epoch) {
            if (!current() || epoch != refreshVersion || foregroundSyncedEpoch != epoch ||
                    !foregroundSyncedSelection.equals(selection) || selection.isEmpty()) return false;
            JSONObject selected = SessionTarget.findThread(state, selection);
            return selected != null && selected.optBoolean("historyReady");
        }

        private void refreshCatalog(long epoch) {
            if (!current() || System.currentTimeMillis() - catalogFetchedAt < 30000 ||
                    !catalogLoading.compareAndSet(false, true)) return;
            catalogWorker.execute(() -> {
                RemoteApi channel = api.readChannel();
                catalogApi = channel;
                try {
                    if (!current() || epoch != refreshVersion) return;
                    JSONObject catalog = channel.call("GET", "/v1/threads", null, null);
                    JSONArray rows = catalog.getJSONArray("threads");
                    boolean changed = false;
                    synchronized (this) {
                        if (!current() || epoch != refreshVersion) return;
                        JSONArray before = state.optJSONArray("catalog");
                        state = MobileState.withCatalog(state, catalog);
                        boolean listed = ChatCatalog.contains(rows, selection);
                        if (selection.isEmpty() && rows.length() > 0) {
                            selection = MobileState.initialSelection(selection, rows);
                            changed = !selection.isEmpty();
                        } else if (missing && listed && !ChatCatalog.contains(before, selection)) {
                            // The same chat was restored on the desktop. Require a
                            // successful select before showing live controls again.
                            missing = false;
                            changed = true;
                        } else if (!missing && !listed && ChatCatalog.contains(before, selection)) {
                            missing = true;
                            state = MobileState.missingSelection(state, selection);
                            changed = true;
                        }
                        if (changed) refreshVersion++;
                        publish();
                    }
                    if (changed) cancelPoll();
                    // Avoid downloading the whole catalog while the cache is
                    // still decrypting. This waits only on the catalog worker.
                    historyLoaded.await();
                    for (int i = 0; i < rows.length() && selectedSynchronized(epoch); i++) {
                        JSONObject row = rows.getJSONObject(i);
                        String id = row.getString("id");
                        JSONObject cached = SessionTarget.findThread(state, id);
                        if (cached != null && (id.equals(selection) && cached.optBoolean("ready") ||
                                cached.optBoolean("historyReady") && cached.optLong("historyUpdatedAt", -1) == row.optLong("updatedAt"))) continue;
                        try {
                            JSONObject history = channel.call("GET", "/v1/history?threadId=" + java.net.URLEncoder.encode(id, "UTF-8"), null, null).getJSONObject("thread");
                            synchronized (this) {
                                if (!current() || epoch != refreshVersion) return;
                                state = MobileState.mergeHistory(state, history);
                            }
                            if (i % 5 == 0) { pendingSave.request(); publish(); }
                        } catch (Exception unavailable) {
                            if (unavailable.getMessage() != null && unavailable.getMessage().contains("不支持")) break;
                        }
                    }
                    pendingSave.request();
                    publish();
                } catch (Exception ignored) {
                } finally {
                    if (current() && epoch == refreshVersion) catalogFetchedAt = System.currentTimeMillis();
                    channel.cancel();
                    catalogApi = null;
                    catalogLoading.set(false);
                }
            });
        }

        private void refreshUsage() {
            if (!current() || System.currentTimeMillis() - usageFetchedAt < 60000 ||
                    !usageLoading.compareAndSet(false, true)) return;
            usageWorker.execute(() -> {
                RemoteApi channel = api.readChannel();
                usageApi = channel;
                JSONObject value = null;
                try {
                    if (current()) value = channel.call("GET", "/v1/usage", null, null);
                } catch (Exception ignored) {
                } finally {
                    channel.cancel();
                    usageApi = null;
                    usageLoading.set(false);
                }
                synchronized (this) {
                    if (!current()) return;
                    usageFetchedAt = System.currentTimeMillis();
                    if (value != null) usage = value;
                    else if (usage != null) try { usage = new JSONObject(usage.toString()).put("stale", true); }
                    catch (Exception ignored) {}
                    sendBroadcast(new Intent(USAGE_UPDATE).setPackage(getPackageName()).putExtra("computer", api.fingerprint));
                }
            });
        }

        private void markMissing(long epoch, String desired) throws Exception {
            synchronized (this) {
                if (obsolete(epoch, desired)) return;
                // A 404 concerns just this chat. Publish it even if the next
                // directory request fails, and keep polling the other chats.
                missing = true;
                state = MobileState.missingSelection(state, desired).put("online",true);
                state.remove("connecting");
                received = true;
                refreshVersion++;
                catalogFetchedAt = 0;
                publish();
            }
            pendingSave.request();
        }

        private void poll() {
            String version = "", opened = "";
            long savedAt = 0, refreshed = refreshVersion;
            long joinDeadline = android.os.SystemClock.elapsedRealtime() + 4500;
            while (current()) {
                long epoch;
                String desired;
                boolean waitingForChat;
                RemoteApi polling = api.readChannel();
                synchronized (this) {
                    if (!current()) return;
                    epoch = refreshVersion;
                    desired = selection;
                    waitingForChat = missing;
                    pollApi = polling;
                }
                try {
                    if (refreshed != epoch) {
                        refreshed = epoch;
                        version = "";
                        opened = "";
                        catalogFetchedAt = 0;
                    }
                    if (!waitingForChat && !desired.isEmpty() && !desired.equals(opened)) {
                        try {
                            polling.call("POST", "/v1/select", new JSONObject().put("threadId", desired), null);
                            opened = desired;
                        } catch (RemoteApi.ApiException error) {
                            if (error.status != 404) throw error;
                            markMissing(epoch, desired);
                            continue;
                        }
                        version = "";
                    }
                    Runnable wake = polling::retireRead;
                    String path;
                    synchronized (this) {
                        if (obsolete(epoch, desired)) continue;
                        path = statePoll.begin(version, !waitingForChat && !desired.isEmpty(), wake);
                    }
                    JSONObject incoming;
                    try { incoming = polling.call("GET", path, null, null); }
                    finally { statePoll.finish(wake); }
                    if (obsolete(epoch, desired)) continue;
                    if (!waitingForChat && MobileState.selectionMissing(incoming, desired)) {
                        // A gateway restart can lose its per-device selection.
                        if (version.isEmpty()) throw new java.io.IOException("电脑尚未恢复当前会话");
                        opened = "";
                        version = "";
                        catalogFetchedAt = 0;
                        continue;
                    }
                    version = String.valueOf(incoming.getLong("version"));
                    // Only a successful, authenticated state read can establish that
                    // this paired computer can reuse the active application network.
                    if (!lan) EasyTierService.rememberVerified(polling);
                    boolean alertsChanged;
                    synchronized (this) {
                        if (obsolete(epoch, desired)) continue;
                        JSONObject previous = state;
                        JSONObject merged = MobileState.merge(previous, incoming);
                        // Never use retained transcripts to infer the current chat.
                        if (selection.isEmpty() && !merged.has("catalog"))
                            selection = MobileState.initialSelection(selection, incoming.optJSONArray("threads"));
                        state = merged.put("selectedThreadId", selection).put("missingThreadId", missing ? selection : "")
                            .put("online", true).put("computer", api.fingerprint);
                        JSONObject arrived = SessionTarget.findThread(incoming, selection);
                        if (!missing && arrived != null && arrived.optBoolean("historyReady")) {
                            if (foregroundSyncedEpoch != epoch || !selection.equals(foregroundSyncedSelection)) catalogFetchedAt = 0;
                            foregroundSyncedEpoch = epoch;
                            foregroundSyncedSelection = selection;
                        }
                        received = true;
                        message = "已连接";
                        alertsChanged = notifications.update(previous, merged);
                        if (!connectionAnnounced) { connectionAnnounced = true; notifications.connected(); }
                        publish();
                    }
                    rememberConnectedLan();
                    checkRoutes(epoch,desired,true);
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (alertsChanged || savedAt == 0 || now - savedAt > 2000) {
                        pendingSave.request();
                        savedAt = now;
                    }
                    refreshCatalog(epoch);
                    refreshUsage();
                } catch (Exception error) {
                    // Visibility changes replace just the pending GET. Preserve
                    // selection, delta baseline and the online status.
                    if (polling.retired()) continue;
                    // Local ET discovery can finish between two monitor ticks.
                    // Retry only the pre-transport check, never a sent request.
                    if (!lan && !received && error instanceof EasyTierService.Connecting
                            && android.os.SystemClock.elapsedRealtime() < joinDeadline) {
                        try { Thread.sleep(150); } catch (InterruptedException ignored) { return; }
                        continue;
                    }
                    version = "";
                    opened = "";
                    if (obsolete(epoch, desired)) continue;
                    synchronized (this) {
                        if (obsolete(epoch, desired)) continue;
                        try {
                            state = MobileState.offline(state);
                            state.remove("connecting");
                        } catch (Exception ignored) {}
                        notifications.disconnected();
                        message = "连接中断，正在重连";
                        publish();
                    }
                    checkRoutes(epoch,desired,false);
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) { return; }
                } finally {
                    pollApi = null;
                    polling.cancel();
                }
            }
        }
    }
}

/** Match a delayed result or action to the exact connection that created it. */
final class SessionTarget {
    static JSONObject offlineCache(JSONObject cached, String fingerprint) throws Exception {
        if (!fingerprint.equals(cached.optString("computer", fingerprint))) return null;
        return MobileState.offline(cached).put("computer", fingerprint);
    }

    static boolean matches(JSONObject saved, String computer, String address, String token, boolean lan) {
        return saved != null && computer.equals(saved.optString("fingerprint"))
            && address.equals(saved.optString("address").replaceAll("/+$", ""))
            && token.equals(saved.optString("token"))
            && lan == !ConnectionRoutes.ET.equals(saved.optString("networkMode"));
    }

    static JSONObject findThread(JSONObject snapshot, String id) {
        JSONArray threads = snapshot == null ? null : snapshot.optJSONArray("threads");
        if (threads != null) for (int i = 0; i < threads.length(); i++) {
            JSONObject row = threads.optJSONObject(i);
            if (row != null && id.equals(row.optString("id"))) return row;
        }
        return null;
    }

    static String approvalDetails(JSONObject request) {
        return "file".equals(request.optString("kind")) ? "文件变更：" + request.optJSONArray("changes") : request.optString("command", "");
    }

    static boolean canApprove(JSONObject snapshot, String computer, JSONObject command) {
        if (snapshot == null || !computer.equals(snapshot.optString("computer")) || !"approve".equals(command.optString("op"))) return false;
        if (MobileState.isMissing(snapshot,command.optString("threadId"))) return false;
        JSONObject thread = findThread(snapshot, command.optString("threadId"));
        if (!MobileState.supports(thread, "approve") || !MobileState.unavailableReason(snapshot, thread, false).isEmpty()) return false;
        JSONArray requests = thread.optJSONArray("approvals");
        if (requests == null) return false;
        for (int i = 0; i < requests.length(); i++) {
            JSONObject request = requests.optJSONObject(i);
            if (request == null || request.optBoolean("submitting") || request.isNull("id") ||
                    !request.opt("id").equals(command.opt("requestId")) ||
                    !request.optString("turnId").equals(command.optString("turnId"))) continue;
            String decision = command.optString("decision");
            if ("accept".equals(decision) && !MobileState.canQuickApprove(request, approvalDetails(request))) return false;
            JSONArray decisions = request.optJSONArray("decisions");
            if (decisions != null) for (int j = 0; j < decisions.length(); j++) {
                if (!decision.isEmpty() && decision.equals(decisions.optString(j))) return true;
            }
        }
        return false;
    }
}
