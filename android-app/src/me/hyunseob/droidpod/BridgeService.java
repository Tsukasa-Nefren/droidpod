package me.hyunseob.droidpod;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.IBinder;
import android.os.LocaleList;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

public class BridgeService extends Service {
    private static final String TAG = "DroidPod";
    public static final String PACKAGE = Edition.PACKAGE;
    /** Restart tsfunnel even when hostname and auth key are unchanged (the UI's explicit restart). */
    public static final String EXTRA_FORCE_RESTART = "force_restart";
    public static final String CHANNEL_ID = "droidpod_channel";
    public static final String ALERT_CHANNEL_ID = "droidpod_alerts";
    static final int STATUS_NOTIFICATION_ID = 1;
    static final int ALERT_NOTIFICATION_ID = 2;
    static final int LOCAL_RPC_PORT = Edition.PORT;
    /** tsfunnel's loopback control API (connected clients, revoke, pause). */
    static final int LOCAL_CONTROL_PORT = Edition.PORT + 1;

    // What the activity and the accessibility service read about this service
    // lives in BridgeState, as one value that is replaced as a whole.

    /**
     * Tracks the last posted alert key so we don't re-buzz the user for the same condition. Null in a new
     * process: Android keeps the notifications of the one before, and its alert may be over.
     */
    private static volatile String lastAlertKey;
    private static volatile String lastAlertBody;
    /** The languages the notifications were written in. */
    private LocaleList locales;
    private static volatile BridgeService instance;
    /**
     * Shared by this process and the tsfunnel child it launches, and new on
     * every app start. It keys both directions of the loopback link and is
     * never sent over it: see {@link LocalLink}.
     */
    static final String localSecret = randomHex(24);
    static final LocalLink localLink = new LocalLink(localSecret);

    volatile boolean running = false;
    private volatile ServerSocket rpcServer;
    private final ExecutorService rpcPool = Executors.newCachedThreadPool();
    final ScheduledExecutorService monitorScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "droidpod-monitor");
        t.setDaemon(true);
        return t;
    });
    private BroadcastReceiver powerReceiver;
    /** Launches tsfunnel, reads what it prints and tells it when the network changes. */
    final TsSupervisor supervisor = new TsSupervisor(this);
    /** Runs what tsfunnel asks for over the local RPC link. */
    final RpcDispatcher rpc = new RpcDispatcher(this);
    private final ScriptAwake scriptAwake = new ScriptAwake(this);

    /** Longest a single RPC may run. tsfunnel's HTTP timeout is this plus 5 seconds. */
    private static final long MAX_BUDGET_MS = 15000;
    /** read_list scrolls a whole list in one call; tsfunnel gives it the same longer budget. */
    private static final long LONG_BUDGET_MS = 45000;

    /** Starts the service if needed. Safe to call repeatedly; a running bridge is left untouched. */
    public static void ensureStarted(Context ctx) {
        start(ctx, null, null);
    }

    public static void start(Context ctx, String hostname, String authKey) {
        Intent svc = new Intent(ctx, BridgeService.class);
        if (hostname != null && !hostname.isEmpty()) svc.putExtra(Prefs.KEY_HOSTNAME, hostname);
        if (authKey != null && !authKey.isEmpty()) svc.putExtra(Prefs.KEY_AUTHKEY, authKey);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
        } catch (RuntimeException e) {
            // Background-start restrictions; the next foreground entry point retries.
            Log.w(TAG, "Could not start BridgeService: " + e);
        }
    }

    /**
     * Switches between Public Funnel and Tailnet Only. The preference is read
     * on every launch of tsfunnel, so the restart is what applies it.
     */
    public static void setNetworkMode(Context ctx, String mode) {
        Context app = ctx.getApplicationContext();
        String want = Prefs.MODE_TAILNET.equals(mode) ? Prefs.MODE_TAILNET : Prefs.MODE_FUNNEL;
        if (want.equals(Prefs.networkMode(app))) return;
        app.getSharedPreferences(Prefs.PREFS, MODE_PRIVATE).edit().putString(Prefs.KEY_NETWORK_MODE, want).commit();
        Log.i(TAG, "network_mode=" + want);
        BridgeService svc = instance;
        if (svc != null) {
            BridgeState.update(bs -> bs.funnelReady = false);
            svc.updateStatus(svc.getString(Prefs.MODE_TAILNET.equals(want)
                    ? R.string.status_switching_tailnet
                    : R.string.status_switching_funnel));
            svc.supervisor.restartTsProcess();
        } else {
            ensureStarted(app);
        }
    }

    /**
     * Clears local Tailscale node state (machine keys, cached TLS certs, saved
     * auth key) while preserving Android permissions and OAuth client state
     * ({@code mcp-state.json}), then restarts tsfunnel for a clean sign-in.
     *
     * <p>The pending reset flag is persisted before terminating tsfunnel so a
     * concurrent launch or service restart cannot skip cleanup and reconnect
     * with stale node state.
     */
    public static boolean resetTailscaleNode(Context ctx) {
        Context app = ctx.getApplicationContext();
        boolean committed = app.getSharedPreferences(Prefs.PREFS, MODE_PRIVATE).edit()
                .remove(Prefs.KEY_AUTHKEY)
                .putBoolean(Prefs.KEY_PENDING_TS_RESET, true)
                .commit();
        Log.i(TAG, "tailscale_node_reset committed=" + committed);
        if (!committed) {
            String failedStatus = app.getString(R.string.status_reset_tailscale_failed);
            BridgeState.update(bs -> {
                bs.funnelReady = false;
                bs.tsOnline = false;
                bs.authUrl = "";
                bs.tsStartError = TsEvents.ERR_RESET_FAILED;
                bs.lastStatus = failedStatus;
            });
            BridgeService svc = instance;
            if (svc != null) svc.postStatus();
            refreshAlertNotification(app);
            return false;
        }
        String resettingStatus = app.getString(R.string.status_resetting_tailscale);
        BridgeState.update(bs -> {
            bs.funnelReady = false;
            bs.mcpUrl = "";
            bs.authUrl = "";
            bs.lastStatus = resettingStatus;
            bs.setupError = "";
            bs.funnelHelpUrl = "";
            bs.tsStartError = "";
            bs.certProvisioning = false;
            bs.certProvisioningSince = 0L;
            bs.certError = "";
            bs.tsOnline = true;
            bs.tsBackendState = "";
            bs.tsKeyExpired = false;
            bs.tsKeyExpiryAt = 0L;
            bs.tsKeyExpiringSoon = false;
        });
        BridgeService svc = instance;
        if (svc != null) {
            svc.postStatus();
            svc.supervisor.resetTsStateAndRestart();
            refreshAlertNotification(app);
            return true;
        }
        boolean cleared = TsSupervisor.clearTailscaleState(new File(app.getFilesDir(), "tsnet-state"));
        if (cleared && Prefs.setPendingTsReset(app, false)) {
            ensureStarted(app);
            refreshAlertNotification(app);
            return true;
        }
        String failedStatus = app.getString(R.string.status_reset_tailscale_failed);
        BridgeState.update(bs -> {
            bs.tsOnline = false;
            bs.tsStartError = TsEvents.ERR_RESET_FAILED;
            bs.lastStatus = failedStatus;
        });
        refreshAlertNotification(app);
        return false;
    }

    /**
     * Flips the kill switch. The preference is the source of truth: it gates
     * the local RPC at once, is pushed to the running tsfunnel, and is handed
     * to every tsfunnel started later.
     */
    public static void setPaused(Context ctx, boolean paused) {
        Context app = ctx.getApplicationContext();
        InputPauseGuard.setPaused(app, paused);
        Log.i(TAG, "paused=" + paused);
        if (paused) {
            PhoneAccessibilityService.releaseScreenHold();
            PhoneAccessibilityService.hideOverlayNow();
            LegacyScreenCapture.release(app);
            PhoneAccessibilityService.clearScreenshotsNow();
            FileTransferStore.shared().clear();
            Updater.cancelAgentUpdate(null);
        }
        BridgeService svc = instance;
        if (svc != null) svc.postStatus();
        ControlClient.controlPool.execute(() -> ControlClient.syncControl(app));
    }

    /** Whole days remaining before the Tailscale node key expires, or -1 if expiry is disabled. */
    public static int daysUntilKeyExpiry() {
        return Alerts.daysUntilKeyExpiry(BridgeState.get().tsKeyExpiryAt, System.currentTimeMillis() / 1000L);
    }

    /** Clears the background-kill notice after the user acknowledges it in the UI. */
    public static void dismissBackgroundKillNotice(Context ctx) {
        BridgeState.update(bs -> bs.recentBackgroundKillNotice = "");
        refreshAlertNotification(ctx);
    }

    /**
     * Reads Android's current Battery Saver and Data Saver flags. They are
     * reported in phone_status for reference only: a foreground service is
     * exempt from Data Saver, and the battery optimization exemption also keeps
     * Battery Saver's network restriction off DroidPod (verified on device), so
     * neither one raises an alert. A missing battery exemption has its own.
     */
    public static void refreshPowerAndDataState(Context ctx) {
        if (ctx == null) return;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            boolean saving = pm != null && pm.isPowerSaveMode();
            BridgeState.update(bs -> bs.powerSaveMode = saving);
        } catch (Exception ignored) {
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            boolean restricted = cm != null
                    && cm.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
            BridgeState.update(bs -> bs.backgroundDataRestricted = restricted);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        locales = getResources().getConfiguration().getLocales();
        createChannel();
        Notification notif = buildNotification(getString(R.string.status_standalone_starting));
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(STATUS_NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(STATUS_NOTIFICATION_ID, notif);
        }
        running = true;
        BridgeState.update(bs -> bs.serviceRunning = true);
        instance = this;
        Diagnostics.record(this, Diagnostics.Event.SERVICE_START);
        Prefs.getPairingCode(this);
        Prefs.webhookUrl(this);
        refreshPowerAndDataState(this);
        checkRecentBackgroundKill();
        if (Prefs.isPaused(this)) postStatus();
        supervisor.registerNetworkCallback();
        registerPowerReceivers();
        startLocalRpcServer();
        supervisor.startTsFunnelSupervisor();
        Updater.onServiceStart(this);
        // Periodically sync Tailscale health & battery/data restrictions in the
        // background so alerts surface even when the user hasn't opened the app.
        monitorScheduler.scheduleWithFixedDelay(this::sync, 1, 5, TimeUnit.MINUTES);
        refreshAlertNotification(this);
    }

    void sync() {
        if (!running) return;
        FileTransferStore.shared().purge();
        PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
        if (ax != null) ax.images.size(); // drops what ran out
        Context app = getApplicationContext();
        // Counted here alone: the alert is refreshed at other moments too, which say nothing about time.
        boolean seen = Prefs.accessibilitySeen(app);
        BridgeState.update(bs -> bs.accessibilityMissed =
                seen && PhoneAccessibilityService.instance == null ? bs.accessibilityMissed + 1 : 0);
        ControlClient.syncControl(app);
        Updater.checkIfDue(app);
    }

    /** Android connected the accessibility service: from now on its absence is worth an alert, and one that shows is over. */
    static void accessibilityConnected(Context ctx) {
        Prefs.setAccessibilitySeen(ctx, true);
        boolean missed = BridgeState.get().accessibilityMissed > 0;
        BridgeState.update(bs -> bs.accessibilityMissed = 0);
        if (missed) refreshAlertNotification(ctx);
    }

    private void registerPowerReceivers() {
        try {
            powerReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                        PhoneAccessibilityService.displayTurned(true);
                        return;
                    }
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                        PhoneAccessibilityService.displayTurned(false);
                        PhoneAccessibilityService.releaseScreenHold();
                        PhoneAccessibilityService.clearScreenshotsNow();
                        // Its clock stands still while the phone sleeps: it would be there when the owner is back.
                        PhoneAccessibilityService.hideOverlayNow();
                        return;
                    }
                    refreshPowerAndDataState(context);
                    refreshAlertNotification(context);
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            filter.addAction(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(powerReceiver, filter);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not register power receiver: " + e);
            powerReceiver = null;
        }
    }

    /**
     * Checks Android's process exit history (API 30+) to detect when the OS or
     * OEM battery manager killed DroidPod in the background.
     */
    private void checkRecentBackgroundKill() {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) return;
            List<ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(getPackageName(), 0, 5);
            if (exits == null || exits.isEmpty()) return;
            for (ApplicationExitInfo exit : exits) {
                if (getPackageName().equals(exit.getProcessName())) {
                    Diagnostics.lastExit(this, exit);
                    break;
                }
            }
            ApplicationExitInfo latest = exits.get(0);
            long ts = latest.getTimestamp();
            SharedPreferences sp = getSharedPreferences(Prefs.PREFS, MODE_PRIVATE);
            long seen = sp.getLong(Prefs.KEY_LAST_EXIT_TS, 0L);
            if (ts <= seen) return;
            sp.edit().putLong(Prefs.KEY_LAST_EXIT_TS, ts).apply();
            // Do not warn before the user has finished initial setup once.
            if (!sp.getBoolean(Prefs.KEY_SETUP_COMPLETED, false)) return;

            int reason = latest.getReason();
            // Android 11 ends the app itself when the owner lets it install its updates.
            String why = latest.getDescription();
            if (why != null && why.startsWith("REQUEST_INSTALL_PACKAGES")) return;
            if (reason == ApplicationExitInfo.REASON_LOW_MEMORY) {
                BridgeState.update(bs -> bs.recentBackgroundKillNotice = BridgeState.BG_KILL_LOW_MEMORY);
            } else if (reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
                    || reason == ApplicationExitInfo.REASON_FREEZER
                    || reason == ApplicationExitInfo.REASON_OTHER) {
                BridgeState.update(bs -> bs.recentBackgroundKillNotice = BridgeState.BG_KILL_GENERIC);
            }
        } catch (Exception e) {
            Log.w(TAG, "checkRecentBackgroundKill failed: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            SharedPreferences sp = getSharedPreferences(Prefs.PREFS, MODE_PRIVATE);
            boolean changed = intent.getBooleanExtra(EXTRA_FORCE_RESTART, false);
            if (intent.hasExtra(Prefs.KEY_HOSTNAME)) {
                String h = intent.getStringExtra(Prefs.KEY_HOSTNAME);
                if (h != null && !h.trim().isEmpty() && !h.trim().equals(sp.getString(Prefs.KEY_HOSTNAME, Prefs.DEFAULT_HOSTNAME))) {
                    sp.edit().putString(Prefs.KEY_HOSTNAME, h.trim()).apply();
                    changed = true;
                }
            }
            if (intent.hasExtra(Prefs.KEY_AUTHKEY)) {
                String k = intent.getStringExtra(Prefs.KEY_AUTHKEY);
                if (k != null && !k.trim().isEmpty() && !k.trim().equals(sp.getString(Prefs.KEY_AUTHKEY, ""))) {
                    sp.edit().putString(Prefs.KEY_AUTHKEY, k.trim()).apply();
                    changed = true;
                }
            }
            if (changed) {
                BridgeState.update(bs -> bs.mcpUrl = "");
                supervisor.restartTsProcess();
            }
        }
        return START_STICKY;
    }

    /**
     * Keeps the RPC server up for the life of the service. Another app can
     * hold the port, by accident or to pose as this server, so a failed bind
     * is retried until the port is free again; tsfunnel sends nothing to a
     * listener that cannot prove it holds this launch's secret.
     */
    private void startLocalRpcServer() {
        Thread t = new Thread(() -> {
            boolean reported = false;
            while (running) {
                try (ServerSocket server = new ServerSocket(LOCAL_RPC_PORT, 16, InetAddress.getByName("127.0.0.1"))) {
                    rpcServer = server;
                    BridgeState.update(bs -> bs.rpcListening = running);
                    reported = false;
                    Log.i(TAG, "Local RPC server listening on 127.0.0.1:" + LOCAL_RPC_PORT);
                    while (running) {
                        accepted(server.accept());
                    }
                } catch (Exception e) {
                    if (!running) break;
                    BridgeState.update(bs -> bs.rpcListening = false);
                    if (!reported) {
                        Diagnostics.record(this, Diagnostics.Event.RPC_FAILED);
                        reported = true;
                        Log.e(TAG, "Local RPC server cannot listen on 127.0.0.1:" + LOCAL_RPC_PORT
                                + " (is another app using the port?); retrying", e);
                    }
                    sleepMs(2000);
                }
            }
        }, "droidpod-rpc");
        t.setDaemon(true);
        t.start();
    }

    /** Gives one connection a thread. Android has none left when the memory is short: that costs this call, not the listener. */
    void accepted(Socket sock) {
        try {
            rpcPool.execute(InputPauseGuard.atArrival(this, () -> handleLocalHttp(sock)));
        } catch (RuntimeException | Error e) {
            try {
                sock.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void handleLocalHttp(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            localLink.serve(sock, (method, path, body) -> {
                if (!"POST".equals(method) || !("/rpc".equals(path)
                        || LocalLink.FILE_UPLOAD_PATH.equals(path) || LocalLink.FILE_DOWNLOAD_PATH.equals(path))) {
                    return new LocalLink.Answer(404, "{\"ok\":false,\"error\":\"not_found\"}".getBytes(StandardCharsets.UTF_8));
                }
                BridgeState.update(bs -> bs.rpcLastAt = System.currentTimeMillis());
                if (LocalLink.FILE_UPLOAD_PATH.equals(path)) {
                    return PhoneFiles.handleBinaryUpload(this, body);
                }
                if (LocalLink.FILE_DOWNLOAD_PATH.equals(path)) {
                    return PhoneFiles.handleBinaryDownload(this, PhoneAccessibilityService.instance, body);
                }
                return handleRpc(rpc::dispatch, body);
            });
        } catch (Throwable e) { // an Error on this thread would end the process, and every client's call with it
            // The class name only: the message could quote the request.
            Log.e(TAG, "handleLocalHttp error: " + e.getClass().getSimpleName());
            try {
                sock.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** {@link RpcDispatcher#dispatch}. */
    interface Dispatcher {
        JSONObject dispatch(String action, JSONObject p, long deadline, String callerName, long leaseTtlMs);
    }

    /**
     * Runs one request of tsfunnel. ok:false says that nothing was run, and tsfunnel tells the client not_sent: so only
     * a request that cannot be read gets it. Whatever fails later leaves open what became of an input, or is left out
     * of an answer that is there already.
     */
    LocalLink.Answer handleRpc(Dispatcher dispatcher, byte[] body) throws JSONException {
        JSONObject resp = new JSONObject(), result;
        String action = "", coordsLayout;
        boolean script, runs = false;
        try {
            JSONObject req = new JSONObject(new String(body, StandardCharsets.UTF_8));
            action = req.optString("action", "");
            coordsLayout = req.optString("coords_layout", "");
            JSONObject params = req.optJSONObject("params");
            if (params == null) params = new JSONObject();
            long cap = "read_list".equals(action) ? LONG_BUDGET_MS : MAX_BUDGET_MS;
            long budget = Math.max(1000, Math.min(req.optLong("deadline_ms", MAX_BUDGET_MS), cap));
            String callerName = req.optString("caller_name", "");
            // Set here on every request, so a client cannot name another one in its arguments.
            params.put(RpcDispatcher.PARAM_CALLER_ID, req.optString("caller_id", ""));
            params.put(RpcDispatcher.PARAM_COORDS_LAYOUT, req.opt("coords_layout")); // null takes it out
            params.put(RpcDispatcher.PARAM_COORDS_APPS, req.opt("coords_apps"));
            ScreenLayout.reads(null, false);
            ScreenLayout.readsApps(null);
            ScreenLayout.appsBefore(null);
            long leaseTtlMs = Math.max(0L, req.optLong("lease_ttl_ms", 0L));
            script = req.has("script_epoch");
            // Reject an old script even before the control sync reaches Go.
            boolean old = script && req.getLong("script_epoch") != InputPauseGuard.capture(this).epoch;
            if (script && !old) scriptAwake.hold(budget);
            runs = !old;
            result = old
                    ? BridgeException.guarded("paused", "DroidPod was paused on the phone.").toJson(true)
                    : dispatcher.dispatch(action, params, SystemClock.uptimeMillis() + budget, callerName, leaseTtlMs);
        } catch (Throwable e) {
            if (!runs) {
                resp.put("ok", false);
                resp.put("error_code", "bad_request");
                resp.put("error", e.getMessage() != null ? e.getMessage() : e.toString());
                return new LocalLink.Answer(200, resp.toString().getBytes(StandardCharsets.UTF_8));
            }
            result = RpcDispatcher.lost(action, e);
            ScreenLayout.reads(null, false); // it shows nothing
            coordsLayout = "";
            script = false;
        }
        resp.put("ok", true);
        resp.put("result", result);
        try {
            ScreenLayout.tell(resp, result, coordsLayout);
            PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
            if (ax != null) ScreenLayout.tellApps(resp, result, script, ax::appsAfter);
        } catch (Throwable e) {
            Log.e(TAG, "layout of an answer", e);
        }
        try {
            // tsfunnel passes it on to the client, next to a result.
            JSONObject update = Updater.noticeJson(this);
            if (update != null) resp.put("update_notice", update);
        } catch (Throwable e) {
            Log.e(TAG, "update notice of an answer", e);
        }
        JSONObject whole = result;
        try {
            return new LocalLink.Answer(200, resp.toString().getBytes(StandardCharsets.UTF_8), () -> brief(whole));
        } catch (Throwable e) {
            Log.e(TAG, "answer to " + action, e);
            return new LocalLink.Answer(200, brief(whole));
        }
    }

    private static byte[] brief(JSONObject result) {
        try {
            return new JSONObject().put("ok", true).put("result", RpcDispatcher.brief(result)).toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /**
     * Applies one of tsfunnel's events: {@link TsEvents} says what it does to
     * the state, and the status and the alert follow from that.
     */
    void handleTsEvent(String event) {
        boolean tailnetOnly = Prefs.MODE_TAILNET.equals(Prefs.networkMode(this));
        long elapsedNow = SystemClock.elapsedRealtime();
        TsEvents.Outcome[] out = new TsEvents.Outcome[1];
        UiStrings strings = AndroidStrings.of(this);
        BridgeState.update(bs -> out[0] = TsEvents.apply(bs, event, tailnetOnly, elapsedNow, strings));
        if (out[0].status != null) updateStatus(out[0].status);
        Diagnostics.event(this, event);
        if (out[0].refreshAlert) refreshAlertNotification(this);
        // A pause or resume made while the process was starting could not be told to it.
        if (running && event.startsWith("CONTROL_LISTENING=")) ControlClient.pollControl(this);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            NotificationChannel alerts = new NotificationChannel(
                    ALERT_CHANNEL_ID, getString(R.string.channel_alerts_name), NotificationManager.IMPORTANCE_DEFAULT);
            alerts.setDescription(getString(R.string.channel_alerts_desc));
            nm.createNotificationChannel(alerts);
            Updater.createChannel(this, nm);
        }
    }

    static PendingIntent launchMainIntent(Context ctx) {
        Intent open = new Intent(ctx, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification(String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_stat_droidpod)
                .setContentIntent(launchMainIntent(this))
                .setOngoing(true)
                .build();
    }

    /**
     * Posts or clears a heads-up alert notification when a condition can cut
     * off DroidPod while the app is not open on screen.
     */
    public static void refreshAlertNotification(Context ctx) {
        if (ctx == null) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            SharedPreferences sp = ctx.getSharedPreferences(Prefs.PREFS, MODE_PRIVATE);
            boolean setupDone = sp.getBoolean(Prefs.KEY_SETUP_COMPLETED, false);
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            boolean batteryOk = pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());

            Alerts.Alert alert = Alerts.pick(BridgeState.get(), setupDone, batteryOk, AccessibilityMonitor.unbound(ctx),
                    System.currentTimeMillis() / 1000L, AndroidStrings.of(ctx));
            if (alert == null) {
                if (!"".equals(lastAlertKey)) {
                    lastAlertKey = "";
                    nm.cancel(ALERT_NOTIFICATION_ID);
                }
                return;
            }
            // The same trouble in other words, such as a switch the owner has turned since: said without a sound, and
            // only where the alert still stands. One that was put away stays away.
            boolean same = alert.key.equals(lastAlertKey);
            if (same && (alert.body.equals(lastAlertBody) || !alertShown(nm))) return;
            lastAlertKey = alert.key;
            lastAlertBody = alert.body;

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, ALERT_CHANNEL_ID)
                    : new Notification.Builder(ctx);
            Notification notification = b.setContentTitle(alert.title)
                    .setContentText(alert.body)
                    .setStyle(new Notification.BigTextStyle().bigText(alert.body))
                    .setSmallIcon(R.drawable.ic_stat_droidpod)
                    .setContentIntent(launchMainIntent(ctx))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(same)
                    .build();
            nm.notify(ALERT_NOTIFICATION_ID, notification);
        } catch (Exception e) {
            Log.w(TAG, "refreshAlertNotification failed: " + e.getClass().getSimpleName());
        }
    }

    private static boolean alertShown(NotificationManager nm) {
        for (StatusBarNotification n : nm.getActiveNotifications()) {
            if (n.getId() == ALERT_NOTIFICATION_ID) return true;
        }
        return false;
    }

    void updateStatus(String status) {
        if (status.equals(BridgeState.get().lastStatus)) return;
        BridgeState.update(bs -> bs.lastStatus = status);
        postStatus();
    }

    /** Shows the current status, or the pause notice while paused, in the ongoing notification. */
    private void postStatus() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            String status = BridgeState.get().lastStatus;
            if ("Starting…".equals(status)) status = getString(R.string.status_starting);
            nm.notify(STATUS_NOTIFICATION_ID, buildNotification(Prefs.isPaused(this) ? getString(R.string.status_paused) : status));
        }
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Every fold and rotation comes here too: what the owner has swiped away stays away then.
        LocaleList now = getResources().getConfiguration().getLocales();
        if (now.equals(locales)) return;
        locales = now;
        // Re-post channels, status and alert notifications in the new locale.
        createChannel();
        lastAlertKey = "";
        ControlClient.resetWebhookLocaleCache();
        postStatus();
        refreshAlertNotification(this);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (instance == this) instance = null;
        BridgeState.update(bs -> {
            bs.serviceRunning = false;
            bs.rpcListening = false;
            bs.clientCount = -1;
            bs.funnelReady = false;
        });
        PhoneAccessibilityService.dismissBlackScreenNow();
        PhoneAccessibilityService.releaseScreenHold();
        LegacyScreenCapture.release(this);
        PhoneAccessibilityService.clearScreenshotsNow();
        FileTransferStore.shared().clear();
        supervisor.unregisterNetworkCallback();
        if (powerReceiver != null) {
            try {
                unregisterReceiver(powerReceiver);
            } catch (Exception ignored) {
            }
            powerReceiver = null;
        }
        monitorScheduler.shutdownNow();
        supervisor.restartTsProcess();
        try {
            if (rpcServer != null) rpcServer.close();
        } catch (Exception ignored) {
        }
        Diagnostics.record(this, Diagnostics.Event.SERVICE_STOP);
        rpcPool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
