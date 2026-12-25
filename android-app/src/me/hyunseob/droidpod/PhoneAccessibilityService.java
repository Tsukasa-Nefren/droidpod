package me.hyunseob.droidpod;

import static me.hyunseob.droidpod.ScreenTree.boundsJson;
import static me.hyunseob.droidpod.ScreenTree.clip;
import static me.hyunseob.droidpod.ScreenTree.isPasswordNode;
import static me.hyunseob.droidpod.ScreenTree.realText;
import static me.hyunseob.droidpod.ScreenTree.shortResId;
import static me.hyunseob.droidpod.ScreenTree.str;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.InputMethod;
import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Parcelable;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Toast;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class PhoneAccessibilityService extends AccessibilityService {
    private static final String TAG = "DroidPod";
    public static volatile PhoneAccessibilityService instance;
    /** Package of the last window-state event. Only a fallback; see {@link #foregroundPackage}. */
    public static volatile String lastPackage = "";

    /** How long the keyboard may take to come back from another client's window. */
    private static final int EDITOR_BACK_MS = 1500;
    /** How long an editor that gives no text is taken for one that the app has just closed. */
    private static final int EDITOR_SILENT_MS = 500;
    private static final int SETTLE_QUIET_MS = 220;
    private static final int SETTLE_CHURN_MS = 450;
    private static final int SETTLE_MAX_MS = 1800;
    private static final int FAST_SETTLE_QUIET_MS = 100;
    private static final int FAST_SETTLE_CHURN_MS = 200;
    private static final int FAST_SETTLE_MAX_MS = 700;
    /** How long a map that was dragged or pinched is given to come to rest before its picture is taken; so is a clicked one. */
    private static final int GLIDE_MS = 700;
    /** How long a tap may go without any report: what knows a double tap too waits 300 ms for the second one. */
    private static final int LATE_TAP_MS = 500;
    private static final int SCROLL_SETTLE_QUIET_MS = 150;
    private static final int SCROLL_SETTLE_CHURN_MS = 320;
    private static final int SCROLL_SETTLE_MAX_MS = 700;
    private static final int FAST_SCROLL_SETTLE_QUIET_MS = 80;
    private static final int FAST_SCROLL_SETTLE_CHURN_MS = 160;
    private static final int FAST_SCROLL_SETTLE_MAX_MS = 400;
    private static final int MIN_LOOP_SETTLE_QUIET_MS = 60;
    private static final int MIN_LOOP_SETTLE_CHURN_MS = 120;
    private static final int MIN_LOOP_SETTLE_MAX_MS = 250;
    private static final int LAYOUT_POLL_MS = 90;
    /** The window of the on-screen keyboard, whatever its app. It reports that it opens 0.1 to 1.5 s before Android lists it. */
    private static final String KEYBOARD_WINDOW = "android.inputmethodservice.SoftInputWindow";
    private static final int KEYBOARD_OPEN_MS = 2000;
    /** How long the keyboard may take to report that after a click into a field, and after a click that led to a field. */
    private static final int KEYBOARD_START_MS = 1200;
    private static final int FAST_KEYBOARD_START_MS = 700;
    private static final int KEYBOARD_FOLLOW_MS = 600;
    /** How long a web page may take to be laid out for the place that a keyboard which came or went leaves it. */
    private static final int PAGE_FITS_MS = 1000;
    private static final int FAST_PAGE_FITS_MS = 400;
    /** By so much at most the edge of a page differs from its view's: both are rounded. */
    private static final int PAGE_ROUNDS_PX = 8;
    /** How long the place of a window that is gone may stay empty before that counts as the result. */
    private static final int WINDOW_GAP_MS = 1000;
    private static final int LAYOUT_SAMPLE_NODES = 80;
    /** How many children of one node a sample looks at, from where they come into view. */
    private static final int LAYOUT_LOOK_AT = 320;
    /** A performAction() that fails only after this long may still have been delivered. */
    private static final int SLOW_ACTION_MS = 2000;
    static final int MAX_VISIT = 2000;
    static final long CAPTURE_BUDGET_MS = 2500;
    /** A search that saw only a part in less time than this was not held up by the app. */
    private static final long STALL_MS = 1000;
    /** How long a walk may take at most that has to see everything. */
    private static final long PATIENT_MS = 7000;
    /** How long Android waits for an app that does not answer, before it gives null instead. */
    private static final long UNANSWERED_MS = 5000;
    /** Loops (wait, scroll-until) stop this long before the RPC deadline so a tree still fits. */
    private static final long TREE_RESERVE_MS = 1500;
    private static final long SCROLL_LOOP_BUDGET_MS = 12000;
    private static final int WAIT_MS = 5000, WAIT_MAX_MS = 10000;
    /** How long an app that was gone for a moment has to stay before it counts as where a link ended. */
    private static final long GIVE_WAY_MS = 700;
    /** Where Android asks something before an app comes up: for a permission, or which of its screens to use. */
    private static final Set<String> SYSTEM_QUESTIONS = new HashSet<>(Arrays.asList(
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.intentresolver", "android"));

    private static final int IDS_PER_GEN = 1000;
    private static final int GEN_MOD = 100000;
    private static final int GEN_BLOCK = 500;
    private static final String KEY_GEN_BASE = "tree_gen_base";

    private static final int UI_EVENT_MASK = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            | AccessibilityEvent.TYPE_WINDOWS_CHANGED
            | AccessibilityEvent.TYPE_VIEW_SCROLLED
            | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            | AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
            | AccessibilityEvent.TYPE_VIEW_FOCUSED
            | AccessibilityEvent.TYPE_VIEW_CLICKED
            | AccessibilityEvent.TYPE_VIEW_SELECTED;

    /** Events that indicate a window, navigation, scroll, focus or selection transition. */
    private static final int STRUCTURAL_EVENT_MASK = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            | AccessibilityEvent.TYPE_WINDOWS_CHANGED
            | AccessibilityEvent.TYPE_VIEW_SCROLLED
            | AccessibilityEvent.TYPE_VIEW_FOCUSED
            | AccessibilityEvent.TYPE_VIEW_CLICKED
            | AccessibilityEvent.TYPE_VIEW_SELECTED;

    private volatile long lastUiEventAt;
    private volatile long lastStructuralEventAt;
    /**
     * When the on-screen keyboard reported that it opens, until it is there; when a field last reported a touch or the
     * focus, and when one last became the keyboard's. 0 is never.
     */
    private volatile long keyboardOpensAt, fieldTouchedAt, fieldOpenedAt;
    private volatile int keyboardWindow = -1;
    /** When it went away; apps lay out their screens for the whole of their place this long after. */
    private volatile long keyboardGoneAt;
    private static final int KEYBOARD_GONE_MS = 300;
    /** The hash of the field that was clicked last without the keyboard coming: its app has keys of its own. */
    private volatile int keylessField;
    /** The hashes of views with a web page that does not reach to their lower edge: waiting for that was in vain. */
    private final Set<Integer> looseViews = ConcurrentHashMap.newKeySet();
    /** When Android's copies of the nodes were last dropped, and how old a call may find them. */
    private volatile long refreshedAt;
    private static final int COPIES_MS = 100;
    /** The same two times for each window, for a call that is about one of several apps (see {@link Watch}). */
    private final WindowEvents windowEvents = new WindowEvents();
    private volatile String lastAppPackage = "";
    /** It took the place of a protected one, and no call has looked since. */
    private volatile boolean leftProtected;
    private volatile AgentOverlay overlay;
    final ControlScreenHold screenHold = new ControlScreenHold(this);
    final Glance glance = new Glance(this);
    /** One dispatched gesture at a time, in arrival order (dispatchGesture cancels an active one). */
    private final ReentrantLock gestureLock = new ReentrantLock(true);
    private static final long GESTURE_QUEUE_WAIT_MS = 2500;
    private final VolumePause volumePause = new VolumePause();
    private final ScreenLayout turns = new ScreenLayout();
    private final AppWindows seenApps = new AppWindows();
    private final DisplayManager.DisplayListener turned = new DisplayManager.DisplayListener() {
        @Override public void onDisplayChanged(int id) {
            turns.turning(layout(), now());
        }

        @Override public void onDisplayAdded(int id) {}

        @Override public void onDisplayRemoved(int id) {}
    };

    // ---------------------------------------------------------------- black screen

    volatile BlackScreen blackScreen;
    /** Android takes it out of the display when it disconnects the service. */
    BlackLayer blackLayer;
    /** The windows of the last one and of the one before, which can stay listed a moment. What Android reports of them says nothing about the screen. */
    private volatile int curtainWindow = -1, curtainBefore = -1;
    /** When the last one was taken down, which the display shows a few frames later. */
    private volatile long curtainGoneAt;
    private static final long CURTAIN_GONE_MS = 200;

    /** Only MainActivity's local action starts this session. Never restore it on reconnect. */
    boolean startBlackScreen() {
        if (Build.VERSION.SDK_INT < 33 || blackScreen != null || overlay == null || !isScreenOn() || !canCover()
                || glance.look()) return false;
        BlackScreen screen = new BlackScreen(this);
        try {
            screen.show();
        } catch (RuntimeException unavailable) {
            screen.remove();
            return false;
        }
        if (curtainWindow >= 0) curtainBefore = curtainWindow;
        curtainWindow = screen.windowId();
        blackScreen = screen;
        overlay.curtainChanged();
        updateHardwarePause();
        return true;
    }

    void curtainAttached(BlackScreen screen, int windowId) {
        if (screen == blackScreen && windowId >= 0) curtainWindow = windowId;
    }

    private boolean isCurtain(int windowId) {
        return windowId >= 0 && (windowId == curtainWindow || windowId == curtainBefore);
    }

    /**
     * Whether touches at all the starts would go through by now. The curtain is intentionally excluded from
     * windowsSafe(). Inspect only its input region here.
     */
    boolean curtainIsOpen(int... starts) {
        Region actual = new Region();
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    || window.getId() != curtainWindow) continue; // the other edition's has the same title
            window.getRegionInScreen(actual);
            boolean open = true;
            for (int i = 0; i < starts.length; i += 2) open &= !actual.contains(starts[i], starts[i + 1]);
            if (open && !actual.isEmpty()) return true;
        }
        return false;
    }

    /**
     * Whether the black screen of the other edition of DroidPod covers the phone. Its indicator has the same title, but
     * Android lists no window that takes no touches. Should a phone list one all the same, this service's own shows it.
     */
    private boolean isCoveredByOther() {
        if (Build.VERSION.SDK_INT < 33) return false;
        boolean found = false;
        int[] size = screenSize();
        Region area = new Region();
        for (AccessibilityWindowInfo w : listedWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY || isCurtain(w.getId())
                    || !AgentOverlay.WINDOW_TITLE.contentEquals(str(w.getTitle()))) continue;
            AgentOverlay ov = overlay;
            if (ov != null && w.getId() == ov.windowId()) return false;
            w.getRegionInScreen(area);
            // Two points: a gesture of its own agent opens it at one.
            found |= area.contains(size[0] / 2, size[1] / 2) || area.contains(size[0] / 4, size[1] / 4);
        }
        return found;
    }

    /** Whether a black screen may stand, apart from what app is in front. */
    private boolean canCover() {
        return instance == this && BridgeState.get().serviceRunning && !Prefs.isPaused(this)
                && !LockScreen.isShowing(this) && !LockScreen.needsCredential(this) && !LegacyScreenCapture.consentPending();
    }

    void dismissBlackScreen(BlackScreen screen) {
        closeBlackScreen(screen, false);
    }

    /** After the start and once more after that: while the page goes, it can still be listed. */
    static final long[] STAYS_MS = {1000, 2000};

    /**
     * Ends the black screen when the page of DroidPod that the owner started it from stays in front, as it may in a
     * pop-up window: every agent is refused there, and he cannot see that under the black. Takes a few seconds.
     *
     * @param untouched whether that page was neither left nor opened again since; an agent that opens it ends nothing
     * @return whether it was ended
     */
    boolean endIfOwnPageStays(BlackScreen screen, BooleanSupplier untouched) {
        for (long ms : STAYS_MS) {
            sleep(ms);
            if (screen == null || screen != blackScreen || !untouched.getAsBoolean() || !showsOwnPage()) return false;
        }
        dismissBlackScreen(screen);
        return true;
    }

    private boolean showsOwnPage() {
        refreshCache();
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && BridgeService.PACKAGE.equals(windowPackage(w))) return true;
        }
        return false;
    }

    void closeBlackScreen(BlackScreen screen, boolean restoreIndicator) {
        if (screen == null || screen != blackScreen) return;
        if (Looper.myLooper() != getMainLooper()) {
            new Handler(getMainLooper()).post(() -> closeBlackScreen(screen, restoreIndicator));
            return;
        }
        curtainGoneAt = now();
        blackScreen = null;
        screen.remove();
        if (overlay != null) {
            if (restoreIndicator) overlay.curtainChanged();
            else overlay.hideNow();
        }
        updateHardwarePause();
    }

    static void dismissBlackScreenNow() {
        PhoneAccessibilityService ax = instance;
        if (ax != null) ax.dismissBlackScreen(ax.blackScreen);
    }

    /** Ends the black screen for a call, an alarm or a timer that would fill a locked phone's screen. Nothing of it is kept or logged. */
    static void uncoverFor(Notification n) {
        PhoneAccessibilityService ax = instance;
        // Android's own timer names no category.
        if (ax != null && n != null && n.fullScreenIntent != null && (n.category == null
                || Notification.CATEGORY_CALL.equals(n.category) || Notification.CATEGORY_ALARM.equals(n.category))) {
            ax.closeBlackScreen(ax.blackScreen, true);
        }
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onServiceConnected() {
        dismissBlackScreen(blackScreen);
        blackLayer = null;
        super.onServiceConnected();
        leftApps.clear();
        underQuestion.clear();
        windowApps.clear();
        instance = this;
        wasOff = !isScreenOn();
        Diagnostics.record(this, Diagnostics.Event.ACCESS_CONNECTED);
        BridgeService.accessibilityConnected(this);
        updateHardwarePause();
        overlay = new AgentOverlay(this);
        DisplayManager displays = getSystemService(DisplayManager.class);
        displays.unregisterDisplayListener(turned);
        displays.registerDisplayListener(turned, new Handler(Looper.getMainLooper()));
        turned.onDisplayChanged(Display.DEFAULT_DISPLAY);
        // Loads the pairing code so it is redacted from the first tree on.
        Prefs.getPairingCode(this);
        // The system rebinds this service after boot, app updates and process
        // death, which makes it the most dependable place to bring the bridge back.
        if (!BridgeState.get().serviceRunning) {
            BridgeService.ensureStarted(this);
        }
    }

    void updateHardwarePause() {
        boolean enabled = blackScreen != null || Prefs.hardwarePauseEnabled(this);
        // Two presses can span either edge of a black screen while the switch in the settings is on.
        if (!enabled) volumePause.reset();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return;
        int flag = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        if (enabled == ((info.flags & flag) != 0)) return;
        info.flags = enabled ? info.flags | flag : info.flags & ~flag;
        setServiceInfo(info);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        // Never consume a key. Ignore all other key codes without storing or logging them.
        if (event.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN
                || (blackScreen == null && !Prefs.hardwarePauseEnabled(this))) {
            return false;
        }
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        if (volumePause.press(event.getDeviceId(), action == KeyEvent.ACTION_DOWN, event.getEventTime(),
                event.isCanceled() || event.getRepeatCount() != 0)) {
            BridgeService.setPaused(this, true);
            Toast.makeText(this, R.string.toast_hardware_paused, Toast.LENGTH_SHORT).show();
        }
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || isCurtain(event.getWindowId())) return;
        int type = event.getEventType();
        if ((type & UI_EVENT_MASK) != 0) {
            long t = SystemClock.uptimeMillis();
            lastUiEventAt = t;
            if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) WebScroll.onEvent(event);
            boolean structural = (type & STRUCTURAL_EVENT_MASK) != 0 || isStructuralContentChange(type, event);
            if (structural) {
                lastStructuralEventAt = t;
            }
            if (!isFocusMove(type, event)) windowEvents.note(event.getWindowId(), t, structural);
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && KEYBOARD_WINDOW.contentEquals(str(event.getClassName()))) {
                keyboardWindow = event.getWindowId();
                keyboardOpensAt = t;
                keylessField = 0;
            } else if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED && event.getWindowId() == keyboardWindow) {
                int changes = event.getWindowChanges();
                if ((changes & AccessibilityEvent.WINDOWS_CHANGE_ADDED) != 0) keyboardOpensAt = 0;
                if ((changes & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0) keyboardGoneAt = t;
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED && (event.getWindowChanges() & (AccessibilityEvent.WINDOWS_CHANGE_ADDED
                    | AccessibilityEvent.WINDOWS_CHANGE_REMOVED | AccessibilityEvent.WINDOWS_CHANGE_BOUNDS)) != 0) {
                seenApps.changed(event.getWindowId(), t);
            }
            // Between two calls an app can come and go without any look at it, so its window's own event names it.
            // One on another display is never on the list, and would count as closing at the next look.
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.getWindowId() >= 0 && !(Build.VERSION.SDK_INT >= 34 && event.getDisplayId() > Display.DEFAULT_DISPLAY)
                    && isGuarded(str(event.getPackageName()))) {
                windowApps.putIfAbsent(event.getWindowId(), str(event.getPackageName()));
            } else if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED && (event.getWindowChanges() & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0) {
                leftList(event.getWindowId());
            }
            if ((type == AccessibilityEvent.TYPE_VIEW_CLICKED || type == AccessibilityEvent.TYPE_VIEW_FOCUSED)
                    && "android.widget.EditText".contentEquals(str(event.getClassName()))) {
                fieldTouchedAt = t;
            }
        }
        // Android tells of a new notification here even without notification access.
        if (blackScreen != null && type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                && event.getParcelableData() instanceof Notification) {
            uncoverFor((Notification) event.getParcelableData());
        }
        RecentToasts.onEvent(this, event);
        ToastLog.onEvent(this, event);
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            String pkg = event.getPackageName() == null ? null : event.getPackageName().toString();
            // The activities that open the lock screen or two apps are gone in a moment; they are not an app anybody is in.
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != null
                    && !LockScreenActivity.class.getName().equals(str(event.getClassName()))
                    && !SplitActivity.class.getName().equals(str(event.getClassName()))) {
                lastPackage = pkg;
            }
            // An app can appear and disappear between RPCs, even without a screen hold.
            boolean look = isAnythingUp();
            if (images.size() > 0 && Prefs.sensitiveGuardEnabled(this)) {
                if (Prefs.sensitiveApps(this).covers(pkg)) {
                    clearScreenshots();
                } else if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED || pkg == null) {
                    look = true;
                }
            }
            if (!look) followProtected(event.getWindowId());
            // A protected secondary window can appear without changing the foreground package.
            if (look && glance.look()) endedByProtected();
            else if (blackScreen != null && isScreenOn() && !canCover()) dismissBlackScreen(blackScreen); // else when the display is off
            screenHold.checkWindow(pkg, true);
        }
    }

    /**
     * Under the lock screen and the shade Android lists no app, and the last one that was seen counts as the one in front.
     * While no agent is at work nobody looks, so this follows a protected app that was seen last: the user can leave it,
     * and come back. It counts as left only once other apps are listed and none of them can be a protected one.
     *
     * @param window the one that an event tells of
     */
    private void followProtected(int window) {
        String was = lastAppPackage;
        // An app over the lock screen, such as a call, says nothing about the one below.
        boolean follows = isGuarded(was) || leftProtected && isGuarded(nameOf(window));
        if (!follows && underQuestion.isEmpty() || LockScreen.isShowing(this)) return;
        // As the shade comes down, Android goes on listing the app that had the focus for a moment, and not the one beside it.
        long half = halfScreenArea();
        for (AccessibilityWindowInfo w : listedWindows()) {
            Rect b = boundsOf(w);
            if (w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM && (long) b.width() * b.height() > half) return;
        }
        Set<Integer> silent = new HashSet<>();
        String there = protectedByNow(silent);
        // One that was only beside the app in front left the list. That look said whether a question took it, before a later one comes.
        if (!follows) return;
        if (there != null) lastAppPackage = there; // also beside another one that has the focus
        // A question of Android's, such as the one for an app to share with, lies over the app and takes it off the list.
        else if ((!silent.isEmpty() || SYSTEM_QUESTIONS.contains(lastAppPackage)) && isGuarded(was)) lastAppPackage = was;
        leftProtected = !isGuarded(lastAppPackage);
    }

    private boolean isAnythingUp() {
        AgentOverlay ov = overlay;
        return ov != null && ov.isShown() || blackScreen != null || screenHold.isHeld();
    }

    /** Whether there is anything that a protected app ends when it comes up. */
    boolean isGlanceNeeded() {
        return isAnythingUp() || images.size() > 0;
    }

    /** No agent sees or touches what is there now, so none is shown to be at work in it. */
    void endedByProtected() {
        screenHold.cancel();
        hideOverlay();
    }

    /** The same for an app that does not say its name, but that is no reason to end the owner's black screen. */
    void endedByUnknown() {
        screenHold.cancel();
        hideIndicator();
    }

    /**
     * Whether a window reports only that it got or lost the focus and its place on top. Every touch in the
     * app beside it does that, and moves nothing in it.
     */
    private static boolean isFocusMove(int type, AccessibilityEvent event) {
        if (type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return false;
        int changes = event.getWindowChanges();
        return changes != 0 && (changes & ~(AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED
                | AccessibilityEvent.WINDOWS_CHANGE_ACCESSIBILITY_FOCUSED | AccessibilityEvent.WINDOWS_CHANGE_LAYER)) == 0;
    }

    private static boolean isStructuralContentChange(int type, AccessibilityEvent event) {
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || Build.VERSION.SDK_INT < 28) return false;
        int changes = event.getContentChangeTypes();
        return (changes & (AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED
                | AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED)) != 0;
    }

    @Override
    public void onInterrupt() {
        dismissBlackScreen(blackScreen);
        screenHold.cancel();
        LegacyScreenCapture.release(this);
        volumePause.reset();
    }

    private void disconnected(Diagnostics.Event event) {
        dismissBlackScreen(blackScreen);
        Diagnostics.record(this, event);
        // Android can destroy an old one after it connected the next.
        if (instance == this) instance = null;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        disconnected(Diagnostics.Event.ACCESS_UNBOUND);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        disconnected(Diagnostics.Event.ACCESS_DESTROYED);
        getSystemService(DisplayManager.class).unregisterDisplayListener(turned);
        currentEditor = null;
        clearScreenshots();
        screenHold.cancel();
        LegacyScreenCapture.release(this);
        volumePause.reset();
        super.onDestroy();
        if (overlay != null) {
            overlay.destroy();
            overlay = null;
        }
    }

    // ---------------------------------------------------------------- overlay

    /** Returns the id to end it with, or 0 while the indicator is off. */
    public int overlayActionStart(String callerName, String action, String callerId) {
        AgentOverlay ov = overlay;
        return ov != null && (blackScreen != null || Prefs.showOverlayEnabled(this)) ? ov.onActionStart(callerName, action, callerId) : 0;
    }

    public void overlayActionEnd(int id, String callerId, long leaseTtlMs) {
        AgentOverlay ov = overlay;
        if (ov != null && id != 0) {
            ov.onActionEnd(id, callerId, leaseTtlMs);
        }
    }

    /** Nobody works here any more, or on something the owner has to see: this ends a black screen too. */
    public void hideOverlay() {
        dismissBlackScreen(blackScreen);
        hideIndicator();
    }

    void hideIndicator() {
        AgentOverlay ov = overlay;
        if (ov != null) ov.hideNow();
    }

    /** The client gave the screen up: the indicator fades, unless another one uses the phone. */
    void overlayRelease(String callerId) {
        AgentOverlay ov = overlay;
        if (ov != null) ov.onRelease(callerId);
    }

    static void releaseScreenHold() {
        PhoneAccessibilityService ax = instance;
        if (ax != null) ax.screenHold.cancel();
    }

    public static void hideOverlayNow() {
        PhoneAccessibilityService ax = instance;
        if (ax != null) ax.hideOverlay();
    }

    /** Forgets what the screen showed. */
    static void clearScreenshotsNow() {
        ToastLog.clear();
        PhoneAccessibilityService ax = instance;
        if (ax == null) return;
        ax.clearScreenshots();
        ax.unwaited.clear();
        ax.submits.clear();
    }

    /** The same for one client, whose access ended: the others go on with theirs. */
    static void forgetClient(String client) {
        ToastLog.clearClient(client);
        PhoneAccessibilityService ax = instance;
        if (ax == null) return;
        ax.overlayRelease(client);
        synchronized (ax.lastScreenshots) {
            ax.lastScreenshots.remove(client);
        }
        ax.images.clearClient(client);
        ax.unwaited.remove(client);
        ax.submits.remove(client);
    }

    /** The indicator no longer stands for this client, whose access was revoked, even while a call of it runs. */
    static void overlayRevoked(String client) {
        PhoneAccessibilityService ax = instance;
        AgentOverlay ov = ax == null ? null : ax.overlay;
        if (ov != null) ov.onRevoke(client);
    }

    /**
     * Glides the agent cursor to a point and optionally waits for it to arrive,
     * so the input that follows lands as the pointer does. Adds at most
     * AgentOverlay.GLIDE_CAP_MS and nothing at all while the control indicator
     * is off, not showing, or when waitForArrival is false. Called on the RPC
     * thread with inputLock held; the wait is a bounded sleep that takes no
     * other lock.
     *
     * Always re-runs pause and sensitive-screen checks right before the input
     * goes out, even when the cursor did not block (e.g. fast/none settle or
     * selector lookup time).
     */
    private void aimCursor(int x, int y, boolean waitForArrival) throws BridgeException {
        AgentOverlay ov = overlay;
        if (ov != null && Prefs.showOverlayEnabled(this)) {
            if (waitForArrival) {
                ov.glideTo(x, y);
            } else {
                ov.moveTo(x, y);
            }
        }
        recheckScreen();
    }

    /** aimCursor for a whole node: its centre, or wherever in it the cursor already rests. */
    private void aimCursorAt(AccessibilityNodeInfo node, boolean keepIfInside, boolean waitForArrival)
            throws BridgeException {
        AgentOverlay ov = overlay;
        if (ov != null && node != null && Prefs.showOverlayEnabled(this)) {
            Rect r = visibleBounds(node);
            if (r != null) {
                if (waitForArrival) {
                    if (keepIfInside) ov.glideInto(r);
                    else ov.glideTo(r.centerX(), r.centerY());
                } else if (keepIfInside) {
                    ov.moveInto(r);
                } else {
                    ov.moveTo(r.centerX(), r.centerY());
                }
            }
        }
        recheckScreen();
    }

    private static boolean waitCursor(SettleMode mode) {
        return mode == SettleMode.NORMAL;
    }

    private void recheckScreen() throws BridgeException {
        if (Prefs.isPaused(this)) {
            clearScreenshots();
            throw BridgeException.guarded("paused", "DroidPod is paused on the phone.");
        }
        guardScreen(true);
    }

    /** The part of a node that is on screen, or null when there is too little to point at. */
    private Rect visibleBounds(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        int[] size = screenSize();
        if (!r.intersect(0, 0, size[0], size[1]) || r.width() < 4 || r.height() < 4 || !Visibility.clip(node, r)) return null;
        return r;
    }

    /** The cursor presses at a point for as long as the real contact lasts. */
    private void cursorPress(int x, int y, long holdMs) {
        AgentOverlay ov = overlay;
        if (ov != null && Prefs.showOverlayEnabled(this)) ov.press(x, y, holdMs);
    }

    /** A click or long click delivered as a node action: press at the node's centre. */
    private void cursorPressNode(AccessibilityNodeInfo node, boolean longClick) {
        AgentOverlay ov = overlay;
        if (ov == null || node == null || !Prefs.showOverlayEnabled(this)) return;
        Rect r = visibleBounds(node);
        if (r != null) ov.press(r.centerX(), r.centerY(), longClick ? AgentOverlay.NODE_LONG_HOLD_MS : TAP_MS);
    }

    private void cursorDrag(int x1, int y1, int x2, int y2, long durationMs) {
        AgentOverlay ov = overlay;
        if (ov != null && Prefs.showOverlayEnabled(this)) ov.drag(x1, y1, x2, y2, durationMs);
    }

    /** A scroll delivered as a node action has no finger path; the cursor nudges the way it went. */
    private void cursorNudgeNode(AccessibilityNodeInfo node, String dir) {
        AgentOverlay ov = overlay;
        if (ov == null || node == null || !Prefs.showOverlayEnabled(this)) return;
        Rect r;
        try {
            r = visibleBounds(node);
        } catch (Ask.AppSlow e) {
            return; // The scroll is out, and counts.
        }
        if (r == null) return;
        int dx = "left".equals(dir) ? -1 : "right".equals(dir) ? 1 : 0;
        int dy = "up".equals(dir) ? -1 : "down".equals(dir) ? 1 : 0;
        ov.nudge(r.centerX(), r.centerY(), dx, dy);
    }

    // ---------------------------------------------------------------- small helpers

    private static long now() {
        return SystemClock.uptimeMillis();
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static Set<String> keys(String... names) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(names)));
    }

    private static final Set<String> SELECTOR_BASE_KEYS = keys(
            "text", "desc", "hint", "text_regex", "res_id", "class", "editable", "clickable");
    private static final Set<String> SELECTOR_KEYS = keys(
            "text", "desc", "hint", "text_regex", "res_id", "class", "editable", "clickable", "within", "index");
    private static final Set<String> TYPE_SELECTOR_HINT_KEYS = keys(
            "desc", "hint", "text_regex", "res_id", "class", "editable", "clickable", "within", "index");
    private static final Set<String> GET_TREE_KEYS = keys("format", "only_interactive", "max_nodes", "settle", "window");
    private static final Set<String> FIND_KEYS = keys(
            "text", "desc", "hint", "text_regex", "res_id", "class", "editable", "clickable", "within", "index", "max", "max_chars", "offset", "settle", "window");
    private static final Set<String> CLICK_KEYS = keys(
            "node_id", "target", "text", "desc", "hint", "text_regex", "res_id", "class", "editable", "clickable", "within", "index",
            "x", "y", "coord_space", "screenshot_id", "long_click", "double_click",
            "return_screenshot", "return_tree", "settle", "window");
    private static final Set<String> DRAG_KEYS = keys(
            "from_node_id", "from", "x1", "y1", "to_node_id", "to", "x2", "y2", "via",
            "coord_space", "screenshot_id", "hold_ms", "duration_ms",
            "return_screenshot", "return_tree", "settle", "window");
    private static final Set<String> PINCH_KEYS = keys(
            "scale", "node_id", "center_x", "center_y", "coord_space", "screenshot_id",
            "duration_ms", "return_screenshot", "return_tree", "settle", "window");
    private static final Set<String> KEY_KEYS = keys("key", "text", "index", "repeat", "return_tree", "settle", "window");
    private static final Set<String> TYPE_KEYS = keys(
            "text", "replace", "node_id", "target", "append", "at_cursor", "ime_fallback", "submit", "return_tree", "settle",
            "window");
    private static final Set<String> SCROLL_KEYS = keys(
            "direction", "node_id", "until_text", "exact", "max_scrolls",
            "x1", "y1", "x2", "y2", "duration_ms", "coord_space", "screenshot_id", "return_tree", "settle",
            "window");
    private static final Set<String> WAIT_KEYS = keys(
            "text", "text_gone", "exact", "package", "desc", "hint", "text_regex", "res_id", "class",
            "editable", "clickable", "within", "timeout_ms", "waited_ms", "return_tree", "settle", "window", "gone");
    private static final Set<String> READ_LIST_KEYS = keys(
            "direction", "max_scrolls", "max_items", "within", "item_res_id",
            "stop_on_text", "exact", "stop_regex", "group_selector", "return_tree", "settle", "window");
    private static final Set<String> GLOBAL_ACTION_KEYS = keys("action", "return_tree", "settle", "window");
    private static final Set<String> GET_PIXELS_KEYS = keys(
            "window", "coord_space", "points", "region", "step", "max_samples", "unique");
    private static final Set<String> OCR_KEYS = keys("window", "coord_space", "region");

    static boolean hasValue(JSONObject p, String key) {
        return p != null && p.has(key) && !p.isNull(key);
    }

    // The public contract is enforced in Go before the lease or RPC. Check
    // the sealed request again before optString/optBoolean can coerce a value.
    private static void validateOption(JSONObject p, String key, boolean input, String context)
            throws BridgeException {
        Object v = p.opt(key);
        boolean valid;
        switch (key) {
            case "grid": case "only_interactive": case "editable": case "clickable":
            case "long_click": case "double_click": case "return_tree": case "return_screenshot":
            case "append": case "at_cursor": case "ime_fallback": case "submit": case "exact": case "allow_deep_link": case "start_page":
            case "only_replyable": case "allow_duplicate": case "gone": case "unique": case "display_in_use":
                strictBool(p, key, input);
                return;
            case "node_id": case "from_node_id": case "to_node_id":
            case "width": case "height":
                valid = strictInt(p, key, input) > 0;
                break;
            case "index": case "x": case "y": case "x1": case "y1": case "x2": case "y2":
            case "center_x": case "center_y": case "offset":
                valid = strictInt(p, key, input) >= 0;
                break;
            case "max_nodes": case "max": case "limit": case "max_scrolls": case "max_items": case "max_chars":
            case "duration_ms": case "hold_ms": case "repeat": case "timeout_ms": case "waited_ms":
            case "max_width": case "quality": case "grid_step": case "step": case "max_samples":
                strictInt(p, key, input);
                return;
            case "scale": case "zoom":
                valid = v instanceof Number;
                break;
            case "crop": case "region":
                valid = v instanceof JSONObject;
                break;
            case "points": case "via":
                valid = v instanceof JSONArray;
                break;
            case "window":
                // An id, a slot or package name, or {id, slot, package}; targetWindow reads it.
                valid = v instanceof JSONObject || v instanceof Number
                        || (v instanceof String && !Selector.blank((String) v));
                break;
            case "target": case "from": case "to": case "within": case "group_selector":
                valid = v instanceof JSONObject || (v instanceof String && !Selector.blank((String) v));
                break;
            case "text":
                valid = v instanceof String && ("phone_type".equals(context) || "phone_clipboard".equals(context)
                        || !Selector.blank((String) v));
                break;
            case "query": case "package_filter": case "app":
                valid = v instanceof String;
                break;
            case "message": case "text_regex": case "stop_regex": case "replace":
                valid = v instanceof String && !((String) v).isEmpty();
                break;
            case "res_id": case "item_res_id":
                valid = v instanceof String && !Selector.blank(((String) v).trim().replaceFirst("^#", ""));
                break;
            default:
                valid = v instanceof String && !Selector.blank((String) v);
        }
        if (!valid) {
            String msg = "Invalid " + context + "." + key + ".";
            throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
        }
    }

    static void validateOptions(JSONObject p, Set<String> allowed, boolean input, String context,
            Set<String> targetHintKeys) throws BridgeException {
        if (p == null) return;
        List<String> unknown = null;
        boolean hintTarget = false;
        java.util.Iterator<String> it = p.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (RpcDispatcher.PARAM_CALLER_ID.equals(k) || RpcDispatcher.PARAM_COORDS_LAYOUT.equals(k)
                    || RpcDispatcher.PARAM_COORDS_APPS.equals(k) || RpcDispatcher.PARAM_DIRECT.equals(k)) continue;
            if (allowed.contains(k)) {
                validateOption(p, k, input, context);
                continue;
            }
            if (unknown == null) unknown = new ArrayList<>();
            unknown.add(k);
            if (targetHintKeys != null && targetHintKeys.contains(k)) hintTarget = true;
        }
        if (unknown != null) {
            Collections.sort(unknown);
            StringBuilder msg = new StringBuilder("Unknown argument");
            if (unknown.size() > 1) msg.append('s');
            msg.append(" for ").append(context).append(": ");
            for (int i = 0; i < unknown.size(); i++) {
                if (i > 0) msg.append(", ");
                msg.append(unknown.get(i));
            }
            msg.append('.');
            if (hintTarget) msg.append(" Put selector keys inside target: {...}.");
            throw input ? BridgeException.notSent("invalid_args", msg.toString())
                    : BridgeException.failed("invalid_args", msg.toString());
        }
    }

    static Integer strictInt(JSONObject p, String key, boolean input) throws BridgeException {
        if (!p.has(key)) return null;
        Object v = p.opt(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (Double.isFinite(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE && d == Math.rint(d)) {
                return (int) d;
            }
        }
        String msg = key + " must be an integer.";
        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
    }

    static Boolean strictBool(JSONObject p, String key, boolean input) throws BridgeException {
        if (p == null || !p.has(key)) return null;
        Object v = p.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        String msg = key + " must be a boolean.";
        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
    }

    private static String optStr(JSONObject p, String key) {
        if (!p.has(key) || p.isNull(key)) return null;
        String s = p.optString(key, "");
        return s.isEmpty() ? null : s;
    }

    /**
     * A text to look for (wait text, until_text, stop_on_text): null when
     * not given, invalid_args when it shows nothing (only spaces or
     * zero-width characters), since it would then match every text.
     */
    private static String optQuery(JSONObject p, String key, boolean input) throws BridgeException {
        String s = optStr(p, key);
        if (s == null || !Selector.blank(s)) return s;
        String msg = key + " is blank: give a text with at least one visible character.";
        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    enum SettleMode { NORMAL, FAST, NONE }

    static boolean hasExplicitSettle(JSONObject p) {
        return p != null && p.has("settle") && !p.isNull("settle");
    }

    static SettleMode parseSettle(JSONObject p, boolean input) throws BridgeException {
        if (!hasExplicitSettle(p)) return SettleMode.NORMAL;
        Object raw = p.opt("settle");
        if (!(raw instanceof String)) {
            String msg = "settle must be normal, fast or none.";
            throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
        }
        String s = (String) raw;
        switch (s) {
            case "normal":
                return SettleMode.NORMAL;
            case "fast":
                return SettleMode.FAST;
            case "none":
                return SettleMode.NONE;
            default:
                String msg = "settle must be normal, fast or none.";
                throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
        }
    }

    private void refreshCache() {
        refreshedAt = now();
        // Without this the client-side node cache can still answer with the
        // pre-action state right after an input.
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                clearCache();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Window ids and bounds, or null while an active/focused window is still
     * sliding onto the screen: mid-transition it reports bounds partly off
     * screen, and every node under it inherits the offset. The same goes for
     * the watched window. One that is known to rest there counts like any
     * other; where the rest of them are goes to outside, if given. The apps
     * beside the watched window are left out.
     */
    private String windowsSignature(Watch watch, Map<Integer, String> outside) {
        int[] size = screenSize();
        StringBuilder sb = new StringBuilder();
        Rect b = new Rect();
        boolean sliding = false;
        for (AccessibilityWindowInfo w : windowsSafe()) {
            w.getBoundsInScreen(b);
            boolean beside = watch != null && watch.beside.contains(w.getId());
            boolean slides = watch != null && !beside && isSliding(w, b, watch);
            boolean past = slides || b.left < 0 || b.top < 0 || b.right > size[0] || b.bottom > size[1];
            if (!past) restsOutside.remove(w.getId());
            if (beside) continue;
            String at = b.flattenToString();
            if (past && (slides || w.isActive() || w.isFocused() || watch != null && w.getId() == watch.windowId)
                    && !at.equals(restsOutside.get(w.getId()))) {
                if (outside != null) outside.put(w.getId(), at);
                sliding = true;
            }
            sb.append(w.getId()).append(':').append(at).append(';');
        }
        return sliding ? null : sb.toString();
    }

    /**
     * Whether w is still on its way into the half of a split screen that is watched. Android cuts its place off at the edge of
     * that half and tells it anew only every few hundred milliseconds, so it seems to stand still; what it holds is as large as
     * the half, and not where that is.
     */
    private static boolean isSliding(AccessibilityWindowInfo w, Rect b, Watch watch) {
        Rect half = watch.half;
        boolean across = b.width() != half.width();
        if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || b.isEmpty() || !half.contains(b)
                || across == (b.height() != half.height())) return false;
        AccessibilityNodeInfo root = Ask.root(w);
        if (root == null) return false;
        Rect all = new Rect();
        root.getBoundsInScreen(all);
        return Math.abs(across ? all.width() - half.width() : all.height() - half.height()) <= 2;
    }

    /**
     * Window bounds plus a BFS sample of visible node bounds and child counts
     * in the active window, paired with the last structural event timestamp.
     * With apps side by side the active window is the one touched last, by
     * anyone: when it is beside the watched one, that one is sampled instead.
     * Bottom sheets and modal dialogs often keep a full-screen Window while
     * animating an inner container's translationY; sampling the active tree
     * detects those slides even when no accessibility events fire during the
     * property animation. Continuous content-only churn (timers, progress bars,
     * live tickers) leaves the signature unchanged once geometry settles.
     */
    private String layoutSignature(Watch watch, Map<Integer, String> outside) {
        String winSig = windowsSignature(watch, outside);
        if (winSig == null || watch != null && isBetweenWindows(watch)) return null;
        // An app beside it is not even asked: it may be slow to answer, busy with somebody else's work.
        if (watch != null && watch.beside.contains(activeWindowId())) {
            return winSig + sample(rootOf(watch)) + ":s" + lastEvent(true, watch);
        }
        StringBuilder sb = new StringBuilder(winSig);
        AccessibilityNodeInfo root = activeRoot(0);
        if (root != null) {
            if (watch != null && watch.beside.contains(root.getWindowId())) root = null;
            sb.append(sample(root));
        }
        if (watch != null && (root == null || root.getWindowId() != watch.windowId)) {
            // A dialog or the next screen is in front. The window itself can still be there.
            AccessibilityNodeInfo own = rootOf(watch);
            if (own != null && (root == null || root.getWindowId() != own.getWindowId())) sb.append(sample(own));
        }
        sb.append(":s").append(lastEvent(true, watch));
        return sb.toString();
    }

    private static String sample(AccessibilityNodeInfo root) {
        if (root == null) return "";
        Rect b = new Rect();
        int hash = 17;
        int sampled = 1;
        // Nodes that are only passed through (Visibility), counted apart so that they never thin the sample.
        int opened = 0;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        NodeBlocks nodes = new NodeBlocks(root);
        Visibility.Looks looks = Visibility.fewLooks();
        while (!q.isEmpty()) {
            AccessibilityNodeInfo n = q.poll();
            int cc = n.getChildCount();
            if (n == root || n.isVisibleToUser()) {
                n.getBoundsInScreen(b);
                hash = 31 * hash + b.left;
                hash = 31 * hash + b.top;
                hash = 31 * hash + b.right;
                hash = 31 * hash + b.bottom;
                hash = 31 * hash + cc;
            }
            int from = cc > LAYOUT_LOOK_AT ? Visibility.firstInView(n) : 0;
            for (int i = from; i < Math.min(cc, from + LAYOUT_LOOK_AT) && sampled < LAYOUT_SAMPLE_NODES; i++) {
                AccessibilityNodeInfo c = nodes.child(n, i);
                if (c == null) continue;
                if (c.isVisibleToUser()) {
                    sampled++;
                    q.add(c);
                } else if (opened < LAYOUT_SAMPLE_NODES && Visibility.opens(n, i, c, looks)) {
                    opened++;
                    q.add(c);
                }
            }
        }
        return "r:" + root.getWindowId() + ':' + sampled + ':' + hash;
    }

    /**
     * What settling looks at when a call is about one window and other apps
     * share the screen. What moves in those is none of the call's business.
     * Everything else counts, whichever window it comes from: a dialog, a
     * menu, the keyboard or the next screen of the app has an id nobody knew
     * before, and some events name no window at all.
     */
    static final class Watch {
        final int windowId;
        /** Where the window was when the call began. */
        final Rect bounds;
        /** The same, or where it was on its way to then. */
        Rect half;
        /** The windows that were beside it then. */
        final Set<Integer> beside = new HashSet<>();
        /** When its place was first found empty, or 0. */
        long emptySince;

        Watch(int windowId, Rect bounds) {
            this.windowId = windowId;
            this.bounds = half = bounds;
        }
    }

    /**
     * Where windows rest past the edge of the screen, by id: a pop-up can be left there and a split screen can push
     * an app there, for good. Settling waits for such a window once, to its end and in vain, and not at every call.
     */
    private final Map<Integer, String> restsOutside = new ConcurrentHashMap<>();

    /** What was in the same place in the last two looks of a settling that ran to its end rests there. */
    private void noteResting(Map<Integer, String> before, Map<Integer, String> last) {
        last.entrySet().retainAll(before.entrySet());
        if (last.isEmpty()) return;
        Set<Integer> listed = new HashSet<>();
        for (AccessibilityWindowInfo w : windowsSafe()) listed.add(w.getId());
        restsOutside.keySet().retainAll(listed);
        restsOutside.putAll(last);
    }

    /**
     * To be called before the input, whose own new windows are not beside
     * anything. Null when the whole screen is to be watched: no app is beside
     * the window, or it is no app's (what is done in the keyboard or a bar
     * shows in an app). An app that shows two pages of its own side by side
     * has no divider between them, and is watched as one.
     */
    private Watch watch(int windowId) {
        if (windowId < 0) return null;
        List<AccessibilityWindowInfo> ws = windowsSafe();
        AccessibilityWindowInfo own = null;
        for (AccessibilityWindowInfo w : ws) if (w.getId() == windowId) own = w;
        if (own == null || own.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return null;
        Watch watch = new Watch(windowId, boundsOf(own));
        boolean divided = dividers(ws).length > 0;
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || w.getId() == windowId
                    || Rect.intersects(watch.bounds, boundsOf(w))) continue;
            if (divided ? !eq(placeOf(own, ws), placeOf(w, ws)) : !eq(windowPackage(own), windowPackage(w))) {
                watch.beside.add(w.getId());
            }
        }
        if (watch.beside.isEmpty()) return null;
        if (divided) watch.half = halfOf(own, watch, ws);
        return watch;
    }

    /** Where a watched window comes to rest: where it is, or as far as its content goes when it is still on its way, see {@link #isSliding}. */
    private Rect halfOf(AccessibilityWindowInfo own, Watch watch, List<AccessibilityWindowInfo> ws) {
        Rect b = watch.bounds, all = new Rect(), to = new Rect(b);
        AccessibilityNodeInfo root = Ask.root(own);
        if (root == null || b.isEmpty()) return b;
        root.getBoundsInScreen(all);
        int wider = all.width() - b.width(), higher = all.height() - b.height();
        if (wider > 2 && Math.abs(higher) <= 2) {
            if (Math.abs(all.left - b.left) <= 2) to.left -= wider;
            else if (Math.abs(all.right - b.right) <= 2) to.right += wider;
        } else if (higher > 2 && Math.abs(wider) <= 2) {
            if (Math.abs(all.top - b.top) <= 2) to.top -= higher;
            else if (Math.abs(all.bottom - b.bottom) <= 2) to.bottom += higher;
        }
        int[] size = screenSize();
        if (!new Rect(0, 0, size[0], size[1]).contains(to)) return b;
        // The keyboard can push an app out at the edge of the screen for good: there is no room for all of it.
        for (AccessibilityWindowInfo w : ws) if (watch.beside.contains(w.getId()) && Rect.intersects(to, boundsOf(w))) return b;
        return to;
    }

    /** The same for the window p names. One that is not there is for the caller to report. */
    private Watch watch(JSONObject p) {
        try {
            AccessibilityWindowInfo w = targetWindow(p, false);
            return w == null ? null : watch(w.getId());
        } catch (BridgeException e) {
            return null;
        }
    }

    private int activeWindowId() {
        for (AccessibilityWindowInfo w : windowsSafe()) if (w.isActive()) return w.getId();
        return -1;
    }

    /** The content of the watched window or, once that is gone, of the topmost one of an app in its place; or null. */
    private AccessibilityNodeInfo rootOf(Watch watch) {
        AccessibilityNodeInfo own = rootOf(watch.windowId);
        if (own != null) return own;
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || watch.beside.contains(w.getId())) continue;
            Rect b = boundsOf(w);
            if (b.contains(watch.bounds.centerX(), watch.bounds.centerY())
                    || watch.bounds.contains(b.centerX(), b.centerY())) return rootOf(w.getId());
        }
        return null;
    }

    /**
     * Whether the watched window is gone and the next one is not there yet, or still without content. Android
     * also leaves out a window that lies under a menu, small as that may be. A place that stays empty is
     * given up after a while.
     */
    private boolean isBetweenWindows(Watch watch) {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        for (AccessibilityWindowInfo w : ws) if (w.getId() == watch.windowId) return false;
        for (AccessibilityWindowInfo w : ws) {
            // Whatever covers the place without being next, as the shade or an app from beside that grew, ends it too.
            boolean next = w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !watch.beside.contains(w.getId());
            Rect b = boundsOf(w);
            if (w.getType() != AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
                    && (b.contains(watch.bounds.centerX(), watch.bounds.centerY())
                    || next && watch.bounds.contains(b.centerX(), b.centerY()))
                    && !(next && Ask.root(w) == null)) return false;
        }
        if (watch.emptySince == 0) watch.emptySince = now();
        return now() - watch.emptySince < WINDOW_GAP_MS;
    }

    private long lastEvent(boolean structural, Watch watch) {
        if (watch != null) return windowEvents.last(structural, watch.beside);
        return structural ? lastStructuralEventAt : lastUiEventAt;
    }

    /**
     * Waits for the screen to settle after an input (or when a read sees recent
     * activity), unifying event-quiet waiting with structural layout stability
     * so a static screen never pays a second wait and continuous content-only
     * updates (timers, spinners, live feeds) exit once structure stops moving.
     */
    private void settleLayout(long actionAt, int quietMs, int churnSettleMs, int maxMs, boolean checkLayout, Watch watch) {
        long start = now(), waited = Ask.waited();
        int pollMs = quietMs > 0 ? Math.min(LAYOUT_POLL_MS, Math.max(40, quietMs / 2)) : LAYOUT_POLL_MS;
        long minEnd = checkLayout ? start + Math.max(quietMs, pollMs * 2L + 40L) : start;
        long end = Math.max(actionAt + maxMs, minEnd);
        String prevSig = null;
        // The windows past the edge in the last look and in the one before: two agents can be settling at once.
        Map<Integer, String> outside = new HashMap<>(), outsideBefore = outside;
        long prevSampleAt = Long.MIN_VALUE;
        boolean layoutStable = !checkLayout;
        boolean refreshed = false;
        boolean sleptForLayout = false;

        while (true) {
            long t = now();
            long quietFor = t - Math.max(lastEvent(false, watch), actionAt);
            long structuralQuietFor = t - Math.max(lastEvent(true, watch), actionAt);
            boolean allQuiet = quietFor >= quietMs;
            boolean churnSettled = structuralQuietFor >= quietMs && (t - actionAt) >= churnSettleMs;

            boolean readyToSample = checkLayout
                    && (allQuiet || churnSettled || (t - actionAt) >= Math.max(0, quietMs - pollMs));
            if (readyToSample) {
                boolean spaced = prevSampleAt == Long.MIN_VALUE
                        || (t - prevSampleAt) >= pollMs
                        || sleptForLayout;
                if (spaced) {
                    refreshCache();
                    refreshed = true;
                    outsideBefore = outside;
                    outside = new HashMap<>();
                    String sig = layoutSignature(watch, outside);
                    layoutStable = prevSampleAt != Long.MIN_VALUE && sig != null && sig.equals(prevSig);
                    prevSig = sig;
                    prevSampleAt = t;
                    sleptForLayout = false;
                } else if ((allQuiet || churnSettled) && layoutStable) {
                    refreshCache();
                    refreshed = true;
                    outsideBefore = outside;
                    outside = new HashMap<>();
                    String sig = layoutSignature(watch, outside);
                    if (sig == null || !sig.equals(prevSig)) {
                        layoutStable = false;
                        prevSig = sig;
                        prevSampleAt = t;
                    }
                }
            }

            if ((allQuiet || churnSettled) && layoutStable) {
                if (!refreshed) refreshCache();
                Ask.rested(now() - start - (Ask.waited() - waited));
                return;
            }
            if (t >= end) {
                if (prevSig == null) noteResting(outsideBefore, outside);
                if (!refreshed) refreshCache();
                Ask.rested(now() - start - (Ask.waited() - waited));
                return;
            }

            long sleepMs;
            if (allQuiet || churnSettled) {
                long sinceSample = prevSampleAt == Long.MIN_VALUE ? 0 : Math.max(0, t - prevSampleAt);
                sleepMs = Math.max(15, pollMs - sinceSample);
                sleptForLayout = true;
            } else {
                long untilQuiet = quietMs - quietFor;
                long untilChurn = Math.max(quietMs - structuralQuietFor, churnSettleMs - (t - actionAt));
                long nextEventGoal = Math.min(untilQuiet, untilChurn);
                long untilSampleStart = checkLayout && prevSampleAt == Long.MIN_VALUE
                        ? Math.max(0, quietMs - pollMs) - (t - actionAt)
                        : Long.MAX_VALUE;
                long nextGoal = untilSampleStart > 0 ? Math.min(nextEventGoal, untilSampleStart) : nextEventGoal;
                sleepMs = Math.min(45, Math.max(15, nextGoal));
            }
            sleepMs = Math.min(sleepMs, Math.max(1, end - t));
            refreshed = false;
            sleep(sleepMs);
        }
    }

    private void settleForAction(long actionAt, SettleMode mode, boolean checkLayout, Watch watch) {
        if (mode == SettleMode.NONE) {
            if (checkLayout) refreshCache();
            return;
        }
        if (mode == SettleMode.FAST) {
            settleLayout(actionAt, FAST_SETTLE_QUIET_MS, FAST_SETTLE_CHURN_MS, FAST_SETTLE_MAX_MS, checkLayout, watch);
        } else {
            settleLayout(actionAt, SETTLE_QUIET_MS, SETTLE_CHURN_MS, SETTLE_MAX_MS, checkLayout, watch);
        }
    }

    /**
     * Waits for the on-screen keyboard while it opens. An answer from before that shows the page as it was, and a tap on
     * what it shows would press a key.
     *
     * @param until how long to wait for the keyboard to report that it opens, 0 to go by what it has reported
     * @return whether it came during the wait
     */
    private boolean awaitKeyboard(long until) {
        long opens = 0;
        for (boolean waited = false; ; waited = true) {
            opens = Math.max(opens, keyboardOpensAt);
            if (imeBounds(windowsSafe()) != null) {
                keyboardOpensAt = 0;
                return waited;
            }
            if (now() >= (opens == 0 ? until : Math.max(until, opens + KEYBOARD_OPEN_MS))) return false;
            sleep(40);
            refreshCache();
        }
    }

    /** Waits until the apps have the place of a keyboard that has just gone; whether there was one. */
    private boolean awaitPlace() {
        long left = keyboardGoneAt + KEYBOARD_GONE_MS - now();
        if (keyboardGoneAt == 0 || left <= 0 || left > KEYBOARD_GONE_MS) return false;
        sleep(left);
        return true;
    }

    /**
     * {@link #awaitKeyboard} for a field that was touched and may open it, for as long as that can take. It has the focus
     * a moment before it becomes the keyboard's; one that never does opens none. Only Android 13 and later tell.
     */
    private boolean awaitKeyboardOf(long touchedAt, int maxMs) {
        while (!editing() && now() < touchedAt + KEYBOARD_FOLLOW_MS) sleep(40);
        return awaitKeyboard(editing() ? touchedAt + maxMs : 0);
    }

    /**
     * Waits for a web page that is not laid out again yet for the place that a keyboard which came or went leaves it.
     * Until then what it fixes to its lower edge stands where the keyboard is now, or counts as hidden. The page may
     * report nothing when it is done, but it ends where its view does only then.
     *
     * @return whether it waited
     */
    private boolean awaitPageFits(Snapshot before, SettleMode mode) {
        boolean up = imeBounds(windowsSafe()) != null;
        if (!up && (keyboardGoneAt == 0 || now() - keyboardGoneAt > KEYBOARD_OPEN_MS)) return false;
        refreshCache(); // in Android's copies both can still be as they were
        AccessibilityNodeInfo page;
        try {
            page = focusedView(); // the field itself can be what is hidden
        } catch (RuntimeException e) {
            return false;
        }
        if (page == null || !TouchPoint.ofChrome(page)
                || before != null && before.watch != null && before.watch.beside.contains(page.getWindowId())) return false;
        AccessibilityNodeInfo view = Ask.parent(page);
        for (int i = 0; i < 64 && view != null && TouchPoint.ofChrome(view); i++) {
            page = view;
            view = Ask.parent(view);
        }
        if (view == null) return false;
        long from = now(), end = from + Math.min(mode == SettleMode.FAST ? FAST_PAGE_FITS_MS : PAGE_FITS_MS, Ask.left() - TREE_RESERVE_MS);
        Rect p = new Rect(), v = new Rect();
        int loose = up ? view.hashCode() : ~view.hashCode(); // a browser's page can end above its view, and fits beside a keyboard
        for (boolean waited = false; ; waited = true) {
            page.getBoundsInScreen(p);
            view.getBoundsInScreen(v);
            if (up ? p.bottom <= v.bottom + PAGE_ROUNDS_PX : p.bottom >= v.bottom - PAGE_ROUNDS_PX) {
                looseViews.remove(loose);
                return waited;
            }
            if (looseViews.contains(loose)) return waited;
            if (now() >= end) {
                if (end - from >= FAST_PAGE_FITS_MS) looseViews.add(loose); // a call that has no time left has seen nothing
                return waited;
            }
            sleep(40);
            if (!Ask.refresh(page) || !Ask.refresh(view)) return true;
        }
    }

    private boolean editing() {
        ImeEditor e = currentEditor;
        return Build.VERSION.SDK_INT < 33 || e != null && e.field;
    }

    /** Whether a field may open the on-screen keyboard now: it is not there yet, and the phone has no keys of its own. */
    private boolean keyboardMayOpen() {
        Configuration c = getResources().getConfiguration();
        boolean keys = c.keyboard > Configuration.KEYBOARD_NOKEYS && c.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES;
        return !keys && imeBounds(windowsSafe()) == null;
    }

    /**
     * {@link #finishAction} after a click at x, y, which can open the on-screen keyboard: when it went into a field or
     * led to one, the keyboard gets the time to come. No other click waits.
     *
     * @param target the clicked node, or null for coordinates
     */
    private void finishClick(JSONObject out, Snapshot before, long actionAt, JSONObject p, AccessibilityNodeInfo target,
            int x, int y) throws Exception {
        SettleMode mode = parseSettle(p, true);
        boolean settle = wantsSettle(p, mode);
        Ask.result(out);
        if (settle) {
            settleForAction(actionAt, mode, true, before.watch);
            boolean touched = fieldTouchedAt >= before.at;
            if ((touched || Build.VERSION.SDK_INT >= 33 && editing()) && keyboardMayOpen()) {
                int max = mode == SettleMode.FAST ? FAST_KEYBOARD_START_MS : KEYBOARD_START_MS, field = fieldAt(x, y);
                boolean came = field != 0 && field != keylessField ? awaitKeyboardOf(actionAt, max)
                        : awaitKeyboard(fieldOpenedAt < before.at ? 0 : Math.min(actionAt + max, fieldOpenedAt + KEYBOARD_FOLLOW_MS));
                if (came) settleForAction(now(), mode, true, before.watch);
                else if (field != 0) keylessField = field;
            }
        } else if (target != null && target.isEditable()) {
            fieldTouchedAt = actionAt; // its own report can be later than the next tap
        }
        if (settle && mode == SettleMode.NORMAL) {
            boolean picture = Boolean.TRUE.equals(p.opt("return_screenshot")), tree = p.optBoolean("return_tree", true);
            if (picture) {
                sleep(actionAt + GLIDE_MS - now());
                refreshCache();
            } else if (TAPS.contains(out.optString("method")) && !p.optBoolean("long_click") && tree) {
                awaitLateTap(before, actionAt, x, y);
            }
            if (p.optBoolean("long_click") && (tree || picture)) awaitMenu(before, actionAt);
        }
        tellUnchanged(out, before, finishAction(out, before, actionAt, p, settle), p);
        // What the page does comes first.
        if (before.plain != null && (!out.has("hint") || out.getString("hint").startsWith(UNCHANGED))) out.put("hint", before.plain);
        if (mode != SettleMode.NONE && !p.optBoolean("return_tree", true) && !Boolean.TRUE.equals(p.opt("return_screenshot"))) {
            int window = hasWindowParam(p) ? before.windowId : target != null ? target.getWindowId() : -1;
            boolean tap = TAPS.contains(out.optString("method")) && !p.optBoolean("long_click");
            unwaited.put(InputPauseGuard.client(), new Touched(before, window, actionAt, x, y, tap, settle));
        }
    }

    /** What {@link #click} calls a single touch. */
    private static final Set<String> TAPS = new HashSet<>(Arrays.asList("gesture_xy", "gesture_web", "gesture_bounds_fallback"));

    /** Samsung's My Files marks the file first, and opens the menu for it 1.2 s after the long press. */
    private static final int LATE_MENU_MS = 1500;

    /** After a long press that has opened no window: waits a little for one, and for the screen to settle then. */
    private void awaitMenu(Snapshot before, long pressedAt) {
        for (boolean waited = false; ; waited = true) {
            for (AccessibilityWindowInfo w : windowsSafe()) {
                if (w.getId() <= before.newest || w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
                if (waited) settleForAction(now(), SettleMode.NORMAL, true, before.watch);
                return;
            }
            if (now() >= pressedAt + LATE_MENU_MS) break;
            sleep(50);
        }
        refreshCache();
    }

    /** After a tap at x, y that nothing has reported about: waits for the first report, and for the screen to settle then. */
    private void awaitLateTap(Snapshot before, long tappedAt, int x, int y) {
        long end = tappedAt + LATE_TAP_MS;
        if (now() >= end || reported(before, tappedAt, x, y)) return;
        boolean late = false;
        while (!late && now() < end) {
            sleep(Math.min(40, end - now()));
            late = reported(before, tappedAt, x, y);
        }
        if (late) settleForAction(now(), SettleMode.NORMAL, true, before.watch);
        else refreshCache();
    }

    /**
     * Whether anything has reported a change since that tap. The bars of the system and DroidPod's own frame do so for
     * reasons of their own, and so do the apps beside.
     */
    private boolean reported(Snapshot before, long tappedAt, int x, int y) {
        Set<Integer> but = new HashSet<>();
        if (before.watch != null) but.addAll(before.watch.beside);
        for (AccessibilityWindowInfo w : windowsSafe()) {
            int type = w.getType();
            if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    || type == AccessibilityWindowInfo.TYPE_SYSTEM && !windowContains(w, x, y)) but.add(w.getId());
        }
        return windowEvents.last(false, but) >= tappedAt - TAP_MS;
    }

    /** The hash of the field with the focus when x, y is in it, else 0. */
    private int fieldAt(int x, int y) {
        try {
            AccessibilityNodeInfo f = focusedInput();
            Rect b = new Rect();
            if (f != null) f.getBoundsInScreen(b);
            return b.contains(x, y) ? f.hashCode() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** @param window the one that was scrolled, or -1 */
    private void settleScrollStep(int window, long actionAt, SettleMode mode, boolean loop, Watch watch) {
        if (loop || mode != SettleMode.NONE) WebScroll.awaitRead(window);
        if (mode == SettleMode.NONE) {
            if (loop) {
                settleLayout(actionAt, MIN_LOOP_SETTLE_QUIET_MS, MIN_LOOP_SETTLE_CHURN_MS, MIN_LOOP_SETTLE_MAX_MS, false, watch);
            } else {
                refreshCache();
            }
            return;
        }
        if (mode == SettleMode.FAST) {
            settleLayout(actionAt, FAST_SCROLL_SETTLE_QUIET_MS, FAST_SCROLL_SETTLE_CHURN_MS, FAST_SCROLL_SETTLE_MAX_MS, true, watch);
        } else {
            settleLayout(actionAt, SCROLL_SETTLE_QUIET_MS, SCROLL_SETTLE_CHURN_MS, SCROLL_SETTLE_MAX_MS, true, watch);
        }
    }

    /** The phone counts as on before the first frame is on the display, and that one fades in. */
    static final long COMES_ON_MS = 1000;
    /** The display was off when last heard of. */
    private volatile boolean wasOff;
    private volatile long onSince = -COMES_ON_MS;

    static void displayTurned(boolean on) {
        PhoneAccessibilityService ax = instance;
        if (ax == null) return;
        if (on) ax.comesOn();
        else ax.wasOff = true;
    }

    /** How long the display still takes to come on; 0 or less when it is there. Android's report can be later than the call. */
    private long comesOn() {
        if (wasOff) onSince = now();
        wasOff = false;
        return onSince + COMES_ON_MS - now();
    }

    public boolean isScreenOn() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isInteractive();
    }

    public boolean isLocked() {
        return LockScreen.isShowing(this);
    }

    /**
     * Puts away a lock screen that asks for no credential; true when none is
     * left. Where a vendor's system does not let an app show over the lock
     * screen, Android is never asked, so this swipes it up as a person would.
     */
    boolean openLockScreen() throws BridgeException {
        if (LockScreen.dismiss(this)) return true;
        if (!canSwipeLockScreen()) return !LockScreen.isShowing(this);
        int[] size = screenSize();
        swipe(size[0] / 2, size[1] * 4 / 5, size[0] / 2, size[1] / 5, 250, null);
        return LockScreen.waitGone(this, 1000);
    }

    /**
     * Whether a swipe would reach a lock screen that asks for nothing, and
     * nothing else. Android calls the lock screen showing while an incoming
     * call or an alarm covers it, and a swipe could answer that one; only the
     * windows tell. It hides every other app window.
     */
    private boolean canSwipeLockScreen() {
        refreshCache();
        try {
            recheckScreen();
        } catch (BridgeException refused) {
            return false;
        }
        List<AccessibilityWindowInfo> ws = windowsSafe();
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) return false;
        }
        return !ws.isEmpty() && LockScreen.isShowing(this) && !LockScreen.needsCredential(this);
    }

    private int displayRotation() {
        try {
            DisplayManager dmgr = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            Display d = dmgr == null ? null : dmgr.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) return d.getRotation();
        } catch (Exception ignored) {
        }
        return Surface.ROTATION_0;
    }

    private String layout() {
        return ScreenLayout.of(screenSize(), displayRotation());
    }

    /**
     * Before anything is read for a client: lets a turn of the phone end, and notes the layout for the answer.
     *
     * @return whether it waited: windows found before are not where they were
     */
    boolean beforeRead() {
        String layout = layout();
        long end = now() + 2 * ScreenLayout.TURN_MS;
        long left;
        boolean waited = false;
        while ((left = turns.turning(layout, now())) > 0 && now() < end && !Thread.currentThread().isInterrupted()) {
            sleep(left);
            waited = true;
            refreshCache();
            layout = layout();
        }
        ScreenLayout.reads(left == 0 ? layout : null, imeBounds(windowsSafe()) != null);
        return waited;
    }

    /**
     * Refuses plain coordinates that the caller has from a screen of another size or rotation than now: the same
     * pixel can be another app's. The parameter is there only for such coordinates, and not for a caller that has seen
     * no screen yet.
     */
    private static void requireSeen(JSONObject p, String now, boolean input) throws BridgeException {
        String seen = p.optString(RpcDispatcher.PARAM_COORDS_LAYOUT, "");
        if (seen.isEmpty() || ScreenLayout.fits(seen, now)) return;
        throw staleCoordinates("The phone was folded or turned since the last screen you were given; these coordinates may belong to something else.", input);
    }

    private static BridgeException staleCoordinates(String msg, boolean input) {
        return (input ? BridgeException.notSent("stale_screenshot", msg) : BridgeException.failed("stale_screenshot", msg))
                .put("hint", "Work them out again from the screen as it is now. A script has to call read() or status() first.")
                .withScreen();
    }

    /**
     * The same for one point of them, once it is known where on the screen it is: the size and rotation can be as before
     * and another app lies there. A keyboard, bar or panel at that place is for the other checks.
     */
    private void requireSameApp(JSONObject p, int x, int y, boolean input) throws BridgeException {
        String seen = p.optString(RpcDispatcher.PARAM_COORDS_APPS, "");
        if (seen.isEmpty()) return;
        List<AccessibilityWindowInfo> ws = windowsSafe();
        for (AccessibilityWindowInfo w : ws) { // topmost first, as in rejectIfCovered
            if (!windowContains(w, x, y) || isAccessoryBarWindow(w)) continue;
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return;
            break;
        }
        JSONObject crop = p.optJSONObject("crop");
        WindowQuery q = "window".equals((crop == null ? p : crop).optString("coord_space")) ? parseWindow(p, input) : null;
        int named = q == null || q.slot != null ? -1 : resolveWindow(q, input).getId();
        String change = seenApps.change(seen, appWindows(ws), x, y, named, p.optString(RpcDispatcher.PARAM_CALLER_ID, ""), now());
        if (change != null) throw staleCoordinates(change + ", unlike in the last screen you were given.", input);
    }

    private void requireSameApp(JSONObject p, Rect region) throws BridgeException {
        requireSameApp(p, region.centerX(), region.centerY(), false);
    }

    private List<AppWindows.Win> appWindows(List<AccessibilityWindowInfo> ws) {
        List<AppWindows.Win> out = new ArrayList<>();
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            out.add(appWindow(w.getId(), windowPackage(w), boundsOf(w)));
        }
        return out;
    }

    private static AppWindows.Win appWindow(int id, String pkg, Rect b) {
        return new AppWindows.Win(id, pkg, b.left, b.top, b.right, b.bottom);
    }

    String appsNow() {
        return AppWindows.list(appWindows(windowsSafe()));
    }

    /** The same once the call is over, whose answer waits for no app: a window that does not say its name has none. */
    String appsAfter() {
        Ask.begin(now());
        try {
            hurry();
            return appsNow();
        } finally {
            Ask.end();
        }
    }

    /** @param window the one the input is kept to, or null */
    AppWindows.Input inputBegins(String client, Snapshot window) {
        return seenApps.begins(client, window == null ? null : appWindow(window.windowId, "", window.bounds), now());
    }

    void inputEnds(AppWindows.Input input, JSONObject result) {
        seenApps.ends(input, result == null || !BridgeException.NOT_SENT.equals(result.optString("outcome")), now());
    }

    private Screenshot.ScreenContext screenContext() {
        int[] size = screenSize();
        Snapshot snap = snapshot();
        return new Screenshot.ScreenContext(size[0], size[1], displayRotation(), snap.fgPkg, snap.windowId,
                windowBounds(snap.windowId));
    }

    /** The geometry a screenshot of p belongs to: the named window's, or the active one's. */
    private Screenshot.ScreenContext screenContextFor(AccessibilityWindowInfo target) {
        int[] size = screenSize();
        if (target != null) {
            return new Screenshot.ScreenContext(size[0], size[1], displayRotation(),
                    windowPackage(target), target.getId(), windowBounds(target.getId()));
        }
        return screenContext();
    }

    /** The root to read or scan for p: the named window's, else the active root. */
    private AccessibilityNodeInfo currentRoot(JSONObject p, boolean input) throws BridgeException {
        AccessibilityWindowInfo target = targetWindow(p, input);
        return target != null ? windowRoot(target) : getActiveRoot();
    }

    private int[] screenSize() {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            DisplayManager dmgr = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            Display d = dmgr == null ? null : dmgr.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) {
                d.getRealMetrics(dm);
                if (dm.widthPixels > 0 && dm.heightPixels > 0) return new int[] {dm.widthPixels, dm.heightPixels};
            }
        } catch (Exception ignored) {
        }
        dm = getResources().getDisplayMetrics();
        return new int[] {dm.widthPixels, dm.heightPixels};
    }

    /**
     * Rejects UI input that cannot land: screen off, or the keyguard is up.
     * A keyguard that asks for no credential can still be swiped away, so
     * coordinate swipes pass allowInsecureKeyguard.
     */
    void guardInput(boolean allowInsecureKeyguard) throws BridgeException {
        if (!isScreenOn()) {
            throw BridgeException.notSent("screen_off", "The screen is off.");
        }
        if (LockScreen.isShowing(this)) {
            if (allowInsecureKeyguard && !LockScreen.needsCredential(this)) return;
            throw LockScreen.refusal(this);
        }
    }

    // ---------------------------------------------------------------- windows

    private boolean isOwnOverlay(AccessibilityWindowInfo w) {
        if (w.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return false;
        if (AgentOverlay.WINDOW_TITLE.equals(str(w.getTitle()))) return true;
        return BridgeService.PACKAGE.equals(windowPackage(w));
    }

    /** All of them, also DroidPod's own overlays, without a question to an app. */
    private List<AccessibilityWindowInfo> listedWindows() {
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            return ws == null ? Collections.emptyList() : ws;
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
    }

    /** The highest window id seen so far, also of windows that are hidden or gone by now. */
    private volatile int newestSeen = -1;

    private List<AccessibilityWindowInfo> windowsSafe() {
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return Collections.emptyList();
            List<AccessibilityWindowInfo> filtered = new ArrayList<>(ws.size());
            Set<Integer> listed = new HashSet<>();
            for (AccessibilityWindowInfo w : ws) {
                listed.add(w.getId());
                newestSeen = Math.max(newestSeen, w.getId());
                String app = leftApps.get(w.getId());
                if (app != null) windowApps.putIfAbsent(w.getId(), app); // it is back
            }
            for (AccessibilityWindowInfo w : ws) if (!isOwnOverlay(w)) filtered.add(w);
            for (Integer known : windowApps.keySet()) if (!listed.contains(known)) leftList(known);
            return filtered;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /** What is still drawn although it left the list. */
    private final ClosingPages closing = new ClosingPages();
    /** The window of the browser that was at DroidPod's address, or -1. */
    private volatile int ownPageWindow = -1;

    /** A look or an event finds that a window is gone: from now on it closes, and nothing is asked of it any more. */
    private void leftList(int window) {
        String app = windowApps.get(window);
        if (app == null) return;
        leftApps.put(window, app); // before it goes here, so that nobody finds no name in between
        if (!windowApps.remove(window, app)) return; // told by another thread
        if (isGuarded(app)) underQuestion.add(app);
        boolean own = window == ownPageWindow;
        if (own) ownPageWindow = -1;
        if (own || isGuarded(app)) closing.closes(own ? null : app);
    }

    private boolean isGuarded(String app) {
        return Prefs.sensitiveGuardEnabled(this) && Prefs.sensitiveApps(this).covers(app);
    }

    /** How often {@link #getActiveRoot} looks again for the content of the window in front, and how far apart. */
    private static final int ROOT_LOOKS = 8, ROOT_LOOK_MS = 40;
    /** That was in vain the last time, so the state lasts and is not waited for again. */
    private volatile boolean rootless;

    /**
     * The content of the window in front. While a dialog closes or an app opens, that window shows nothing
     * for a moment, or no window is listed at all. That is no reason to take the taskbar for the screen: then
     * this looks again, and gives null when an app window is there and still shows nothing.
     */
    private AccessibilityNodeInfo getActiveRoot() {
        return activeRoot(ROOT_LOOKS);
    }

    /** @param looks how often to look again: not at all in a loop, or for a snapshot, which is of one moment */
    private AccessibilityNodeInfo activeRoot(int looks) {
        long end = now() + looks * ROOT_LOOK_MS;
        for (int look = 0; ; look++) {
            AccessibilityNodeInfo root = Ask.active(this);
            if (root != null && isCurtain(root.getWindowId())) root = null; // the owner touched the black screen
            List<AccessibilityWindowInfo> ws = root != null ? null : windowsSafe();
            if (root == null) root = frontRoot(ws);
            if (root != null) {
                rootless = false;
                return root;
            }
            boolean app = false;
            for (AccessibilityWindowInfo w : ws) app |= w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION;
            AccessibilityNodeInfo bar = systemRoot(ws);
            boolean last = look >= looks || now() > end;
            if (last && looks > 0) rootless = true;
            if (last || rootless || !isScreenOn()) return app ? null : bar;
            sleep(ROOT_LOOK_MS);
            refreshCache();
        }
    }

    private static AccessibilityNodeInfo frontRoot(List<AccessibilityWindowInfo> windows) {
        // 1. Focused window (covers dialogs/popups)
        for (AccessibilityWindowInfo w : windows) {
            if (w.isFocused()) {
                AccessibilityNodeInfo r = Ask.root(w);
                if (r != null) return r;
            }
        }
        // 2. Application windows
        for (AccessibilityWindowInfo w : windows) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                AccessibilityNodeInfo r = Ask.root(w);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** System and overlay windows, for a screen without any app. */
    private static AccessibilityNodeInfo systemRoot(List<AccessibilityWindowInfo> windows) {
        for (AccessibilityWindowInfo w : windows) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM
                    || w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                AccessibilityNodeInfo r = Ask.root(w);
                if (r != null) return r;
            }
        }
        return null;
    }

    /**
     * The app of each window that is listed, by its id. A window keeps its app and Android gives its id to no
     * other, while asking waits for the main thread of that app. Only names are kept, never that there was none.
     */
    private final Map<Integer, String> windowApps = new ConcurrentHashMap<>();
    /**
     * The same for those that left the list, of which one can come back. Android's question whether to close an app that
     * hangs takes every app off the list while it stands, and afterwards that app could not say its name.
     */
    private final Map<Integer, String> leftApps = Collections.synchronizedMap(new LinkedHashMap<Integer, String>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, String> eldest) {
            return size() > LEFT_APPS;
        }
    });
    /**
     * The protected apps whose windows left the list since the guard last saw an app on it without a question of Android's.
     * Such a question, as whether to close an app that hangs or which app to share with, takes every app below it off the
     * list, and they are drawn under it as before.
     */
    private final Set<String> underQuestion = ConcurrentHashMap.newKeySet();
    private volatile boolean questionSeen;
    /** DroidPod opened an app since then. A prompt for a permission is that app's, which covers what was there before. */
    private volatile boolean opened;

    /** Whether Android asks something in a window of its own, as that an app isn't responding. */
    private boolean asks(List<AccessibilityWindowInfo> ws) {
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM && !str(w.getTitle()).trim().isEmpty() && "android".equals(windowPackage(w))) return true;
        }
        return false;
    }

    /** As many are remembered, those that were asked for last. */
    static final int LEFT_APPS = 64;

    /** The app of a window as far as it is known without asking, or null. */
    private String nameOf(int window) {
        String app = windowApps.get(window);
        return app != null ? app : leftApps.get(window);
    }

    /**
     * The app w belongs to, or null while that is not known: a new window shows nothing yet. One that is closing
     * or busy keeps its name; whether it shows anything is for {@link #hasContent} to say.
     */
    private String windowPackage(AccessibilityWindowInfo w) {
        String known = nameOf(w.getId());
        if (known != null) return known;
        try {
            AccessibilityNodeInfo r = Ask.root(w);
            if (r != null && r.getPackageName() != null) {
                String pkg = r.getPackageName().toString();
                if (!pkg.isEmpty() && w.getId() >= 0) windowApps.put(w.getId(), pkg);
                return pkg;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** The names that are asked for on other threads right now, by window. */
    private final Map<Integer, Answer<String>> naming = new ConcurrentHashMap<>();

    /**
     * For a call that must not wait for an app that hangs: from here on it asks each app only briefly (see
     * {@link Ask#hurry}). The names that are not known are asked for at once, so that one such app does not take the
     * time of the others. A name that comes too late is there for the next call.
     */
    void hurry() {
        Ask.hurry(Collections.emptySet());
        naming.values().removeIf(Answer::isThere);
        Map<Integer, Answer<String>> asked = new HashMap<>();
        long end = now() + Ask.HURRY_MS;
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (nameOf(w.getId()) != null) continue;
            // There can be more windows than threads. Those of apps that answer are free again at once.
            asked.put(w.getId(), naming.computeIfAbsent(w.getId(),
                    id -> Answer.to(() -> windowPackage(w), Math.max(0, end - now()))));
        }
        Set<Integer> silent = new HashSet<>();
        asked.forEach((id, name) -> {
            if (name == null || !name.await(Math.max(0, end - now()))) silent.add(id);
        });
        Ask.hurry(silent);
    }

    /**
     * {@link #sensitiveOnScreen} for the main thread, see {@link Glance}. The names that are not known are asked for on
     * other threads, one question at a time for each window.
     *
     * @param silent gets the windows whose app has not said its name by now
     */
    String protectedByNow(Set<Integer> silent) {
        if (!Prefs.sensitiveGuardEnabled(this)) return null;
        naming.values().removeIf(Answer::isThere);
        Map<Integer, Answer<String>> asked = new HashMap<>();
        for (AccessibilityWindowInfo w : listedWindows()) {
            if (nameOf(w.getId()) != null || AgentOverlay.WINDOW_TITLE.equals(str(w.getTitle()))) continue;
            asked.put(w.getId(), naming.computeIfAbsent(w.getId(), id -> Answer.to(() -> windowPackage(w))));
        }
        asked.forEach((id, name) -> {
            if (name == null || !name.await(Math.max(0, name.since + Glance.WAIT_MS - now()))) silent.add(id);
        });
        AtomicReference<String> found = new AtomicReference<>();
        Ask.on(Ask.brief(silent), () -> {
            List<AccessibilityWindowInfo> ws = windowsSafe();
            String app = sensitiveOnScreen(ws);
            if (app != null && !isGuessed(ws, app)) found.set(app);
            silent.addAll(Ask.passed());
        });
        return found.get();
    }

    /**
     * {@link #guardScreen} for an activity of DroidPod that is in front, on the main thread.
     *
     * @return false while an app beside it has not said its name
     */
    boolean guardBeside(View own) throws BridgeException {
        // It would answer on this very thread.
        AccessibilityNodeInfo node = own.createAccessibilityNodeInfo();
        if (node != null && node.getWindowId() >= 0) windowApps.put(node.getWindowId(), BridgeService.PACKAGE);
        if (LegacyScreenCapture.consentPending()) guardScreen(false);
        Set<Integer> silent = new HashSet<>();
        String app = protectedByNow(silent);
        if (app != null) throw BridgeException.blockedApp(app);
        return silent.isEmpty();
    }

    /** Whether a window has said its name and is still on the list: what one that is gone showed nobody can look at any more. */
    boolean isNamed(int window) {
        return windowApps.containsKey(window);
    }

    /** Whether an app window is there whose app did not say its name to a call in a hurry: any app, also a protected one. */
    private boolean isAnyoneThere(List<AccessibilityWindowInfo> ws) {
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && isUnnamed(w)) return true;
        }
        return false;
    }

    private boolean isUnnamed(AccessibilityWindowInfo w) {
        return Ask.passed().contains(w.getId()) && nameOf(w.getId()) == null;
    }

    /** Whether the window that {@link #listedApp} takes for the one in front is such a one. */
    private boolean isFrontUnnamed(List<AccessibilityWindowInfo> ws) {
        for (int pass = 0; pass < 3; pass++) {
            for (AccessibilityWindowInfo w : ws) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || pass == 0 && !w.isActive()
                        || pass == 1 && !w.isFocused()) continue;
                if (isUnnamed(w)) return true;
                if (windowPackage(w) != null) return false;
            }
        }
        return false;
    }

    /** For the status: whether a protected app is on the screen; null when an app there does not say who it is. */
    Object sensitiveAppActive() {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        String app = sensitiveOnScreen(ws);
        if (app == null) return guardOn && isAnyoneThere(ws) ? JSONObject.NULL : false;
        return isGuessed(ws, app) ? JSONObject.NULL : true;
    }

    /** The guard also goes by the app that was in front before, which is only a guess about a window without a name. */
    private boolean isGuessed(List<AccessibilityWindowInfo> ws, String app) {
        if (!isFrontUnnamed(ws)) return false;
        for (AccessibilityWindowInfo w : ws) if (app.equals(windowPackage(w))) return false;
        return true;
    }

    /** Whether w shows anything right now. A window that is closing or not drawn yet is listed as well. */
    private static boolean hasContent(AccessibilityWindowInfo w) {
        try {
            return Ask.root(w) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The app the user is in: the active (else focused, else topmost) application
     * window. Raw event packages are useless for this, because system UI and the
     * keyboard emit events all the time.
     */
    private String foregroundPackage(List<AccessibilityWindowInfo> ws) {
        return foregroundPackage(listedApp(ws, false));
    }

    private String foregroundPackage(String pkg) {
        if (pkg != null) {
            lastAppPackage = pkg;
            leftProtected = false;
            return pkg;
        }
        // The notification shade and the keyguard hide every app window; the
        // app underneath is still the one in the foreground.
        return !lastAppPackage.isEmpty() ? lastAppPackage : lastPackage;
    }

    /**
     * The same from the windows alone: null while no app window is listed.
     *
     * @param shown only a window that shows something counts, as for whoever waits for an app to come up
     */
    private String listedApp(List<AccessibilityWindowInfo> ws, boolean shown) {
        for (int pass = 0; pass < 3; pass++) {
            for (AccessibilityWindowInfo w : ws) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                if (pass == 0 && !w.isActive()) continue;
                if (pass == 1 && !w.isFocused()) continue;
                String pkg = shown && !hasContent(w) ? null : windowPackage(w);
                if (pkg != null) return pkg;
            }
        }
        return null;
    }

    private String listedApp(List<AccessibilityWindowInfo> ws) {
        return listedApp(ws, true);
    }

    /** The app whose content is in front, or the last one while nothing is. */
    public String foregroundPackage() {
        return foregroundPackage(listedApp(windowsSafe()));
    }

    private static String windowTypeName(int type) {
        switch (type) {
            case AccessibilityWindowInfo.TYPE_APPLICATION:
                return "app";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD:
                return "ime";
            case AccessibilityWindowInfo.TYPE_SYSTEM:
                return "system";
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY:
                return "overlay";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER:
                return "divider";
            default:
                return "other";
        }
    }

    /** @param guard leave out the title of a protected app's window, which the app chooses freely */
    private JSONObject windowJson(AccessibilityWindowInfo w, boolean guard, int[][] dividers) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", w.getId());
        o.put("type", windowTypeName(w.getType()));
        String pkg = windowPackage(w);
        if (pkg != null) o.put("package", pkg);
        String title = str(w.getTitle());
        if (!title.isEmpty() && !(guard && (isUnnamed(w) || Prefs.sensitiveApps(this).covers(pkg)))) {
            o.put("title", clip(title, 60));
        }
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        o.put("bounds", boundsJson(b));
        if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) o.put("slot", slotOf(b, dividers));
        if (w.isActive()) o.put("active", true);
        int[] size = screenSize();
        windowParts.saw(partsWin(w, pkg), size[0], size[1]);
        return o;
    }

    private String slotOf(Rect bounds, int[][] dividers) {
        int[] size = screenSize();
        return WindowSlots.slot(bounds.left, bounds.top, bounds.right, bounds.bottom, dividers, size[0], size[1]);
    }

    /** A narrow shortcut bar from a non-app window, which never blocks the screen. */
    private boolean isAccessoryBarWindow(AccessibilityWindowInfo w) {
        if (w.getType() == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
                || w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) return false;
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        int[] size = screenSize();
        String pkg = windowPackage(w);
        return WindowSlots.isAccessoryBar(false,
                SYSTEM_UI.equals(pkg), b.left, b.top, b.right, b.bottom, size[0], size[1]);
    }

    // Such a bar of a protected app leaves the rest of the screen usable, but
    // is itself out of reach: not touched, not read, black in every picture.

    private boolean isProtectedBar(AccessibilityWindowInfo w) {
        return isAccessoryBarWindow(w) && Prefs.sensitiveGuardEnabled(this) && Prefs.sensitiveApps(this).covers(windowPackage(w));
    }

    private BridgeException protectedBar(AccessibilityWindowInfo w) {
        return BridgeException.blockedApp(windowPackage(w))
                .put("hint", "Only this app's small bar at the edge of another app is out of reach. The rest of the screen can be used.");
    }

    private List<Rect> protectedBars() {
        List<Rect> bars = new ArrayList<>();
        for (AccessibilityWindowInfo w : windowsSafe()) if (isProtectedBar(w)) bars.add(boundsOf(w));
        return bars;
    }

    /** The checks before a frame once more after it. @param before when they were made, and bars read */
    private void recheckFrame(long before, List<Rect> bars) throws BridgeException {
        recheckScreen();
        closing.requireNone(this, before);
        guardPixels();
        requireSameBars(bars);
    }

    /** Refuses a frame when bars, read before it was taken, are no longer where they were. */
    private void requireSameBars(List<Rect> bars) throws BridgeException {
        if (!bars.equals(protectedBars())) {
            throw BridgeException.failed("screenshot_failed", "A bar of a protected app moved during the capture. Retry.");
        }
    }

    /**
     * The handle under the cursor of a text field or at an end of a selection: a popup of its app without content, gone
     * after seconds. A popup with something to press is larger than that at least one way.
     */
    private boolean isTextHandle(AccessibilityWindowInfo w) {
        if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || w.isActive()) return false;
        Rect b = boundsOf(w);
        float button = 48 * getResources().getDisplayMetrics().density;
        return b.width() < button && b.height() < button && popupTitle().contentEquals(str(w.getTitle()));
    }

    /** What Android calls a popup window that got no title of its own, in the language of the phone. */
    private static String popupTitle() {
        Resources android = Resources.getSystem();
        int id = android.getIdentifier("popup_window_default_title", "string", "android");
        return id == 0 ? "Popup Window" : android.getString(id);
    }

    /** Every app window but {@link #isTextHandle}, and of the others (bars, keyboard, dividers) the topmost maxOthers. */
    private JSONArray windowsJson(List<AccessibilityWindowInfo> ws, int maxOthers) {
        boolean guard = Prefs.sensitiveGuardEnabled(this);
        JSONArray arr = new JSONArray();
        int[][] dividers = dividers(ws);
        int others = 0;
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION && ++others > maxOthers || isTextHandle(w)) continue;
            try {
                arr.put(windowJson(w, guard, dividers));
            } catch (Exception ignored) {
            }
        }
        return arr;
    }

    private static Rect imeBounds(List<AccessibilityWindowInfo> ws) {
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                Rect b = new Rect();
                w.getBoundsInScreen(b);
                if (!b.isEmpty()) return b;
            }
        }
        return null;
    }

    private static boolean windowContains(AccessibilityWindowInfo w, int x, int y) {
        if (Build.VERSION.SDK_INT >= 33) {
            Region region = new Region();
            w.getRegionInScreen(region);
            return region.contains(x, y);
        }
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        return b.contains(x, y);
    }

    /**
     * Refuses a gesture whose point is covered by a window the caller did not
     * mean to touch: a heads-up notification, an overlay, the status or
     * navigation bar, and (unless the caller gave explicit coordinates) the
     * keyboard or another app window. The active window is no exception when
     * the caller named a window: with apps side by side, or a window over
     * another, it can be a different app's. Only a target in a window that
     * Android does not list (content embedded from another process) may be
     * under the active one: that is the window it is shown in. The taskbar, a
     * shortcut bar of the home app, counts for a target in an app's window:
     * the touch would open another app.
     *
     * @param nodeWindowId window the target lives in or the caller named, or -1 for raw coordinates
     * @param allowIme whether touching the keyboard is acceptable
     */
    private void rejectIfCovered(int x, int y, int nodeWindowId, boolean allowIme) throws BridgeException {
        AccessibilityWindowInfo top = null;
        for (AccessibilityWindowInfo w : windowsSafe()) { // topmost first
            if (!windowContains(w, x, y)) continue;
            if (isAccessoryBarWindow(w)) {
                if (isProtectedBar(w)) throw protectedBar(w);
                if (!isTaskbarOver(w, nodeWindowId)) continue;
            }
            top = w;
            break;
        }
        if (top == null) return;
        int type = top.getType();
        if (nodeWindowId >= 0) {
            if (top.getId() == nodeWindowId) return;
            if (top.isActive() && windowById(nodeWindowId) == null) return;
        } else {
            if (top.isActive()) return;
            if (type == AccessibilityWindowInfo.TYPE_APPLICATION) return;
            if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && allowIme) return;
        }
        BridgeException e = BridgeException.notSent("obscured",
                "Point (" + x + "," + y + ") is covered by another window (" + windowTypeName(type) + ").");
        try {
            JSONObject by = windowJson(top, Prefs.sensitiveGuardEnabled(this), dividers(windowsSafe()));
            int[] size = screenSize();
            if (PinchArea.isBar(type, boundsOf(top), size[0], size[1])) by.put("bar", true);
            e.put("covered_by", by);
            // Such as the handle of a pop-up window, which is always over it.
            if (nodeWindowId < 0 && type != AccessibilityWindowInfo.TYPE_INPUT_METHOD && type != AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
                    && !by.has("bar") && !isUnnamed(top) && !isGuarded(windowPackage(top))) {
                e.put("hint", "Another window covers that point. If that is the one to touch, such as the handle of a pop-up window,"
                        + " repeat the call with window:{\"id\":" + top.getId() + "}. Otherwise dismiss it or wait, then retry.");
            }
        } catch (Exception ignored) {
        }
        throw e.withScreen();
    }

    /** Whether w, a shortcut bar, is the home app's and the window with this id, if any, another app's. */
    private boolean isTaskbarOver(AccessibilityWindowInfo w, int windowId) {
        AccessibilityWindowInfo target = windowById(windowId);
        if (target == null) return false;
        String home = homePackage();
        return home != null && home.equals(windowPackage(w)) && !home.equals(windowPackage(target));
    }

    /** The split-screen divider whose window is the topmost at a point, or -1. */
    private int dividerAt(int x, int y) {
        for (AccessibilityWindowInfo w : windowsSafe()) { // topmost first, as in rejectIfCovered
            if (!windowContains(w, x, y) || isAccessoryBarWindow(w)) continue;
            return w.getType() == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER ? w.getId() : -1;
        }
        return -1;
    }

    /**
     * The points of a gesture and what they were worked out from. With apps
     * side by side a gesture can wait for another client's. Once the phone is
     * folded or the split changed, the same pixels may belong to another app.
     */
    private final class Aim {
        private final int[] size = screenSize();
        private final int rotation = displayRotation();
        private final boolean byNode;
        private boolean allowIme;
        /** x, y and the window id, as {@link #rejectIfCovered} takes them. */
        private final List<int[]> points = new ArrayList<>();
        private final List<Rect> windows = new ArrayList<>();
        /** Of the points, those the caller gave as coordinates. */
        private final List<int[]> given = new ArrayList<>();
        private JSONObject call;
        private int[] middle;

        /** @param byNode the caller named a node or an area, not coordinates */
        Aim(boolean byNode, boolean allowIme) {
            this.byNode = byNode;
            this.allowIme = allowIme;
        }

        /** The caller names coordinates: they have to be from a screen like this one, for a key from one with the keyboard. */
        void coordinatesOf(JSONObject p) throws BridgeException {
            requireSeen(p, ScreenLayout.of(size, rotation), true);
            call = p;
            allowIme &= ScreenLayout.mayTouchKeys(p.optString(RpcDispatcher.PARAM_COORDS_LAYOUT, ""));
        }

        /** The same for coordinates in a picture. */
        void coordinatesOf(Screenshot shot) {
            allowIme &= shot.keyboard;
        }

        /** Where on the screen coordinates of the caller are: {@link #at} then looks whether the same app is there still. */
        Aim given(int x, int y) {
            given.add(new int[] {x, y});
            return this;
        }

        private void checkGiven() throws BridgeException {
            for (int[] g : given) requireSameApp(call, g[0], g[1], true);
        }

        /** Adds a point that must not be covered, neither now nor when the gesture had to wait. */
        Aim at(int x, int y, int windowId) throws BridgeException {
            // One that is on its way would come under the finger.
            long touched = fieldTouchedAt;
            if (now() < touched + KEYBOARD_START_MS && touched != 0 && keyboardMayOpen()) awaitKeyboardOf(touched, KEYBOARD_START_MS);
            else awaitKeyboard(0);
            checkGiven();
            rejectIfCovered(x, y, windowId, allowIme);
            rejectProtectedRow(x, y);
            points.add(new int[] {x, y, windowId});
            windows.add(windowBounds(windowId));
            return this;
        }

        /** The middle of a pinch: the shade opens the notification between the fingers, not under them. */
        Aim around(int x, int y) throws BridgeException {
            rejectProtectedRow(x, y);
            middle = new int[] {x, y};
            return this;
        }

        boolean resized() {
            int[] now = screenSize();
            return now[0] != size[0] || now[1] != size[1] || displayRotation() != rotation;
        }

        String staleCode() {
            return byNode ? "stale_node" : "stale_screenshot";
        }

        void check() throws BridgeException {
            boolean same = !resized();
            for (int i = 0; same && i < points.size(); i++) {
                Rect was = windows.get(i);
                Rect is = windowBounds(points.get(i)[2]);
                if (was != null && is == null) {
                    throw BridgeException.notSent("window_not_found",
                                    "The window closed while the gesture waited for its turn.")
                            .put("windows", windowsJson(windowsSafe(), 5));
                }
                same = was == null || was.equals(is);
            }
            if (!same) {
                String msg = "The screen was folded, turned or divided differently before the gesture had its turn.";
                // A new picture is the way on only for coordinates that came from one.
                if (!byNode && !"screenshot".equals(call.optString("coord_space"))) throw staleCoordinates(msg, true);
                throw BridgeException.notSent(staleCode(), msg).withScreen();
            }
            checkGiven();
            for (int[] p : points) {
                rejectIfCovered(p[0], p[1], p[2], allowIme);
                rejectProtectedRow(p[0], p[1]);
            }
            if (middle != null) rejectProtectedRow(middle[0], middle[1]);
        }
    }

    /** Refuses a touch on the notification of a protected app, or on a button that dismisses it with the others. */
    private void rejectProtectedRow(int x, int y) throws BridgeException {
        if (!Prefs.sensitiveGuardEnabled(this) || NotificationBridgeService.known(this) == GuardRows.Known.NOTHING) return;
        for (AccessibilityWindowInfo w : windowsSafe()) { // topmost first, as in rejectIfCovered
            if (isAccessoryBarWindow(w) || !windowContains(w, x, y)) continue;
            ShadeRows.refuse(this, w, x, y);
            return;
        }
    }

    private Rect windowBounds(int id) {
        return boundsOf(windowById(id));
    }

    private static Rect boundsOf(AccessibilityWindowInfo w) {
        if (w == null) return null;
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        return b;
    }

    // ---------------------------------------------------------------- window targeting

    /** What a caller named to pick one window: id, slot, package or a mix. */
    static final class WindowQuery {
        Integer id;
        String slot;
        String pkg;

        boolean isEmpty() {
            return id == null && slot == null && pkg == null;
        }
    }

    static boolean hasWindowParam(JSONObject p) {
        return hasValue(p, "window");
    }

    static WindowQuery parseWindow(JSONObject p, boolean input) throws BridgeException {
        if (p == null || !hasValue(p, "window")) return null;
        Object raw = p.opt("window");
        WindowQuery q = new WindowQuery();
        String err = null;
        if (raw instanceof Number) {
            double d = ((Number) raw).doubleValue();
            if (Double.isFinite(d) && d >= 0 && d <= Integer.MAX_VALUE && d == Math.rint(d)) q.id = (int) d;
            else err = "window id must be a non-negative integer.";
        } else if (raw instanceof String) {
            String s = ((String) raw).trim();
            if (WindowSlots.isSlot(s)) q.slot = s;
            else if (!s.isEmpty() && s.indexOf('.') > 0 && !s.matches(".*\\s.*")) q.pkg = s;
            else err = "window string must be a slot (" + WindowSlots.NAMES + ") or a package name.";
        } else if (raw instanceof JSONObject) {
            JSONObject o = (JSONObject) raw;
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if ("id".equals(k)) {
                    Object v = o.opt(k);
                    if (v instanceof Number) {
                        double d = ((Number) v).doubleValue();
                        if (Double.isFinite(d) && d >= 0 && d <= Integer.MAX_VALUE && d == Math.rint(d)) q.id = (int) d;
                        else err = "window.id must be a non-negative integer.";
                    } else {
                        err = "window.id must be a non-negative integer.";
                    }
                } else if ("slot".equals(k)) {
                    Object v = o.opt(k);
                    if (v instanceof String && WindowSlots.isSlot(((String) v).trim())) q.slot = ((String) v).trim();
                    else err = "window.slot must be one of " + WindowSlots.NAMES + ".";
                } else if ("package".equals(k)) {
                    Object v = o.opt(k);
                    if (v instanceof String && !Selector.blank((String) v) && !((String) v).matches(".*\\s.*")) {
                        q.pkg = ((String) v).trim();
                    } else {
                        err = "window.package must be a package name.";
                    }
                } else {
                    err = "Unknown key for window: " + k + ". Use id, slot or package.";
                }
                if (err != null) break;
            }
            if (err == null && q.isEmpty()) err = "window needs id, slot or package.";
        } else {
            err = "window must be an id, a slot, a package name, or an object with id, slot or package.";
        }
        if (err != null) {
            throw input ? BridgeException.notSent("invalid_args", err) : BridgeException.failed("invalid_args", err);
        }
        return q;
    }

    /** With the display off Android lists the windows without what is in them: they are dark, not gone. */
    private void requireLitWindows() throws BridgeException {
        if (!isScreenOn()) throw BridgeException.notSent("screen_off", "The screen is off.");
    }

    /** One window matching q from the windows on screen now, or a structured error. */
    private AccessibilityWindowInfo resolveWindow(WindowQuery q, boolean input) throws BridgeException {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        List<AccessibilityWindowInfo> matches = new ArrayList<>();
        int[][] dividers = dividers(ws);
        for (AccessibilityWindowInfo w : ws) {
            if (q.id != null && w.getId() != q.id) continue;
            if (q.slot != null) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                if (!q.slot.equals(slotOf(boundsOf(w), dividers))) continue;
            }
            if (q.pkg != null && !(q.pkg.equals(windowPackage(w)) && (hasContent(w) || Ask.passed().contains(w.getId())))) continue;
            matches.add(w);
        }
        if (matches.isEmpty() && q.slot != null) {
            matches = standIns(q, ws);
            if (matches.size() > 1) throw ambiguousWindow(matches);
        }
        if (matches.isEmpty()) {
            requireLitWindows();
            JSONArray avail = windowsJson(ws, 5);
            BridgeException e = BridgeException.notSent("window_not_found",
                    "No window matches the requested window.").put("windows", avail);
            if (!listsApp(ws)) sayWhatHidesApps(e, ws, q.id != null);
            throw input ? e : e;
        }
        if (matches.size() == 1) return matches.get(0);
        // Prefer app windows; then the focused one; then the active one; then the largest.
        List<AccessibilityWindowInfo> apps = new ArrayList<>();
        for (AccessibilityWindowInfo w : matches) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) apps.add(w);
        }
        // The focus tells a dialog from the app under it, not one half of a split
        // screen from the other: there it is where the last touch went, anyone's.
        Set<String> places = new HashSet<>();
        for (AccessibilityWindowInfo w : apps) places.add(placeOf(w, ws));
        places.remove(null);
        if (places.size() > 1) throw ambiguousWindow(apps);
        List<AccessibilityWindowInfo> pool = apps.isEmpty() ? matches : apps;
        List<AccessibilityWindowInfo> focused = new ArrayList<>();
        for (AccessibilityWindowInfo w : pool) if (w.isFocused()) focused.add(w);
        if (!focused.isEmpty()) pool = focused;
        if (pool.size() == 1) return pool.get(0);
        List<AccessibilityWindowInfo> active = new ArrayList<>();
        for (AccessibilityWindowInfo w : pool) if (w.isActive()) active.add(w);
        if (!active.isEmpty()) pool = active;
        if (pool.size() == 1) return pool.get(0);
        Rect best = new Rect(), other = new Rect();
        AccessibilityWindowInfo top = null;
        long topArea = -1;
        boolean tie = false;
        for (AccessibilityWindowInfo w : pool) {
            w.getBoundsInScreen(best);
            long area = (long) best.width() * best.height();
            if (area > topArea) {
                topArea = area;
                top = w;
                tie = false;
            } else if (area == topArea) {
                tie = true;
            }
        }
        if (!tie && top != null) return top;
        throw ambiguousWindow(pool);
    }

    private static boolean listsApp(List<AccessibilityWindowInfo> ws) {
        for (AccessibilityWindowInfo w : ws) if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) return true;
        return false;
    }

    /**
     * Android lists no window that another one covers whole. At times it lists none for a moment, and rarely for seconds;
     * whoever named one by its id is to pick another.
     */
    private void sayWhatHidesApps(BridgeException e, List<AccessibilityWindowInfo> ws, boolean byId) {
        String hint = lockHint();
        for (AccessibilityWindowInfo w : ws) {
            if (hint != null) break;
            hint = panelHint(w);
            // For tsfunnel, which closes it for a script's step back.
            if (hint != null && isShade(w) && Build.VERSION.SDK_INT >= 31) e.put("shade_open", true);
            // As that an app isn't responding.
            if (hint == null && asks(Collections.singletonList(w))) hint = QUESTION_HINT;
        }
        e.put("hint", hint != null || byId ? hint : NO_APP_HINT);
    }

    private static final String NO_APP_HINT = "Android lists no app window at this moment, as for a while after the phone was woken,"
            + " folded or turned. Wait for your page with phone_wait (wait() in a script) and the same window, then go on.";
    private static final String QUESTION_HINT = "Android asks something in front of the apps: that has to be answered first."
            + " phone_get_tree without window shows it.";
    private static final String STILL_NO_APP_HINT = "Android still lists no app window. phone_screenshot shows what is on the screen.";

    /** e of a window that a wait has looked for: more waiting is no advice then. */
    private static BridgeException afterWait(BridgeException e) {
        return NO_APP_HINT.equals(e.extra.opt("hint")) ? e.put("hint", STILL_NO_APP_HINT) : e;
    }

    /** What to say of w when it is something of Android's over the apps: not a bar or a small panel, nor the lock screen. Else null. */
    private String panelHint(AccessibilityWindowInfo w) {
        if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM || !SYSTEM_UI.equals(windowPackage(w))) return null;
        Rect b = boundsOf(w);
        if ((long) b.width() * b.height() <= halfScreenArea() || isLocked()) return null;
        return isShade(w) ? shadeHint() : PANEL_HINT;
    }

    /**
     * Whether such a window is the notification shade or quick settings. The power menu and the question of an app for a
     * PIN or a fingerprint are dialogs: those have a title, if only a blank one. The shade of another maker may have one
     * as well, but Android offers to dismiss the shade only while it is open.
     */
    private boolean isShade(AccessibilityWindowInfo panel) {
        if (panel.getTitle() == null) return true;
        List<AccessibilityNodeInfo.AccessibilityAction> offered = Build.VERSION.SDK_INT < 31 ? null : getSystemActions();
        if (offered == null) return false;
        for (AccessibilityNodeInfo.AccessibilityAction a : offered) {
            if (a.getId() == GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) return true;
        }
        return false;
    }

    /** How long the shade may take to close. */
    private static final long SHADE_CLOSES_MS = 1000;

    /**
     * Closes the notification shade or quick settings before an app is started. Android 16 does so by itself while
     * DroidPod's indicator is on the screen, and else leaves them open over the app. Once: whoever pulls it down again
     * meanwhile wants it. Says whether it was open.
     */
    boolean closeShade() throws BridgeException {
        if (Build.VERSION.SDK_INT < 31 || !showsShade()) return false;
        boolean earlier = Ask.inputWent();
        InputPauseGuard.beforeInput(this);
        Ask.inputWent(earlier); // no app has got anything yet
        if (!performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)) return true;
        // The apps come back into Android's list with it, as a rule at once.
        for (long end = now() + SHADE_CLOSES_MS; (showsShade() || !listsApp(windowsSafe())) && now() < end; sleep(40)) refreshCache();
        return true;
    }

    private boolean showsShade() {
        for (AccessibilityWindowInfo w : windowsSafe()) if (panelHint(w) != null && isShade(w)) return true;
        return false;
    }

    private static final String PANEL_HINT = "Something of Android's is open over the app: phone_get_tree without window shows it."
            + " A PIN or fingerprint it asks for is the user's to give; otherwise phone_global_action back, without window, closes it.";

    private static String shadeHint() {
        return "The notification shade is open over the app. If you meant the app, close the shade with phone_global_action "
                + (Build.VERSION.SDK_INT >= 31 ? "dismiss_notifications." : "back, without window.");
    }

    private BridgeException ambiguousWindow(List<AccessibilityWindowInfo> pool) {
        JSONArray candidates = new JSONArray();
        boolean guard = Prefs.sensitiveGuardEnabled(this);
        int[][] dividers = dividers(windowsSafe());
        for (AccessibilityWindowInfo w : pool) {
            if (candidates.length() >= 8) break;
            try {
                candidates.put(windowJson(w, guard, dividers));
            } catch (Exception ignored) {
            }
        }
        return BridgeException.notSent("ambiguous_window",
                        pool.size() + " windows match; add window.id or a slot/package that names one.")
                .put("candidates", candidates);
    }

    /**
     * The windows that answer to a half or quarter of a split screen no app
     * window fills. While an app shows a dialog or a menu, Android lists that
     * window in place of the app's own. An app that got nine tenths of the
     * screen fills it by the measure of {@link WindowSlots#slot}, and is still
     * the app of its side. Several only if they are dialogs or pop-up windows
     * of different apps; otherwise the topmost.
     */
    private List<AccessibilityWindowInfo> standIns(WindowQuery q, List<AccessibilityWindowInfo> ws) {
        List<AccessibilityWindowInfo> found = new ArrayList<>();
        int[] size = screenSize();
        int[][] dividers = dividers(ws);
        int[] part = WindowSlots.part(q.slot, dividers, size[0], size[1]);
        if (part == null) return found;
        Rect b = new Rect();
        Set<String> pkgs = new HashSet<>();
        for (AccessibilityWindowInfo w : ws) { // topmost first
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || w.isInPictureInPictureMode()) continue;
            if (q.id != null && w.getId() != q.id) continue;
            w.getBoundsInScreen(b);
            String slot = slotOf(b, dividers);
            if (!WindowSlots.FLOATING.equals(slot) && !(WindowSlots.FULL.equals(slot)
                    && WindowSlots.endsAtDividers(b.left, b.top, b.right, b.bottom, dividers))) continue;
            if (!WindowSlots.contains(part[0], part[1], part[2], part[3], b.centerX(), b.centerY())) continue;
            // One that closes stands for nothing any more.
            String pkg = hasContent(w) ? windowPackage(w) : null;
            if (q.pkg != null && !q.pkg.equals(pkg)) continue;
            // The app of that side itself, whatever lies over it.
            if (WindowSlots.FULL.equals(slot)) return new ArrayList<>(Collections.singletonList(w));
            if (pkgs.add(pkg)) found.add(w);
        }
        // The system draws a handle on top of some apps, which is not what anybody means by their place.
        if (found.size() > 1) found.removeIf(w -> SYSTEM_UI.equals(windowPackage(w)));
        return found;
    }

    private static int[][] dividers(List<AccessibilityWindowInfo> ws) {
        List<int[]> out = new ArrayList<>();
        Rect b = new Rect();
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) continue;
            w.getBoundsInScreen(b);
            out.add(new int[] {b.left, b.top, b.right, b.bottom});
        }
        return out.toArray(new int[0][]);
    }

    /** The slot a window fills or, for a dialog or menu in a split screen, the part it is in; else null. */
    private String placeOf(AccessibilityWindowInfo w, List<AccessibilityWindowInfo> ws) {
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        int[] size = screenSize();
        int[][] dividers = dividers(ws);
        String slot = slotOf(b, dividers);
        // An app with nine tenths of the screen fills it, and is the app of its side all the same.
        boolean large = WindowSlots.FULL.equals(slot) && dividers.length > 0
                && WindowSlots.endsAtDividers(b.left, b.top, b.right, b.bottom, dividers);
        if (!WindowSlots.FLOATING.equals(slot) && !large) return slot;
        return WindowSlots.partAt(b.centerX(), b.centerY(), dividers, size[0], size[1]);
    }

    /** The window named by p's `window` argument, or null when p names none. */
    private AccessibilityWindowInfo targetWindow(JSONObject p, boolean input) throws BridgeException {
        WindowQuery q = parseWindow(p, input);
        if (q == null) return null;
        AccessibilityWindowInfo w = resolveWindow(q, input);
        if (isProtectedBar(w)) throw protectedBar(w);
        return w;
    }

    /**
     * The window p names, which an input goes to: for RpcDispatcher's per-window input lock, and for
     * {@link #captureAfterFailure}.
     *
     * @param lookAgain one that is not there or shows nothing may come in a moment
     */
    Snapshot inputWindow(JSONObject p, boolean lookAgain) throws BridgeException {
        for (; ; lookAgain = false) {
            try {
                AccessibilityWindowInfo w = resolveWindow(parseWindow(p, true), true);
                Snapshot s = new Snapshot();
                s.windowId = w.getId();
                s.rootPkg = str(windowPackage(w));
                w.getBoundsInScreen(s.bounds);
                if (!lookAgain || hasContent(w) || !awaitWindow(p)) {
                    s.watch = watch(s.windowId);
                    return s;
                }
            } catch (BridgeException e) {
                if (!lookAgain || !"window_not_found".equals(e.code) || !awaitWindow(p)) throw e;
            }
        }
    }

    /**
     * An app that changes its screen leaves its place empty for a moment, or shows a window there without
     * content. A call that names the place or the app waits here for the next one, as {@link #sameWindow}
     * does. What the call then finds or not is for the call to say.
     *
     * @return false for the id of a window that is not there: no other ever gets that
     */
    boolean awaitWindow(JSONObject p) {
        for (int i = 0; i < 8 && !InputPauseGuard.blocked(this); i++) {
            // Dark, or refused whatever comes.
            if (!isScreenOn() || sensitiveOnScreen() != null) break;
            WindowQuery q = null;
            try {
                q = parseWindow(p, true);
                if (q == null) return false;
                AccessibilityWindowInfo w = resolveWindow(q, true);
                if (Ask.root(w) != null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || Ask.passed().contains(w.getId())) break;
            } catch (BridgeException e) {
                if (!"window_not_found".equals(e.code)) break;
                if (q != null && q.id != null) return false;
            }
            sleep(100);
            refreshCache();
        }
        return true;
    }

    /** Where the windows agents were told about are or were (see {@link #sameWindow}). */
    private final WindowParts windowParts = new WindowParts();

    /**
     * For each window reference in p.others, whether it means the same part of
     * the screen as p.window. One that cannot be placed counts as the same: it
     * may be. One whose half or quarter of the screen went to p.window's app
     * does not: whoever used it has nothing left there. Throws like an input
     * would when p.window names nothing; its id is in the answer. p.wait_ms is
     * how long the phone_wait that follows would look for that window. Without
     * p.window the answer is {@link #goneWindows}.
     */
    JSONObject sameWindow(JSONObject p) throws Exception {
        WindowQuery q = parseWindow(p, true);
        if (q == null) return goneWindows(p.getJSONArray("others"));
        JSONArray others = p.getJSONArray("others"), same = new JSONArray();
        // An app that changes its screen has no window for a moment; the client may be waiting for the next one.
        boolean wait = p.has("wait_ms");
        long look = p.optLong("wait_ms", 800), end = now() + look;
        // The naps count too: an interrupted thread does not sleep, and a clock can stand still.
        for (long slept = 0; slept <= look && now() < end && others.length() > 0 && q.id == null && isMissing(q); slept += 100) {
            if (InputPauseGuard.blocked(this)) throw BridgeException.guarded("paused", "DroidPod was paused on the phone.");
            if (wait) {
                guardScreen(false);
                refreshCache();
            }
            sleep(Math.min(100, end - now()));
        }
        WindowParts.Layout layout = partsLayout();
        AccessibilityWindowInfo asked;
        try {
            asked = resolveWindow(q, true);
        } catch (BridgeException e) {
            // Behind a dark or locked screen no app's window is listed. Two apps are two windows without a look.
            boolean unseen = "screen_off".equals(e.code) || "window_not_found".equals(e.code) && isLocked();
            if (!unseen || others.length() == 0) throw wait ? afterWait(e) : e;
            for (int i = 0; i < others.length(); i++) {
                String other = parseWindow(new JSONObject().put("window", others.get(i)), true).pkg;
                if (q.pkg == null || other == null || q.pkg.equals(other)
                        || !layout.launchable.test(q.pkg) || !layout.launchable.test(other)) throw e;
                same.put(false);
            }
            return new JSONObject().put("same", same);
        }
        WindowParts.Win own = partsWin(asked, windowPackage(asked));
        // The apps of the others may hang. That is not this client's matter, so they get no more time than a moment.
        if (others.length() > 0) hurry();
        for (int i = 0; i < others.length(); i++) {
            boolean s = true;
            WindowQuery o = parseWindow(new JSONObject().put("window", others.get(i)), true);
            if (isElsewhere(layout, own, o)) {
                same.put(false);
                continue;
            }
            try {
                AccessibilityWindowInfo w = resolveWindow(o, true);
                s = WindowParts.same(layout, own, partsWin(w, windowPackage(w)));
            } catch (BridgeException e) {
                if ("window_not_found".equals(e.code)) s = windowParts.mayBeIn(layout, own, o.id, o.slot, o.pkg);
            }
            same.put(s);
        }
        return new JSONObject().put("same", same).put("id", asked.getId());
    }

    /**
     * Whether every window that o, the name of an app, can mean lies apart from own. This asks no app, not even briefly:
     * tsfunnel wants to know before each call, and a question to an app that hangs keeps one of few threads for 5 s.
     */
    private static boolean isElsewhere(WindowParts.Layout layout, WindowParts.Win own, WindowQuery o) {
        if (o.pkg == null || o.slot != null) return false;
        boolean any = false;
        for (WindowParts.Win w : layout.windows) {
            if (!o.pkg.equals(w.pkg) || o.id != null && w.id != o.id) continue;
            if (WindowParts.same(layout, own, w)) return false;
            any = true;
        }
        return any;
    }

    private WindowParts.Layout partsLayout() {
        List<WindowParts.Win> ws = new ArrayList<>();
        int[] size = screenSize();
        for (AccessibilityWindowInfo w : windowsSafe()) {
            WindowParts.Win win = partsWin(w, windowPackage(w));
            ws.add(win);
            windowParts.saw(win, size[0], size[1]);
        }
        PackageManager pm = getPackageManager();
        return new WindowParts.Layout(ws, size[0], size[1], pkg -> pm.getLaunchIntentForPackage(pkg) != null);
    }

    /** For each of others, whether its window is closed and another app has its place: what a call for the whole screen asks. */
    private JSONObject goneWindows(JSONArray others) throws Exception {
        WindowParts.Layout layout = partsLayout();
        hurry(); // one that does not answer is listed all the same, so it is not gone
        JSONArray gone = new JSONArray();
        for (int i = 0; i < others.length(); i++) {
            WindowQuery o = parseWindow(new JSONObject().put("window", others.get(i)), true);
            gone.put(isMissing(o) && windowParts.gone(layout, o.id, o.slot, o.pkg));
        }
        return new JSONObject().put("gone", gone);
    }

    private boolean isMissing(WindowQuery q) {
        try {
            resolveWindow(q, true);
            return false;
        } catch (BridgeException e) {
            return "window_not_found".equals(e.code);
        }
    }

    private static WindowParts.Win partsWin(AccessibilityWindowInfo w, String pkg) {
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        int type = w.getType();
        return new WindowParts.Win(w.getId(), type == AccessibilityWindowInfo.TYPE_APPLICATION ? WindowParts.Kind.APP
                : type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER ? WindowParts.Kind.DIVIDER : WindowParts.Kind.OTHER,
                pkg, b.left, b.top, b.right, b.bottom);
    }

    /** The app in the window p names, or null when there is none. */
    String appInWindow(JSONObject p) {
        try {
            AccessibilityWindowInfo w = targetWindow(p, false);
            return w == null ? null : windowPackage(w);
        } catch (BridgeException e) {
            return null;
        }
    }

    private AccessibilityNodeInfo windowRoot(AccessibilityWindowInfo w) throws BridgeException {
        AccessibilityNodeInfo root = null;
        try {
            root = Ask.root(w);
        } catch (Exception ignored) {
        }
        if (root == null) {
            requireLitWindows();
            throw BridgeException.notSent("window_not_found", "The target window has no readable content.");
        }
        return root;
    }

    /** w as the window that answered to p, under the slot p asked for. */
    JSONObject windowInfoJson(AccessibilityWindowInfo w, JSONObject p) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", w.getId());
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        WindowQuery q = parseWindow(p, false);
        if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
            o.put("slot", q != null && q.slot != null ? q.slot : slotOf(b, dividers(windowsSafe())));
        }
        String pkg = windowPackage(w);
        if (pkg != null) o.put("package", pkg);
        o.put("bounds", boundsJson(b));
        if (w.isActive()) o.put("active", true);
        return o;
    }

    /** Adds to a refusal of coordinates where the window is, in the pixels every reply counts. */
    static BridgeException saysWhere(BridgeException e, Rect window) {
        return e.put("hint", "The window is at " + boundsJson(window) + " in screen pixels, which coordinates are unless coord_space says otherwise.");
    }

    /** Maps a point given relative to win into screen pixels, or throws out_of_bounds. */
    private static int[] windowPoint(AccessibilityWindowInfo win, int x, int y) throws BridgeException {
        Rect b = new Rect();
        win.getBoundsInScreen(b);
        int sx = b.left + x, sy = b.top + y;
        if (x < 0 || y < 0 || !b.contains(sx, sy)) {
            throw saysWhere(BridgeException.notSent("out_of_bounds",
                    "(" + x + "," + y + ") is outside the " + b.width() + "x" + b.height() + " window."), b);
        }
        return new int[] {sx, sy};
    }

    /**
     * The coordinate space of a point argument: "screen" (the default, also when a
     * window is named, since every reply counts these pixels), "window" or "screenshot".
     */
    private static String inputSpace(JSONObject p, AccessibilityWindowInfo win) throws BridgeException {
        String space = p == null || p.isNull("coord_space") ? "screen" : p.optString("coord_space", "screen");
        if (!"window".equals(space) && !"screen".equals(space) && !"screenshot".equals(space)) {
            throw BridgeException.notSent("invalid_args",
                    "coord_space must be screen, window or screenshot.");
        }
        if ("window".equals(space) && win == null) {
            throw BridgeException.notSent("invalid_args", "coord_space \"window\" needs a window argument.");
        }
        return space;
    }

    private static void requireInsideWindow(AccessibilityWindowInfo win, int x, int y) throws BridgeException {
        if (win == null) return;
        Rect b = new Rect();
        win.getBoundsInScreen(b);
        if (!b.contains(x, y)) {
            throw saysWhere(BridgeException.notSent("out_of_bounds",
                    "(" + x + "," + y + ") is outside the requested " + b.width() + "x" + b.height() + " window."), b);
        }
    }

    // ---------------------------------------------------------------- protected screens

    /**
     * The app covered by Sensitive App Guard that is on screen, or null. A
     * protected app in any window counts, not only the foreground one: a
     * screenshot or a coordinate tap reaches split-screen and floating
     * windows just the same. Always null while the guard is switched off.
     */
    public String sensitiveOnScreen() {
        return sensitiveOnScreen(windowsSafe());
    }


    private String sensitiveOnScreen(List<AccessibilityWindowInfo> ws) {
        boolean on = Prefs.sensitiveGuardEnabled(this);
        // Every path that reads the screen comes through here first, so this
        // is where the per-node checks below learn the current setting.
        SensitiveApps apps = Prefs.sensitiveApps(this);
        guardOn = on;
        guardedApps = apps;
        hiddenTexts = on ? NotificationBridgeService.protectedTexts() : Collections.<String>emptySet();
        shadeRows = ShadeRows.look(this, on);
        if (!on) return null;
        String fg = foregroundPackage(ws);
        if (apps.covers(fg)) {
            clearScreenshots();
            return fg;
        }
        for (AccessibilityWindowInfo w : ws) {
            String pkg = windowPackage(w);
            if (apps.covers(pkg) && !isAccessoryBarWindow(w)) {
                clearScreenshots();
                return pkg;
            }
        }
        if (!underQuestion.isEmpty()) {
            boolean ofOpened = opened && fg.endsWith(".permissioncontroller");
            if (asks(ws) || !ofOpened && (asks(ws, fg) || isAsked(ws))) {
                for (String app : underQuestion) {
                    if (!apps.covers(app)) continue;
                    questionSeen = true;
                    clearScreenshots();
                    return app;
                }
            } else if (ofOpened && listsApp(ws) || showsApps(ws)) {
                // Answered: an app that the answer closed is drawn for a moment more.
                if (questionSeen) for (String app : underQuestion) if (apps.covers(app)) closing.closes(app);
                questionSeen = false;
                underQuestion.clear();
            }
        }
        if (showsApps(ws) || isAsked(ws)) opened = false;
        return null;
    }

    /** Whether one of the listed apps is Android with a question, also in one half while the other one has the focus. */
    private boolean isAsked(List<AccessibilityWindowInfo> ws) {
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && asks(ws, windowPackage(w))) return true;
        }
        return false;
    }

    /** Whether apps are listed and no question of Android's. A window that opens shows nothing for a moment, and can be one. */
    private boolean showsApps(List<AccessibilityWindowInfo> ws) {
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && windowPackage(w) == null) return false;
        }
        return listsApp(ws) && !isAsked(ws);
    }

    /** Whether a listed window is known to be a protected app's. This asks no app, so nothing can hold it up. */
    boolean isProtectedListed() {
        if (!Prefs.sensitiveGuardEnabled(this)) return false;
        SensitiveApps apps = Prefs.sensitiveApps(this);
        for (AccessibilityWindowInfo w : listedWindows()) {
            String app = nameOf(w.getId());
            if (app != null && apps.covers(app) && !isAccessoryBarWindow(w)) return true;
        }
        return false;
    }

    /**
     * Refuses to read or touch the screen while a protected app is on it.
     *
     * @param alsoOwnUi also refuse while DroidPod's own screen is showing. That
     *     screen holds the pairing code and the switches for these very
     *     protections, so a client may read its (redacted) tree but never
     *     capture its pixels or operate it.
     */
    public void guardScreen(boolean alsoOwnUi) throws BridgeException {
        // The legacy consent dialog is DroidPod's own permission flow: no
        // remote read or input may reach it, whatever started earlier.
        if (LegacyScreenCapture.consentPending()) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod is asking for screenshot permission on the phone.");
        }
        List<AccessibilityWindowInfo> ws = windowsSafe();
        String blocked = sensitiveOnScreen(ws);
        if (blocked != null) throw BridgeException.blockedApp(blocked);
        if (!alsoOwnUi) return;
        String ownUrl = BridgeState.get().mcpUrl;
        for (AccessibilityWindowInfo w : ws) {
            String pkg = windowPackage(w);
            if (BridgeService.PACKAGE.equals(pkg)) {
                throw BridgeException.guarded("protected_ui",
                        "DroidPod's own screen cannot be operated or captured remotely.");
            }
            if (OwnPages.shownIn(this, w, pkg, ownUrl)) {
                ownPageWindow = w.getId();
                throw BridgeException.guarded("protected_ui",
                        "The browser is at DroidPod's own address, whose pages are for the owner only.");
            }
        }
    }

    /** Waits, at most ms, until no window of DroidPod's own is listed: {@link #guardScreen} refuses a call that finds one. */
    void awaitOwnWindowGone(long ms) {
        for (long end = SystemClock.uptimeMillis() + ms; ; sleep(20)) {
            boolean listed = false;
            for (AccessibilityWindowInfo w : windowsSafe()) listed |= BridgeService.PACKAGE.equals(windowPackage(w));
            if (!listed || SystemClock.uptimeMillis() >= end || Thread.currentThread().isInterrupted()) return;
        }
    }

    /** Text read from DroidPod's own windows, with the pairing code and the webhook settings blanked out. */
    static String ownSafe(AccessibilityNodeInfo n, String s) {
        if (s.isEmpty()) return s;
        CharSequence pkg = n.getPackageName();
        if (pkg == null || !BridgeService.PACKAGE.contentEquals(pkg)) return s;
        return Prefs.redactOwnSecrets(s);
    }

    // A protected app's content also turns up outside its own windows, where
    // the window check above cannot see it: the system UI draws its
    // notifications (shade, lock screen, heads-up banner), a window of another
    // app can embed one of its views, and the recents screen shows a picture
    // of it. The three checks below cover those.

    static final String SYSTEM_UI = "com.android.systemui";

    /** Sensitive App Guard as of the last {@link #sensitiveOnScreen}. */
    private static volatile boolean guardOn;
    /** The protected apps as of the last {@link #sensitiveOnScreen}. */
    private static volatile SensitiveApps guardedApps = SensitiveApps.of("");
    /** What protected apps' notifications say, as of the last {@link #sensitiveOnScreen}; empty while the guard is off. */
    private static volatile Set<String> hiddenTexts = Collections.emptySet();
    /** The rows of the notification shade that belong to them, for the same look at the screen; null before the first. */
    private static volatile GuardRows<AccessibilityNodeInfo> shadeRows;

    private static final String ACTIVITY_LOG_ID = ":id/activity_log";

    private static final String DIAGNOSTICS_ID = ":id/connection_diagnostics";

    /** Owner-only activity log and connection report, independent of the app guard. */
    static boolean isOwnerOnlyNode(AccessibilityNodeInfo n) {
        CharSequence pkg = n.getPackageName();
        if (pkg == null || !BridgeService.PACKAGE.contentEquals(pkg)) return false;
        // The names of the views keep the official package in another edition.
        String id = str(n.getViewIdResourceName());
        return id.endsWith(ACTIVITY_LOG_ID) || id.endsWith(DIAGNOSTICS_ID);
    }

    /**
     * A node that is left out of every tree and search with everything in it:
     * one a protected app put into somebody else's window, the row of its
     * notification in the shade, or the activity log.
     */
    static boolean isProtectedNode(AccessibilityNodeInfo n) {
        if (isOwnerOnlyNode(n)) return true;
        if (!guardOn) return false;
        CharSequence pkg = n.getPackageName();
        return pkg != null && (guardedApps.covers(pkg.toString()) || isProtectedRow(n));
    }

    private static boolean isProtectedRow(AccessibilityNodeInfo n) {
        GuardRows<AccessibilityNodeInfo> rows = shadeRows;
        return rows != null && ShadeRows.isSystemUi(n) && rows.covers(n);
    }

    /** Whether s, shown by the system UI, is text of a protected app's notification. */
    static boolean isProtectedText(AccessibilityNodeInfo n, String s) {
        Set<String> hidden = hiddenTexts;
        if (hidden.isEmpty() || s.isEmpty()) return false;
        CharSequence pkg = n.getPackageName();
        return pkg != null && SYSTEM_UI.contentEquals(pkg) && GuardText.matches(s, hidden);
    }

    /**
     * Whether n is a small picture, such as a notification's icon in the status
     * bar. Android describes that icon with the app's name, and older versions
     * also with what the notification says, but none of it is in the picture.
     */
    boolean isIcon(AccessibilityNodeInfo n) {
        CharSequence cls = n.getClassName();
        if (cls == null || !"android.widget.ImageView".contentEquals(cls)) return false;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return GuardText.isIconSized(r.width(), r.height(), getResources().getDisplayMetrics().density);
    }

    private static final long APP_NAMES_TTL_MS = 60_000;

    /** The names of the installed apps that one list covers, and when they were read. */
    private static final class AppNames {
        final SensitiveApps apps;
        /** Normalized display name -> package. */
        final Map<String, String> names;
        /** The home apps. Android's recents screen belongs to one of them, not always to the one in use. */
        final Set<String> homes = new HashSet<>();
        /** This app's own normalized display name. Another edition's may be a part of it. */
        String own = "";
        final long at;

        AppNames(SensitiveApps apps, Map<String, String> names, long at) {
            this.apps = apps;
            this.names = names;
            this.at = at;
        }

        /** The app that an element of a home or recents screen with this text is about, or null. */
        String namedIn(String shown) {
            String s = GuardText.normalize(shown);
            if (!s.isEmpty()) {
                for (Map.Entry<String, String> e : names.entrySet()) if (GuardText.holdsName(s, e.getKey(), own)) return e.getValue();
            }
            return null;
        }
    }

    private volatile AppNames protectedAppNames;

    /** The names of the installed apps the guard covers. */
    private AppNames protectedAppNames() {
        long t = now();
        SensitiveApps apps = guardedApps;
        AppNames known = protectedAppNames;
        // Names read for another list say nothing about an app added since.
        if (known != null && known.apps == apps && t - known.at < APP_NAMES_TTL_MS) return known;
        Map<String, String> names = new HashMap<>();
        AppNames read = new AppNames(apps, names, t);
        try {
            PackageManager pm = getPackageManager();
            for (ApplicationInfo app : pm.getInstalledApplications(0)) {
                if (BridgeService.PACKAGE.equals(app.packageName)) read.own = GuardText.normalize(app.loadLabel(pm));
                if (!apps.covers(app.packageName)) continue;
                putName(names, app.loadLabel(pm), app.packageName);
                // A task is named after its activity, which may carry a label of its own.
                Intent launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setPackage(app.packageName);
                for (ResolveInfo ri : pm.queryIntentActivities(launch, 0)) {
                    putName(names, ri.loadLabel(pm), app.packageName);
                }
            }
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            for (ResolveInfo ri : pm.queryIntentActivities(home, 0)) {
                // The settings stand in for a home app until the phone is unlocked, with a negative priority.
                if (ri.priority >= 0) read.homes.add(ri.activityInfo.packageName);
            }
        } catch (Exception ignored) {
            // Without the list of apps there are no names to look for.
        }
        protectedAppNames = read;
        return read;
    }

    private static void putName(Map<String, String> names, CharSequence label, String pkg) {
        String name = GuardText.normalize(label);
        if (name.length() >= 2) names.put(name, pkg);
    }

    /**
     * Refuses a screenshot that would show a protected app from outside its
     * own windows. The tree leaves such content out node by node; pixels
     * cannot be cut out of a picture as reliably, so the picture is not taken.
     * A notification counts while its text can be seen, not for its icon alone.
     * Nor is a picture taken while the screen is off, or handed out when it went
     * off meanwhile: it is black, or shows the always-on display. While the screen
     * comes on, this waits until it is there, and while a protected page closes, until it is gone.
     */
    public void guardPixels() throws BridgeException {
        if (LegacyScreenCapture.consentPending()) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod is asking for screenshot permission on the phone.");
        }
        requireLitWindows();
        long left = comesOn();
        if (left > 0) {
            sleep(left);
            refreshCache();
            requireLitWindows();
        }
        if (closing.await(this)) {
            closing.requireNone(this, now());
            refreshCache();
        }
        List<AccessibilityWindowInfo> ws = windowsSafe();
        String blocked = sensitiveOnScreen(ws);
        if (blocked != null) throw BridgeException.blockedApp(blocked);
        if (!guardOn) return;
        if (RecentToasts.mayShow(guardedApps)) {
            throw BridgeException.guarded("blocked_notification",
                            "A short message (toast) from an app protected by Sensitive App Guard may still be on screen,"
                                    + " so the screen is not captured.")
                    .put("hint", "The message is gone in a few seconds: retry then. phone_get_tree still reads this screen.");
        }
        final long screenArea = (long) screenSize()[0] * screenSize()[1];
        final AppNames known = protectedAppNames();
        final Map<String, String> names = known.names;
        final Rect r = new Rect();
        for (AccessibilityWindowInfo w : ws) {
            if (isAccessoryBarWindow(w)) continue;
            final boolean systemUi = SYSTEM_UI.equals(windowPackage(w));
            final boolean app = w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION;
            final boolean home = app && known.homes.contains(windowPackage(w));
            AccessibilityNodeInfo root;
            try {
                root = Ask.root(w);
            } catch (Exception e) {
                continue;
            }
            final String[] found = new String[2];
            Visitor shown = n -> {
                String text = isPasswordNode(n) ? "" : str(n.getText());
                String desc = str(n.getContentDescription());
                if (text.isEmpty() && desc.isEmpty()) desc = NodeFields.name(n);
                if (systemUi && (isProtectedText(n, text) || isProtectedText(n, desc) && !isIcon(n))) {
                    found[0] = "blocked_notification";
                    return false;
                }
                if (app) {
                    // A big element named after a protected app is a picture of
                    // it: its card on the recents screen, or one of its widgets.
                    String pkg = names.get(GuardText.normalize(desc));
                    if (pkg == null) pkg = names.get(GuardText.normalize(text));
                    // Elsewhere a short name in a longer text is only a word.
                    if (pkg == null && home) pkg = known.namedIn(desc);
                    if (pkg == null && home) pkg = known.namedIn(text);
                    if (pkg != null) {
                        n.getBoundsInScreen(r);
                        // On a wide screen the cards beside the middle one are small, or stick out of the edge.
                        if (GuardText.isPreviewSized((long) r.width() * r.height(), screenArea)
                                || home && GuardText.isRecentsCard(str(n.getViewIdResourceName()))) {
                            found[0] = "blocked_app";
                            found[1] = pkg;
                            return false;
                        }
                    }
                }
                return true;
            };
            Visitor leftOut = n -> {
                // A view the protected app itself put there, whatever it is
                // called and however small: a widget, an autofill suggestion.
                if (isOwnerOnlyNode(n)) return true;
                GuardRows<AccessibilityNodeInfo> rows = shadeRows; // the same look for both questions
                if (rows != null && ShadeRows.isSystemUi(n) && rows.covers(n)) {
                    if (rows.isPlain(n)) return true;
                    found[0] = rows.isUnsure() ? "unsure" : "blocked_notification";
                    return false;
                }
                found[0] = "blocked_app";
                found[1] = str(n.getPackageName());
                return false;
            };
            Walked end = walked(root, shown, now() + patience(), leftOut);
            if ("unsure".equals(found[0])) throw ShadeRows.unsure();
            if ("blocked_notification".equals(found[0])) {
                throw BridgeException.guarded("blocked_notification",
                        "A notification from an app protected by Sensitive App Guard is on screen,"
                                + " so the screen is not captured.");
            }
            if (end == Walked.LATE) {
                throw BridgeException.failed("app_slow",
                        "The app was slow to answer, so the screen could not be checked for protected apps and is not captured.");
            }
            if (end == Walked.MANY) {
                throw BridgeException.failed("screenshot_failed",
                        "This screen holds too much to check all of it for protected apps, so it is not"
                                + " captured. phone_get_tree still reads it.");
            }
            if (found[0] != null) throw BridgeException.blockedApp(found[1]);
        }
    }

    /**
     * Legacy (Android 10 and older) screenshot: no accessibility
     * takeScreenshot before API 30, so the frame comes from the
     * MediaProjection facade. Consent comes only from MainActivity;
     * guards run before and after the frame, the overlay is suppressed
     * only around the capture itself, and encoding happens after it
     * returns. The frame goes through the same {@link Screenshot} as
     * the modern path, so grid/zoom/crop and screenshot_id coordinates
     * work the same on legacy devices.
     */
    public JSONObject takeLegacyScreenshotBase64(JSONObject p) throws Exception {
        AccessibilityWindowInfo targetWin = targetWindow(p, false);
        Screenshot.ScreenContext ctx = screenContextFor(targetWin);
        requireSeen(p, ScreenLayout.of(new int[] {ctx.width, ctx.height}, ctx.rotation), false);
        Screenshot shot = Screenshot.create(ctx, p, lastScreenshotFor(p), targetWin != null && ctx.bounds != null ? ctx.bounds : boundsOf(targetWin));
        showsApps(shot, p);
        int quality = p.optInt("quality", 75);
        long checked = now();
        List<Rect> bars = protectedBars();
        AgentOverlay ov = overlay;
        Bitmap soft;
        if (ov != null) ov.suppressForScreenshot(true);
        try {
            soft = LegacyScreenCapture.capture(this, () -> {
                if (Prefs.isPaused(this)) {
                    throw BridgeException.guarded("paused", "DroidPod is paused on the phone.");
                }
                guardScreen(true);
                guardPixels();
            });
        } finally {
            if (ov != null) ov.suppressForScreenshot(false);
        }
        Screenshot.Encoded encoded;
        try {
            shot.checkSize(soft.getWidth(), soft.getHeight());
            soft = Screenshot.blackOut(soft, bars);
            // A grid drawn on the source needs a mutable bitmap; a
            // cropped legacy frame can be an immutable subset.
            Bitmap enc = soft;
            if (shot.drawOnSource() && !soft.isMutable()) {
                enc = soft.copy(Bitmap.Config.ARGB_8888, true);
                if (enc == null) throw new IllegalStateException("Cannot copy screenshot");
            }
            try {
                encoded = shot.encode(enc, quality);
            } finally {
                if (enc != soft) enc.recycle();
            }
        } finally {
            soft.recycle();
        }
        recheckFrame(checked, bars);
        shot.checkContext(screenContextFor(targetWin));
        JSONObject out = deliver(shot, encoded);
        if (targetWin != null) out.put("window", windowInfoJson(targetWin, p));
        recordScreenshot(p, shot);
        return out;
    }

    /**
     * The response for a frame that passed every check, with a short-lived
     * {@code file_id} for the exact JPEG bytes it delivers. Issuing is best
     * effort: when the handle cannot be kept the screenshot still arrives,
     * without {@code file_id}. The handle is bound to the caller and the bytes
     * are kept in memory only ({@link ImageStore}).
     */
    private JSONObject deliver(Screenshot shot, Screenshot.Encoded encoded) throws Exception {
        JSONObject out = encoded.result;
        String fileId = null;
        try {
            fileId = images.put(shot.caller, encoded.jpeg, System.currentTimeMillis());
        } catch (RuntimeException e) {
            Log.w(TAG, "file_id not issued: " + e.getClass().getSimpleName());
        }
        if (fileId != null) {
            out.put("file_id", fileId);
            out.put("file_id_ttl_seconds", ImageStore.TTL_MS / 1000L);
        }
        return out;
    }

    /**
     * {@code phone_files}: delegates to {@link PhoneFiles}.
     */
    public JSONObject files(JSONObject p) throws Exception {
        return PhoneFiles.dispatch(this, this, p);
    }

    /** What the user is looking at, reduced to what tells two screens apart. */
    public static final class Snapshot {
        /** The app in front or, for a window the caller named, the app of that window. */
        String fgPkg;
        int windowId = -1;
        String title = "";
        String rootPkg = "";
        /** Where the window is. */
        final Rect bounds = new Rect();
        /** The windows of all apps on the screen. */
        final Set<Integer> apps = new HashSet<>();
        /** The highest window id there has been: Android numbers windows as they are opened. */
        int newest = -1;
        /** What to watch while the input settles: set when the call names a window or a node, see {@link #watch}. */
        private Watch watch;
        private final long at = now();
        /** All {@link InputPauseGuard#inputs} by then. */
        private final long inputs = InputPauseGuard.inputs(-1, "");
        /** The windows on the screen, see {@link #windowsLook}. */
        private long look;
        /** The {@link InputPauseGuard#inputs} of this client by then. */
        private long own;
        /** The click that this is from before, when it goes to a web page and is waited for, see {@link #awaitEffect}; else null. */
        private PageClick click;
        /** What {@link #plainHint} says of the target of a click; or null. */
        private String plain;

        boolean sameWindow(Snapshot o) {
            return windowId == o.windowId && eq(title, o.title) && eq(rootPkg, o.rootPkg);
        }
    }

    private AccessibilityWindowInfo windowById(int id) {
        if (id < 0) return null;
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getId() == id) return w;
        }
        return null;
    }

    /** The content of the window with this id, or null when it has none any more. */
    private AccessibilityNodeInfo rootOf(int windowId) {
        AccessibilityWindowInfo w = windowById(windowId);
        try {
            return w == null ? null : Ask.root(w);
        } catch (Exception e) {
            return null;
        }
    }

    public Snapshot snapshot() {
        return snapshot(windowsSafe(), activeRoot(0), false);
    }

    private Snapshot snapshotFor(AccessibilityWindowInfo target) throws BridgeException {
        if (target == null) return snapshot();
        Snapshot s = snapshot(windowsSafe(), windowRoot(target), true);
        s.watch = watch(target.getId());
        return s;
    }

    private Snapshot snapshot(List<AccessibilityWindowInfo> ws, AccessibilityNodeInfo root, boolean scoped) {
        Snapshot s = new Snapshot();
        s.fgPkg = foregroundPackage(ws);
        if (root != null) {
            s.windowId = root.getWindowId();
            s.rootPkg = str(root.getPackageName());
        }
        // In a split screen the app in front is only the half touched last.
        if (scoped && !s.rootPkg.isEmpty()) s.fgPkg = s.rootPkg;
        s.newest = newestSeen;
        s.own = InputPauseGuard.inputs(s.windowId, InputPauseGuard.client());
        s.look = windowsLook(1, ws);
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) s.apps.add(w.getId());
            if (w.getId() == s.windowId) {
                s.title = str(w.getTitle());
                w.getBoundsInScreen(s.bounds);
            }
        }
        return s;
    }

    public void fillStatus(JSONObject out) throws Exception {
        beforeRead();
        List<AccessibilityWindowInfo> ws = windowsSafe();
        ScreenLayout.readsApps(AppWindows.list(appWindows(ws)));
        boolean unknown = isFrontUnnamed(ws);
        out.put("foreground_package", unknown ? JSONObject.NULL : foregroundPackage(ws));
        JSONArray silent = new JSONArray();
        for (AccessibilityWindowInfo w : ws) if (isUnnamed(w)) silent.put(w.getId());
        if (silent.length() > 0) out.put("windows_not_answering", silent);
        if (blackScreen != null) out.put("black_screen", true);
        out.put("ime_visible", imeBounds(ws) != null);
        int[] size = screenSize();
        out.put("screen_size", new JSONArray().put(size[0]).put(size[1]));
        out.put("panel", FoldDisplay.panel(size[0], size[1]));
        out.put("rotation", (displayRotation() & 3) * 90);
        out.put("windows", windowsJson(ws, 5));
        // What the system actually granted this service, as opposed to what the XML asks for.
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            if (Build.VERSION.SDK_INT >= 31) out.put("accessibility_tool", info.isAccessibilityTool());
            if (Build.VERSION.SDK_INT >= 33) {
                out.put("ime_editor", (info.flags & AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR) != 0
                        && getInputMethod() != null);
            }
        }
    }

    /** Polls until pkg is the foreground app, or it is clear that it will not be soon (see {@link #waitForStart}). */
    boolean waitForForeground(String pkg, Snapshot before, long maxMs) {
        return waitForStart(() -> pkg.equals(foregroundPackage()), before, maxMs) == Started.UP;
    }

    /** The same, but with the package that pkg shows: itself, or another one ({@link #pageOf}), or null. */
    String waitForPageOf(String pkg, Snapshot before, long maxMs) {
        Started s = waitForStart(() -> pkg.equals(foregroundPackage()), before, maxMs);
        return s == Started.UP ? pkg : s == Started.OTHER ? pageOf(before) : null;
    }

    /**
     * The app in front as a page of the app that was just started, or null when it cannot be told to be
     * one. The search of the settings, a file picker or a browser tab is part of the app that opened it
     * and belongs to another package. An app of its own that was on the screen before may be just that.
     */
    private String pageOf(Snapshot before) {
        String front = frontApp();
        if (front == null || front.equals(getPackageName()) || front.equals(homePackage())) return null;
        if (Prefs.sensitiveGuardEnabled(this) && Prefs.sensitiveApps(this).covers(front)) return null;
        Snapshot now = snapshot();
        if (asks(windowsSafe(), front)) return now.sameWindow(before) ? front : null;
        return !before.apps.contains(now.windowId) || getPackageManager().getLaunchIntentForPackage(front) == null
                ? front : null;
    }

    /** Whether front is Android with a question. A page of the settings about permissions fills the screen, a prompt never does. */
    private boolean asks(List<AccessibilityWindowInfo> ws, String front) {
        if (front == null || !SYSTEM_QUESTIONS.contains(front)) return false;
        if (!front.endsWith(".permissioncontroller")) return true;
        Rect b = boundsOf(largestWindow(ws, front));
        int[] size = screenSize();
        return b == null || !b.contains(0, 0, size[0], size[1]);
    }

    private String homePackage() {
        ResolveInfo home = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return home == null || home.activityInfo == null ? null : home.activityInfo.packageName;
    }

    /** How waiting for an app that was started ended: it is up, Android asks something, another app stays in front. */
    private enum Started { UP, ASKED, OTHER, TOO_LATE }

    /**
     * Polls after an app was started until up says that it is there. Gives up before maxMs when
     * Android asks something instead, since that stays until somebody answers, and when another
     * app has been in front without any change for {@link #changeWaitMs}, since an app that only takes
     * its time would have replaced it with its own (still empty) window by then. The home screen says
     * nothing about that: what was started may be on its way for longer.
     *
     * @param before the screen before the start: a question that was already there says nothing
     */
    private Started waitForStart(BooleanSupplier up, Snapshot before, long maxMs) {
        return waitForStart(up, null, before, maxMs);
    }

    /** @param slow another app that says nothing by staying in front; or null */
    private Started waitForStart(BooleanSupplier up, String slow, Snapshot before, long maxMs) {
        opened = true;
        long end = now() + maxMs;
        long since = now();
        Snapshot last = before;
        String homePkg = homePackage();
        while (true) {
            if (up.getAsBoolean()) return Started.UP;
            long t = now();
            if (t >= end) return Started.TOO_LATE;
            List<AccessibilityWindowInfo> ws = windowsSafe();
            String front = listedApp(ws);
            Snapshot s = snapshot(ws, activeRoot(0), false);
            if (front == null || front.equals(homePkg) || front.equals(slow) || !s.sameWindow(last)) since = t;
            last = s;
            if (asks(ws, front) && !s.sameWindow(before)) return Started.ASKED;
            if (t - since >= changeWaitMs(SettleMode.NORMAL)) return Started.OTHER;
            sleep(Math.min(60, Math.max(1, end - t)));
        }
    }

    /** Polls until pkg shows what was handed to it, also when it was in front before. Ends early as above. */
    boolean waitForHandover(String pkg, Snapshot before, long maxMs) {
        return waitForStart(() -> {
            List<AccessibilityWindowInfo> ws = windowsSafe();
            return pkg.equals(listedApp(ws))
                    && (!pkg.equals(before.fgPkg) || !snapshot(ws, activeRoot(0), false).sameWindow(before));
        }, before, maxMs) == Started.UP;
    }

    /**
     * Polls until pkg, started with all its pages closed, shows its start page. The page it had can stay in
     * front until then, and one that was under a dialog can come up again: only a window opened since counts.
     */
    boolean waitForStartPage(String pkg, Snapshot before, long maxMs) {
        return waitForStart(() -> newWindowOf(pkg, before) >= 0, pkg, before, maxMs) == Started.UP;
    }

    /** The window pkg is in front with, unless it was there before, also behind the home screen; otherwise -1. */
    int newWindowOf(String pkg, Snapshot before) {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        AccessibilityWindowInfo w = pkg.equals(listedApp(ws)) ? largestWindow(ws, pkg) : null;
        return w == null || w.getId() <= before.newest ? -1 : w.getId();
    }

    /** The app in front by the windows listed right now, or null while there is none. */
    String frontApp() {
        return listedApp(windowsSafe());
    }

    /**
     * Polls until a, which was just started, and b share the screen; ends early as {@link #waitForStart}
     * does. Gives the package that a shows there: itself, or another one ({@link #pageOf}), or null.
     *
     * @param asked gets whether Android asks something instead
     */
    String waitForSplit(String a, String b, Snapshot before, long maxMs, boolean[] asked) {
        long end = now() + maxMs;
        Started s;
        do {
            s = waitForStart(() -> sideBySide(a, b) != null, before, Math.max(0, end - now()));
            // Its first page can be gone at once, for the next one or for a question.
        } while (s == Started.UP && sideBySide(a, b) == null && now() < end);
        asked[0] = s == Started.ASKED;
        if (s == Started.UP) return a;
        String page = s == Started.OTHER ? pageOf(before) : null;
        return page != null && sideBySide(page, b) != null ? page : null;
    }

    /** Whether pkg is in front and shares the screen with no other app. */
    boolean inFrontAlone(String pkg) {
        return pkg.equals(frontApp()) && besideOthersNow(pkg) == null;
    }

    /**
     * Hands the focus to the window of pkg, one of two apps side by side, without starting or touching
     * anything in it: Android moves the focus to the app an accessibility action is for, and there is
     * nothing to scroll into view at the top of a window.
     *
     * @return the window when it did not get the focus, or null
     */
    Integer focusApp(String pkg) {
        AccessibilityWindowInfo w = largestWindow(windowsSafe(), pkg);
        if (w == null || w.isActive()) return null;
        AccessibilityNodeInfo root = Ask.root(w);
        try {
            if (root != null) act(root, AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        } catch (BridgeException e) {
            return w.getId();
        }
        for (long end = now() + 1000; now() < end; sleep(40)) if (pkg.equals(frontApp())) return null;
        return w.getId();
    }

    /**
     * The windows of a and b, in this order, when both are on screen and neither covers the other;
     * otherwise null. An app under a floating window, or one that is only fading out, is not beside it.
     */
    JSONArray sideBySide(String a, String b) {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        AccessibilityWindowInfo wa = largestWindow(ws, a), wb = largestWindow(ws, b);
        if (wa == null || wb == null) return null;
        Rect ra = new Rect(), rb = new Rect();
        wa.getBoundsInScreen(ra);
        wb.getBoundsInScreen(rb);
        if (ra.isEmpty() || rb.isEmpty() || Rect.intersects(ra, rb)) return null;
        try {
            return new JSONArray().put(windowInfoJson(wa, null)).put(windowInfoJson(wb, null));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Refuses to put a and b side by side while a protected app or DroidPod's own screen shares the screen
     * with another app: its owner opened it there, and the new pair would take its place.
     */
    void guardNeighbour(String a, String b) throws BridgeException {
        if (sideBySide(a, b) != null) return; // nothing is opened then
        SensitiveApps apps = Prefs.sensitiveGuardEnabled(this) ? Prefs.sensitiveApps(this) : SensitiveApps.of("");
        for (AccessibilityWindowInfo w : windowsSafe()) {
            String pkg = windowPackage(w);
            boolean own = getPackageName().equals(pkg);
            if (pkg == null || !own && !apps.covers(pkg) || besideOthersNow(pkg) == null) continue;
            throw own ? BridgeException.guarded("protected_ui", "DroidPod's own screen is open beside another app.")
                    : BridgeException.blockedApp(pkg);
        }
    }

    /**
     * Where pkg is when it shares the screen with another app beside it, otherwise null. While apps
     * change places a window can be missing for a moment, so two looks have to agree.
     */
    Rect besideOthers(String pkg) {
        Rect r = besideOthersNow(pkg);
        for (int i = 0; i < 5; i++) {
            sleep(100);
            Rect again = besideOthersNow(pkg);
            if (Objects.equals(r, again)) break;
            r = again;
        }
        return r;
    }

    /**
     * Where pkg is when it has a part of a shared screen for itself, otherwise null. A window that floats
     * over another app (picture-in-picture, a pop-up) is no such part, and DroidPod's own is not operated.
     */
    Rect partOf(String pkg) {
        if (getPackageName().equals(pkg) || besideOthersNow(pkg) == null) return null;
        Rect r = besideOthers(pkg);
        return r == null || floats(pkg) ? null : r;
    }

    /** Whether an app window of pkg is on the screen. */
    boolean isListed(String pkg) {
        return largestWindow(windowsSafe(), pkg) != null;
    }

    private boolean floats(String pkg) {
        List<AccessibilityWindowInfo> ws = windowsSafe(); // topmost first
        AccessibilityWindowInfo own = largestWindow(ws, pkg);
        for (int i = ws.indexOf(own) + 1; own != null && i < ws.size(); i++) {
            AccessibilityWindowInfo w = ws.get(i);
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !pkg.equals(windowPackage(w))
                    && Rect.intersects(boundsOf(own), boundsOf(w))) return true;
        }
        return false;
    }

    private Rect besideOthersNow(String pkg) {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        AccessibilityWindowInfo own = largestWindow(ws, pkg);
        if (own == null) return null;
        Rect r = new Rect(), o = new Rect();
        own.getBoundsInScreen(r);
        // An app can show two pages of its own side by side, with nothing between them to divide the screen.
        int[][] dividers = dividers(ws);
        boolean divided = dividers.length > 0;
        // The other half can be without a window for a moment, while its app opens or changes its screen.
        if (divided && WindowSlots.endsAtDividers(r.left, r.top, r.right, r.bottom, dividers)) return r;
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || getPackageName().equals(windowPackage(w))) continue;
            if (!divided && pkg.equals(windowPackage(w))) continue;
            w.getBoundsInScreen(o);
            if (!o.isEmpty() && !Rect.intersects(r, o)) return r;
        }
        return null;
    }

    /** The largest app window in which pkg shows something, or null. */
    private AccessibilityWindowInfo largestWindow(List<AccessibilityWindowInfo> ws, String pkg) {
        AccessibilityWindowInfo best = null;
        Rect r = new Rect();
        long most = -1;
        for (AccessibilityWindowInfo w : ws) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !pkg.equals(windowPackage(w)) || !hasContent(w)) continue;
            w.getBoundsInScreen(r);
            long area = (long) r.width() * r.height();
            if (area > most) {
                most = area;
                best = w;
            }
        }
        return best;
    }

    /** Polls until the active window or foreground app differs from before. */
    public boolean waitForChange(Snapshot before, long maxMs) {
        long end = now() + maxMs;
        while (true) {
            Snapshot s = snapshot();
            if (!s.sameWindow(before) || !eq(s.fgPkg, before.fgPkg)) return true;
            if (now() >= end) return false;
            sleep(Math.min(60, Math.max(1, end - now())));
        }
    }

    /**
     * Finishes a link that should end in pkg: waits until pkg is in front and
     * still there once the screen has settled, then reports launched and the
     * screen. Only a window that is listed right now counts: while apps change
     * places there is none, and {@link #foregroundPackage} names the old app.
     *
     * @param direct Android gives the link to pkg itself; otherwise another app, such as a browser, comes first
     */
    void finishLink(JSONObject out, Snapshot before, JSONObject p, String pkg, boolean direct, long end)
            throws Exception {
        SettleMode mode = parseSettle(p, true);
        boolean settle = wantsSettle(p, mode);
        boolean settled = false;
        boolean launched = false;
        boolean moved = true;
        if (pkg.equals(before.fgPkg)) {
            // In front already, which says nothing yet about the link.
            if (direct) waitForChange(before, Math.min(changeWaitMs(mode), end - now()));
            else moved = waitToGiveWay(pkg, before, end);
        }
        while (moved && !launched) {
            settled = false;
            if (!waitForWindow(pkg, end)) break;
            if (settle) {
                settleForAction(now(), mode, true, null);
                settled = true;
            }
            launched = pkg.equals(listedApp(windowsSafe()));
            if (now() >= end) break;
        }
        out.put("launched", launched);
        finishAction(out, before, now(), p, settled);
    }

    /** Polls until a window of pkg is the app window in front. */
    private boolean waitForWindow(String pkg, long end) {
        while (true) {
            if (pkg.equals(listedApp(windowsSafe()))) return true;
            if (now() >= end) return false;
            sleep(Math.min(60, Math.max(1, end - now())));
        }
    }

    /**
     * For a link that another app opens while pkg is in front: polls until pkg
     * has made way, so that it being in front afterwards means it came back.
     * That other app can be gone again between two polls; pkg then counts as
     * back once it has stayed for a moment after it was gone, or in another
     * window. False when pkg never moved.
     */
    private boolean waitToGiveWay(String pkg, Snapshot before, long end) {
        boolean gone = false;
        long backAt = 0;
        while (true) {
            List<AccessibilityWindowInfo> ws = windowsSafe();
            Snapshot s = snapshot(ws, activeRoot(0), false);
            String app = listedApp(ws);
            if (app == null) {
                gone = true;
                backAt = 0;
            } else if (!pkg.equals(app)) {
                return true;
            } else if (gone || (pkg.equals(s.rootPkg) && s.windowId != before.windowId)) {
                if (backAt == 0) backAt = now();
                if (now() - backAt >= GIVE_WAY_MS) return true;
            }
            if (now() >= end) return false;
            sleep(Math.min(60, Math.max(1, end - now())));
        }
    }

    /** The longest that a click waits for the page behind a link, with all that happens before that is on its way. */
    private static final long LINK_WAIT_MS = 8000;

    /** How long a link may take to change the screen. */
    static long changeWaitMs(SettleMode mode) {
        return mode == SettleMode.FAST ? 1200 : 2500;
    }

    private static boolean wantsSettle(JSONObject p, SettleMode mode) {
        return (p.optBoolean("return_tree", true) || Boolean.TRUE.equals(p.opt("return_screenshot"))
                || hasExplicitSettle(p)) && mode != SettleMode.NONE;
    }

    /** The longest that settling and reading the screen normally take in {@link #finishAction}. */
    static long finishReserveMs(JSONObject p) throws BridgeException {
        SettleMode mode = parseSettle(p, true);
        long settle = !wantsSettle(p, mode) ? 0 : mode == SettleMode.FAST ? FAST_SETTLE_MAX_MS : SETTLE_MAX_MS;
        return settle + (p.optBoolean("return_tree", true) ? TREE_RESERVE_MS : 100);
    }

    // ---------------------------------------------------------------- generations

    private static final class Entry {
        AccessibilityNodeInfo node;
        String cls;
        String resId;
        String text;
        String desc;
        boolean volatileText;
        /** {@link ScreenTree.N#row} when the node got its id, and its {@link ScreenTree.N#rowUp}. */
        ScreenTree.Row row;
        int rowUp;

        /** Whether d, read just now, still shows what this entry recorded (the check resolveNode makes). */
        boolean shows(ScreenTree.N d) {
            return d.cls.equals(cls) && d.resId.equals(resId) && d.desc.equals(desc)
                    && (volatileText || d.text.equals(text))
                    && (row == null || row.isStill(d.row != null && d.rowUp == rowUp ? d.row : ScreenTree.rowNow(d.node, rowUp)));
        }
    }

    /**
     * One captured tree. node_id = gen * 1000 + index, so an id from an older
     * tree can never resolve against a newer one.
     */
    private static final class Generation {
        final int gen;
        final int windowId;
        /** {@link #inputSeq} when the tree was taken: an unscoped input since then means a fresh tree. */
        final long inputMark;
        /** Inputs sent to this window since the tree was taken. */
        final long windowMark;
        /** Whether this tree was captured for a named window rather than the active one. */
        final boolean scoped;
        /** The window the tree was taken of; null for a tree with no nodes. */
        final Snapshot snap;
        final List<Entry> entries = new ArrayList<>();
        final Map<AccessibilityNodeInfo, Integer> index = new HashMap<>();
        /** {@link InputPauseGuard#inputs} before the tree was read, for the client that read it. */
        long inputs;
        String client = "";
        /** The same for all inputs, whoever sent them. */
        long allInputs;
        /** The tree of the same window before this one, of any client, when no input lies between them; else null. */
        volatile Generation older;
        /** What the tree and the windows looked like, in one number; 0 when not all of it was read. */
        long look;
        /** The same of what is in a web page, alone; and of what is outside of it whether something loads, and how much else. */
        long page;
        /** The progress bar, which is there only once the old page is gone in Samsung Internet. */
        boolean progress;
        /** Which web page it is, and its title; 0 without one. */
        long document;
        boolean loads;
        long around;
        /** How much is said outside of it, without the browser's bars: those come and go with the keyboard and with a scroll. */
        long said;
        /** When the reading of this tree began. */
        long at;
        /** Which of its nodes is the field with the focus; 0 for none. */
        long field;
        /** The last input to this window led to a tree that looked like the one before it, and it still does. */
        volatile boolean unchanged;
        /** Where the last click in its page went that was waited for in vain, or null. */
        volatile int[] vain;
        /** The window's web page has something to read in it, or had when it was last not empty. */
        boolean hadPage;

        Generation(int gen, int windowId) {
            this(gen, windowId, -1, 0, false, null);
        }

        Generation(int gen, int windowId, long inputMark, Snapshot snap) {
            this(gen, windowId, inputMark, 0, false, snap);
        }

        Generation(int gen, int windowId, long inputMark, long windowMark, boolean scoped, Snapshot snap) {
            this.gen = gen;
            this.windowId = windowId;
            this.inputMark = inputMark;
            this.windowMark = windowMark;
            this.scoped = scoped;
            this.snap = snap;
        }

        /** @param all {@link #look} of it, with the windows */
        void looks(long[] of, long all) {
            look = of[0] == 0 ? 0 : all;
            field = of[1];
            page = of[4];
            loads = of[5] != 0;
            progress = (of[5] & 1) != 0;
            around = of[6];
            document = of[7];
            said = of[8];
        }

        /** Takes over what other looked like, but for whether it loaded. */
        void looksLike(Generation other) {
            look = other.look;
            page = other.page;
            field = other.field;
            around = other.around;
            said = other.said;
        }

        /**
         * The id of n in this tree. A node recorded earlier keeps its id
         * while it shows the same content; a view that changed in place
         * (async update, a recycled row) gets a new id, and the old one is
         * retired so it fails as stale_node. -1 when the tree is full.
         */
        synchronized int idFor(ScreenTree.N n) {
            Integer known = index.get(n.node);
            if (known != null) {
                Entry old = get(known);
                if (old != null && old.shows(n)) return known;
                entries.set(known % IDS_PER_GEN - 1, null);
                index.remove(n.node);
            }
            if (entries.size() >= IDS_PER_GEN - 1) return -1;
            Entry e = new Entry();
            e.node = n.node;
            e.cls = n.cls;
            e.resId = n.resId;
            e.text = n.text;
            e.desc = n.desc;
            // Field contents change as the agent types; that is not a recycled view.
            e.volatileText = n.editable || n.password;
            if (n.row != null) n.row.nameAmongOthers();
            e.row = n.row;
            e.rowUp = n.rowUp;
            entries.add(e);
            int id = gen * IDS_PER_GEN + entries.size();
            index.put(n.node, id);
            return id;
        }

        synchronized Entry get(int id) {
            if (id / IDS_PER_GEN != gen) return null;
            int idx = id % IDS_PER_GEN;
            return idx >= 1 && idx <= entries.size() ? entries.get(idx - 1) : null;
        }

        /** Whether next shows the same window with no input in between, so that the ids of both are good. */
        boolean leadsTo(Generation next) {
            return snap != null && next.snap != null && scoped == next.scoped && windowId == next.windowId
                    && (client.equals(next.client) ? inputs == next.inputs : isStill()) && snap.sameWindow(next.snap) && eq(snap.fgPkg, next.snap.fgPkg);
        }

        /** Whether no input has gone out since that can have changed what its client saw. */
        private boolean isStill() {
            return inputs == InputPauseGuard.inputs(scoped ? windowId : -1, client);
        }

        /** The tree that holds an id: this one or, until the next input that can have changed it, one before it. */
        Generation holding(int id) {
            if (get(id) != null) return this;
            for (Generation g = older; g != null; g = g.older) if (g.get(id) != null) return g.isStill() ? g : null;
            return null;
        }

        /** How many more ids this tree can give. */
        synchronized int free() {
            return IDS_PER_GEN - 1 - entries.size();
        }
    }

    private volatile Generation current;
    /** The latest window-scoped tree of each window, kept beside the active window's so two agents' node_ids stay valid. */
    private final ConcurrentHashMap<Integer, Generation> scopedCurrent = new ConcurrentHashMap<>();
    private final Object genLock = new Object();
    private int genNext = -1;
    private int genLimit = -1;
    /** Counts inputs sent (RpcDispatcher calls {@link #noteInput} before each). */
    private final AtomicLong inputSeq = new AtomicLong();
    /** Per-window input counters, so an input in one split-screen window leaves the other's ids valid. */
    private final ConcurrentHashMap<Integer, AtomicLong> windowInputSeq = new ConcurrentHashMap<>();

    /** An unscoped input is about to run: every tree becomes stale. */
    public void noteInput() {
        inputSeq.incrementAndGet();
    }

    /** An input scoped to windowId is about to run: only trees of that window become stale. */
    public void noteInput(int windowId) {
        if (windowId < 0) {
            inputSeq.incrementAndGet();
            return;
        }
        AtomicLong mark = windowInputSeq.get(windowId);
        if (mark == null) {
            AtomicLong fresh = new AtomicLong();
            mark = windowInputSeq.putIfAbsent(windowId, fresh);
            if (mark == null) mark = fresh;
        }
        mark.incrementAndGet();
    }

    long windowMark(int windowId) {
        AtomicLong mark = windowInputSeq.get(windowId);
        return mark == null ? 0 : mark.get();
    }

    /**
     * The latest tree when a read-only lookup (find) may add to it instead of
     * starting a new one, so the node_ids an earlier find or read returned
     * stay valid: the same active window and foreground app, no input since
     * it was taken, and no protected app on screen. Otherwise null. Ids keep
     * their own check (resolveNode), so a node that changed is still stale.
     */
    private Generation reusableGeneration(List<AccessibilityWindowInfo> ws, AccessibilityNodeInfo root, boolean scoped) {
        Generation g = scoped ? scopedCurrent.get(root == null ? -1 : root.getWindowId()) : current;
        if (g == null || g.snap == null || root == null || g.windowId != root.getWindowId()) return null;
        if (g.scoped != scoped) return null;
        if (g.inputMark != inputSeq.get() || g.windowMark != windowMark(g.windowId)) return null;
        Snapshot now = snapshot(ws, root, scoped);
        if (!g.snap.sameWindow(now) || !eq(g.snap.fgPkg, now.fgPkg)) return null;
        if (sensitiveOnScreen(ws) != null) return null;
        return g;
    }

    /** Generation numbers are reserved in persisted blocks so ids stay unique across restarts. */
    private int nextGen() {
        synchronized (genLock) {
            if (genNext < 0 || genNext >= genLimit) {
                SharedPreferences sp = getSharedPreferences(Prefs.PREFS, MODE_PRIVATE);
                int base = sp.getInt(KEY_GEN_BASE, 1);
                if (base < 1 || base >= GEN_MOD) base = 1;
                genNext = base;
                genLimit = base + GEN_BLOCK;
                sp.edit().putInt(KEY_GEN_BASE, genLimit >= GEN_MOD ? 1 : genLimit).apply();
            }
            return genNext++;
        }
    }

    private static BridgeException stale(int nodeId, String why) {
        return BridgeException.notSent("stale_node", "node_id " + nodeId + " is stale: " + why).withScreen();
    }

    /** The same for a node of the tree g, with what lies over the app now, if that is something of Android's. */
    private BridgeException covered(Generation g, int nodeId, String why) {
        // A window that is still there is not what lies under it.
        boolean there = g.scoped && windowById(g.windowId) != null;
        return stale(nodeId, why).put("hint", there ? null : inFrontHint(getActiveRoot()));
    }

    /**
     * What to say of something that is not in the window in front, root's, when that is Android with a question, the
     * notification shade or another panel; else null. The caller may have meant that window all the same.
     */
    private String inFrontHint(AccessibilityNodeInfo root) {
        if (root == null) return null;
        if (asks(windowsSafe(), str(root.getPackageName()))) return ASKS_HINT;
        return panelHint(windowById(root.getWindowId()));
    }

    private static final String ASKS_HINT = "Android asks something in front of the app: that has to be answered first."
            + " If you meant one of its buttons, take the exact text from the screen as it is now.";

    /**
     * Turns a node_id back into a live node, or fails with stale_node when the
     * id is from an older tree, the node left the active window, or the view
     * was recycled for other content (RecyclerView / LazyColumn).
     */
    private Generation generationHolding(int nodeId) {
        Generation g = current;
        Generation holding = g == null ? null : g.holding(nodeId);
        if (holding != null) return holding;
        for (Generation sg : scopedCurrent.values()) {
            holding = sg == null ? null : sg.holding(nodeId);
            if (holding != null) return holding;
        }
        return null;
    }

    /** How many trees of one window keep their ids: a client that reads twice still uses those of the first. */
    private static final int KEPT_TREES = 4;

    private void storeGeneration(Generation g, boolean scoped) {
        synchronized (genLock) {
            boolean ofWindow = scoped && g.windowId >= 0;
            Generation before = ofWindow ? scopedCurrent.get(g.windowId) : current;
            // An input beside this window ends only the trees of the client that sent it.
            while (before != null && !before.leadsTo(g)) before = before.older;
            if (before != null) {
                g.older = before;
                Generation last = before;
                for (int kept = 2; kept < KEPT_TREES && last.older != null; kept++) last = last.older;
                last.older = null;
            }
            if (ofWindow) scopedCurrent.put(g.windowId, g);
            else current = g;
        }
    }

    /** Drops window trees whose window has closed, so the map stays as small as the screen. */
    private void pruneScopedGenerations(List<AccessibilityWindowInfo> ws) {
        if (scopedCurrent.isEmpty()) return;
        java.util.Set<Integer> live = new java.util.HashSet<>();
        for (AccessibilityWindowInfo w : ws) live.add(w.getId());
        scopedCurrent.keySet().removeIf(id -> !live.contains(id));
    }

    private AccessibilityNodeInfo resolveNode(int nodeId) throws BridgeException {
        return resolveNode(nodeId, null, null);
    }

    /**
     * @param scrolled the caller's input needs the node in view: one that a web page still has out of view is scrolled
     *         to, and this gets whether the page took that; or null
     * @param only the window the call names, the only one it may scroll in; or null
     */
    private AccessibilityNodeInfo resolveNode(int nodeId, boolean[] scrolled, AccessibilityWindowInfo only) throws BridgeException {
        Generation g = generationHolding(nodeId);
        Entry e = g == null ? null : g.get(nodeId);
        if (e == null) throw stale(nodeId, "it does not belong to the latest tree");
        AccessibilityNodeInfo n = e.node;
        if (!Ask.refresh(n)) throw covered(g, nodeId, "the node is gone");
        boolean away = !n.isVisibleToUser();
        if (away && (scrolled == null || !TouchPoint.ofChrome(n) || only != null && only.getId() != n.getWindowId())) throw covered(g, nodeId, OUT_OF_VIEW);
        if (g.scoped) {
            if (g.windowId != n.getWindowId() || windowById(n.getWindowId()) == null) {
                throw covered(g, nodeId, "its window is gone");
            }
        } else {
            AccessibilityNodeInfo root = getActiveRoot();
            if (root == null || root.getWindowId() != n.getWindowId()) {
                throw covered(g, nodeId, "its window is no longer the active window");
            }
        }
        // Before the content: an old id can point into a row that has become a protected app's.
        ShadeRows.refuse(this, n);
        // Also before a scroll, which must not go to another row that is in this view now.
        if (!e.shows(ScreenTree.describe(n))) throw stale(nodeId, OTHER_CONTENT);
        if (!away) return n;
        scrolled[0] |= bringIntoView(n);
        if (!Ask.refresh(n)) throw stale(nodeId, "the node is gone");
        if (!n.isVisibleToUser() || inClosedSection(n)) throw stale(nodeId, OUT_OF_VIEW);
        if (!e.shows(ScreenTree.describe(n))) throw stale(nodeId, OTHER_CONTENT);
        return n;
    }

    /**
     * n, when it is in the window that the call named, if any. A selector looks that one up by itself: when another has
     * taken its place by then, the call ends as for a window that went, and the dispatcher begins it anew in the next one.
     *
     * @param byId the client named n, so it named the wrong window
     */
    private AccessibilityNodeInfo inNamed(AccessibilityWindowInfo win, AccessibilityNodeInfo n, boolean byId) throws BridgeException {
        if (win == null || n.getWindowId() == win.getId()) return n;
        if (byId) throw BridgeException.notSent("invalid_args", "node_id is not in the requested window.");
        throw BridgeException.notSent("window_not_found", "Another window took the place of the named one during the call.")
                .put("windows", windowsJson(windowsSafe(), 5));
    }

    /**
     * Whether a web page that was just scrolled to n has it in a closed section. Chrome then calls it visible, with
     * bounds that reach from the line the section has become into what comes before and after it, and a tap goes there.
     */
    private boolean inClosedSection(AccessibilityNodeInfo n) {
        Rect b = new Rect(), before = new Rect(), after = new Rect();
        n.getBoundsInScreen(b);
        Set<AccessibilityNodeInfo> around = new HashSet<>();
        for (AccessibilityNodeInfo up = n; up != null && around.size() < 64; up = Ask.parent(up)) around.add(up);
        AccessibilityNodeInfo block = blockOf(n);
        boolean[] past = {false};
        walk(rootOf(n.getWindowId()), k -> {
            past[0] |= k.equals(n);
            if (around.contains(k) || Visibility.isOffscreen(k) || !TouchPoint.ofChrome(k)) return true;
            String[] td = shownText(k);
            Rect r = new Rect();
            k.getBoundsInScreen(r);
            if (r.isEmpty() || b.contains(r) || !k.isClickable() && !k.isEditable() && (td[0] + td[1]).trim().isEmpty()) return true;
            // The pieces of a text share the lines where one ends and the next begins.
            if (Rect.intersects(b, r) && block != null && block.equals(blockOf(k))) return true;
            (past[0] ? after : before).set(r);
            return !past[0];
        });
        int least = b.height() / 8, most = b.height() / 2 + 4;
        int above = before.bottom - b.top, below = b.bottom - after.top;
        boolean over = Rect.intersects(b, before) && before.top < b.top && above >= least && above <= most;
        boolean under = Rect.intersects(b, after) && after.bottom > b.bottom && below >= least && below <= most;
        // One alone tells it only when it reaches to about the middle, where the line is, and is no round button over an edge.
        return over && (under || after.isEmpty() || above >= b.height() * 3 / 8 && isWide(before, b))
                || under && (before.isEmpty() || below >= b.height() * 3 / 8 && isWide(after, b));
    }

    /** Whether r goes along half of b or more. */
    private static boolean isWide(Rect r, Rect b) {
        return Math.min(r.right, b.right) - Math.max(r.left, b.left) >= b.width() / 2;
    }

    private static final Set<String> INLINE = new HashSet<>(Arrays.asList("staticText", "inlineTextBox", "link", "strong", "emphasis",
            "mark", "code", "superscript", "subscript", "abbr", "time"));

    /** What holds the lines that n, a part of a web page, is written in: the paragraph, or n itself. */
    private static AccessibilityNodeInfo blockOf(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo up = n;
        for (int i = 0; i < 8 && up != null && INLINE.contains(String.valueOf(up.getExtras().getCharSequence("AccessibilityNodeInfo.chromeRole"))); i++) up = Ask.parent(up);
        return up;
    }

    /** tsfunnel knows the first by its words and has a hint of its own for it (outOfViewHint). */
    private static final String OUT_OF_VIEW = "the node is no longer visible", OTHER_CONTENT = "the view now shows different content";

    /** The refusal e of an input before which the page was scrolled: that one went out. */
    private static BridgeException afterScroll(BridgeException e) {
        if (!BridgeException.NOT_SENT.equals(e.outcome)) return e;
        return e.put("outcome", BridgeException.SENT).put("scrolled_into_view", true)
                .put("error", e.getMessage().replaceFirst("\\.?$", ". Only the page was scrolled, nothing else was sent."));
    }

    // ---------------------------------------------------------------- tree capture

    private static final class Capture {
        JSONObject screen;
        Snapshot snap;
        Generation tree;
        /** The last tree of this window when that one looked just the same, else null. */
        Generation same;
        /** What there is to read is around a web page, which shows nothing. */
        boolean blankPage;
        /** There is a web page that shows something. */
        boolean page;
        /** There was one in the last tree of this window, and it is gone. */
        boolean lostPage;
        /** The windows on the screen, see {@link #windowsLook}; and those beside the keyboard. */
        long windows, apart;

        /** Whether the page seems to be starting still: nothing to read in it, or Android does not list its window yet. */
        boolean isStarting() {
            if ("blocked_app".equals(screen.optString("error")) || screen.has("hidden_protected")) return false;
            return screen.optInt("node_count") == 0 || blankPage || snap.bounds.isEmpty();
        }

        /** So few lines can be all there is around a web page that shows nothing, see {@link #awaitPageBack}. */
        boolean isShort() {
            return !screen.has("error") && screen.optInt("node_count") <= 5;
        }

        String app() {
            return snap.rootPkg.isEmpty() ? snap.fgPkg : snap.rootPkg;
        }
    }

    /**
     * Takes the windows on the screen into what a tree looks like: a popup or a notification opens beside it. DroidPod's
     * own frame does not count, nor does the size of a bar: the taskbar's changes with the focus of a field. And a touch
     * puts its half of a split screen first in the list, and the small handle on that: neither is anything new.
     */
    private long windowsLook(long look, List<AccessibilityWindowInfo> ws) {
        return windowsLook(look, ws, true);
    }

    private long windowsLook(long look, List<AccessibilityWindowInfo> ws, boolean keyboard) {
        int[] size = screenSize();
        long all = 0;
        Map<Integer, Rect> above = new LinkedHashMap<>();
        for (AccessibilityWindowInfo w : ws) {
            String type = windowTypeName(w.getType());
            if (type.equals("overlay") || type.equals("other") || !keyboard && type.equals("ime")) continue;
            Rect b = boundsOf(w);
            if (PinchArea.isBar(w.getType(), b, size[0], size[1])) b.setEmpty();
            all += ScreenTree.mix(1, w.getId(), w.getType(), b.left, b.top, b.right, b.bottom, str(w.getTitle()).hashCode());
            // Which one is on top tells something only where they meet.
            for (Map.Entry<Integer, Rect> a : above.entrySet()) if (Rect.intersects(a.getValue(), b)) all += ScreenTree.mix(2, a.getKey(), w.getId());
            above.put(w.getId(), b);
        }
        return ScreenTree.mix(look, (int) all, (int) (all >>> 32));
    }

    /** The latest tree of a window, whether a call named the window or not; null without one. */
    private Generation latestOf(int windowId) {
        Generation a = current, b = scopedCurrent.get(windowId);
        if (a == null || a.windowId != windowId) return b;
        return b == null || a.gen > b.gen ? a : b;
    }

    /** What every hint begins with that a toast proves wrong (see RpcDispatcher.addToasts). */
    static final String UNCHANGED = "Nothing in the tree has changed so far.";
    static final String UNCHANGED_HINT = UNCHANGED + " If something should have, wait for it or"
            + " take a phone_screenshot before you repeat it: not everything on the screen is in the tree.";
    private static final String SCROLLED_HINT = UNCHANGED + " The page was scrolled to the element first, that is all. If something"
            + " should have, wait for it or take a phone_screenshot before you repeat it.";
    private static final String LOADING_HINT = "The page is the old one so far, and the browser may still be loading the next one: phone_wait for"
            + " what should come before you repeat it.";
    private static final String CHANGED_HINT = "The page has changed, and the browser is still loading. This can be what came of the input, or the old"
            + " page before the next one: phone_wait for what should come before you repeat it.";
    private static final String UNCHANGED_BEFORE_HINT = "The last input changed nothing in this tree. What it opened can be on"
            + " the screen all the same: take a phone_screenshot.";

    /**
     * Says so when a click, a drag or a step back had its time and the tree is what it was. Where the answer has more to
     * tell, such as the text of a toast, RpcDispatcher takes it out again.
     */
    private void tellUnchanged(JSONObject out, Snapshot before, Capture cap, JSONObject p) throws Exception {
        if (cap == null || cap.same == null || before == null || parseSettle(p, true) != SettleMode.NORMAL) return;
        if (cap.same.allInputs != before.inputs) return; // an input in between can have changed what this one changed back
        // The tree is of the app in front, and the click went to a window that opened over it since: that one is closed now.
        if (before.look != 0 && before.look != cap.windows) {
            cap.tree.unchanged = false;
            return;
        }
        out.put("tree_unchanged", true);
        // Said once, not after each line drawn on a canvas.
        boolean elsewhere = before.click != null && !Arrays.equals(before.click.at, cap.same.vain);
        if ((!cap.same.unchanged || elsewhere) && !out.has("hint") && !Boolean.TRUE.equals(p.opt("return_screenshot"))) out.put("hint", UNCHANGED_HINT);
        cap.tree.unchanged = true;
    }

    public JSONObject captureScreen(JSONObject p) throws Exception {
        return capture(p).screen;
    }

    private Capture capture(JSONObject p) throws Exception {
        return capture(p, targetWindow(p, false), p);
    }

    /** @param named what target was asked for as (see {@link #windowInfoJson}), or null */
    private Capture capture(JSONObject p, AccessibilityWindowInfo target, JSONObject named) throws Exception {
        if (LegacyScreenCapture.consentPending()) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod is asking for screenshot permission on the phone.");
        }
        boolean compact = !"json".equals(p.optString("format", "compact"));
        boolean onlyInteractive = p.optBoolean("only_interactive", true);

        if (beforeRead() && target != null) {
            // Where it was before the phone was turned.
            AccessibilityWindowInfo there = windowById(target.getId());
            if (there != null) target = there;
        }
        String client = InputPauseGuard.client();
        long inputs = InputPauseGuard.inputs(target == null ? -1 : target.getId(), client), allInputs = InputPauseGuard.inputs(-1, "");
        AccessibilityNodeInfo root = target != null ? windowRoot(target) : getActiveRoot();
        // After the root, which can take a moment to come: the guard below has to see the window it is in.
        List<AccessibilityWindowInfo> ws = windowsSafe();
        ScreenLayout.readsApps(AppWindows.list(appWindows(ws)));
        boolean scoped = target != null;
        int targetedId = target != null ? target.getId() : -1;
        pruneScopedGenerations(ws);
        Capture cap = new Capture();
        cap.snap = snapshot(ws, root, scoped);

        JSONObject screen = new JSONObject();
        cap.screen = screen;
        screen.put("format", compact ? "compact" : "json");
        screen.put("package", cap.snap.fgPkg);
        if (root != null && !cap.snap.rootPkg.isEmpty() && !cap.snap.rootPkg.equals(cap.snap.fgPkg)) {
            screen.put("tree_package", cap.snap.rootPkg);
        }
        // guardScreen refuses every input here, so the tree says at once that its buttons are the owner's.
        if (root != null && BridgeService.PACKAGE.equals(cap.snap.rootPkg)) screen.put("owner_only", true);
        screen.put("screen_on", isScreenOn());
        if (blackScreen != null) screen.put("black_screen", true);
        screen.put("is_locked", isLocked());
        screen.put("ime_visible", imeBounds(ws) != null);
        screen.put("windows", windowsJson(ws, 5));
        if (target != null) screen.put("window", windowInfoJson(target, named));

        // Every tree a client ever receives is built here, so this one check
        // also covers the screen an allowed input led into (a tap on a
        // launcher icon, a link, the back button).
        String blocked = sensitiveOnScreen(ws);
        if (blocked != null) {
            Generation emptyGen = new Generation(nextGen(), targetedId);
            storeGeneration(emptyGen, scoped);
            screen.put("truncated", false);
            screen.put("node_count", 0);
            screen.put("error", "blocked_app");
            screen.put("blocked_package", blocked);
            if (compact) screen.put("tree", "");
            else screen.put("nodes", new JSONArray());
            return cap;
        }

        if (root == null) {
            Generation emptyGen = new Generation(nextGen(), targetedId);
            storeGeneration(emptyGen, scoped);
            screen.put("truncated", false);
            screen.put("node_count", 0);
            screen.put("error", isScreenOn() ? "no_active_window" : "screen_off");
            if (compact) screen.put("tree", "");
            else screen.put("nodes", new JSONArray());
            return cap;
        }

        boolean[] truncated = new boolean[2];
        int[] hidden = {0};
        long[] look = new long[ScreenTree.LOOKS];
        long begun = now();
        List<ScreenTree.N> kept = ScreenTree.lines(root, onlyInteractive, truncated, hidden, look,
                pkg -> OwnPages.isBrowser(getPackageManager(), pkg));

        int omitted = 0;
        int limit = Math.max(10, Math.min(p.optInt("max_nodes", defaultLines(root, scoped)), 300));
        if (kept.size() > limit) {
            omitted = kept.size() - limit;
            kept = ScreenTree.trim(kept, limit, screenSize()[1]);
            truncated[0] = true;
        }

        Generation g = new Generation(nextGen(), root.getWindowId(), inputSeq.get(),
                windowMark(root.getWindowId()), scoped, cap.snap);
        g.inputs = inputs;
        g.client = client;
        g.allInputs = allInputs;
        g.at = begun;
        g.looks(look, windowsLook(look[0], ws));
        Generation last = latestOf(g.windowId);
        cap.tree = g;
        cap.blankPage = look[2] != 0;
        cap.page = look[3] != 0;
        // A click on a button takes the focus from the field; one that puts it into a field has done something.
        cap.same = last != null && looksLike(g, last) ? last : null;
        g.unchanged = cap.same != null && last.unchanged;
        if (cap.same != null) g.vain = last.vain;
        cap.lostPage = !cap.page && !cap.blankPage && last != null && last.hadPage;
        cap.windows = windowsLook(1, ws);
        cap.apart = windowsLook(1, ws, false);
        g.hadPage = cap.blankPage ? last != null && last.hadPage
                : kept.stream().anyMatch(n -> !n.cls.equals("WebView") && TouchPoint.ofChrome(n.node));
        StringBuilder lines = new StringBuilder();
        JSONArray nodes = new JSONArray();
        int count = 0;
        for (ScreenTree.N n : kept) {
            int id = g.idFor(n);
            if (id < 0) {
                truncated[0] = true;
                break;
            }
            count++;
            if (compact) {
                if (lines.length() > 0) lines.append('\n');
                ScreenTree.appendLine(lines, id, n);
            } else {
                nodes.put(ScreenTree.nodeJson(id, n));
            }
        }
        storeGeneration(g, scoped);

        screen.put("truncated", truncated[0]);
        screen.put("node_count", count);
        if (omitted > 0) screen.put("omitted", omitted);
        if (truncated[1]) screen.put("app_slow", true);
        // Says only that something was left out, never what.
        if (hidden[0] > 0) screen.put("hidden_protected", hidden[0]);
        if (compact) screen.put("tree", lines.toString());
        else screen.put("nodes", nodes);
        if (!cap.isStarting()) unreadable.remove(cap.app());
        return cap;
    }

    /** How many lines a tree has when the call names no number: an app on the whole inner screen shows about two panes. */
    private int defaultLines(AccessibilityNodeInfo root, boolean scoped) {
        int[] size = screenSize();
        if (scoped || !FoldDisplay.isInner(size[0], size[1])) return 120;
        Rect b = new Rect();
        root.getBoundsInScreen(b);
        return WindowSlots.FULL.equals(WindowSlots.slot(b.left, b.top, b.right, b.bottom, size[0], size[1])) ? 200 : 120;
    }

    /** A selectable target, addressed by an id from the generation attached to the same result. */
    private JSONObject candidateJson(AccessibilityNodeInfo node, String matched, Generation g) throws Exception {
        return candidateJson(node, matched, g, new ScreenTree.Rows());
    }

    private JSONObject candidateJson(AccessibilityNodeInfo node, String matched, Generation g, ScreenTree.Rows rows)
            throws Exception {
        ScreenTree.N n = g == null ? ScreenTree.describe(node) : ScreenTree.describeInRow(node, rows);
        JSONObject o = new JSONObject();
        int id = g == null ? -1 : g.idFor(n);
        if (id > 0) o.put("node_id", id);
        o.put("class", n.cls);
        String text = !n.text.isEmpty() ? n.text : (matched != null ? matched : "");
        if (!text.isEmpty()) o.put("text", clip(text, 120));
        if (!n.desc.isEmpty()) o.put("desc", clip(n.desc, 120));
        if (!n.hint.isEmpty()) o.put("hint", clip(n.hint, 80));
        if (!n.resId.isEmpty()) o.put("res_id", n.resId);
        if (n.password) o.put("password", true);
        Visibility.clip(node, n.b);
        ScreenTree.putBounds(o, n.b, n.offscreen);
        return o;
    }

    /** A text match, reported as the row it belongs to so its id is one the tree shows. */
    private JSONObject matchJson(AccessibilityNodeInfo match, String matched, Generation g) throws Exception {
        AccessibilityNodeInfo row = actionableAncestor(match, false);
        if (row == null) row = match;
        return putState(candidateJson(row, matched, g), row);
    }

    /** What a click on node would turn around: whether it is open or on already, as {@link #find} says it. */
    private JSONObject putState(JSONObject o, AccessibilityNodeInfo node) throws Exception {
        ScreenTree.N n = ScreenTree.describe(node);
        if (n.hidden) return o;
        ControlInfo.putJson(o, n);
        if (!n.checkable && node.isClickable()) n = checkableIn(node, halfArea(node));
        if (n != null && n.checkable && !n.partiallyChecked) o.put("checked", n.checked);
        return o;
    }

    /** A row has fewer nodes than this. */
    private static final int ROW_NODES = 60;

    /**
     * What says whether row is on or chosen: row itself, or the only thing in it that can be checked, such as the radio
     * button beside a label. Null when there is none or more than one, and when row is a whole list or page.
     */
    private static ScreenTree.N checkableIn(AccessibilityNodeInfo row, long half) {
        Rect b = new Rect();
        row.getBoundsInScreen(b);
        if (row.isScrollable() || (long) b.width() * b.height() > half || Ask.isSlow()) return null;
        if (row.isCheckable()) return ScreenTree.describe(row);
        AccessibilityNodeInfo[] only = new AccessibilityNodeInfo[1];
        int[] left = {ROW_NODES};
        boolean all = walk(row, n -> {
            if (!n.isCheckable() || Visibility.isOffscreen(n)) return --left[0] > 0;
            if (only[0] != null) return false;
            only[0] = n;
            return true;
        }, Long.MAX_VALUE);
        ScreenTree.N n = all && only[0] != null ? ScreenTree.describe(only[0]) : null;
        return n == null || n.hidden ? null : n;
    }

    /**
     * For reads that no input preceded: if the screen is in the middle of a
     * transition, let it finish, since a tree taken halfway mixes two screens
     * and reports bounds that are still moving.
     */
    private void steadyScreen(SettleMode mode, Watch watch) {
        // Android drops its copy of a node when the app reports a change. A web page that is only laid out anew reports none.
        if (now() - refreshedAt > COPIES_MS) refreshCache();
        if (mode == SettleMode.NONE) return;
        if (awaitPlace()) refreshCache();
        long t = now();
        int windowMs = mode == SettleMode.FAST ? 80 : 150;
        long structuralAt = lastEvent(true, watch), uiAt = lastEvent(false, watch);
        boolean structuralBusy = structuralAt > 0 && t - structuralAt < windowMs;
        boolean contentBusy = mode == SettleMode.NORMAL && uiAt > 0 && t - uiAt < 150;
        String winSig = windowsSignature(watch, null);
        if (!structuralBusy && !contentBusy && winSig != null) return;
        if (mode == SettleMode.FAST) {
            int quiet = structuralBusy ? 80 : 0;
            int churn = structuralBusy ? 150 : 0;
            settleLayout(t, quiet, churn, 350, true, watch);
        } else if (structuralBusy || winSig == null) {
            int quiet = structuralBusy ? 150 : 0;
            int churn = structuralBusy ? 350 : 0;
            settleLayout(t, quiet, churn, 900, true, watch);
        } else {
            // Content-only events without a structural change: confirm two spaced
            // layout samples agree rather than stalling for a timer or spinner.
            settleLayout(t, 120, 120, 450, true, watch);
        }
    }

    public JSONObject getTree(JSONObject p) throws Exception {
        boolean direct = p.remove(RpcDispatcher.PARAM_DIRECT) != null;
        validateOptions(p, GET_TREE_KEYS, false, "phone_get_tree", null);
        boundedInt(p, "max_nodes", 120, 10, 300, false);
        if (hasValue(p, "format")) {
            Object fmt = p.opt("format");
            if (!(fmt instanceof String) || (!"compact".equals(fmt) && !"json".equals(fmt))) {
                throw BridgeException.failed("invalid_args", "format must be compact or json.");
            }
        }
        SettleMode mode = parseSettle(p, false);
        boolean loading = direct && mode == SettleMode.NORMAL && awaitSubmitted(p);
        if (direct && mode == SettleMode.NORMAL) awaitTapped(p);
        steadyScreen(mode, watch(p));
        Capture cap = capture(p);
        if (mode != SettleMode.NONE && (cap.blankPage || cap.isShort()) && awaitPageBack(rootOf(cap.snap.windowId))) {
            steadyScreen(mode, watch(p));
            cap = capture(p);
        }
        JSONObject out = new JSONObject().put("screen", cap.screen);
        if (cap.blankPage) return out.put("hint", blankPageHint(cap.tree));
        if (loading) return out.put("hint", LOADING_HINT);
        return !cap.page && !cap.screen.has("error") && drawsUntoldPage(rootOf(cap.snap.windowId)) ? out.put("hint", LATE_PAGE_HINT) : out;
    }

    /**
     * Settles after an input and attaches the resulting screen. window_changed
     * and app_changed are observations of what the input led to, not errors.
     */
    public void finishAction(JSONObject out, Snapshot before, long actionAt, JSONObject p) throws Exception {
        finishAction(out, before, actionAt, p, false);
    }

    /** @return the screen it attached, or null */
    private Capture finishAction(JSONObject out, Snapshot before, long actionAt, JSONObject p, boolean alreadySettled)
            throws Exception {
        boolean tree = p.optBoolean("return_tree", true);
        SettleMode mode = parseSettle(p, true);
        boolean wantSettle = wantsSettle(p, mode);
        if (out.has("outcome")) Ask.result(out);
        unwaited.remove(InputPauseGuard.client());
        submits.remove(InputPauseGuard.client());
        // Who asks for no wait at all means it.
        if (tree || wantSettle || mode == SettleMode.NONE || before == null) rushed.remove(InputPauseGuard.client());
        else rushed.put(InputPauseGuard.client(), new long[] {before.windowId, actionAt});
        if (!tree && !wantSettle) {
            refreshCache(); // the next read must not get the state before this input
            pictureWindow(out, before, p);
            return null;
        }
        if (wantSettle && !alreadySettled) {
            try {
                settleForAction(actionAt, mode, true, before == null ? null : before.watch);
            } catch (Ask.AppSlow e) {
                // An app that hangs and was left just now has no say in what is there instead.
                if (e.window < 0 || windowById(e.window) != null) throw e;
                Ask.goOn();
            }
        } else if (tree && !alreadySettled) {
            refreshCache();
        }
        if (wantSettle) {
            if (awaitKeyboard(0) || awaitPlace()) settleForAction(now(), mode, true, before == null ? null : before.watch);
            if (awaitPageFits(before, mode)) settleForAction(now(), SettleMode.FAST, true, before == null ? null : before.watch);
            fieldTouchedAt = 0; // had its time
        }
        if (!tree) {
            pictureWindow(out, before, p);
            return null;
        }
        long read = now();
        Capture cap = captureAfterInput(out, before, p);
        // What it leads to can be a page that is empty still.
        if (cap != null && wantSettle && mode == SettleMode.NORMAL && before != null && before.click != null && before.click.at != null) {
            cap = awaitEffect(cap, out, before, p, changeWaitMs(mode), actionAt, read);
        }
        if (cap != null && wantSettle) cap = awaitPage(cap, out, before, p, changeWaitMs(mode));
        if (cap != null && wantSettle && (p.has("url") || loadsPage(cap))) {
            long most = 2 * changeWaitMs(mode);
            cap = awaitLinkedPage(cap, out, before, p, p.has("url") ? most : Math.min(most, read + LINK_WAIT_MS - now()));
        }
        if (cap != null && cap.lostPage && !out.has("hint") && drawsUntoldPage(rootOf(cap.snap.windowId))) out.put("hint", LATE_PAGE_HINT);
        if (cap == null) return null;
        if (before != null) {
            out.put("window_changed", !before.sameWindow(cap.snap));
            out.put("app_changed", !eq(before.fgPkg, cap.snap.fgPkg));
        }
        out.put("screen", cap.screen);
        return cap;
    }

    /**
     * Without a tree out says which window the picture can be of: the one p
     * names ({@link #namedAfter}), or after window_gone the one in its place. Without settling an
     * input shows its effect only later; tsfunnel then looks for a window of
     * the same app in the same place (shootInstead).
     */
    private void pictureWindow(JSONObject out, Snapshot before, JSONObject p) throws Exception {
        if (!Boolean.TRUE.equals(p.opt("return_screenshot")) || before == null || !hasWindowParam(p)) return;
        AccessibilityWindowInfo own = windowById(before.windowId), w = null;
        try {
            w = namedAfter(p, before, own);
        } catch (BridgeException e) {
            if ("screen_off".equals(e.code)) return; // dark, not gone
        }
        if (w == null) w = own;
        if (w == null) {
            out.put("window_gone", true);
            w = windowInPlaceOf(before);
        }
        if (w == null) return;
        JSONObject info = windowInfoJson(w, new JSONObject().put("window", w.getId()));
        // A window that is closing can be without the content that tells its app.
        if (!info.has("package") && w.getId() == before.windowId) info.put("package", before.rootPkg);
        out.put("window", info);
    }

    /**
     * {@link #finishAction} after a drag or a pinch. What was moved can glide on after the fingers
     * have left, and a map or canvas sends no events to wait for, so a picture takes its time.
     */
    private void finishMoved(JSONObject out, Snapshot before, JSONObject p) throws Exception {
        long liftedAt = now();
        Ask.result(out);
        SettleMode mode = parseSettle(p, true);
        boolean wait = Boolean.TRUE.equals(p.opt("return_screenshot")) && mode != SettleMode.NONE;
        if (wait) {
            settleForAction(liftedAt, mode, true, before.watch);
            sleep(liftedAt + GLIDE_MS - now());
            refreshCache();
        }
        tellUnchanged(out, before, finishAction(out, before, liftedAt, p, wait), p);
        if (wait || mode == SettleMode.NONE) return;
        unwaited.put(InputPauseGuard.client(), new Touched(before, hasWindowParam(p) ? before.windowId : -1, liftedAt, 0, 0, false, true));
    }

    /**
     * The screen an input led to, or null when there is none to show. The
     * input is out, so nothing that goes wrong here may replace its outcome.
     * With a window named it is about the window the input went to, wherever
     * that is by now, or about what p's name stands for in its place. When that
     * window closed and the name finds nothing, out says so (window_gone) and
     * the screen is the window its app shows there now, else out lists the
     * windows. An app that changes its screen leaves its place empty for a
     * moment, so this looks again for as long as it is (0.9 s at most, which
     * fits into {@link #TREE_RESERVE_MS}).
     */
    private Capture captureAfterInput(JSONObject out, Snapshot before, JSONObject p) throws Exception {
        boolean named = before != null && hasWindowParam(p);
        SettleMode mode = parseSettle(p, true);
        int looks = !named || mode == SettleMode.NONE ? 0 : mode == SettleMode.FAST ? 4 : 9;
        for (int look = 0; ; look++) {
            // The second look is for a window that closed while the first one read it.
            boolean more = named && (look == 0 || look <= looks && isPlaceEmpty(before));
            try {
                if (!named) return capture(p);
                AccessibilityWindowInfo own = windowById(before.windowId), w = namedAfter(p, before, own);
                boolean byName = w != null && (more || hasContent(w));
                if (!byName) {
                    w = own != null ? own : windowInPlaceOf(before);
                    // It can have come up right after the name was looked for.
                    AccessibilityWindowInfo again = own != null || w == null ? null : namedAfter(p, before, null);
                    byName = again != null && again.getId() == w.getId();
                }
                if (w != null) {
                    Capture cap = capture(p, w, byName ? p : null);
                    if (own == null && !byName) out.put("window_gone", true);
                    return cap;
                }
            } catch (BridgeException e) {
                if (!named || GUARD_STOPS.contains(e.code)) {
                    out.put("error_code", e.code).put("error", e.getMessage());
                    return null;
                }
                if ("screen_off".equals(e.code)) break;
            }
            if (!more) break;
            if (look > 0) sleep(100);
            refreshCache();
        }
        if (!isScreenOn()) {
            // Dark, not gone.
        } else if (windowById(before.windowId) == null) {
            out.put("window_gone", true).put("window_changed", true);
            AccessibilityWindowInfo there = topIn(before.bounds);
            String app = there == null || there.getType() != AccessibilityWindowInfo.TYPE_APPLICATION ? null : windowPackage(there);
            if (app != null) out.put("app_changed", !app.equals(before.rootPkg));
        } else {
            out.put("hint", "The input was sent, do not repeat it. Its window shows nothing to read yet: read it again in a moment.");
        }
        out.put("windows", windowsJson(windowsSafe(), 5));
        return null;
    }

    // No key helps everywhere: dpad_down brings the page back in Chrome, and goes to the address field in Samsung Internet.
    private static final String BLANK_PAGE_HINT = "The web page has nothing to read so far: wait for what should be on it. If it had"
            + " before, a dialog may hide it all, and some pages draw everything themselves, as a game or a map does: take a phone_screenshot"
            + " and click by x/y.";
    private static final String HIDDEN_PAGE_HINT = "The web page had more to read before. Unless it is still loading, a dialog on it"
            + " probably hides all of it from the tree: take a phone_screenshot and click by x/y; after that the tree is usually back."
            + " In Chrome, phone_key dpad_down, without window, brings it back too (press it again if the page is still empty).";
    /** Samsung Internet hands a page over once it has loaded all of it or is told to stop. Stopped before it draws anything, it stays blank. */
    private static final String STOP_LOADING = " If the page is there, click the browser's stop button while it has one: that brings its text at once."
            + " If it is blank, wait once more, then reload it.";
    private static final String LATE_PAGE_HINT = "The browser has not handed over the text of its web page yet: with many ads that takes up to 20 s."
            + " Use phone_wait with timeout_ms 10000 for a text that should be on the page. If that is in vain, take a phone_screenshot."
            + STOP_LOADING + " phone_ocr reads what is on the screen, for clicks by x/y.";
    private static final String NO_PAGE_HINT = "No web page is on the screen so far. Unless the tree shows what the link led to, such as a file, use phone_wait for a text that should be on the page, or read the screen again in a moment."
            + " If it takes longer, take a phone_screenshot." + STOP_LOADING;

    private static final String NEVER_PAGE_HINT = "The browser shows no web page so far. If the tree shows a question or another screen of the browser,"
            + " go on from there. If it shows only the browser's bars, take a phone_screenshot." + STOP_LOADING
            + " If that does not help either, the site does not answer or the phone has no internet:"
            + " try another address once, and tell the user if that does not come up either.";

    private static final String STILL_BLANK_HINT = "The web page still has nothing to read. Take a phone_screenshot: a page that draws everything"
            + " itself, as a game or a map does, or that a dialog hides, takes clicks by x/y. If it is empty there too, the site does not answer yet.";

    /** @param last the last tree of the window, or null */
    private static String blankPageHint(Generation last) {
        return last != null && last.hadPage ? HIDDEN_PAGE_HINT : BLANK_PAGE_HINT;
    }

    /** The apps such a wait was in vain for: they show nothing to read, and are not waited for again until they do. */
    private final Set<String> unreadable = ConcurrentHashMap.newKeySet();

    /**
     * The page an input opens can be in front before it shows anything, or before Android lists its window, and
     * settling takes both for a screen at rest. Then this waits for it and reads the screen again.
     *
     * @param cap what {@link #captureAfterInput} gave; only that tells, so that no other page costs a question
     */
    private Capture awaitPage(Capture cap, JSONObject out, Snapshot before, JSONObject p, long maxMs) throws Exception {
        boolean named = before != null && hasWindowParam(p);
        long start = now(), full = start + maxMs, end = start + Math.min(maxMs, Ask.left() - TREE_RESERVE_MS);
        int looks = 0;
        while (cap != null) {
            if (!cap.isStarting() || unreadable.contains(cap.app())) break;
            int id = cap.snap.windowId;
            boolean shows = false, gone = false;
            while (!shows && !gone && now() < end) {
                if (InputPauseGuard.blocked(this)) return cap;
                if (!isScreenOn()) return captureAfterInput(out, before, p); // says so
                sleep(40);
                refreshCache();
                AccessibilityNodeInfo root = named ? rootOf(id) : activeRoot(0);
                shows = root != null && (cap.blankPage ? !isBlankPage(root) : showsMore(root)) && windowById(root.getWindowId()) != null;
                // A protected app is for the read to report.
                gone = named && windowById(id) == null || sensitiveOnScreen() != null;
            }
            if (shows || gone) {
                // The first of a web page that shows is not all of it.
                if (shows && cap.blankPage) settleForAction(now(), SettleMode.FAST, true, before == null ? null : before.watch);
                out.remove("window_gone");
                cap = captureAfterInput(out, before, p);
            }
            if (gone || cap == null || !cap.isStarting()) continue;
            // The list of recent apps shows at once, but moves in from outside the screen.
            if (shows && ++looks < 4 && now() + 200 < end) {
                sleep(150);
                refreshCache();
                cap = captureAfterInput(out, before, p);
                continue;
            }
            // Shows without anything to read, as a game does: that does not change by waiting.
            if (shows || end == full) unreadable.add(cap.app());
            break;
        }
        // The first key sent for that often does nothing yet.
        if (cap != null && cap.blankPage && (cap.same == null || cap.tree.hadPage && out.has("key")) && !out.has("hint")) {
            // What the window showed before a link was another page.
            out.put("hint", p.has("url") ? BLANK_PAGE_HINT : blankPageHint(cap.tree));
        }
        return cap;
    }

    /**
     * The same after a link that a browser opens. While a heavy page loads, Samsung Internet shows only its bars for
     * seconds, without any node for the page.
     */
    private Capture awaitLinkedPage(Capture cap, JSONObject out, Snapshot before, JSONObject p, long maxMs) throws Exception {
        String app = cap.app();
        if (cap.blankPage || cap.screen.has("error") || cap.screen.has("hidden_protected") || !OwnPages.isBrowser(getPackageManager(), app)) return cap;
        long end = now() + Math.min(maxMs, Ask.left() - TREE_RESERVE_MS);
        boolean waited = false, named = before != null && !p.has("url") && hasWindowParam(p);
        int id = cap.snap.windowId;
        while (true) {
            AccessibilityNodeInfo root = named ? rootOf(id) : activeRoot(0);
            if (named && windowById(id) == null) return readAgain(out, before, p);
            // In front of the named one it has a window of its own.
            if (named && opened(before, id)) return readAgain(out, before, p);
            boolean other = root != null && !app.equals(str(root.getPackageName())), there = other || root != null && holdsPage(root);
            // It can come up right after that tree was read.
            boolean read = !waited && root != null && root.getWindowId() == cap.snap.windowId;
            if (there && read && cap.page) return cap;
            if (there || sensitiveOnScreen() != null) {
                cap = readAgain(out, before, p);
                // The page can have gone again before it was read, as the first one of a redirect does.
                if (other || !there || cap == null || cap.page || cap.blankPage || cap.screen.has("error") || cap.screen.has("hidden_protected")
                        || !app.equals(cap.app()) || !lacksPage(named ? rootOf(id) : activeRoot(0))) return cap;
            }
            // What the link led to is a dialog, about a download for instance.
            if (root != null && (before == null || root.getWindowId() > before.newest) && isOverItsApp(root)) {
                return read ? cap : readAgain(out, before, p);
            }
            if (now() >= end || InputPauseGuard.blocked(this) || !isScreenOn()) break;
            waited = true;
            sleep(100);
            refreshCache();
        }
        // What came in that time without being a page, such as a file the browser shows itself.
        if (waited) cap = readAgain(out, before, p);
        if (cap == null || cap.screen.has("error") || !app.equals(cap.app()) || cap.page) return cap;
        if (!out.has("hint")) out.put("hint", cap.blankPage ? BLANK_PAGE_HINT : p.has("url") ? NO_PAGE_HINT : LATE_PAGE_HINT);
        return cap;
    }

    /** Whether an app has opened a window over window id since before. */
    private boolean opened(Snapshot before, int id) {
        AccessibilityWindowInfo own = windowById(id);
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (own != null && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && w.getId() > before.newest && w.getId() != id
                    && !wasBeside(before, w) && Rect.intersects(boundsOf(own), boundsOf(w))) return true;
        }
        return false;
    }

    /**
     * A page that asks its server for what a link or a button shows takes a second or two for it, and its tree says nothing
     * of that. Whoever gets the old tree presses again, and that click goes to what is there by then. So this waits for the
     * first change, unless one was waited for in vain after the last click at the same place, as on a canvas. What the
     * browser's bars show of the loading is not what the click was for, nor is that the keyboard goes, nor what the old page
     * does until the next one is there ({@link #isLeaving}, {@link #lacksResults}).
     *
     * @param at when the input went out
     * @param seen when cap was read
     */
    private Capture awaitEffect(Capture cap, JSONObject out, Snapshot before, JSONObject p, long maxMs, long at, long seen) throws Exception {
        PageClick click = before.click;
        Generation was = click.base, same = cap.same;
        if (click.tap) {
            // It can also have changed while the browser was watched.
            if (startsLoading(cap, click, at) || cap.tree != null && lastEvent(false, before.watch) >= seen) {
                seen = now();
                cap = captureAfterInput(out, before, p);
                if (cap != null) cap.same = same != null && cap.tree != null && looksLike(cap.tree, same) ? same : null;
            }
            if (cap == null || cap.tree == null || !cap.tree.loads || was.loads || !isSameDocument(cap, click)) {
                before.click = null;
                return cap;
            }
            if (was.look == 0) was.looksLike(cap.tree);
        }
        if (cap.tree == null || was.look == 0 || Arrays.equals(click.at, was.vain)) return cap;
        long windows = click.windows, start = now(), left = Ask.left() - TREE_RESERVE_MS;
        boolean typed = false, waited = false, asked = click.tap, longer = click.submit;
        while (true) {
            // The page has another height then and is laid out anew. That is what the rest is compared with.
            if (keyboardMoved(click, cap)) {
                click.typing = !click.typing;
                typed = true;
                was = cap.tree;
                windows = cap.windows;
            }
            boolean still = isStill(cap, click, was, windows), leaving = !still && isLeaving(cap, click);
            boolean bare = !still && !leaving && lacksResults(cap, click);
            if (!still && !leaving && !bare) {
                // The page can be quicker with something of its own than the browser is with the next one.
                if (asked || !startsLoading(cap, click, at)) {
                    waited |= !asked && lastEvent(false, before.watch) >= seen;
                    break;
                }
                asked = waited = true;
                seen = now();
                cap = captureAfterInput(out, before, p);
                if (cap == null) return null;
                continue;
            }
            cap.same = still && same != null && looksLike(cap.tree, same) ? same : null;
            // While the browser shows that the next page is on its way there is more to wait for. A click can have done
            // all it was for, and something in the page loads.
            longer |= still && cap.tree.loads;
            // A page that was loading still at the submit goes on doing so for the next one, or for reasons of its own.
            long end = start + Math.min(cap.tree.loads && (!click.base.loads || click.submit) && longer ? 2 * maxMs : maxMs, left);
            boolean over;
            while (!(over = now() >= end || InputPauseGuard.blocked(this) || !isScreenOn())) {
                sleep(60);
                if (lastEvent(false, before.watch) >= seen) break;
            }
            if (over) {
                if (!isScreenOn()) return captureAfterInput(out, before, p); // says so
                // Its results came without another title, or are not there: the tree says which.
                if (bare) break;
                boolean loading = !looksLike(cap.tree, was) || cap.tree.loads && (typed || !click.base.loads);
                if (!loading && !typed) cap.tree.vain = click.at;
                if (out.has("hint")) return cap;
                if (leaving) out.put("hint", CHANGED_HINT);
                else if (loading) out.put("hint", LOADING_HINT);
                // Else tellUnchanged says so. The others ask for a picture.
                else if (!typed && (cap.same == null || cap.same.allInputs != before.inputs) && !Boolean.TRUE.equals(p.opt("return_screenshot"))) {
                    out.put("hint", click.scrolled ? SCROLLED_HINT : UNCHANGED_HINT);
                }
                return cap;
            }
            settleForAction(now(), SettleMode.FAST, true, before.watch);
            if (click.typing && (awaitPlace() || awaitPageFits(before, SettleMode.FAST))) refreshCache();
            seen = now();
            cap = captureAfterInput(out, before, p);
            if (cap == null) return null;
            waited = true;
        }
        if (!waited || loadsPage(cap)) return cap;
        // A page is taken apart and put together again in steps.
        settleForAction(now(), SettleMode.NORMAL, true, before.watch);
        if (lastEvent(false, before.watch) < seen) return cap;
        boolean lost = cap.lostPage;
        cap = captureAfterInput(out, before, p);
        if (cap != null) {
            // The tree before this one is from after the input.
            cap.lostPage |= lost && !cap.page && !cap.blankPage;
            cap.same = null;
        }
        return cap;
    }

    private static boolean looksLike(Generation tree, Generation was) {
        return tree.look != 0 && tree.look == was.look && (tree.field == 0 || tree.field == was.field);
    }

    /** Whether cap shows what was there before, but for what the bars of the browser show while it loads. */
    private static boolean isStill(Capture cap, PageClick click, Generation was, long windows) {
        Generation tree = cap.tree;
        if (tree == null || windows != 0 && windows != cap.windows) return false;
        if (looksLike(tree, was)) return true;
        if (tree.page == 0 || tree.page != was.page || tree.field != 0 && tree.field != was.field) return false;
        // Its buttons change or go. A message of its own adds to them, and back takes away what was opened there.
        return tree.progress || was.progress || click.browser && (click.target == null ? tree.around == was.around : tree.around <= was.around);
    }

    /**
     * Whether cap shows the page that was there at the click, however it has changed, while the browser loads the next one: a
     * form closes its suggestions, or gets them only then, and a page can empty itself before it goes.
     */
    private static boolean isLeaving(Capture cap, PageClick click) {
        return cap.tree != null && cap.tree.loads && (!click.base.loads || click.submit && !isCleared(click)) && isSameDocument(cap, click);
    }

    /** Whether the page has taken the text out of the field that was submitted, as a chat does, which goes nowhere for it. */
    private static boolean isCleared(PageClick click) {
        return click.target != null && !isPasswordNode(click.target) && Ask.refresh(click.target) && click.target.isVisibleToUser()
                && realText(click.target).trim().isEmpty();
    }

    /**
     * Whether the field that was submitted is gone, and its page has the title that it had: some build what was found in
     * steps, and name it last. One that asks for the next thing, as a login does for the password, puts the cursor there.
     */
    private static boolean lacksResults(Capture cap, PageClick click) throws Exception {
        return cap.tree != null && click.submit && cap.tree.field >= 0 && isSameDocument(cap, click) && (!Ask.refresh(click.target) || !click.target.isVisibleToUser());
    }

    /** Whether the page of the click is gone from cap. A browser keeps it for a back, and its nodes answer as if they were there. */
    private static boolean isPastPage(Capture cap, PageClick click) {
        return cap.tree.document != 0 && click.base.document != 0 && cap.tree.document != click.base.document
                && !cap.tree.index.containsKey(click.target);
    }

    /** The same for a page that has no title, or none yet, or nothing at all so far. */
    private static boolean isNameless(Capture cap, PageClick click) {
        return cap.tree.document == 0 && click.base.document != 0 && (cap.page || cap.blankPage) && !cap.tree.index.containsKey(click.target);
    }

    /** With the windows of then, but for the keyboard, and without a message of the browser. */
    private static boolean isSameDocument(Capture cap, PageClick click) {
        return cap.tree.document != 0 && cap.tree.document == click.base.document && cap.apart == click.apart
                && (cap.tree.progress || cap.tree.said <= click.base.said);
    }

    /** Samsung Internet's bar shows 0.3 to 0.4 s after an input that the next page is on its way. */
    private static final int LOAD_START_MS = 500;

    /** Whether the browser with the page of then begins to load by that time after the input went out. */
    private boolean startsLoading(Capture cap, PageClick click, long at) {
        if (cap.tree == null || cap.tree.loads || !click.browser || click.base.loads || !isSameDocument(cap, click)) return false;
        while (true) {
            refreshCache();
            if (ScreenTree.loading(rootOf(cap.snap.windowId))[0] != 0) return true;
            if (now() >= at + LOAD_START_MS || InputPauseGuard.blocked(this) || !isScreenOn()) return false;
            sleep(50);
        }
    }

    /**
     * Whether cap is without the keyboard that was there at the click, with the rest and the target there still. A submit
     * can go out before the keyboard for that field is there.
     */
    private boolean keyboardMoved(PageClick click, Capture cap) throws Exception {
        return click.target != null && (click.typing || click.submit) && cap.tree != null
                && cap.screen.optBoolean("ime_visible", click.typing) != click.typing && click.apart == cap.apart
                && !isPastPage(cap, click)
                && Ask.refresh(click.target) && click.target.isVisibleToUser() && click.says.equals(says(click.target, click.submit));
    }

    /** @param submit the state of n does not count: a search field closes its suggestions then */
    private String says(AccessibilityNodeInfo n, boolean submit) throws Exception {
        if (submit) return String.join("\n", shownText(n));
        JSONObject state = new JSONObject();
        putState(state, n);
        return String.join("\n", shownText(n)) + n.isSelected() + state;
    }

    /** A click, or a back, that a web page may answer only after a while. */
    private static final class PageClick {
        /** Where it goes; null until that is known. */
        int[] at;
        /** The tree right before it, and the windows then, see {@link #windowsLook}. */
        Generation base;
        long windows;
        boolean browser;
        /** The page was scrolled to the target by this call. */
        boolean scrolled;
        /** Enter in the field that is the target. */
        boolean submit;
        /** A tap at a place, see {@link #notePageTap}. */
        boolean tap;
        /** Null for a back and a tap. */
        AccessibilityNodeInfo target;
        /** What the target says, and its state. */
        String says;
        /** The keyboard was open, beside windows that look like this. */
        boolean typing;
        long apart;
    }

    /**
     * Notes what is there before a click on target, which is in a web page. In the field that has the focus it only moves
     * the cursor, and no tree tells of that.
     *
     * @return whether the page was read for it, which takes a while
     */
    private boolean notePageClick(AccessibilityNodeInfo target, Snapshot before, JSONObject p) throws Exception {
        AccessibilityNodeInfo n = target;
        for (int up = 0; up < 8 && n != null && !n.isEditable() && !n.isClickable(); up++) n = Ask.parent(n);
        if (n != null && n.isEditable() && n.isFocused()) return false;
        int id = target.getWindowId();
        PageClick click = clickOn(target, false);
        click.scrolled = before.windowId == id && InputPauseGuard.inputs(id, InputPauseGuard.client()) != before.own;
        return noteBase(click, id, before, p);
    }

    /** The same before field, which is in a web page, is submitted. */
    private void notePageSubmit(AccessibilityNodeInfo field, Snapshot before, JSONObject p) throws Exception {
        PageClick click = clickOn(field, true);
        click.at = new int[] {-2, field.hashCode()};
        noteBase(click, field.getWindowId(), before, p);
    }

    /**
     * The same before a tap at a place. What is there nobody was asked, and in a game or on a map nothing in the tree
     * changes with it: only a browser that begins to load tells that there is more to wait for.
     */
    private void notePageTap(int x, int y, Snapshot before, JSONObject p) throws BridgeException {
        if (!p.optBoolean("return_tree", true) || parseSettle(p, true) != SettleMode.NORMAL
                || !OwnPages.isBrowser(getPackageManager(), before.rootPkg)) return;
        long[] is = ScreenTree.loading(rootOf(before.windowId));
        if (is[1] == 0) return;
        Generation last = latestOf(before.windowId);
        List<AccessibilityWindowInfo> ws = windowsSafe();
        PageClick click = new PageClick();
        click.tap = click.browser = true;
        click.at = new int[] {x, y};
        // Who works from pictures has the last tree from long ago. Then the first one after the tap stands for it.
        click.base = new Generation(0, before.windowId);
        click.base.said = Long.MAX_VALUE;
        if (isFresh(last, before) && last.document == is[1]) click.base.looksLike(last);
        click.base.loads = is[0] != 0;
        click.base.document = is[1];
        click.windows = windowsLook(1, ws);
        click.apart = windowsLook(1, ws, false);
        before.click = click;
    }

    private PageClick clickOn(AccessibilityNodeInfo target, boolean submit) throws Exception {
        PageClick click = new PageClick();
        click.target = target;
        click.submit = submit;
        click.says = says(target, submit);
        click.browser = OwnPages.isBrowser(getPackageManager(), str(target.getPackageName()));
        List<AccessibilityWindowInfo> ws = windowsSafe();
        click.typing = imeBounds(ws) != null;
        click.apart = windowsLook(1, ws, false);
        return click;
    }

    /** The same before a back that goes to a browser. An open keyboard takes that one. */
    private void notePageBack(Snapshot before, JSONObject p) throws BridgeException {
        List<AccessibilityWindowInfo> ws = windowsSafe();
        if (!OwnPages.isBrowser(getPackageManager(), before.rootPkg) || imeBounds(ws) != null) return;
        PageClick click = new PageClick();
        click.apart = windowsLook(1, ws, false);
        click.browser = true;
        click.at = new int[] {-1, -1};
        noteBase(click, before.windowId, before, p);
        // Its list of tabs or its settings are no page.
        if (before.click != null && before.click.base.page == 0) before.click = null;
    }

    /** Whether the tree last shows all of what is there now: nothing has happened since. */
    private boolean isFresh(Generation last, Snapshot before) {
        return last != null && last.look != 0 && last.allInputs == InputPauseGuard.inputs(-1, "") && lastEvent(false, before.watch) < last.at;
    }

    /** Takes the last tree of window id for {@link PageClick#base}, or what is there now when anything has happened since. */
    private boolean noteBase(PageClick click, int id, Snapshot before, JSONObject p) throws BridgeException {
        if (!p.optBoolean("return_tree", true) || parseSettle(p, true) != SettleMode.NORMAL) return false;
        List<AccessibilityWindowInfo> ws = windowsSafe();
        click.windows = windowsLook(1, ws);
        Generation last = latestOf(id);
        if (isFresh(last, before)) {
            click.base = last;
            before.click = click;
            return false;
        }
        AccessibilityNodeInfo root = rootOf(id);
        if (root == null) return false;
        long[] look = new long[ScreenTree.LOOKS];
        ScreenTree.lines(root, p.optBoolean("only_interactive", true), new boolean[2], new int[1], look, pkg -> false);
        click.base = new Generation(0, id);
        click.base.looks(look, windowsLook(look[0], ws));
        if (last != null && looksLike(click.base, last)) click.base.vain = last.vain;
        before.click = click;
        return true;
    }

    /** Whether the page in a browser went away with an input, for another one that is loading. */
    private boolean loadsPage(Capture cap) {
        if (!cap.lostPage || cap.screen.has("error")) return false;
        AccessibilityNodeInfo root = rootOf(cap.snap.windowId);
        return lacksPage(root) && showsProgress(root);
    }

    private static boolean showsProgress(AccessibilityNodeInfo root) {
        boolean[] is = {false};
        walk(root, n -> !(is[0] = isProgressBar(n)));
        return is[0];
    }

    /**
     * Whether a browser shows its page without telling anything of it: Samsung Internet draws a page and has no node for it
     * until the page is loaded to its end, which many ads put off for up to 20 seconds.
     */
    private boolean drawsUntoldPage(AccessibilityNodeInfo root) {
        if (!lacksPage(root)) return false;
        // It is there on an empty tab and under a screen of the browser's own, too: that one has something to read between the
        // bars. And a page can be there with nothing in it, as a game: only while it loads that is another matter.
        boolean[] draws = {false}, other = {false}, bare = {false}, loads = {false};
        long half = halfArea(root);
        Rect b = new Rect(), all = new Rect();
        root.getBoundsInScreen(all);
        walk(root, n -> {
            n.getBoundsInScreen(b);
            boolean large = (long) b.width() * b.height() >= half;
            draws[0] |= large && ScreenTree.isDrawn(ScreenTree.shortClass(n.getClassName()));
            bare[0] |= large && isBrowserView(n);
            loads[0] |= isProgressBar(n);
            String text = str(n.getText());
            int middle = b.centerY() - all.top;
            other[0] = text.contains("about:blank") || !(text.isEmpty() && str(n.getContentDescription()).isEmpty())
                    && middle * 4 > all.height() && middle * 4 < 3 * all.height();
            return !other[0];
        });
        return draws[0] && !other[0] && (!bare[0] || loads[0]);
    }

    /** Whether most of the window is a web page with nothing in it, also in the eyes of its own browser. */
    private boolean showsBarePage(AccessibilityNodeInfo root) {
        if (showsEmptyPage(root)) return true;
        boolean[] is = {false};
        long half = halfArea(root);
        Rect b = new Rect();
        if (lacksPage(root)) walk(root, n -> {
            n.getBoundsInScreen(b);
            return !(is[0] = isBrowserView(n) && (long) b.width() * b.height() >= half);
        });
        return is[0];
    }

    private static boolean isProgressBar(AccessibilityNodeInfo n) {
        return "android.widget.ProgressBar".contentEquals(str(n.getClassName()));
    }

    private static final long LATE_PAGE_MS = 15_000;

    /** Waits until the browser tells of the page, or something else is there. */
    private void awaitUntoldPage(int windowId, String app, long maxMs) throws BridgeException {
        for (long end = now() + maxMs; now() < end; ) {
            sleep(200);
            refreshCache();
            if (listStop(app, windowId) != null || !drawsUntoldPage(windowId < 0 ? getActiveRoot() : rootOf(windowId))) break;
        }
        // The first of a page that is there is not all of it.
        settleForAction(now(), SettleMode.FAST, true, watch(windowId));
    }

    /** Whether this window lies over a larger one of the same app, as a dialog does. */
    private boolean isOverItsApp(AccessibilityNodeInfo root) {
        AccessibilityWindowInfo top = windowById(root.getWindowId());
        if (top == null) return false;
        Rect b = boundsOf(top);
        String app = str(root.getPackageName());
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getId() == top.getId() || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || w.getLayer() >= top.getLayer()) continue;
            Rect under = boundsOf(w);
            if (under.contains(b) && !under.equals(b) && app.equals(windowPackage(w))) return true;
        }
        return false;
    }

    private Capture readAgain(JSONObject out, Snapshot before, JSONObject p) throws Exception {
        settleForAction(now(), SettleMode.FAST, true, before == null ? null : before.watch);
        return captureAfterInput(out, before, p);
    }

    /** Whether a web page with something in it is on the screen. */
    private static boolean holdsPage(AccessibilityNodeInfo root) {
        boolean[] is = {false};
        walk(root, n -> !(is[0] = "android.webkit.WebView".contentEquals(str(n.getClassName())) && n.getChildCount() > 0));
        return is[0] && !isBlankPage(root);
    }

    /** Whether a browser is there without a page, as while it waits for the site. */
    private boolean lacksPage(AccessibilityNodeInfo root) {
        return root != null && OwnPages.isBrowser(getPackageManager(), str(root.getPackageName())) && !holdsPage(root);
    }

    /** Whether it still holds a web page with nothing in it. */
    private static boolean isBlankPage(AccessibilityNodeInfo root) {
        boolean[] is = {false}, holds = {false};
        walk(root, n -> {
            boolean page = "android.webkit.WebView".contentEquals(str(n.getClassName()));
            is[0] |= page;
            // Firefox and older engines do not mark what they made.
            if (page) walk(n, k -> !(holds[0] = !"android.webkit.WebView".contentEquals(str(k.getClassName()))));
            else holds[0] = TouchPoint.ofChrome(n);
            return !holds[0];
        });
        return is[0] && !holds[0];
    }

    /** Whether anything is visible in it besides the root itself. */
    private static boolean showsMore(AccessibilityNodeInfo root) {
        boolean[] shows = {false};
        walk(root, n -> !(shows[0] = n != root));
        return shows[0];
    }

    /**
     * What p's window argument stands for after an input that went to the window own (null once it is gone):
     * that window, or what the input opened over it or in its place. Null when the name finds nothing, or a
     * window that was beside it or came up elsewhere: two halves of the screen can have changed places.
     */
    private AccessibilityWindowInfo namedAfter(JSONObject p, Snapshot before, AccessibilityWindowInfo own) throws BridgeException {
        AccessibilityWindowInfo w;
        try {
            w = targetWindow(p, false);
        } catch (BridgeException e) {
            if ("window_not_found".equals(e.code) || "ambiguous_window".equals(e.code)) return null;
            throw e;
        }
        if (w.getId() == before.windowId || parseWindow(p, false).id != null) return w;
        return wasBeside(before, w) || own != null && !Rect.intersects(boundsOf(own), boundsOf(w)) ? null : w;
    }

    private static boolean wasBeside(Snapshot before, AccessibilityWindowInfo w) {
        return before.watch != null && before.watch.beside.contains(w.getId());
    }

    /** The topmost window over the middle of place, or null. */
    private AccessibilityWindowInfo topIn(Rect place) {
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
                    && boundsOf(w).contains(place.centerX(), place.centerY())) return w;
        }
        return null;
    }

    /** Whether nothing is where the window was, or only one that shows nothing yet, and settling has not waited for that. */
    private boolean isPlaceEmpty(Snapshot before) {
        Watch watch = before.watch;
        if (watch != null && watch.emptySince != 0 && now() - watch.emptySince >= WINDOW_GAP_MS) return false;
        AccessibilityWindowInfo w = topIn(before.bounds);
        return w == null || w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !wasBeside(before, w) && Ask.root(w) == null;
    }

    /** The topmost window of the same app where the closed window was: what it opened, or what was under it. */
    private AccessibilityWindowInfo windowInPlaceOf(Snapshot closed) {
        Rect b = new Rect();
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || wasBeside(closed, w)) continue;
            w.getBoundsInScreen(b);
            if ((b.contains(closed.bounds.centerX(), closed.bounds.centerY())
                    || closed.bounds.contains(b.centerX(), b.centerY()))
                    && closed.rootPkg.equals(windowPackage(w)) && hasContent(w)) {
                return w;
            }
        }
        return null;
    }

    /**
     * Attaches the screen to a failed input, after whatever it set off has settled. With a window named it is
     * the window the input was for (before), wherever that is by now, or what its app opened over it or shows in
     * its place since; else out lists the windows.
     */
    void captureAfterFailure(JSONObject out, JSONObject p, Snapshot before) throws Exception {
        SettleMode mode = SettleMode.NORMAL;
        try {
            mode = parseSettle(p, false);
        } catch (BridgeException ignored) {
        }
        Watch watch = before != null ? before.watch : watch(p);
        if (mode == SettleMode.NONE) {
            refreshCache();
        } else if (mode == SettleMode.FAST) {
            settleLayout(now(), 80, 150, 350, true, watch);
        } else {
            settleLayout(now(), 120, 250, 700, true, watch);
        }
        if (before == null) {
            out.put("screen", captureScreen(p));
            return;
        }
        AccessibilityWindowInfo own = windowById(before.windowId);
        AccessibilityWindowInfo w = own == null ? windowInPlaceOf(before) : namedAfter(p, before, own);
        if (w != null || own != null) {
            out.put("screen", capture(p, w != null ? w : own, own != null && w != null ? p : null).screen);
        } else if (isScreenOn() && !out.has("windows")) {
            out.put("windows", windowsJson(windowsSafe(), 5));
        }
    }

    // ---------------------------------------------------------------- traversal & selectors

    interface Visitor {
        /** @return false to stop the walk */
        boolean visit(AccessibilityNodeInfo n);
    }

    /** Document-order walk over root and the visible nodes under it ({@link Visibility}). */
    static void walk(AccessibilityNodeInfo root, Visitor v) {
        walk(root, v, Long.MAX_VALUE);
    }

    /**
     * The same walk, ending by limit (an uptime) when that comes before its
     * own {@link #CAPTURE_BUDGET_MS}: a loop of reads (read_list) passes its
     * RPC deadline, so no read starts a fresh budget past it. The return value
     * distinguishes a complete search from a stopped or partially hidden one.
     */
    static boolean walk(AccessibilityNodeInfo root, Visitor v, long limit) {
        return walked(root, v, Math.min(now() + CAPTURE_BUDGET_MS, limit), null) == Walked.ALL;
    }

    /** How a walk ended: all was seen; something was left out, or the visitor had enough; too many nodes; the time ran out. */
    private enum Walked { ALL, PART, MANY, LATE }

    /**
     * How long a walk may take that has to see everything: longer than others when the app is slow and the call
     * can still wait for one more answer after it.
     */
    private static long patience() {
        return Math.max(CAPTURE_BUDGET_MS, Math.min(PATIENT_MS, Ask.left() - UNANSWERED_MS));
    }

    /**
     * @param deadline the uptime at which it ends
     * @param leftOut is shown each visible node the walk leaves out (see {@link #isProtectedNode}); or null
     */
    private static Walked walked(AccessibilityNodeInfo root, Visitor v, long deadline, Visitor leftOut) {
        if (root == null || isProtectedNode(root)) return Walked.PART;
        boolean complete = true;
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(root);
        int visited = 0;
        // Nodes that are not in view themselves, counted apart so that they never take the place of those that are.
        int opened = 0;
        NodeBlocks nodes = new NodeBlocks(root);
        Visibility.Looks looks = Visibility.looks();
        while (!stack.isEmpty() && visited < MAX_VISIT && now() < deadline) {
            AccessibilityNodeInfo n = stack.pop();
            if (n == root || n.isVisibleToUser()) {
                // What a web page has beside or below the view is visible to Android as well.
                if (n == root || !Visibility.isOffscreen(n)) visited++;
                else if (++opened > MAX_VISIT) continue;
                if (!v.visit(n)) return Walked.PART;
            }
            // What is in a web page is the browser's own: no view of another app, and no card of the recents screen.
            if (leftOut != null && TouchPoint.ofChrome(n)) continue;
            for (int i = n.getChildCount() - 1; i >= 0; i--) {
                AccessibilityNodeInfo c = nodes.child(n, i);
                if (c == null) {
                    complete = false;
                } else if (isProtectedNode(c)) {
                    complete = false;
                    if (leftOut != null && c.isVisibleToUser() && !leftOut.visit(c)) return Walked.PART;
                } else if (c.isVisibleToUser()) {
                    stack.push(c);
                } else if (Visibility.opens(n, i, c, looks) && ++opened <= MAX_VISIT) {
                    stack.push(c);
                }
            }
        }
        if (opened > MAX_VISIT || !stack.isEmpty() && visited >= MAX_VISIT) return Walked.MANY;
        if (!stack.isEmpty()) return Walked.LATE;
        return complete ? Walked.ALL : Walked.PART;
    }

    /** Text and description a node shows, minus placeholders and passwords. */
    static String[] shownText(AccessibilityNodeInfo n) {
        String t = isPasswordNode(n) ? "" : realText(n).trim();
        String d = str(n.getContentDescription());
        if (t.isEmpty() && d.isEmpty()) t = d = NodeFields.name(n); // found by either
        if (isProtectedText(n, t) || isProtectedText(n, d)) return new String[] {"", ""};
        return new String[] {ownSafe(n, t), ownSafe(n, d)};
    }

    long halfScreenArea() {
        int[] size = screenSize();
        return (long) size[0] * size[1] / 2;
    }

    /**
     * Half of the window n is in, or of the screen when Android does not list
     * that window: a node larger than this is no control. A menu can consist of
     * one row that fills it, so a small window counts as an eighth of the screen.
     */
    private long halfArea(AccessibilityNodeInfo n) {
        long half = halfScreenArea();
        Rect w = n == null ? null : windowBounds(n.getWindowId());
        if (w == null || w.isEmpty()) return half;
        return Math.max(Math.min(half, (long) w.width() * w.height() / 2), half / 8);
    }

    /**
     * The node itself when it is clickable, else the nearest clickable ancestor
     * that is still "the same control": the climb stops at a scrolling container
     * or anything covering most of the window (a clickable WebView or root), which
     * would turn a click on a label into a click on the page.
     */
    private AccessibilityNodeInfo actionableAncestor(AccessibilityNodeInfo n, boolean longClick) {
        return actionableAncestor(n, longClick, halfArea(n));
    }

    private static AccessibilityNodeInfo actionableAncestor(AccessibilityNodeInfo n, boolean longClick, long half) {
        Rect b = new Rect();
        AccessibilityNodeInfo cur = n;
        for (int up = 0; up < 7 && cur != null; up++) {
            if (up > 0) {
                if (cur.isScrollable()) return null;
                cur.getBoundsInScreen(b);
                if ((long) b.width() * b.height() > half) return null;
            }
            // Not a holder that is passed through on the way to visible nodes: it is never a target itself.
            if (cur.isVisibleToUser() && (longClick ? ScreenTree.longClickable(cur) : cur.isClickable())) return cur;
            cur = Ask.parent(cur);
        }
        return null;
    }

    /** Shared effective-clickable definition used by find() output and selector clickable filtering. */
    private static boolean isEffectivelyClickable(AccessibilityNodeInfo n, long half) {
        return n.isClickable() || actionableAncestor(n, false, half) != null;
    }

    /**
     * The selector in an action's parameters (text, desc, hint, text_regex,
     * res_id, class, editable, clickable, within, index), or null when none of
     * its matching keys is set. A bad text_regex is invalid_regex; nothing is sent.
     */
    static Selector selectorFrom(JSONObject p) throws BridgeException {
        return selectorFrom(p, true);
    }

    static Selector selectorFrom(JSONObject p, boolean input) throws BridgeException {
        if (p == null) return null;
        try {
            Selector within = null;
            if (p.has("within") && p.isNull("within")) {
                String msg = "within must be a string or an object.";
                throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
            }
            Object w = p.opt("within");
            // A within that names nothing (blank string or empty/blank object) is
            // refused, not dropped: dropping it would widen the match to the whole screen.
            if (w != null && !JSONObject.NULL.equals(w)) {
                if (w instanceof String) {
                    if (Selector.blank((String) w)) {
                        String msg = "within is blank: give a text, #res_id or an object.";
                        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
                    }
                    within = Selector.ofString((String) w);
                    if (within == null || within.isEmpty()) {
                        String msg = "within needs a key: text, desc, hint, text_regex, res_id, class, editable or clickable.";
                        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
                    }
                } else if (w instanceof JSONObject) {
                    JSONObject o = (JSONObject) w;
                    validateOptions(o, SELECTOR_BASE_KEYS, input, "within", null);
                    within = new Selector(optStr(o, "text"), optStr(o, "desc"), optStr(o, "hint"),
                            optStr(o, "text_regex"), optStr(o, "res_id"), optStr(o, "class"),
                            strictBool(o, "editable", input), strictBool(o, "clickable", input), null, null);
                    if (within.isEmpty()) {
                        String msg = "within needs a key: text, desc, hint, text_regex, res_id, class, editable or clickable.";
                        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
                    }
                } else {
                    String msg = "within must be a string or an object.";
                    throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
                }
            }
            Integer index = strictInt(p, "index", input);
            if (index != null && index < 0) {
                String msg = "index must be 0 or more.";
                throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
            }
            Boolean editable = strictBool(p, "editable", input);
            Boolean clickable = strictBool(p, "clickable", input);
            Selector sel = new Selector(optStr(p, "text"), optStr(p, "desc"), optStr(p, "hint"),
                    optStr(p, "text_regex"), optStr(p, "res_id"), optStr(p, "class"),
                    editable, clickable, within, index);
            return sel.isEmpty() ? null : sel;
        } catch (Selector.InvalidRegex e) {
            throw input ? BridgeException.notSent("invalid_regex", e.getMessage())
                    : BridgeException.failed("invalid_regex", e.getMessage());
        }
    }

    /** Parses a target selector (object or non-blank text shorthand), shared by phone_type and phone_click. */
    private static Selector parseTargetSelector(JSONObject p, String context) throws BridgeException {
        if (p == null || !p.has("target")) return null;
        if (p.isNull("target")) {
            throw BridgeException.notSent("invalid_args", "target must be a selector object or non-blank text.");
        }
        Object t = p.opt("target");
        Selector sel;
        if (t instanceof JSONObject) {
            JSONObject to = (JSONObject) t;
            validateOptions(to, SELECTOR_KEYS, true, context, null);
            sel = selectorFrom(to, true);
        } else if (t instanceof String) {
            if (Selector.blank((String) t)) {
                throw BridgeException.notSent("invalid_args", "target is blank.");
            }
            try {
                sel = selectorFrom(new JSONObject().put("text", t), true);
            } catch (BridgeException e) {
                throw e;
            } catch (Exception e) {
                throw BridgeException.notSent("invalid_args", "target is invalid.");
            }
        } else {
            throw BridgeException.notSent("invalid_args", "target must be a selector object or non-blank text.");
        }
        if (sel == null) {
            throw BridgeException.notSent("invalid_args",
                    "target needs a key: text, desc, hint, text_regex, res_id, class, editable or clickable.");
        }
        return sel;
    }

    /** A node the selector matched, with how well. */
    private static final class Hit {
        final AccessibilityNodeInfo node;
        final int quality;
        /** The labels of a row that matched folded into one; null when the node itself says it. */
        final String folded;

        Hit(AccessibilityNodeInfo node, int quality) {
            this(node, quality, null);
        }

        Hit(AccessibilityNodeInfo node, int quality, String folded) {
            this.node = node;
            this.quality = quality;
            this.folded = folded;
        }

        String words() {
            return folded != null ? folded : wordsOf(node);
        }
    }

    /** The text a node shows, or else its description. */
    private static String wordsOf(AccessibilityNodeInfo n) {
        String[] td = shownText(n);
        return !td[0].isEmpty() ? td[0] : td[1];
    }

    /** One search of a window: what it found, and whether it got to see all of the window. */
    private static final class Look {
        final long limit;
        List<Hit> hits;
        /** The time ran out: what is missing may still be there, and what was found may not be the only one. */
        boolean cut;
        /** The window has more nodes than a search looks at. */
        boolean many;
        /** There is a row that has what the selector asks for besides words, see {@link #canBeRow}. */
        boolean row;

        Look(long limit) {
            this.limit = limit;
        }

        int found() {
            return hits == null ? 0 : hits.size();
        }

        /** Whether the time is up, asked before something that is then left out. */
        boolean over() {
            return cut |= now() >= limit;
        }

        void walk(AccessibilityNodeInfo scope, Visitor v) {
            Walked end = walked(scope, v, limit, null);
            cut |= end == Walked.LATE;
            many |= end == Walked.MANY;
        }

        /** {@link ScreenTree#foldedRows} */
        List<ScreenTree.N> foldedRows(AccessibilityNodeInfo scope) {
            boolean[] left = new boolean[2];
            List<ScreenTree.N> rows = ScreenTree.foldedRows(scope, limit, left);
            cut |= left[1];
            return rows;
        }
    }

    /**
     * Searches a window, and once more when the time ran out before all of it was read: by then the app has mostly
     * caught up. The second search may take most of the time the call has left. Android's cache is kept, so it asks
     * only for what the first did not get to.
     */
    private Look look(AccessibilityNodeInfo root, Selector sel) throws BridgeException {
        Look first = new Look(now() + CAPTURE_BUDGET_MS);
        first.hits = collectMatches(root, sel, first);
        boolean back = !first.cut && first.found() == 0 && timeForAnother() && awaitPageBack(root);
        if (!back && (!first.cut || !timeForAnother())) return first;
        Look again = new Look(now() + Math.min(PATIENT_MS, Ask.left() - UNANSWERED_MS));
        again.hits = collectMatches(root, sel, again);
        return again.cut && first.found() > again.found() ? first : again;
    }

    private static final long PAGE_BACK_MS = 1000, VAIN_MS = 10_000;
    /** The page such a wait was in vain for, and when: a page that stays empty does not slow every search. */
    private volatile AccessibilityNodeInfo vainPage;
    private volatile long vainAt;

    /**
     * Waits for a web page that shows nothing at all. A browser makes its nodes only once somebody asks for them, and
     * when its view gets another size, as by the keyboard that opens, it has none of them for a moment.
     *
     * @return whether it is back, so that a search is worth another try
     */
    private boolean awaitPageBack(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo page = emptyPage(root);
        if (page == null || page.equals(vainPage) && now() - vainAt < VAIN_MS) return false;
        for (long end = now() + PAGE_BACK_MS; now() < end; ) {
            sleep(40);
            refreshCache();
            if (!Ask.refresh(root)) return false;
            if (emptyPage(root) == null) return true;
        }
        vainPage = page;
        vainAt = now();
        return false;
    }

    /** A browser's view with nothing visible in it but itself and the page as a whole; or null. */
    private static AccessibilityNodeInfo emptyPage(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo[] empty = {null};
        walk(root, n -> {
            if (!isBrowserView(n) || TouchPoint.ofChrome(n)) return true;
            boolean[] shows = {false};
            walk(n, k -> !(shows[0] = !isBrowserView(k)));
            if (!shows[0]) empty[0] = n;
            return shows[0];
        });
        return empty[0];
    }

    /** Whether such a page takes up most of the window; an advertisement does not. */
    private boolean showsEmptyPage(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo page = emptyPage(root);
        if (page == null) return false;
        Rect b = new Rect();
        page.getBoundsInScreen(b);
        return (long) b.width() * b.height() >= halfArea(root);
    }

    private static boolean isBrowserView(AccessibilityNodeInfo n) {
        String cls = str(n.getClassName());
        return cls.endsWith(".WebView") || cls.endsWith(".GeckoView");
    }

    /** {@link #reveal} for what a search that read all of the window did not find in it. */
    private boolean revealed(Look look, AccessibilityNodeInfo root, Selector sel, boolean editable) throws BridgeException {
        return look.hits != null && !look.cut && !offers(look, editable) && timeForAnother() && reveal(root, sel, editable);
    }

    private static final int REVEAL_NODES = 30_000;
    private static final long REVEAL_MS = 4000;

    /**
     * Scrolls a web page to what sel names in it above or below the view, where Android calls nothing visible. Only
     * what one node alone fits exactly by its id, description or hint; what stands beside the page is there to be out
     * of sight.
     *
     * @return whether the page took that, so that a search is worth another try
     */
    private boolean reveal(AccessibilityNodeInfo root, Selector sel, boolean editable) throws BridgeException {
        if (sel.within != null || sel.index != null || sel.resId == null && sel.desc == null && sel.hint == null) return false;
        ArrayDeque<AccessibilityNodeInfo> left = new ArrayDeque<>();
        walk(root, n -> {
            if (isOuterPage(n)) left.push(n);
            return true;
        });
        long until = now() + Math.min(REVEAL_MS, Ask.left() - UNANSWERED_MS), half = halfArea(root);
        AccessibilityNodeInfo found = null;
        Rect view = new Rect();
        if (left.isEmpty()) return false;
        NodeBlocks nodes = new NodeBlocks(left.peek());
        for (int reads = 0; !left.isEmpty(); reads++) {
            if (reads == REVEAL_NODES || now() >= until) {
                // On a long page not all can be looked at. An id is there once.
                if (found != null && sel.resId != null) break;
                return false;
            }
            AccessibilityNodeInfo n = left.pop();
            if (isOuterPage(n)) n.getBoundsInScreen(view);
            for (int i = n.getChildCount() - 1; i >= 0; i--) {
                AccessibilityNodeInfo k = nodes.child(n, i);
                if (k != null && !isProtectedNode(k)) left.push(k);
            }
            if (n.isVisibleToUser() || editable && !n.isEditable()) continue;
            Bundle at = n.getExtras();
            if (at.getInt(WebScroll.RIGHT) <= view.left || at.getInt(WebScroll.LEFT, view.right) >= view.right) continue;
            try {
                if (rate(n, sel, half) != Selector.EXACT) continue;
            } catch (Selector.RegexTimeout e) {
                return false;
            }
            if (found != null) return false;
            found = n;
        }
        if (found == null || !bringIntoView(found) || !Ask.refresh(root)) return false;
        if (Ask.refresh(found) && found.isVisibleToUser() && inClosedSection(found)) {
            throw afterScroll(BridgeException.notSent("not_visible", "It is in a closed part of the web page.")
                    .put("hint", "Scrolling does not show it. Click the heading or button that opens this part, then repeat the call.").withScreen());
        }
        return true;
    }

    /** A web page, but not one that another shows in a frame. */
    private static boolean isOuterPage(AccessibilityNodeInfo n) {
        if (!WebScroll.isPage(n)) return false;
        AccessibilityNodeInfo up = Ask.parent(n);
        return up == null || !TouchPoint.ofChrome(up);
    }

    /** Scrolls a web page to n, which it has out of view; whether the page took that. */
    private boolean bringIntoView(AccessibilityNodeInfo n) throws BridgeException {
        // A page that just made room for the keyboard may go elsewhere the first time.
        for (int tries = 0; tries < 2; tries++) {
            long[] sentAt = new long[1];
            if (stepStop() != null || !act(n, android.R.id.accessibilityActionShowOnScreen, null, sentAt)) return tries > 0;
            WebScroll.moves(n.getWindowId());
            settleScrollStep(n.getWindowId(), sentAt[0], SettleMode.NORMAL, true, watch(n.getWindowId()));
            refreshCache();
            if (!Ask.refresh(n) || n.isVisibleToUser()) break;
        }
        return true;
    }

    /** Whether the call can wait for one more answer of an app that may give none. */
    private static boolean timeForAnother() {
        return Ask.left() > UNANSWERED_MS + 500;
    }

    private static boolean offers(Look look, boolean editable) {
        if (look.hits != null) for (Hit h : look.hits) if (!editable || h.node.isEditable()) return true;
        return false;
    }

    /** Says that nobody knows whether sel is on screen, or is there only once, in place of an answer that would be a guess. */
    private static BridgeException appSlow(Selector sel, boolean input) {
        String msg = "The app was slow to answer, so only part of the screen was read. Whether it has "
                + sel.describe() + ", and only once, is not known.";
        return input ? BridgeException.notSent("app_slow", msg + " Nothing was sent.") : BridgeException.failed("app_slow", msg);
    }

    /**
     * Every visible node under root the selector matches, in document order,
     * limited to the inside of the within containers when there are any.
     * Protected nodes are skipped by the walk and protected text never
     * matches (shownText). Only when no node matches, a text can be that of a
     * whole row as the tree shows it, or of a label in the row that has the
     * other keys, or within the control itself. Returns null when within
     * matches no container.
     */
    private List<Hit> collectMatches(AccessibilityNodeInfo root, Selector sel) throws BridgeException {
        return collectMatches(root, sel, new Look(now() + CAPTURE_BUDGET_MS));
    }

    private List<Hit> collectMatches(AccessibilityNodeInfo root, Selector sel, final Look look) throws BridgeException {
        List<AccessibilityNodeInfo> scopes = new ArrayList<>();
        List<Hit> containers = null;
        if (sel.within != null) {
            containers = bestQuality(collectMatches(root, sel.within, look));
            if (containers.isEmpty()) return null;
            for (Hit h : containers) scopes.add(h.node);
        } else {
            scopes.add(root);
        }
        look.row = false;
        List<Hit> hits = matchInside(scopes, sel, sel.within != null, look);
        if (!hits.isEmpty()) return hits;
        if (sel.within == null) return matchFolded(scopes, sel, false, look);
        // A list row rarely labels itself: the label is a sibling of the
        // button inside a plain row container. When nothing matched inside
        // the nodes within named, look inside the rows that hold them.
        List<AccessibilityNodeInfo> rows = new ArrayList<>();
        for (Hit h : containers) {
            if (look.over()) break;
            AccessibilityNodeInfo row = rowContainer(h.node);
            if (row != null && !rows.contains(row)) rows.add(row);
        }
        if (!rows.isEmpty()) hits = matchInside(rows, sel, true, look);
        if (hits.isEmpty()) hits = matchFolded(scopes, sel, true, look);
        if (hits.isEmpty()) hits = matchFolded(rows, sel, true, look);
        if (!hits.isEmpty()) return hits;
        // Last, so that a row's label never wins over the button in its row.
        long half = halfArea(root);
        for (Hit h : containers) {
            int q = rate(h.node, sel, half);
            if (q != Selector.NONE) hits.add(new Hit(h.node, q));
        }
        return hits.size() == 1 ? hits : new ArrayList<>();
    }

    /**
     * Drops scopes that sit inside another scope in the same list, so a broad
     * within (such as {editable: false}) never re-walks the same subtree for
     * every descendant container.
     */
    private static List<AccessibilityNodeInfo> pruneNestedScopes(List<AccessibilityNodeInfo> scopes) {
        if (scopes.size() <= 1) return scopes;
        Set<AccessibilityNodeInfo> set = new HashSet<>(scopes);
        List<AccessibilityNodeInfo> out = new ArrayList<>(scopes.size());
        for (AccessibilityNodeInfo s : scopes) {
            boolean nested = false;
            AccessibilityNodeInfo cur = Ask.parent(s);
            for (int up = 0; up < 64 && cur != null; up++) {
                if (set.contains(cur)) {
                    nested = true;
                    break;
                }
                cur = Ask.parent(cur);
            }
            if (!nested) out.add(s);
        }
        return out;
    }

    /** Every node under the scopes the selector matches, in document order; skipScope leaves the scopes out. */
    private List<Hit> matchInside(List<AccessibilityNodeInfo> scopes, Selector sel, final boolean skipScope,
            final Look look) throws BridgeException {
        List<AccessibilityNodeInfo> pruned = pruneNestedScopes(scopes);
        final long half = sel.clickable != null && !pruned.isEmpty() ? halfArea(pruned.get(0)) : 0L;
        final Map<AccessibilityNodeInfo, Hit> out = new LinkedHashMap<>();
        final boolean pair = sel.namesRowAndLabel();
        try {
            for (final AccessibilityNodeInfo scope : pruned) {
                if (look.over()) break;
                look.walk(scope, n -> {
                    if (skipScope && n.equals(scope)) return true;
                    int q = rate(n, sel, half);
                    if (q != Selector.NONE && !out.containsKey(n)) out.put(n, new Hit(n, q));
                    if (pair && !look.row) look.row = canBeRow(n, sel);
                    return true;
                });
            }
        } catch (Selector.RegexTimeout e) {
            throw BridgeException.notSent("invalid_regex", e.getMessage() + "; simplify the pattern.");
        }
        return new ArrayList<>(out.values());
    }

    /** How well sel fits what n itself shows. */
    private static int rate(AccessibilityNodeInfo n, Selector sel, long half) {
        String[] td = shownText(n);
        String hint = "";
        if (sel.hint != null) {
            hint = str(n.getHintText());
            if (isProtectedText(n, hint)) hint = "";
            hint = ownSafe(n, hint);
        }
        return sel.match(td[0], td[1], hint, str(n.getViewIdResourceName()), str(n.getClassName()),
                n.isEditable(), () -> isEffectivelyClickable(n, half));
    }

    /** Whether the tree can show n in one line with labels in it ({@link ScreenTree#mergeLabels}), and n has all that sel asks for but the words. */
    private static boolean canBeRow(AccessibilityNodeInfo n, Selector sel) {
        return sel.resIdMatches(str(n.getViewIdResourceName())) && sel.classMatches(str(n.getClassName()))
                && n.isClickable() && !n.isScrollable() && !n.isEditable() && n.getChildCount() > 0
                && (sel.desc == null || Selector.rate(Selector.norm(shownText(n)[1]), Selector.norm(sel.desc)) != Selector.NONE);
    }

    /**
     * The rows under the scopes that sel matches by all their labels in one, "Wi-Fi | Connected", which
     * is how a tree shows them, or by one of these beside what the row has itself, such as its res_id. Costs a
     * tree, so only for a text that looks like that or when there is such a row, and not once the time is up:
     * then the text may still be on a node that was not read.
     */
    private List<Hit> matchFolded(List<AccessibilityNodeInfo> scopes, Selector sel, boolean skipScope, Look look) {
        List<Hit> out = new ArrayList<>();
        if (!sel.namesFoldedRow() && !look.row || scopes.isEmpty()) return out;
        long half = halfArea(scopes.get(0));
        for (AccessibilityNodeInfo scope : pruneNestedScopes(scopes)) {
            if (look.over()) break;
            for (ScreenTree.N n : look.foldedRows(scope)) {
                if (skipScope && n.node.equals(scope)) continue;
                String label = ScreenTree.label(n);
                int q = Selector.NONE;
                List<String> said = new ArrayList<>(look.row ? n.merged : Collections.<String>emptyList());
                said.add(label);
                for (String words : said) {
                    q = Math.max(q, sel.match(words, n.desc, n.hint, str(n.node.getViewIdResourceName()), str(n.node.getClassName()),
                            n.editable, () -> isEffectivelyClickable(n.node, half)));
                }
                if (q != Selector.NONE) out.add(new Hit(n.node, q, label));
            }
        }
        return out;
    }

    /** A list or scrolling container, by what it does or what it is. */
    static boolean isListLike(AccessibilityNodeInfo n) {
        if (n.isScrollable() || n.getCollectionInfo() != null) return true;
        String cls = str(n.getClassName());
        return cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("GridView")
                || cls.endsWith("ScrollView");
    }

    /**
     * The row or card a label sits in, for within: climbing from the label
     * to the nearest list (through wrappers of any size), the child of the
     * list on the way, narrowed down past wrappers as tall as the list and
     * past sections that hold other rows with labels of their own. Without
     * a list, the nearest clickable ancestor that is not most of the window.
     * Never the list, the root or a container covering most of the window;
     * null when there is no such row or the label is the row itself, so a
     * button in a neighbouring row is never taken for the label's.
     */
    private AccessibilityNodeInfo rowContainer(AccessibilityNodeInfo label) {
        long big = halfArea(label) * 3 / 2;
        List<AccessibilityNodeInfo> path = new ArrayList<>();
        path.add(label);
        Rect b = new Rect();
        AccessibilityNodeInfo cur = Ask.parent(label);
        for (int up = 0; up < 16 && cur != null; up++) {
            if (isListLike(cur)) return rowIn(cur, path);
            if (Ask.parent(cur) == null) break;
            // The same nodes visibleChildren lists: holders it passes through are no rows.
            if (cur.isVisibleToUser()) path.add(cur);
            cur = Ask.parent(cur);
        }
        for (int i = 1; i < path.size(); i++) {
            path.get(i).getBoundsInScreen(b);
            if ((long) b.width() * b.height() > big) break;
            if (path.get(i).isClickable()) return path.get(i);
        }
        return null;
    }

    /** rowContainer once it found the list: path runs from the label up to the list's child. */
    private static AccessibilityNodeInfo rowIn(AccessibilityNodeInfo listNode, List<AccessibilityNodeInfo> path) {
        Rect list = new Rect();
        listNode.getBoundsInScreen(list);
        Rect b = new Rect();
        int cand = path.size() - 1;
        while (cand >= 1) {
            AccessibilityNodeInfo c = path.get(cand);
            c.getBoundsInScreen(b);
            // ScrollView > LinearLayout > rows: the wrapper is not a row.
            boolean wrapper = visibleChildren(c).size() >= 2
                    && b.height() * 10L >= list.height() * 9L && b.width() * 10L >= list.width() * 9L;
            if (!wrapper && !holdsOtherRows(c, path.get(cand - 1))) break;
            cand--;
        }
        return cand >= 1 ? path.get(cand) : null;
    }

    /**
     * Whether c is a section rather than one row: own is itself a container,
     * and beside own c holds a full-width container stacked above or below it
     * that looks like a sibling row (its own label, a clickable row, or a
     * same-class row container holding controls). When own is a leaf label, c
     * is the tightest container around it.
     */
    private static boolean holdsOtherRows(AccessibilityNodeInfo c, AccessibilityNodeInfo own) {
        if (own.getChildCount() == 0) return false;
        List<AccessibilityNodeInfo> kids = visibleChildren(c);
        if (kids.size() < 2) return false;
        Rect cb = new Rect();
        c.getBoundsInScreen(cb);
        Rect ob = new Rect();
        own.getBoundsInScreen(ob);
        Rect kb = new Rect();
        for (AccessibilityNodeInfo k : kids) {
            if (k.equals(own) || k.getChildCount() == 0) continue;
            k.getBoundsInScreen(kb);
            boolean stacked = kb.top >= ob.bottom || kb.bottom <= ob.top;
            if (!stacked || kb.width() * 10L < cb.width() * 6L) continue;
            if (hasOwnLabel(k, 0) || k.isClickable() || hasInteractive(k, 0)) return true;
        }
        return false;
    }

    /** Whether n holds any interactive control below it (a button-only sibling row). */
    private static boolean hasInteractive(AccessibilityNodeInfo n, int depth) {
        for (AccessibilityNodeInfo k : visibleChildren(n)) {
            if (k.isClickable() || ScreenTree.longClickable(k) || k.isCheckable() || k.isEditable()) return true;
            if (depth < 4 && hasInteractive(k, depth + 1)) return true;
        }
        return false;
    }

    /** Whether n holds visible text outside any control below it: a row label rather than a button caption. */
    static boolean hasOwnLabel(AccessibilityNodeInfo n, int depth) {
        for (AccessibilityNodeInfo k : visibleChildren(n)) {
            if (k.isClickable() || ScreenTree.longClickable(k) || k.isCheckable() || k.isEditable()) continue;
            if (!Selector.norm(shownText(k)[0]).isEmpty()) return true;
            if (depth < 4 && hasOwnLabel(k, depth + 1)) return true;
        }
        return false;
    }

    /** The exact matches when there are any, else the partial ones. */
    private static List<Hit> bestQuality(List<Hit> hits) {
        List<Hit> exact = new ArrayList<>();
        if (hits == null) return exact;
        for (Hit h : hits) if (h.quality == Selector.EXACT) exact.add(h);
        return exact.isEmpty() ? hits : exact;
    }

    /** Sorts nodes into reading order: top to bottom, then a row left to right (Selector.readingOrder). */
    private static void sortReading(List<AccessibilityNodeInfo> nodes) {
        int n = nodes.size();
        int[] left = new int[n];
        int[] top = new int[n];
        Rect r = new Rect();
        for (int k = 0; k < n; k++) {
            nodes.get(k).getBoundsInScreen(r);
            left[k] = r.left;
            top[k] = r.top;
        }
        int[] order = Selector.readingOrder(left, top);
        List<AccessibilityNodeInfo> sorted = new ArrayList<>(n);
        for (int idx : order) sorted.add(nodes.get(idx));
        nodes.clear();
        nodes.addAll(sorted);
    }

    private static BridgeException noMatch(Selector sel, String why) {
        return BridgeException.notSent("no_match", "No visible node matches " + sel.describe()
                + (why == null ? "." : ": " + why + ".")).withScreen();
    }

    /**
     * Resolves a selector to the single target it names. An exact match wins
     * when it is unique; several distinct targets are never guessed between
     * and come back as ambiguous_selector with candidates, unless index picks
     * one of them in reading order. For a click the target is the clickable
     * control a matched label belongs to; for typing (editable) only input
     * fields count.
     */
    private AccessibilityNodeInfo resolveSelector(Selector sel, boolean longClick, boolean editable, JSONObject p)
            throws Exception {
        return resolveSelector(sel, longClick, editable, p, null, null);
    }

    /**
     * Puts what a click is about to hit into out, while it is still on screen: a selector can
     * match a control whose label only contains the text that was asked for. With an index, which
     * find counts differently, the bounds say which one it was.
     */
    private AccessibilityNodeInfo hit(AccessibilityNodeInfo target, Hit matched, boolean exact,
            Selector sel, JSONObject out, AccessibilityNodeInfo[] label) throws Exception {
        if (label != null) label[0] = matched.node;
        if (out == null) return target;
        JSONObject match = candidateJson(target, matched.words(), null);
        if (sel.index == null) match.remove("bounds");
        out.put("match", match);
        if (!exact) out.put("exact", false);
        return target;
    }

    /** What to say when a click goes to plain text while a control with these words is out of sight, as the button of a form under the keyboard; or null. */
    private String plainHint(AccessibilityNodeInfo root, Selector sel) {
        if (!sel.words() || sel.within != null || isProtectedNode(root)) return null;
        Past past = past(root, sel.ofControls(), false, false, PAST_EDGE_FIND_MS);
        return past == null ? null : "This is plain text. A control that fits is further " + past.dir
                + ", off the screen, or in a part there that is closed. If nothing happened, scroll " + past.dir
                + " and repeat the call with \"clickable\":true.";
    }

    /** The advice when no field matches a text that exactly one field shows as its hint, else null. */
    private String hintInstead(AccessibilityNodeInfo root, Selector sel) throws BridgeException {
        if (sel.text == null) return null;
        int fields = 0;
        for (Hit h : collectMatches(root, new Selector(null, null, sel.text, null, null, null, null, null))) {
            if (h.quality == Selector.EXACT && h.node.isEditable()) fields++;
        }
        return fields == 1 ? "use target {\"hint\":" + JSONObject.quote(sel.text) + "}" : null;
    }

    /**
     * What is wrong with a selector that matches nothing, when a single key makes the difference: the case
     * of text_regex, the class, the res_id, or words given as the description that are the text. Only said, never
     * acted on, since what it finds can be another control than the one meant. Null when there is nothing
     * to say. Searches up to five times, so only for a call that has already failed.
     */
    private String wrongKey(AccessibilityNodeInfo root, Selector sel, boolean editable) throws BridgeException {
        Look look = new Look(now() + CAPTURE_BUDGET_MS);
        String anyCase = sel.textRegex == null ? "" : "(?i)" + sel.textRegex;
        if (!anyCase.isEmpty() && anyCase.length() <= Selector.MAX_REGEX_CHARS
                && !exactly(root, sel.with(sel.text, sel.desc, sel.hint, anyCase, sel.cls), editable, look).isEmpty()) {
            return "text_regex is case-sensitive; begin it with (?i).";
        }
        String words = sel.text != null ? sel.text : sel.desc != null ? sel.desc : sel.hint;
        if (words == null && sel.textRegex == null) return null;
        String given = sel.text != null ? "text" : sel.desc != null ? "description" : sel.hint != null ? "hint" : "text_regex";
        if (sel.cls != null) {
            Selector any = sel.with(sel.text, sel.desc, sel.hint, sel.textRegex, null);
            Map<AccessibilityNodeInfo, AccessibilityNodeInfo> all = exactly(root, any, editable, look);
            for (Map.Entry<AccessibilityNodeInfo, AccessibilityNodeInfo> e : all.entrySet()) {
                if (words == null && all.size() > 1) break; // a pattern can fit whatever is there
                // The class the tree shows is that of the row, unless that is the one that was asked for.
                String row = str(e.getKey().getClassName());
                String cls = sel.classMatches(row) ? str(e.getValue().getClassName()) : row;
                return "The " + given + " is on a node of class " + ScreenTree.shortClass(cls) + ", not "
                        + clip(sel.cls, 60) + ": leave out class.";
            }
        }
        if (sel.resId != null) {
            Map<AccessibilityNodeInfo, AccessibilityNodeInfo> all = exactly(root, sel.withoutResId(), editable, look);
            for (Map.Entry<AccessibilityNodeInfo, AccessibilityNodeInfo> e : all.entrySet()) {
                if (words == null && all.size() > 1) break;
                // A line of the tree has the res_id of the card and the text of a label in it. Any other node with this
                // text can be another control, and the res_id was given to tell the two apart. A click passes over a
                // label that does nothing for a control that says the same.
                if (!editable && all.size() > 1 && !e.getKey().isClickable()) continue;
                AccessibilityNodeInfo around = Ask.parent(e.getValue());
                for (int up = 0; up < 16 && around != null; up++, around = Ask.parent(around)) {
                    if (!sel.resIdMatches(str(around.getViewIdResourceName()))) continue;
                    return "The " + given + " is on another node than this res_id: leave out res_id.";
                }
            }
        }
        if (words == null) return null;
        // More than one of these keys, and nobody knows which is wrong.
        if ((sel.text != null ? 1 : 0) + (sel.desc != null ? 1 : 0) + (sel.hint != null ? 1 : 0) > 1) return null;
        for (String key : new String[] {"description", "hint", "text"}) {
            // text looks at descriptions, too.
            if (key.equals(given) || sel.text != null && key.equals("description")) continue;
            Selector other = sel.with(key.equals("text") ? words : null, key.equals("description") ? words : null,
                    key.equals("hint") ? words : null, sel.textRegex, sel.cls);
            if (exactly(root, other, editable, look).size() == 1 && !look.cut) {
                return "It is the " + key + ", not the " + given + ": use " + selectorJson(other) + ".";
            }
        }
        return null;
    }

    /** What to say of something that is not on the screen root is of, when that is the lock screen; else null. */
    private String behindLock(AccessibilityNodeInfo root) {
        return root == null || !ShadeRows.isSystemUi(root) ? null : lockHint();
    }

    /** That the lock screen is showing, and who opens it; null while it is not. */
    private String lockHint() {
        if (!isLocked()) return null;
        return "The lock screen is showing: nothing behind it can be seen. " + (LockScreen.needsCredential(this)
                ? "Ask the user to unlock the phone." : "phone_global_action wake opens it.");
    }

    /** How long the look past the edge of the screen may take, after a wait or a click that found nothing. */
    private static final int PAST_EDGE_MS = 150;
    /** The same for a find, which scripts send many of. */
    private static final int PAST_EDGE_FIND_MS = 50;

    /**
     * Where sel can still be after a search of the screen did not find it: behind the lock screen, or further up or
     * down. A browser lists all of a page and a plain scroll view all that is in it, marked as not visible. Null when
     * there is nothing to say; what lies past the edge of something that does not scroll, or that has come to its end
     * that way, is a closed menu or sheet. One that still scrolls can hold such a sheet too, and nothing tells the two apart.
     * With a within only what that names is looked through, when it is the one thing that scrolls.
     *
     * @param fields whether an input field counts
     */
    private String notSeen(AccessibilityNodeInfo root, Selector sel, boolean exact, boolean fields, int maxMs) {
        String locked = behindLock(root);
        if (locked != null || root == null || isProtectedNode(root)) return locked;
        if (sel.within != null && (root = onlyScroller(root, sel.within, maxMs)) == null) return null;
        Past past = past(root, sel, exact, fields, maxMs);
        return past == null ? null : "It is further " + past.dir + ", off the screen, or in a part there that is closed: scroll "
                + past.dir + (past.node.isEditable() ? "." : ", with until_text to stop at it."); // which passes over fields
    }

    /** Something past the edge of what scrolls, and which way it lies. */
    private static final class Past {
        final AccessibilityNodeInfo node;
        final String dir;

        Past(AccessibilityNodeInfo node, String dir) {
            this.node = node;
            this.dir = dir;
        }
    }

    /** The first thing sel names past the edge of something that still scrolls that way, for {@link #notSeen}; or null. */
    private Past past(AccessibilityNodeInfo root, Selector sel, boolean exact, boolean fields, int maxMs) {
        long limit = now() + maxMs;
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        ArrayDeque<Rect> areas = new ArrayDeque<>();
        Map<Rect, AccessibilityNodeInfo> scrollers = new java.util.IdentityHashMap<>();
        // A page that fits the screen does not say that it scrolls, but it does while the keyboard covers half of it.
        boolean keyboard = imeBounds(windowsSafe()) != null;
        stack.push(root);
        areas.push(new Rect());
        Rect b = new Rect();
        NodeBlocks nodes = new NodeBlocks();
        try {
            while (!stack.isEmpty() && now() < limit) {
                AccessibilityNodeInfo n = stack.pop();
                Rect area = areas.pop();
                if (n == root || n.isVisibleToUser()) {
                    if (n.isScrollable() || keyboard && isOuterPage(n)) {
                        n.getBoundsInScreen(area = new Rect());
                        scrollers.put(area, n);
                    }
                } else if (!area.isEmpty() && (fields || !n.isEditable())) {
                    n.getBoundsInScreen(b);
                    boolean below = b.top >= area.bottom, above = !below && b.bottom <= area.top && (b.bottom != 0 || b.top != 0);
                    if ((below || above) && rate(n, sel, 0) >= (exact ? Selector.EXACT : Selector.PARTIAL)) {
                        String dir = below ? "down" : "up";
                        AccessibilityNodeInfo scroller = scrollers.get(area);
                        if (hasAnyScrollAction(scroller) && !hasAction(scroller, specificScrollAction(dir))
                                && !hasAction(scroller, genericScrollAction(dir))) continue; // nothing more comes from there
                        return new Past(n, dir);
                    }
                }
                for (int i = n.getChildCount() - 1; i >= 0; i--) {
                    AccessibilityNodeInfo c = nodes.child(n, i);
                    if (c == null || isProtectedNode(c)) continue;
                    stack.push(c);
                    areas.push(area);
                }
            }
        } catch (Selector.RegexTimeout | Ask.AppSlow e) {
            // The search on the screen has had its say.
        }
        return null;
    }

    /** What sel names on the screen, when that is a single node and one that scrolls; else null. */
    private AccessibilityNodeInfo onlyScroller(AccessibilityNodeInfo root, Selector sel, int maxMs) {
        try {
            List<Hit> hits = bestQuality(collectMatches(root, sel, new Look(now() + maxMs)));
            return hits.size() == 1 && hits.get(0).node.isScrollable() ? hits.get(0).node : null;
        } catch (BridgeException | Ask.AppSlow e) {
            return null; // the same as in notSeen
        }
    }

    /** The page a browser shows, all of it. Its text is the title, which is nowhere on the page itself. */
    private static boolean isPage(AccessibilityNodeInfo n) {
        return "android.webkit.WebView".contentEquals(str(n.getClassName())) && !str(n.getText()).isEmpty();
    }

    /** What sel matches exactly: the control it belongs to, as a click finds it, and the node that says it. */
    private Map<AccessibilityNodeInfo, AccessibilityNodeInfo> exactly(AccessibilityNodeInfo root, Selector sel,
            boolean editable, Look look) throws BridgeException {
        Map<AccessibilityNodeInfo, AccessibilityNodeInfo> out = new LinkedHashMap<>();
        List<Hit> hits = collectMatches(root, sel, look);
        if (hits == null) return out;
        for (Hit h : hits) {
            if (h.quality != Selector.EXACT || editable && !h.node.isEditable() || sel.cls == null && isPage(h.node)) continue;
            AccessibilityNodeInfo control = editable ? null : actionableAncestor(h.node, false);
            out.putIfAbsent(control != null ? control : h.node, h.node);
        }
        return out;
    }

    private static JSONObject selectorJson(Selector s) {
        JSONObject o = new JSONObject();
        try {
            o.putOpt("text", s.text).putOpt("desc", s.desc).putOpt("hint", s.hint).putOpt("text_regex", s.textRegex)
                    .putOpt("res_id", s.resId).putOpt("class", s.cls).putOpt("editable", s.editable)
                    .putOpt("clickable", s.clickable).putOpt("within", s.within == null ? null : selectorJson(s.within));
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e); // only a number can fail
        }
        return o;
    }

    /**
     * The targets that only hold another one that says the same: a web link and its text, a heading and
     * its link. A finger on the inner one reaches both. On a web page the outer one can be as wide as the
     * page, elsewhere a control that much larger is one of its own.
     */
    private static Set<AccessibilityNodeInfo> holders(List<AccessibilityNodeInfo> targets) {
        Set<AccessibilityNodeInfo> all = new HashSet<>(targets), out = new HashSet<>();
        for (AccessibilityNodeInfo t : targets) {
            String words = Selector.norm(wordsOf(t));
            AccessibilityNodeInfo in = t;
            for (int down = 0; down < 4 && !words.isEmpty(); down++) {
                List<AccessibilityNodeInfo> kids = visibleChildren(in);
                if (kids.size() != 1) break;
                in = kids.get(0);
                if (all.contains(in) && words.equals(Selector.norm(wordsOf(in))) && (isWebContentNode(t) || fills(in, t))) {
                    out.add(t);
                    break;
                }
            }
        }
        return out;
    }

    private static boolean fills(AccessibilityNodeInfo inner, AccessibilityNodeInfo outer) {
        Rect in = new Rect(), out = new Rect();
        inner.getBoundsInScreen(in);
        outer.getBoundsInScreen(out);
        return in.width() * 10L >= out.width() * 9L && in.height() * 10L >= out.height() * 9L;
    }

    /** Too little of it is on screen for a line in the tree ({@link ScreenTree#MIN_SIDE}). */
    private static boolean isSliver(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return b.width() < ScreenTree.MIN_SIDE || b.height() < ScreenTree.MIN_SIDE;
    }

    /**
     * @param out gets what a click is about to hit; or null
     * @param label gets the node that matched, which the target is or holds; or null
     */
    private AccessibilityNodeInfo resolveSelector(Selector sel, boolean longClick, boolean editable, JSONObject p,
            JSONObject out, AccessibilityNodeInfo[] label) throws Exception {
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        AccessibilityNodeInfo root = targetWin != null ? windowRoot(targetWin) : getActiveRoot();
        if (root == null) {
            requireLitWindows();
            throw BridgeException.notSent("no_active_window", "No active window to search.").withScreen();
        }
        Look look = look(root, sel);
        boolean input = editable || out != null;
        // Android may have answered from copies: a view that only comes into sight again does not renew its own.
        if (!look.cut && !offers(look, editable) && now() - refreshedAt > COPIES_MS && timeForAnother()) {
            refreshCache();
            AccessibilityNodeInfo fresh = targetWin != null ? windowRoot(targetWin) : getActiveRoot();
            if (fresh != null) {
                root = fresh;
                look = look(root, sel);
            }
        }
        if (input) {
            long from = now();
            boolean again = revealed(look, root, sel, editable);
            if (!again && now() - from > COPIES_MS && timeForAnother()) {
                // A long page takes seconds to read: by now it may show what it did not when that began.
                refreshCache();
                AccessibilityNodeInfo fresh = targetWin != null ? windowRoot(targetWin) : getActiveRoot();
                if (fresh != null) {
                    root = fresh;
                    again = true;
                }
            }
            if (again) look = look(root, sel);
        }
        // What this client's last input leads to can take a moment to show.
        boolean recent = !offers(look, editable) && recentInput(root.getWindowId()) && !(now() - vainAt < VAIN_MS && emptyPage(root) != null);
        long end = now() + CATCH_UP_MS;
        int slept = 0;
        for (; recent && !look.cut && !offers(look, editable) && slept < CATCH_UP_MS && now() < end
                && timeForAnother() && !InputPauseGuard.blocked(this); slept += 80) {
            sleep(80);
            refreshCache();
            AccessibilityNodeInfo next = targetWin != null ? windowRoot(targetWin) : getActiveRoot();
            if (next == null) break;
            root = next;
            look = look(root, sel);
        }
        if (slept > 0) {
            recheckScreen();
            if (input && revealed(look, root, sel, editable)) look = look(root, sel);
        }
        List<Hit> hits = look.hits;
        if (hits == null) throw look.cut ? appSlow(sel, true) : noMatch(sel, "no container matches within");
        Hit control = null;
        if (editable) {
            for (Hit h : hits) {
                if (control == null && h.quality == Selector.EXACT && h.node.isClickable()) control = h;
            }
            List<Hit> fields = new ArrayList<>();
            for (Hit h : hits) if (h.node.isEditable()) fields.add(h);
            hits = fields;
        }
        // Only the title of the page says it: a touch would go to whatever is in the middle.
        boolean titled = !editable && sel.cls == null && sel.words() && hits.removeIf(h -> isPage(h.node));
        List<Hit> pool = bestQuality(hits);
        if (pool.isEmpty()) {
            if (look.cut) throw appSlow(sel, true);
            if (titled) throw noMatch(sel, "it is only the title of the page");
            String instead = editable ? hintInstead(root, sel) : null;
            if (instead == null && control != null) {
                throw noField(sel.describe() + " matches", control.node).withScreen();
            }
            if (instead == null) {
                String hint = timeForAnother() ? wrongKey(root, sel, editable) : null;
                if (hint == null && timeForAnother()) hint = notSeen(root, sel, false, editable, PAST_EDGE_MS);
                if (hint == null && targetWin == null) hint = inFrontHint(root);
                Generation last = latestOf(root.getWindowId());
                if (hint == null && showsEmptyPage(root)) hint = blankPageHint(last);
                if (hint == null && drawsUntoldPage(root)) hint = LATE_PAGE_HINT;
                // An input since then, sent without asking for a tree, may have changed all of it.
                if (hint == null && last != null && last.unchanged && last.allInputs == InputPauseGuard.inputs(-1, "")) hint = UNCHANGED_BEFORE_HINT;
                throw noMatch(sel, editable ? "no input field does" : null).put("hint", hint);
            }
            throw noMatch(sel, "no input field, but one field has this as its hint: " + instead)
                    .put("hint", "Repeat the call with the target named in the error.");
        }
        boolean exact = pool.get(0).quality == Selector.EXACT;

        // target -> matched node, in document order
        Map<AccessibilityNodeInfo, Hit> targetsOf = new LinkedHashMap<>();
        Set<AccessibilityNodeInfo> clickableTargets = new HashSet<>();
        long half = halfArea(root);
        for (Hit h : pool) {
            AccessibilityNodeInfo target = h.node;
            if (!editable) {
                AccessibilityNodeInfo actionable = actionableAncestor(h.node, longClick, half);
                if (actionable != null) {
                    target = actionable;
                    clickableTargets.add(target);
                }
            }
            if (!targetsOf.containsKey(target)) targetsOf.put(target, h);
        }
        // A plain label that merely repeats the text is not a rival to a clickable target.
        List<AccessibilityNodeInfo> targets = new ArrayList<>();
        for (AccessibilityNodeInfo t : targetsOf.keySet()) if (clickableTargets.contains(t)) targets.add(t);
        if (targets.isEmpty()) targets.addAll(targetsOf.keySet());
        if (targets.size() > 1) {
            List<AccessibilityNodeInfo> usable = new ArrayList<>(targets);
            usable.removeIf(PhoneAccessibilityService::isSliver);
            if (!usable.isEmpty()) targets = usable;
            if (!editable) targets.removeAll(holders(targets));
        }
        // There may be another one, also before the one that index names.
        if (look.cut && (targets.size() == 1 || sel.index != null)) throw appSlow(sel, true);

        if (sel.index != null) {
            sortReading(targets);
            if (sel.index >= targets.size()) {
                throw noMatch(sel, "index " + sel.index + " is out of range, " + targets.size()
                        + (targets.size() == 1 ? " target matches" : " targets match"));
            }
            AccessibilityNodeInfo t = targets.get(sel.index);
            return hit(t, targetsOf.get(t), exact, sel, out, label);
        }
        if (targets.size() == 1) {
            AccessibilityNodeInfo only = targets.get(0);
            if (out != null) out.put("hint", clickableTargets.contains(only) ? null : plainHint(root, sel));
            return hit(only, targetsOf.get(only), exact, sel, out, label);
        }

        // Of two controls in the same place a person sees and touches one.
        Set<AccessibilityNodeInfo> covered = new HashSet<>(), maybeCovered = new HashSet<>();
        for (int i = 0; i < targets.size(); i++) {
            for (int j = i + 1; j < targets.size(); j++) {
                AccessibilityNodeInfo a = targets.get(i), b = targets.get(j);
                if (!samePlace(a, b)) continue;
                Boolean over = drawnOver(b, a);
                if (over == null) maybeCovered.add(a); // the later one is usually on top
                else covered.add(over ? a : b);
            }
        }
        if (targets.size() - covered.size() == 1) {
            if (look.cut) throw appSlow(sel, true);
            for (AccessibilityNodeInfo t : targets) {
                if (!covered.contains(t)) return hit(t, targetsOf.get(t), exact, sel, out, label);
            }
        }
        sortReading(targets);
        JSONObject screen = capture(p, targetWin, p).screen;
        JSONArray candidates = new JSONArray();
        ScreenTree.Rows rows = new ScreenTree.Rows();
        for (AccessibilityNodeInfo t : targets) {
            if (candidates.length() >= 8) break;
            Generation g = targetWin != null ? scopedCurrent.get(targetWin.getId()) : current;
            JSONObject c = putState(candidateJson(t, targetsOf.get(t).words(), g, rows), t);
            if (covered.contains(t)) c.put("covered", true);
            else if (maybeCovered.contains(t)) c.put("maybe_covered", true);
            candidates.put(c);
        }
        throw BridgeException.notSent("ambiguous_selector",
                        targets.size() + " targets match; refusing to guess. Add index or a narrower key.")
                .put("candidates", candidates)
                .put("screen", screen);
    }

    private static boolean samePlace(AccessibilityNodeInfo a, AccessibilityNodeInfo b) {
        Rect ra = new Rect(), rb = new Rect();
        a.getBoundsInScreen(ra);
        b.getBoundsInScreen(rb);
        return ra.equals(rb);
    }

    /**
     * Whether a is drawn over b, by the order Android reports for the children
     * of the node that holds both. Null when it reports none (Compose, web
     * pages) or when one holds the other.
     */
    static Boolean drawnOver(AccessibilityNodeInfo a, AccessibilityNodeInfo b) {
        List<AccessibilityNodeInfo> above = new ArrayList<>();
        for (AccessibilityNodeInfo n = b; n != null && above.size() < 64; n = Ask.parent(n)) above.add(n);
        AccessibilityNodeInfo under = null;
        int depth = 0;
        for (AccessibilityNodeInfo n = a; n != null && depth++ < 64; under = n, n = Ask.parent(n)) {
            int i = above.indexOf(n);
            if (i < 0) continue;
            if (i == 0 || under == null) return null;
            int da = under.getDrawingOrder(), db = above.get(i - 1).getDrawingOrder();
            return da <= 0 || db <= 0 || da == db ? null : (Boolean) (da > db);
        }
        return null;
    }

    /** What find gives of one text by default, and of all of them together with max_chars. */
    private static final int FIND_CHARS = 500;
    private static final int FIND_TOTAL_CHARS = 100000;

    /**
     * Puts at most max characters of s from offset on, and its whole length
     * when that is not all of it. Without an offset a cut ends in "…"; with
     * one the parts are exact, so that they can be joined. key_may_be_cut
     * says that Android itself may have left out the end.
     */
    private static int putText(JSONObject o, String key, String s, boolean mayBeCut, int max, Integer offset) throws Exception {
        String part = offset == null ? LongText.cut(s, max) : LongText.part(s, offset, max);
        o.put(key, part);
        if (!part.equals(s)) o.put(key + "_length", s.length());
        if (mayBeCut) o.put(key + "_may_be_cut", true);
        return part.length();
    }

    /**
     * Read-only: every visible node a selector matches, with node_ids from a
     * fresh tree (so a later click can use them). The tree goes through
     * capture, so a protected app answers blocked_app and protected text never
     * matches.
     */
    public JSONObject find(JSONObject p) throws Exception {
        validateOptions(p, FIND_KEYS, false, "find", null);
        SettleMode settleMode = parseSettle(p, false);
        Selector sel = selectorFrom(p, false);
        if (sel == null) {
            throw BridgeException.failed("invalid_args",
                    "Give a selector: text, desc, hint, text_regex, res_id, class, editable or clickable.");
        }
        int max = boundedInt(p, "max", 50, 1, 200, false);
        Integer maxChars = hasValue(p, "max_chars") ? boundedInt(p, "max_chars", FIND_CHARS, 1, 20000, false) : null;
        Integer offset = strictInt(p, "offset", false);
        steadyScreen(settleMode, watch(p));
        JSONObject out = new JSONObject();
        AccessibilityWindowInfo target = targetWindow(p, false);
        boolean scoped = target != null;
        AccessibilityNodeInfo root = target != null ? windowRoot(target) : getActiveRoot();
        List<AccessibilityWindowInfo> ws = windowsSafe();
        Generation g = reusableGeneration(ws, root, scoped);
        // A tree with too few ids left for this answer is not added to: the
        // matches start a fresh one instead of coming back without ids.
        if (g != null && g.free() < max) g = null;
        if (g != null) {
            // The screen is the one the latest tree showed: the matches join
            // that tree, and the ids it (or an earlier find) gave stay valid.
            out.put("package", g.snap.fgPkg);
        } else {
            JSONObject treeParams = new JSONObject().put("format", "json").put("max_nodes", 300);
            if (target != null) treeParams.put("window", target.getId());
            Capture cap = capture(treeParams);
            String err = cap.screen.optString("error", "");
            if ("blocked_app".equals(err)) {
                throw BridgeException.blockedApp(cap.screen.optString("blocked_package", ""));
            }
            out.put("package", cap.snap.fgPkg);
            root = target != null ? windowRoot(target) : getActiveRoot();
            if (root == null || !err.isEmpty()) {
                requireLitWindows();
                out.put("count", 0);
                out.put("matches", new JSONArray());
                return out;
            }
            g = target != null ? scopedCurrent.get(target.getId()) : current;
        }
        Look look = look(root, sel);
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        for (Hit h : bestQuality(look.hits)) nodes.add(h.node);
        sortReading(nodes);
        if (sel.index != null) {
            nodes = sel.index < nodes.size()
                    ? new ArrayList<>(Collections.singletonList(nodes.get(sel.index)))
                    : new ArrayList<>();
        }
        if (nodes.isEmpty()) {
            requireLitWindows();
            if (look.cut) throw appSlow(sel, false);
            // Of one match (exists) only whether it is there is asked.
            if (max > 1) {
                String where = notSeen(root, sel, false, true, PAST_EDGE_FIND_MS);
                out.put("hint", where != null || !look.many ? where : "The page holds more than one search looks at, so it may"
                        + " be there all the same: scroll towards it, or take a phone_screenshot.");
            }
        }
        long half = halfArea(root);
        JSONArray matches = new JSONArray();
        ScreenTree.Rows rows = new ScreenTree.Rows();
        Map<AccessibilityNodeInfo, ScreenTree.N> checkable = new HashMap<>();
        long chars = 0, labelsUntil = now() + CAPTURE_BUDGET_MS;
        boolean labelsCut = false;
        for (AccessibilityNodeInfo node : nodes) {
            if (matches.length() >= max) break;
            ScreenTree.N n = ScreenTree.describeInRow(node, rows);
            if (n.hidden) continue;
            JSONObject o = new JSONObject();
            int id = g == null ? -1 : g.idFor(n);
            if (id > 0) o.put("node_id", id);
            // Many long texts do not fit one answer: past the limit the rest are cut as usual.
            boolean full = maxChars != null && chars < FIND_TOTAL_CHARS;
            chars += putText(o, "text", n.text, n.textCut, full ? maxChars : FIND_CHARS, offset);
            chars += putText(o, "desc", n.desc, n.descCut, full ? maxChars : FIND_CHARS, offset);
            if (n.text.isEmpty()) {
                String label = ScreenTree.foldedLabel(node, labelsUntil);
                if (label == null) {
                    labelsCut = true;
                    if (now() >= labelsUntil) o.put("app_slow", true);
                } else if (!label.isEmpty()) chars += putText(o, "label", label, false, full ? maxChars : FIND_CHARS, offset);
            }
            o.put("hint", clip(n.hint, 120));
            ControlInfo.putJson(o, n);
            o.put("res_id", n.resId);
            o.put("class", n.cls);
            Visibility.clip(node, n.b);
            ScreenTree.putBounds(o, n.b, n.offscreen);
            o.put("clickable", isEffectivelyClickable(node, half));
            o.put("editable", n.editable);
            o.put("enabled", n.enabled);
            ScreenTree.N box = n;
            AccessibilityNodeInfo row = n.checkable ? null : actionableAncestor(node, false, half);
            if (row != null) {
                if (!checkable.containsKey(row)) checkable.put(row, checkableIn(row, half));
                box = checkable.get(row);
            }
            if (box != null && box.checkable && !box.partiallyChecked) o.put("checked", box.checked);
            if (n.password) o.put("password", true);
            matches.put(o);
        }
        out.put("count", nodes.size());
        if (nodes.size() > matches.length() || look.cut || look.many || labelsCut) out.put("truncated", true);
        if (look.cut) out.put("app_slow", true);
        out.put("matches", matches);
        return out;
    }

    // ---------------------------------------------------------------- gestures

    private enum Gesture { COMPLETED, CANCELLED, REJECTED, TIMEOUT, BUSY }

    /**
     * Android cancels any gesture already in progress when dispatchGesture is
     * called again (even by another service), so every dispatch goes through
     * this fair FIFO queue: a second gesture waits for the first to finish.
     */
    private boolean acquireGestureSlot(Aim aim) throws BridgeException {
        return acquireGestureSlot(GESTURE_QUEUE_WAIT_MS, aim);
    }

    /** @param aim the points of a gesture; null for an input that has none of its own */
    private boolean acquireGestureSlot(long waitMs, Aim aim) throws BridgeException {
        boolean waited;
        try {
            waited = !gestureLock.tryLock(0, TimeUnit.MILLISECONDS);
            if (waited && !gestureLock.tryLock(waitMs, TimeUnit.MILLISECONDS)) return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        boolean usable = false;
        try {
            if (waited || aim != null && aim.resized()) {
                // The screen was checked before the wait. It may be off, locked or
                // showing a protected app by now.
                guardInput(false);
                guardScreen(true);
                if (aim != null) aim.check();
            }
            usable = true;
            return true;
        } finally {
            if (!usable) gestureLock.unlock();
        }
    }

    private static BridgeException gestureQueueBusy() {
        return BridgeException.notSent("busy",
                "Another gesture is still running on the phone; the gesture queue is busy. Retry shortly.")
                .put("retry_after_ms", RpcDispatcher.BUSY_RETRY_MS);
    }

    /** Shorter than SLOW_ACTION_MS, so that waiting for a turn is not taken for an app that is slow to refuse. */
    private static final long ACTION_TURN_WAIT_MS = 1500;
    /** Android hands the focus to another window within about 50 ms. */
    private static final long FOCUS_MOVE_MS = 80;

    private boolean act(AccessibilityNodeInfo node, int action) throws BridgeException {
        return act(node, action, null);
    }

    private boolean act(AccessibilityNodeInfo node, int action, Bundle args) throws BridgeException {
        return act(node, action, args, new long[1]);
    }

    /**
     * Performs an accessibility action. Android first moves the focus to the
     * app the node belongs to, and an app that loses the focus may drop the
     * touch it is receiving. With apps side by side that touch can be another
     * client's gesture, so there the action takes its turn among the gestures
     * and ends it once the focus has moved.
     *
     * @param sentAt gets the time just before the action went out, so that settling does not count the wait
     */
    private boolean act(AccessibilityNodeInfo node, int action, Bundle args, long[] sentAt) throws BridgeException {
        ShadeRows.refuse(this, node);
        int apps = 0;
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) apps++;
        }
        if (apps < 2) return perform(node, action, args, sentAt);
        if (!acquireGestureSlot(ACTION_TURN_WAIT_MS, null)) throw gestureQueueBusy();
        try {
            boolean focused = false;
            for (AccessibilityWindowInfo w : windowsSafe()) {
                if (w.getId() == node.getWindowId()) focused = w.isFocused();
            }
            ShadeRows.refuse(this, node);
            boolean ok = perform(node, action, args, sentAt);
            if (!focused) sleep(FOCUS_MOVE_MS);
            return ok;
        } finally {
            gestureLock.unlock();
        }
    }

    private boolean perform(AccessibilityNodeInfo node, int action, Bundle args, long[] sentAt) throws BridgeException {
        Ask.ready();
        boolean earlier = Ask.inputWent();
        InputPauseGuard.beforeInput(this);
        sentAt[0] = now();
        boolean ok = Ask.perform(node, action, args);
        InputPauseGuard.inputDone();
        WebScroll.acted(node.getWindowId());
        // The focus alone changes nothing in the app, and what was refused at once did not either.
        if (action == AccessibilityNodeInfo.ACTION_FOCUS || !ok && now() - sentAt[0] <= SLOW_ACTION_MS) Ask.inputWent(earlier);
        return ok;
    }

    private Gesture runGesture(Path path, long durationMs, Aim aim, int x, int y) throws BridgeException {
        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, durationMs))
                .build();
        return runGesture(gd, durationMs, aim, x, y);
    }

    /** @param starts x and y of every pixel where a finger comes down */
    private Gesture runGesture(GestureDescription gd, long totalDurationMs, Aim aim, int... starts) throws BridgeException {
        if (!acquireGestureSlot(aim)) return Gesture.BUSY;
        try {
            return runGestureLocked(gd, totalDurationMs, aim, starts);
        } finally {
            gestureLock.unlock();
        }
    }

    /** One dispatch while the caller holds gestureLock, through the owner's black screen if there is one. */
    private Gesture runGestureLocked(GestureDescription gd, long totalDurationMs, Aim aim, int... starts)
            throws BridgeException {
        int[] below = windowsAt(starts);
        try (BlackScreen.Pass pass = passCurtain(starts)) {
            if (pass == null) return dispatchAndWait(gd, totalDurationMs);
            checkGestureTarget(pass, aim, below, starts);
            Gesture result = dispatchAndWait(gd, totalDurationMs);
            if (pass.caught && gd.getStrokeCount() == 1) throw BlackScreen.notRouted();
            return pass.intercepted ? Gesture.CANCELLED : result;
        }
    }

    private BlackScreen.Pass passCurtain(int... starts) throws BridgeException {
        if (isCoveredByOther()) {
            throw BridgeException.notSent("obscured", "The black screen of the other DroidPod on this phone covers it.")
                    .put("hint", "No touch gets through it. Only the user can end it, with a double tap. Pictures and trees still work.");
        }
        BlackScreen screen = blackScreen;
        return screen == null ? null : screen.allow(starts);
    }

    /** The windows under the points of a gesture, topmost only; null when nothing covers the phone. */
    private int[] windowsAt(int... points) {
        if (blackScreen == null) return null;
        List<AccessibilityWindowInfo> ws = windowsSafe();
        int[] ids = new int[points.length / 2];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = -1;
            for (AccessibilityWindowInfo w : ws) {
                if (!windowContains(w, points[2 * i], points[2 * i + 1])) continue;
                ids[i] = w.getId();
                break;
            }
        }
        return ids;
    }

    /**
     * Android takes a few frames to open the black screen at a point. What was checked before that could be under
     * another window by now, or the phone turned, locked or paused.
     */
    private void checkGestureTarget(BlackScreen.Pass pass, Aim aim, int[] below, int... starts) throws BridgeException {
        refreshCache();
        recheckScreen();
        guardInput(false);
        if (aim != null) aim.check();
        if (!pass.canDispatch() || !Arrays.equals(below, windowsAt(starts))) {
            throw BridgeException.notSent("gesture_rejected", "Screen changed before the gesture was sent.");
        }
    }

    /** The indicator steps aside for it. */
    private Gesture dispatchAndWait(GestureDescription gd, long totalDurationMs) throws BridgeException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Gesture> result = new AtomicReference<>(Gesture.TIMEOUT);
        // After the wait for the gesture slot: a pause may have come meanwhile.
        InputPauseGuard.beforeInput(this);
        AgentOverlay ov = overlay;
        if (ov != null) ov.beginInputPassthrough();
        try {
            boolean dispatched = dispatchGesture(gd, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    result.set(Gesture.COMPLETED);
                    latch.countDown();
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                }
            }, null);
            if (!dispatched) return Gesture.REJECTED;
            try {
                // A busy phone confirms late, and "unknown" costs the client a look at the screen.
                latch.await(totalDurationMs + 4000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            InputPauseGuard.inputDone();
            return result.get();
        } finally {
            if (ov != null) ov.endInputPassthrough();
        }
    }

    /** A cancelled or unconfirmed gesture may have touched the screen partway. */
    private static void requireCompleted(Gesture g) throws BridgeException {
        switch (g) {
            case COMPLETED:
                return;
            case REJECTED:
                throw BridgeException.notSent("gesture_rejected", "The system refused to dispatch the gesture.");
            case BUSY:
                throw gestureQueueBusy();
            case CANCELLED:
                throw BridgeException.unknown("gesture_cancelled",
                        "The gesture was cancelled partway and may have partly landed.").withScreen();
            default:
                throw BridgeException.unknown("gesture_timeout",
                        "The gesture was dispatched but never confirmed.").withScreen();
        }
    }

    /** How long a dispatched tap, double tap, and long press keep the finger down. */
    private static final long TAP_MS = 80;
    /** Just over half a pixel: rounded, a held finger moves only at the very end. */
    private static final float HOLD_CREEP_PX = 0.51f;
    private static final long DOUBLE_TAP_STROKE_MS = 60;
    // Android ViewConfiguration.DOUBLE_TAP_MIN_TIME is 40ms and DOUBLE_TAP_TIMEOUT is 300ms.
    private static final long DOUBLE_TAP_GAP_MS = 80;
    private static final long DOUBLE_TAP_TOTAL_MS = DOUBLE_TAP_STROKE_MS * 2 + DOUBLE_TAP_GAP_MS;

    /** The phone's own long-press time, which its owner or maker sets, and enough on top to be sure of it. */
    private static long longPressMs() {
        return Math.max(700, ViewConfiguration.getLongPressTimeout() + 200);
    }

    /** The same before a drag: the item has to be picked up before the finger moves, or the list scrolls. */
    private static int dragHoldMs() {
        return Math.max(500, ViewConfiguration.getLongPressTimeout() + 300);
    }

    private Gesture tap(int x, int y, boolean longPress, Aim aim) throws BridgeException {
        Path p = new Path();
        p.moveTo(x, y);
        return runGesture(p, longPress ? longPressMs() : TAP_MS, aim, x, y);
    }

    private Gesture doubleTap(int x, int y, Aim aim) throws BridgeException {
        Path p1 = new Path();
        p1.moveTo(x, y);
        Path p2 = new Path();
        p2.moveTo(x, y);
        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p1, 0, DOUBLE_TAP_STROKE_MS))
                .addStroke(new GestureDescription.StrokeDescription(
                        p2, DOUBLE_TAP_STROKE_MS + DOUBLE_TAP_GAP_MS, DOUBLE_TAP_STROKE_MS))
                .build();
        return runGesture(gd, DOUBLE_TAP_TOTAL_MS, aim, x, y);
    }

    private Gesture swipe(int x1, int y1, int x2, int y2, long durationMs, Aim aim) throws BridgeException {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return runGesture(p, durationMs, aim, x1, y1);
    }

    /** In place of a window id: the drag may end anywhere, since what it started on has it until the finger lifts. */
    private static final int ANYWHERE = -2;

    /**
     * Press-hold-drag: when holdMs > 0, uses StrokeDescription(willContinue=true)
     * followed immediately in onCompleted by continueStroke() so the finger stays
     * down continuously from the long-press into the move. Android sends an event
     * only when a finger moved, and a stroke is over with its last event: a hold
     * that stands still ends at once. So it creeps towards the destination and
     * reaches the next whole pixel, which is what Android rounds to, just before
     * its time is up; the move goes on from there. If the second stroke is
     * refused after the hold already landed, reports CANCELLED (outcome=unknown),
     * never REJECTED (outcome=not_sent).
     *
     * @param via points on the way, none of them the same as the one before it
     * @param toWinId the window the drag ends in, -1 for raw coordinates, or {@link #ANYWHERE}
     */
    private void dragGesture(int x1, int y1, List<int[]> via, int x2, int y2, int toWinId, long holdMs, long durationMs, Aim aim)
            throws BridgeException {
        if (!acquireGestureSlot(aim)) throw gestureQueueBusy();
        try {
            dragGestureLocked(x1, y1, via, x2, y2, toWinId, holdMs, durationMs, aim);
        } finally {
            gestureLock.unlock();
        }
    }

    private void dragGestureLocked(int x1, int y1, List<int[]> via, int x2, int y2, int toWinId, long holdMs, long durationMs, Aim aim)
            throws BridgeException {
        float heldX = x1, heldY = y1;
        if (holdMs > 0) {
            int[] next = via.isEmpty() ? new int[] {x2, y2} : via.get(0);
            if (next[0] != x1) heldX += HOLD_CREEP_PX * Integer.signum(next[0] - x1);
            else heldY += HOLD_CREEP_PX * Integer.signum(next[1] - y1);
        }
        Path movePath = new Path();
        movePath.moveTo(heldX, heldY);
        for (int[] at : via) movePath.lineTo(at[0], at[1]);
        movePath.lineTo(x2, y2);
        // The pointer only knows straight ways. On another one it stays where the finger came down.
        Runnable pointer = via.isEmpty() ? () -> cursorDrag(x1, y1, x2, y2, durationMs) : () -> cursorPress(x1, y1, durationMs);
        if (holdMs <= 0) {
            pointer.run();
            GestureDescription moveGd = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(movePath, 0, durationMs))
                    .build();
            requireCompleted(runGestureLocked(moveGd, durationMs, aim, x1, y1));
            return;
        }
        int[] below = windowsAt(x1, y1);
        try (BlackScreen.Pass pass = passCurtain(x1, y1)) {
            if (pass != null) checkGestureTarget(pass, aim, below, x1, y1);
            holdAndDrag(x1, y1, x2, y2, heldX, heldY, toWinId, holdMs, durationMs, aim, movePath, pointer, pass);
            if (pass != null && pass.intercepted) requireCompleted(Gesture.CANCELLED);
        }
    }

    private static Handler holds;

    /** Where a drag goes on after the hold: it looks at the screen first, and an app that hangs must not hold up the main thread. */
    private static synchronized Handler holdHandler() {
        if (holds == null) {
            HandlerThread t = new HandlerThread("droidpod-hold");
            t.setDaemon(true);
            t.start();
            holds = new Handler(t.getLooper());
        }
        return holds;
    }

    /** @param pass the way through the owner's black screen, or null */
    private void holdAndDrag(int x1, int y1, int x2, int y2, float heldX, float heldY, int toWinId, long holdMs,
            long durationMs, Aim aim, Path movePath, Runnable pointer, BlackScreen.Pass pass) throws BridgeException {
        AgentOverlay ov = overlay;
        Path holdPath = new Path();
        holdPath.moveTo(x1, y1);
        holdPath.lineTo(heldX, heldY);
        GestureDescription.StrokeDescription holdStroke =
                new GestureDescription.StrokeDescription(holdPath, 0, holdMs, true);
        GestureDescription holdGd = new GestureDescription.Builder()
                .addStroke(holdStroke)
                .build();

        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean expired = new AtomicBoolean(false);
        AtomicBoolean lifted = new AtomicBoolean(false);
        AtomicReference<Gesture> result = new AtomicReference<>(Gesture.TIMEOUT);
        AtomicReference<BridgeException> abortError = new AtomicReference<>();
        InputPauseGuard request = InputPauseGuard.request(this);
        Ask.Call call = Ask.call();
        if (ov != null) ov.beginInputPassthrough();
        boolean dispatched;
        try {
            cursorPress(x1, y1, holdMs);
            InputPauseGuard.beforeInput(this);
            dispatched = dispatchGesture(holdGd, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                if (expired.get()) return;
                try {
                    Ask.on(call, this::goOn);
                } catch (Ask.AppSlow e) {
                    abortError.set(BridgeException.unknown("app_slow", "The drag stopped before moving because an app on the screen"
                            + " did not answer; the initial press already landed and was cancelled."));
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                } catch (Throwable e) {
                    // On a thread of its own, where it would end the process.
                    abortError.set(BridgeException.unknown("internal_error", "The drag stopped before moving because of " + e
                            + "; the initial press already landed and was cancelled."));
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                }
            }

            private void goOn() {
                String stop = stepStop();
                if (stop == null && aim.resized()) stop = aim.staleCode();
                if (stop == null && pass != null && !pass.canDispatch()) stop = "gesture_cancelled";
                if (stop != null) {
                    BridgeException ex = BridgeException.unknown(stop,
                            "The drag stopped before moving because the phone state changed (" + stop
                                    + "); the initial press already landed and was cancelled.");
                    if (!GUARD_STOPS.contains(stop)) ex.withScreen();
                    if ("device_locked".equals(stop)) {
                        ex.put("credential_required", LockScreen.needsCredential(PhoneAccessibilityService.this));
                    }
                    abortError.set(ex);
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                    return;
                }
                try {
                    if (toWinId != ANYWHERE) {
                        rejectIfCovered(x2, y2, toWinId, false);
                        rejectProtectedRow(x2, y2);
                    }
                } catch (BridgeException covered) {
                    abortError.set(BridgeException.unknown(covered.code,
                            "The drag stopped before moving because the destination became covered; "
                                    + "the initial press already landed and was cancelled.").withScreen());
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                    return;
                }
                GestureDescription.StrokeDescription moveStroke =
                        holdStroke.continueStroke(movePath, 0, durationMs, false);
                GestureDescription moveGd = new GestureDescription.Builder()
                        .addStroke(moveStroke)
                        .build();
                pointer.run();
                // The callback runs off the RPC thread, without its ThreadLocal.
                if (request.stale(PhoneAccessibilityService.this)) {
                    abortError.set(BridgeException.unknown("paused",
                            "Paused before moving. The initial press already landed and was cancelled."));
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                    return;
                }
                boolean moved = dispatchGesture(moveGd, new GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gd2) {
                        lifted.set(true);
                        result.set(Gesture.COMPLETED);
                        latch.countDown();
                    }

                    @Override
                    public void onCancelled(GestureDescription gd2) {
                        lifted.set(true);
                        result.set(Gesture.CANCELLED);
                        latch.countDown();
                    }
                }, null);
                if (!moved) {
                    // The hold already touched the screen; never report not_sent.
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                }
            }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    lifted.set(true);
                    result.set(Gesture.CANCELLED);
                    latch.countDown();
                }
            }, holdHandler());
        } catch (RuntimeException | BridgeException e) {
            if (ov != null) ov.endInputPassthrough();
            throw e;
        }
        try {
            if (!dispatched) {
                requireCompleted(Gesture.REJECTED);
                return;
            }
            try {
                // 4 s for each of the two confirmations, but no longer than the call may take: 8 s of finger at most.
                if (!latch.await(Math.min(holdMs + durationMs + 8000, 12000), TimeUnit.MILLISECONDS)) {
                    expired.set(true);
                }
            } catch (InterruptedException ignored) {
                expired.set(true);
                Thread.currentThread().interrupt();
            }
            InputPauseGuard.inputDone();
            if (!lifted.get()) cancelHold(holdStroke, x1, y1);
            if (abortError.get() != null) throw abortError.get();
            requireCompleted(result.get());
        } finally {
            if (ov != null) ov.endInputPassthrough();
        }
    }

    /**
     * Takes the finger of a drag that will not move on off the screen; it would stay down until the next gesture.
     * Lifting it would press what it is on. Android cancels the touch when a stroke goes on from another pixel
     * than the last one ended on, and the hold has crept away from where it began. That presses nothing, so it
     * is right after a pause too.
     */
    private void cancelHold(GestureDescription.StrokeDescription hold, int x1, int y1) {
        try {
            Path from = new Path();
            from.moveTo(x1, y1);
            dispatchGesture(new GestureDescription.Builder().addStroke(hold.continueStroke(from, 0, 1, false)).build(),
                    null, null);
        } catch (RuntimeException e) {
            // What became of the drag matters more.
        }
    }

    private Gesture pinchGesture(int f1x1, int f1y1, int f1x2, int f1y2,
            int f2x1, int f2y1, int f2x2, int f2y2, long durationMs, Aim aim) throws BridgeException {
        Path p1 = new Path();
        p1.moveTo(f1x1, f1y1);
        p1.lineTo(f1x2, f1y2);
        Path p2 = new Path();
        p2.moveTo(f2x1, f2y1);
        p2.lineTo(f2x2, f2y2);
        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p1, 0, durationMs))
                .addStroke(new GestureDescription.StrokeDescription(p2, 0, durationMs))
                .build();
        return runGesture(gd, durationMs, aim, f1x1, f1y1, f2x1, f2y1);
    }

    // ---------------------------------------------------------------- screenshot

    private static final int MAX_SCREENSHOT_CALLERS = 16;
    /** file_id -> delivered JPEG bytes; cleared with the cached screenshot geometry. */
    ImageStore images = new ImageStore();
    private final Map<String, Screenshot> lastScreenshots =
            new LinkedHashMap<String, Screenshot>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Screenshot> eldest) {
                    return size() > MAX_SCREENSHOT_CALLERS;
                }
            };

    private Screenshot lastScreenshotFor(JSONObject p) {
        String caller = p.optString(RpcDispatcher.PARAM_CALLER_ID, "");
        synchronized (lastScreenshots) {
            return lastScreenshots.get(caller);
        }
    }

    private void recordScreenshot(JSONObject p, Screenshot shot) {
        String caller = p.optString(RpcDispatcher.PARAM_CALLER_ID, "");
        synchronized (lastScreenshots) {
            lastScreenshots.put(caller, shot);
        }
    }

    private void clearScreenshots() {
        synchronized (lastScreenshots) {
            lastScreenshots.clear();
        }
        images.clear();
    }

    /** One screenshot is encoded at a time, off the main thread. */
    private static final Executor SHOT_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "droidpod-screenshot");
        t.setDaemon(true);
        return t;
    });

    /** Package-private so Robolectric tests can supply a software bitmap when HardwareBuffer is absent. */
    Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) throws BridgeException {
        HardwareBuffer hb = screenshot.getHardwareBuffer();
        Bitmap hw = null;
        try {
            hw = Bitmap.wrapHardwareBuffer(hb, screenshot.getColorSpace());
            if (hw == null) throw new IllegalStateException("Cannot wrap screenshot");
            shot.checkSize(hw.getWidth(), hw.getHeight());
            Bitmap soft = hw.copy(Bitmap.Config.ARGB_8888, shot.drawOnSource());
            if (soft == null) throw new IllegalStateException("Cannot copy screenshot");
            return soft;
        } finally {
            if (hw != null) hw.recycle();
            if (hb != null) hb.close();
        }
    }

    /**
     * A raw software frame of the whole display (no scaling, no grid), for
     * pixel sampling and OCR. Package-private so Robolectric tests can supply
     * a frame directly.
     */
    Bitmap captureSoftwareFrame() throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            throw BridgeException.failed("unsupported", "Screen capture requires Android 11+ (API 30)");
        }
        return captureDisplay(this::softBitmap);
    }

    Bitmap softBitmap(ScreenshotResult screenshot) {
        HardwareBuffer hb = screenshot.getHardwareBuffer();
        Bitmap hw = null;
        try {
            hw = Bitmap.wrapHardwareBuffer(hb, screenshot.getColorSpace());
            Bitmap soft = hw == null ? null : hw.copy(Bitmap.Config.ARGB_8888, false);
            if (soft == null) throw new IllegalStateException("Cannot copy screenshot");
            return soft;
        } finally {
            if (hw != null) hw.recycle();
            if (hb != null) hb.close();
        }
    }

    /** Reads one captured frame on the capture thread. */
    private interface FrameReader<T> {
        T read(ScreenshotResult screenshot) throws Exception;
    }

    private static final long CAPTURE_WAIT_MS = 10_000;
    /**
     * Android up to 16 loses an answer when its system process cleans up memory between the question and the frame
     * ("consumer not alive" in its log), so a late one is asked for again. Those that came took 10 to 300 ms.
     */
    private static final long CAPTURE_AGAIN_MS = 450;
    /** How long a capture that Android refuses for following another too closely is tried again. */
    private static final long CAPTURE_RETRY_MS = 3000;
    private static final long CAPTURE_GAP_STEP_MS = 100;
    private static final long CAPTURE_GAP_MAX_MS = 1200;
    private final ReentrantLock captureLock = new ReentrantLock(true);
    /** When Android took the last request, and the pause it wants after one: 333 ms since Android 12. */
    private long lastCaptureAt, captureGapMs = 334;

    /**
     * One frame of the whole display. Android refuses captures that follow
     * each other too closely. So the callers take turns and keep the pause it
     * wants; a version that wants a longer one refuses, and the pause grows
     * until it accepts.
     */
    private <T> T captureDisplay(FrameReader<T> reader) throws Exception {
        sleep(curtainGoneAt == 0 ? 0 : curtainGoneAt + CURTAIN_GONE_MS - now());
        return captureTurn(frame -> captureOnce(reader, frame));
    }

    /** Takes one picture: 0 once it is in frame, or the errorCode of Android's refusal. */
    private interface Shutter<T> {
        int take(AtomicReference<T> frame) throws Exception;
    }

    private <T> T captureTurn(Shutter<T> shutter) throws Exception {
        boolean queued = !captureLock.tryLock(0, TimeUnit.MILLISECONDS);
        if (queued && !captureLock.tryLock(CAPTURE_WAIT_MS, TimeUnit.MILLISECONDS)) {
            throw BridgeException.failed("busy", "Another screen capture is still running. Retry shortly.");
        }
        try {
            long giveUp = now() + CAPTURE_RETRY_MS;
            for (boolean again = false; ; again = true) {
                long wait = lastCaptureAt > 0 ? lastCaptureAt + captureGapMs - now() : 0;
                if (again) wait = Math.max(wait, CAPTURE_GAP_STEP_MS);
                if (queued || wait > 0) {
                    if (wait > 0) sleep(wait);
                    // The caller checked the screen before it waited, here or for the lock.
                    recheckScreen();
                    guardPixels();
                }
                long previous = lastCaptureAt;
                AtomicReference<T> frame = new AtomicReference<>();
                int refused = shutter.take(frame);
                if (refused == 0) return frame.get();
                if (refused != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                    requireLitWindows();
                    throw BridgeException.failed("screenshot_failed", "takeScreenshot failed with errorCode=" + refused);
                }
                if (now() >= giveUp) {
                    throw BridgeException.failed("screenshot_failed",
                            "Android refused the capture because it followed another too closely. Retry in a second.");
                }
                if (previous > 0) {
                    // The pause still counts from the last capture that was accepted.
                    lastCaptureAt = previous;
                    captureGapMs = Math.min(CAPTURE_GAP_MAX_MS, captureGapMs + CAPTURE_GAP_STEP_MS);
                }
            }
        } finally {
            captureLock.unlock();
        }
    }

    /**
     * A frame as large as the display, for pixels and text. While the owner's black screen is on it shows what is
     * behind that, and no more than region.
     */
    private CurtainCapture.Frame captureFrame(Rect region) throws Exception {
        if (blackScreen == null && !isCoveredByOther()) {
            Bitmap frame = captureSoftwareFrame();
            if (blackScreen == null && !isCoveredByOther()) return new CurtainCapture.Frame(frame, false, null);
            frame.recycle();
        }
        return captureBehind(region);
    }

    /** Never lifts the black screen for the camera. */
    private CurtainCapture.Frame captureBehind(Rect region) throws Exception {
        if (Build.VERSION.SDK_INT < 34) {
            throw BridgeException.failed("unsupported", "Screenshots with black screen require Android 14 or later.")
                    .put("hint", "Use phone_get_tree. The user can end the black screen with a double tap.");
        }
        return captureTurn(frame -> {
            for (boolean last = false; ; last = true) {
                int[] size = screenSize();
                CurtainCapture windows = new CurtainCapture(this, windowsSafe(), region, SHOT_EXECUTOR);
                try {
                    frame.set(windows.take(size[0], size[1], last));
                } finally {
                    lastCaptureAt = windows.askedAt;
                }
                if (frame.get() != null) return 0;
                refreshCache();
            }
        });
    }

    /** Says in an answer that its picture comes from behind the black screen, and where that leaves it empty. */
    private static void putBehind(JSONObject out, CurtainCapture.Frame frame) throws JSONException {
        if (!frame.behind) return;
        out.put("black_screen", true);
        if (frame.bare != null) out.put("left_black", boundsJson(frame.bare));
    }

    /**
     * Asks Android for one frame, and again while none comes: 0 once it was read into frame, or the errorCode of the
     * refusal. The first answer counts, whichever request it is for.
     */
    private <T> int captureOnce(FrameReader<T> reader, AtomicReference<T> frame) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<BridgeException> error = new AtomicReference<>();
        AtomicInteger refused = new AtomicInteger();
        // Set once an answer is there, before it is read, and when none is wanted any more.
        AtomicBoolean answered = new AtomicBoolean();
        // The requests that Android has not turned away for coming too soon.
        AtomicInteger open = new AtomicInteger();
        TakeScreenshotCallback answer = new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult screenshot) {
                if (answered.getAndSet(true)) {
                    HardwareBuffer late = screenshot.getHardwareBuffer();
                    if (late != null) late.close();
                    return;
                }
                // Copying, scaling and compressing a full-screen bitmap takes long
                // enough to stall the main thread, which also delivers this
                // service's accessibility events; it runs elsewhere.
                SHOT_EXECUTOR.execute(() -> {
                    try {
                        frame.set(reader.read(screenshot));
                    } catch (BridgeException e) {
                        error.set(e);
                    } catch (Throwable e) {
                        error.set(BridgeException.failed("screenshot_failed", "Could not read or encode the screenshot."));
                    } finally {
                        latch.countDown();
                    }
                });
            }

            @Override
            public void onFailure(int errorCode) {
                // Too soon says nothing about the request before, which can still be answered. Any other reason
                // (no such display, no right to it) holds for that one as well.
                if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && open.decrementAndGet() > 0) return;
                if (answered.getAndSet(true)) return;
                refused.set(errorCode);
                latch.countDown();
            }
        };
        AgentOverlay ov = overlay;
        if (ov != null) ov.suppressForScreenshot(true);
        try {
            long end = now() + CAPTURE_WAIT_MS;
            for (boolean again = false; ; again = true) {
                if (again && !answered.get()) {
                    // The frame will be of a later moment than the one that was checked.
                    recheckScreen();
                    guardPixels();
                }
                long previous = lastCaptureAt;
                int asked = 0;
                if (!answered.get()) {
                    asked = open.incrementAndGet();
                    takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, answer);
                    // Taken after the call: hiding the overlay is not part of the pause.
                    lastCaptureAt = now();
                }
                long wait = Math.min(end - now(), Math.max(CAPTURE_AGAIN_MS, captureGapMs));
                boolean done = latch.await(wait, TimeUnit.MILLISECONDS);
                // The pause counts from the last request that Android took.
                if (again && open.get() < asked) lastCaptureAt = previous;
                if (done) break;
                if (now() >= end) throw BridgeException.failed("screenshot_timeout", "takeScreenshot timed out");
            }
        } finally {
            answered.set(true);
            if (ov != null) ov.suppressForScreenshot(false);
        }
        if (error.get() != null) throw error.get();
        return refused.get();
    }

    /** Raw shape of a region argument: x, y, width, height relative to the base space. */
    private int[] parseRegion(JSONObject r, String ctx, boolean input) throws BridgeException {
        if (r == null) throw BridgeException.failed("invalid_args", ctx + " must be an object with x, y, width and height.");
        int[] vals = new int[4];
        String[] names = {"x", "y", "width", "height"};
        for (int i = 0; i < 4; i++) {
            Object v = r.opt(names[i]);
            if (!(v instanceof Number)) {
                throw BridgeException.failed("invalid_args", ctx + "." + names[i] + " must be an integer.");
            }
            double d = ((Number) v).doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw BridgeException.failed("invalid_args", ctx + "." + names[i] + " must be an integer.");
            }
            vals[i] = (int) d;
        }
        if (vals[2] < 1 || vals[3] < 1) throw BridgeException.failed("invalid_args", ctx + ".width and height must be positive.");
        return vals;
    }

    /** Maps a region or point from window or screen space into screen pixels. */
    private Rect regionToScreen(JSONObject p, JSONObject region, AccessibilityWindowInfo target)
            throws BridgeException {
        int[] v = parseRegion(region, "region", false);
        String space = inputSpaceRead(p, target);
        int x = v[0], y = v[1], w = v[2], h = v[3];
        if ("window".equals(space)) {
            Rect wb = new Rect();
            target.getBoundsInScreen(wb);
            if (x < 0 || y < 0 || (long) x + w > wb.width() || (long) y + h > wb.height()) {
                throw saysWhere(BridgeException.failed("out_of_bounds",
                        "region is outside the " + wb.width() + "x" + wb.height() + " window."), wb);
            }
            return new Rect(wb.left + x, wb.top + y, wb.left + x + w, wb.top + y + h);
        }
        int[] size = screenSize();
        if (x < 0 || y < 0 || (long) x + w > size[0] || (long) y + h > size[1]) {
            throw BridgeException.failed("out_of_bounds", "region is outside the screen.");
        }
        Rect out = new Rect(x, y, x + w, y + h);
        if (target != null) {
            Rect wb = new Rect();
            target.getBoundsInScreen(wb);
            if (!wb.contains(out)) {
                throw saysWhere(BridgeException.failed("out_of_bounds", "region is outside the requested window."), wb);
            }
        }
        return out;
    }

    private static String inputSpaceRead(JSONObject p, AccessibilityWindowInfo target) throws BridgeException {
        String space = p == null || p.isNull("coord_space") ? "screen" : p.optString("coord_space", "screen");
        if (!"window".equals(space) && !"screen".equals(space)) {
            throw BridgeException.failed("invalid_args", "coord_space must be screen or window.");
        }
        if ("window".equals(space) && target == null) {
            throw BridgeException.failed("invalid_args", "coord_space \"window\" needs a window argument.");
        }
        return space;
    }

    /** Sample RGB colors without encoding a screenshot: points or a region grid. */
    public JSONObject getPixels(JSONObject p) throws Exception {
        validateOptions(p, GET_PIXELS_KEYS, false, "phone_get_pixels", null);
        AccessibilityWindowInfo target = targetWindow(p, false);
        Object ptsRaw = p.opt("points");
        Object regRaw = p.opt("region");
        boolean hasPoints = ptsRaw instanceof JSONArray;
        boolean hasRegion = regRaw instanceof JSONObject;
        if (hasPoints == hasRegion) {
            throw BridgeException.failed("invalid_args", "Provide either points or region, not both.");
        }
        if (p.has("points") && !p.isNull("points") && !hasPoints) {
            throw BridgeException.failed("invalid_args", "points must be an array of {x, y} objects.");
        }
        if (p.has("region") && !p.isNull("region") && !hasRegion) {
            throw BridgeException.failed("invalid_args", "region must be an object with x, y, width and height.");
        }
        int step = p.has("step") && !p.isNull("step") ? p.optInt("step", 0) : 0;
        if (step < 0 || step > 200) throw BridgeException.failed("invalid_args", "step must be an integer from 1 to 200.");
        int maxSamples = p.has("max_samples") && !p.isNull("max_samples") ? p.optInt("max_samples", 256) : 256;
        if (maxSamples < 1 || maxSamples > PixelSampler.MAX_SAMPLES) {
            throw BridgeException.failed("invalid_args", "max_samples must be an integer from 1 to 1024.");
        }
        boolean unique = p.optBoolean("unique", false);
        String space = inputSpaceRead(p, target);
        int[] size = screenSize();
        requireSeen(p, layout(), false);

        ArrayList<PixelSampler.Point> points = new ArrayList<>();
        if (hasPoints) {
            JSONArray arr = (JSONArray) ptsRaw;
            if (arr.length() < 1 || arr.length() > PixelSampler.MAX_POINTS) {
                throw BridgeException.failed("invalid_args", "points must hold 1 to 64 {x, y} objects.");
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) throw BridgeException.failed("invalid_args", "points[" + i + "] must be an object with x and y.");
                int x = (int) numberField(o, "x", "points[" + i + "].x");
                int y = (int) numberField(o, "y", "points[" + i + "].y");
                if ("window".equals(space)) {
                    int[] mapped = windowPoint(target, x, y);
                    points.add(new PixelSampler.Point(mapped[0], mapped[1]));
                } else {
                    if (x < 0 || y < 0 || x >= size[0] || y >= size[1]) {
                        throw BridgeException.failed("out_of_bounds", "(" + x + "," + y + ") is outside the screen.");
                    }
                    if (target != null) {
                        Rect wb = new Rect();
                        target.getBoundsInScreen(wb);
                        if (!wb.contains(x, y)) {
                            throw saysWhere(BridgeException.failed("out_of_bounds", "(" + x + "," + y + ") is outside the requested window."), wb);
                        }
                    }
                    points.add(new PixelSampler.Point(x, y));
                }
            }
        }
        Rect region = hasRegion ? regionToScreen(p, (JSONObject) regRaw, target) : null;
        if (hasRegion) requireSameApp(p, region);
        for (PixelSampler.Point pt : points) requireSameApp(p, pt.x, pt.y, false);
        if (p.has(RpcDispatcher.PARAM_DIRECT) && awaitTouched(p)) {
            p.remove(RpcDispatcher.PARAM_DIRECT);
            return getPixels(p); // the window can be another by now
        }

        guardScreen(true);
        guardPixels();
        long checked = now();
        List<Rect> bars = protectedBars();
        Rect wanted = hasRegion ? new Rect(region) : new Rect();
        for (PixelSampler.Point pt : points) wanted.union(pt.x, pt.y, pt.x + 1, pt.y + 1);
        CurtainCapture.Frame frame = captureFrame(wanted);
        Bitmap bmp = Screenshot.blackOut(frame.bitmap, bars);
        JSONObject out = new JSONObject();
        try {
            putBehind(out, frame);
            int w = bmp.getWidth(), h = bmp.getHeight();
            checkFrame(bmp, size, target);
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            if (target != null) out.put("window", windowInfoJson(target, p));
            if (hasPoints) {
                JSONArray colors = new JSONArray();
                for (PixelSampler.Point pt : points) {
                    int c = PixelSampler.sample(px, w, h, pt.x, pt.y);
                    JSONObject o = new JSONObject();
                    o.put("x", pt.x);
                    o.put("y", pt.y);
                    o.put("hex", PixelSampler.hex(c));
                    o.put("r", (c >> 16) & 0xFF);
                    o.put("g", (c >> 8) & 0xFF);
                    o.put("b", c & 0xFF);
                    o.put("a", (c >>> 24) & 0xFF);
                    colors.put(o);
                }
                out.put("mode", "points");
                out.put("colors", colors);
            } else {
                PixelSampler.Grid grid = PixelSampler.grid(px, w, h,
                        region.left, region.top, region.width(), region.height(), step, maxSamples);
                out.put("mode", "grid");
                out.put("region", boundsJson(region));
                out.put("step", grid.step);
                out.put("cols", grid.cols);
                out.put("rows", grid.rows);
                if (unique) {
                    JSONArray hist = new JSONArray();
                    for (PixelSampler.ColorCount cc : PixelSampler.histogram(grid.colors)) {
                        hist.put(new JSONObject().put("hex", PixelSampler.hex(cc.argb)).put("count", cc.count));
                    }
                    out.put("colors", hist);
                } else {
                    JSONArray samples = new JSONArray();
                    for (int c : grid.colors) samples.put(PixelSampler.hex(c));
                    out.put("samples", samples);
                }
            }
        } finally {
            bmp.recycle();
        }
        recheckFrame(checked, bars);
        return out;
    }

    /** Refuses a frame of another layout than the one its region was worked out for. */
    private void checkFrame(Bitmap bmp, int[] size, AccessibilityWindowInfo target) throws BridgeException {
        if (bmp.getWidth() != size[0] || bmp.getHeight() != size[1]) {
            // Rotate/resize mismatch means the display changed mid-capture.
            throw BridgeException.failed("screenshot_failed", "The captured frame does not match the screen size.");
        }
        if (target == null) return;
        Rect was = new Rect();
        target.getBoundsInScreen(was);
        if (!was.equals(windowBounds(target.getId()))) {
            throw BridgeException.failed("screenshot_failed", "The window closed or moved before the capture.");
        }
    }

    private static double numberField(JSONObject o, String key, String ctx) throws BridgeException {
        Object v = o.opt(key);
        if (!(v instanceof Number)) throw BridgeException.failed("invalid_args", ctx + " must be an integer.");
        double d = ((Number) v).doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d)) throw BridgeException.failed("invalid_args", ctx + " must be an integer.");
        return d;
    }

    /** On-device lightweight OCR of a region or a named window. */
    public JSONObject runOcr(JSONObject p) throws Exception {
        validateOptions(p, OCR_KEYS, false, "phone_ocr", null);
        AccessibilityWindowInfo target = targetWindow(p, false);
        int[] size = screenSize();
        requireSeen(p, layout(), false);
        Object regRaw = p.opt("region");
        Rect region;
        if (regRaw == null || p.isNull("region")) {
            if (target != null) {
                target.getBoundsInScreen(region = new Rect());
            } else {
                region = new Rect(0, 0, size[0], size[1]);
            }
        } else if (regRaw instanceof JSONObject) {
            region = regionToScreen(p, (JSONObject) regRaw, target);
            requireSameApp(p, region);
        } else {
            throw BridgeException.failed("invalid_args", "region must be an object with x, y, width and height.");
        }
        // A window can hang over any edge of the screen, and only what is on it is in the picture.
        if (!region.intersect(0, 0, size[0], size[1])) {
            throw BridgeException.failed("out_of_bounds", "The region is off the screen.");
        }
        long area = (long) region.width() * region.height();
        if (area > OcrEngine.MAX_PIXELS) {
            throw BridgeException.failed("region_too_large",
                    "The OCR region is " + region.width() + "x" + region.height()
                            + "; keep it under " + OcrEngine.MAX_PIXELS + " pixels (for example a window or a crop).");
        }
        if (p.has(RpcDispatcher.PARAM_DIRECT) && awaitTouched(p)) {
            p.remove(RpcDispatcher.PARAM_DIRECT);
            return runOcr(p); // as in getPixels
        }
        guardScreen(true);
        guardPixels();
        long checked = now();
        List<Rect> bars = protectedBars();
        CurtainCapture.Frame frame = captureFrame(region);
        Bitmap bmp = Screenshot.blackOut(frame.bitmap, bars);
        JSONObject out = new JSONObject();
        try {
            putBehind(out, frame);
            checkFrame(bmp, size, target);
            int rw = region.width(), rh = region.height();
            int[] px = new int[rw * rh];
            bmp.getPixels(px, 0, rw, region.left, region.top, rw, rh);
            OcrEngine.Result res = OcrEngine.recognize(px, rw, rh);
            out.put("engine", OcrEngine.ENGINE);
            out.put("languages", new JSONArray().put("latin"));
            JSONArray lines = new JSONArray();
            for (OcrEngine.Line line : res.lines) {
                JSONObject lo = new JSONObject();
                lo.put("text", line.text);
                lo.put("bounds", new JSONArray()
                        .put(region.left + line.left).put(region.top + line.top)
                        .put(region.left + line.right).put(region.top + line.bottom));
                lo.put("confidence", Math.round(line.confidence * 100) / 100.0);
                lines.put(lo);
            }
            out.put("text", res.text);
            out.put("lines", lines);
            out.put("confidence", Math.round(res.confidence * 100) / 100.0);
            if (res.truncated) out.put("truncated", true);
            out.put("region", boundsJson(region));
            if (target != null) out.put("window", windowInfoJson(target, p));
        } finally {
            bmp.recycle();
        }
        recheckFrame(checked, bars);
        return out;
    }

    public JSONObject takeScreenshotBase64(JSONObject p) throws Exception {
        if (Build.VERSION.SDK_INT < 30) {
            throw BridgeException.failed("unsupported", "takeScreenshot requires Android 11+ (API 30)");
        }
        awaitTouched(p);
        String layout = layout();
        try {
            return takeScreenshot(p, true);
        } catch (BridgeException e) {
            if (!"stale_screenshot".equals(e.code) || layout.equals(layout())) throw e;
        }
        beforeRead(); // the phone turned while the picture was taken
        return takeScreenshot(p, true);
    }

    /** Notes what is on the screen the picture is about to be taken of. */
    private void showsApps(Screenshot shot, JSONObject p) throws BridgeException {
        requireSameApp(p, shot.region());
        List<AccessibilityWindowInfo> ws = windowsSafe();
        shot.keyboard = imeBounds(ws) != null;
        ScreenLayout.readsApps(AppWindows.list(appWindows(ws)));
    }

    /** @param again whether to take another picture when the window moved while this one waited for its turn */
    private JSONObject takeScreenshot(JSONObject p, boolean again) throws Exception {
        AccessibilityWindowInfo targetWin = targetWindow(p, false);
        Screenshot.ScreenContext ctx = screenContextFor(targetWin);
        requireSeen(p, ScreenLayout.of(new int[] {ctx.width, ctx.height}, ctx.rotation), false);
        Screenshot shot = Screenshot.create(ctx, p, lastScreenshotFor(p), targetWin != null && ctx.bounds != null ? ctx.bounds : boundsOf(targetWin));
        showsApps(shot, p);
        int quality = p.optInt("quality", 75);
        long checked = now();
        List<Rect> bars = protectedBars();
        CurtainCapture.Frame behind = blackScreen == null && !isCoveredByOther() ? null : captureBehind(shot.region());
        Screenshot.Encoded encoded;
        if (behind == null) {
            encoded = captureDisplay(screenshot -> {
                Bitmap soft = Screenshot.blackOut(screenshotBitmap(screenshot, shot), bars);
                try {
                    return shot.encode(soft, quality);
                } finally {
                    soft.recycle();
                }
            });
        } else {
            Bitmap soft = Screenshot.blackOut(behind.bitmap, bars);
            try {
                shot.checkSize(soft.getWidth(), soft.getHeight());
                encoded = shot.encode(soft, quality);
            } finally {
                soft.recycle();
            }
        }
        // A callback that arrives after the timeout must not replace the last delivered geometry.
        recheckFrame(checked, bars);
        Screenshot.ScreenContext after = screenContextFor(targetWin);
        if (again && (shot.windowMoved(after) || behind == null && (blackScreen != null || isCoveredByOther()))) return takeScreenshot(p, false);
        shot.checkContext(after);
        if (targetWin != null && windowById(targetWin.getId()) == null) {
            targetWindow(p, false); // says which windows there are when none has its name any more, as with an id
            if (again) return takeScreenshot(p, false);
            throw BridgeException.notSent("stale_screenshot", "The window closed since the screenshot.");
        }
        JSONObject out = deliver(shot, encoded);
        if (behind != null) putBehind(out, behind);
        if (targetWin != null) out.put("window", windowInfoJson(targetWin, p));
        recordScreenshot(p, shot);
        return out;
    }

    // ---------------------------------------------------------------- click

    private static final String WENT_AWAY = "The target went away before the click.";

    public JSONObject click(JSONObject p) throws Exception {
        boolean[] scrolled = {false};
        try {
            return clickOnce(p, scrolled);
        } catch (BridgeException e) {
            if (scrolled[0]) throw afterScroll(e);
            // A page that was drawn anew has put another node in the place of the one the selector found.
            if (!WENT_AWAY.equals(e.getMessage()) || hasValue(p, "node_id") || !timeForAnother()) throw e;
            refreshCache();
            return clickOnce(p, scrolled);
        }
    }

    /** @param scrolled gets whether the page was scrolled to the node, see {@link #resolveNode(int, boolean[], AccessibilityWindowInfo)} */
    private JSONObject clickOnce(JSONObject p, boolean[] scrolled) throws Exception {
        validateOptions(p, CLICK_KEYS, true, "phone_click", null);
        SettleMode settleMode = parseSettle(p, true);
        boolean longClick = p.optBoolean("long_click", false);
        boolean doubleClick = p.optBoolean("double_click", false);
        if (longClick && doubleClick) {
            throw BridgeException.notSent("invalid_args", "Cannot combine long_click and double_click.");
        }
        Integer nodeId = strictInt(p, "node_id", true);
        Selector targetSel = parseTargetSelector(p, "phone_click.target");
        boolean hasTopSelAny = false;
        for (String k : SELECTOR_KEYS) {
            if (p.has(k)) {
                hasTopSelAny = true;
                break;
            }
        }
        if (targetSel != null && hasTopSelAny) {
            throw BridgeException.notSent("invalid_args",
                    "Do not mix target with top-level selector keys.");
        }
        Selector topSel = targetSel != null ? null : selectorFrom(p, true);
        Selector sel = targetSel != null ? targetSel : topSel;
        Integer x = strictInt(p, "x", true);
        Integer y = strictInt(p, "y", true);
        boolean hasSelectorMod = targetSel == null && (hasValue(p, "within") || hasValue(p, "index"));
        boolean hasCoords = x != null || y != null;
        boolean hasCoordMod = hasValue(p, "coord_space") || hasValue(p, "screenshot_id");
        if (hasSelectorMod && topSel == null) {
            throw BridgeException.notSent("invalid_args",
                    "within and index require a selector key: text, desc, hint, text_regex, res_id, class, editable or clickable.");
        }
        int modes = (nodeId != null ? 1 : 0) + (sel != null ? 1 : 0) + (hasCoords ? 1 : 0);
        if (modes > 1) {
            throw BridgeException.notSent("invalid_args",
                    "Provide exactly one target: node_id, a selector (top-level or target), or x and y.");
        }
        if (hasCoords && (x == null || y == null)) {
            throw BridgeException.notSent("invalid_args", "Coordinate clicks need both x and y.");
        }
        boolean byNode = nodeId != null || sel != null;
        if (hasCoordMod && !hasCoords) {
            throw BridgeException.notSent("invalid_args", "Use coord_space and screenshot_id with x and y only.");
        }
        if (!byNode && !hasCoords) {
            throw BridgeException.notSent("invalid_args",
                    "Provide node_id, a selector (top-level or target), or x and y.");
        }
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        guardInput(false);

        Snapshot before = snapshotFor(targetWin);
        JSONObject out = new JSONObject();

        if (!byNode) {
            int tx = x;
            int ty = y;
            Screenshot.ScreenContext ctx = screenContextFor(targetWin);
            Aim aim = new Aim(false, true);
            aim.coordinatesOf(p);
            String space = inputSpace(p, targetWin);
            if ("window".equals(space)) {
                if (hasValue(p, "screenshot_id")) {
                    throw BridgeException.notSent("invalid_args",
                            "screenshot_id requires coord_space \"screenshot\".");
                }
                int[] mapped = windowPoint(targetWin, x, y);
                tx = mapped[0];
                ty = mapped[1];
            } else {
                Screenshot shot = Screenshot.forCoordinates(lastScreenshotFor(p), p, p, ctx);
                if (shot != null) {
                    aim.coordinatesOf(shot);
                    int[] mapped = shot.map(x, y);
                    tx = mapped[0];
                    ty = mapped[1];
                }
                if (tx < 0 || ty < 0 || tx >= ctx.width || ty >= ctx.height) {
                    throw BridgeException.notSent("out_of_bounds",
                            "(" + tx + "," + ty + ") is outside the " + ctx.width + "x" + ctx.height + " screen.");
                }
                requireInsideWindow(targetWin, tx, ty);
            }
            if (!longClick && !doubleClick) notePageTap(tx, ty, before, p);
            aimCursor(tx, ty, waitCursor(settleMode));
            aim.given(tx, ty).at(tx, ty, targetWin != null ? targetWin.getId() : -1);
            long[] sentAt = new long[1];
            if (doubleClick) {
                cursorPress(tx, ty, DOUBLE_TAP_TOTAL_MS);
                requireCompleted(doubleTap(tx, ty, aim));
                out.put("method", "gesture_double_tap_xy");
            } else {
                cursorPress(tx, ty, longClick ? longPressMs() : TAP_MS);
                AccessibilityNodeInfo row = deafTo(tx, ty, longClick);
                if (row != null) aim.check();
                if (row != null && act(row, longClick ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK,
                        null, sentAt)) {
                    out.put("method", "accessibility_action");
                } else {
                    if (row != null) requireQuickRefusal(now() - sentAt[0]);
                    sentAt[0] = 0;
                    requireCompleted(tap(tx, ty, longClick, aim));
                    out.put("method", "gesture_xy");
                }
            }
            out.put("outcome", BridgeException.SENT);
            out.put("x", tx);
            out.put("y", ty);
            finishClick(out, before, sentAt[0] != 0 ? sentAt[0] : now(), p, null, tx, ty);
            return out;
        }

        AccessibilityNodeInfo[] label = {null};
        Callable<AccessibilityNodeInfo> look = () -> inNamed(targetWin, nodeId != null
                ? resolveNode(nodeId, scrolled, targetWin)
                : resolveSelector(sel, longClick, false, p, out, label), nodeId != null);
        AccessibilityNodeInfo target = look.call();
        if (settleMode != SettleMode.NONE && settleRushed(target)) target = look.call();
        target = whenEnabled(target, "The target", look);
        before.plain = (String) out.remove("hint");
        if (scrolled[0]) out.put("scrolled_into_view", true);
        if (targetWin == null) before.watch = watch(target.getWindowId());
        // The click action would give it the focus, but not the keyboard's connection.
        AccessibilityNodeInfo place = shownPlaceOf(target, scrolled);
        if (scrolled[0]) out.put("scrolled_into_view", true);
        if (place != null) {
            target = place;
            label[0] = null;
            out.put("promoted_to_parent", true);
        }

        boolean web = isWebContentNode(target), chrome = TouchPoint.ofChrome(target);
        // What is in a plain container is what it is there for. In Firefox every element says that it is clickable.
        boolean inside = chrome || !web && (target.isClickable() || ScreenTree.longClickable(target));
        if (doubleClick) {
            Aim aim = new Aim(true, false);
            TouchPoint point = touchPoint(target, label[0], inside, true);
            if (point == null) throw BridgeException.notSent("not_visible", "The target is off screen.").withScreen();
            requireUncovered(point, targetWin, p);
            if (web) putRival(out, point);
            int cx = point.x, cy = point.y;
            aimCursor(cx, cy, waitCursor(settleMode));
            aim.at(cx, cy, target.getWindowId());
            cursorPress(cx, cy, DOUBLE_TAP_TOTAL_MS);
            requireCompleted(doubleTap(cx, cy, aim));
            out.put("outcome", BridgeException.SENT);
            out.put("method", "gesture_double_tap");
            out.put("x", cx);
            out.put("y", cy);
            finishClick(out, before, now(), p, target, cx, cy);
            return out;
        }

        if (web && !longClick && notePageClick(target, before, p)) {
            // The page can have moved on in that time.
            if (!Ask.refresh(target) || !target.isVisibleToUser()) throw BridgeException.notSent("stale_node", WENT_AWAY).withScreen();
            if (label[0] != null && !Ask.refresh(label[0])) label[0] = null;
        }
        // Promote to a clickable ancestor only when the target itself is not
        // clickable, and deliver exactly one action.
        // Web DOM nodes (Chrome Custom Tabs, Android WebView, GeckoView) often
        // report ACTION_CLICK=true while only moving focus instead of firing
        // touch/pointer handlers on SPA tabs and custom controls. Deliver a
        // single real touch gesture up front so the click is never sent twice.
        // Not where another control lies at the same point, such as the button
        // of a fixed bar: only the action is sure to reach the one that was named.
        AccessibilityNodeInfo actionable = actionableAncestor(target, longClick);
        if (longClick && actionable != null && !actionable.isLongClickable() && ofKeyboard(actionable)) actionable = null;
        TouchPoint point = null;
        if (place != null) {
            // By an action the page would not know where, and it could take no touch for the field afterwards.
            Rect b = visibleBounds(place);
            for (int i = 0; b != null && point == null && i < 3; i++) point = freePoint(place, b, i);
            if (point == null) throw noFreePlace(b == null);
        } else if (web || actionable == null) {
            point = touchPoint(target, label[0], inside, longClick || !chrome || actionable == null || TouchPoint.isChoice(target));
        }
        // The little window with Cut and Copy lies over the page's own buttons for the text that is selected, and closing it ends that.
        boolean hidden = web && !longClick && actionable != null && point != null && isUnderToolbar(point, target);
        boolean byAction = place == null && actionable != null
                && (point == null || (point.other != null || point.under || hidden) && !longClick);
        AccessibilityNodeInfo holder = actionable;
        if (byAction && chrome && !longClick) actionable = TouchPoint.element(label[0] != null ? label[0] : target, holder);
        // Bring the cursor to where the input lands first.
        if (byAction || point == null) {
            aimCursorAt(target, false, waitCursor(settleMode));
        } else {
            requireUncovered(point, targetWin, p);
            aimCursor(point.x, point.y, waitCursor(settleMode));
        }
        long[] sentAt = new long[1];
        if (before.click != null) {
            Rect b = new Rect();
            target.getBoundsInScreen(b);
            boolean touch = !byAction && point != null;
            before.click.at = new int[] {touch ? point.x : b.centerX(), touch ? point.y : b.centerY()};
        }
        if (byAction) {
            cursorPressNode(target, longClick);
            boolean listed = windowById(target.getWindowId()) != null;
            boolean ok = act(actionable, longClick
                    ? AccessibilityNodeInfo.ACTION_LONG_CLICK
                    : AccessibilityNodeInfo.ACTION_CLICK, null, sentAt);
            long took = now() - sentAt[0];
            if (ok) {
                out.put("outcome", BridgeException.SENT);
                out.put("method", "accessibility_action");
                if (!holder.equals(target) && actionable.equals(holder)) out.put("promoted_to_parent", true);
                Rect b = new Rect();
                target.getBoundsInScreen(b);
                finishClick(out, before, sentAt[0], p, target, b.centerX(), b.centerY());
                if (point != null && !hidden && UNCHANGED_HINT.equals(out.opt("hint"))) {
                    out.put("hint", UNCHANGED + " The element was clicked without a touch, because another control"
                            + " seems to lie over it, and some pages ignore that. If a phone_screenshot shows it uncovered, click there by x and y: "
                            + point.x + ", " + point.y + ".");
                }
                return out;
            }
            requireQuickRefusal(took);
            // Refused, perhaps because the target went away while the click waited for its turn.
            if (listed && windowById(target.getWindowId()) == null) {
                throw BridgeException.notSent("window_not_found", "The window closed before the click.")
                        .put("windows", windowsJson(windowsSafe(), 5));
            }
            if (!Ask.refresh(target) || !target.isVisibleToUser()) {
                throw BridgeException.notSent("stale_node", WENT_AWAY).withScreen();
            }
        }

        Aim aim = new Aim(true, false);
        if (!web && point == null) point = touchPoint(target, label[0], inside, true);
        if (point == null) throw BridgeException.notSent("not_visible", "The target is off screen.").withScreen();
        requireUncovered(point, targetWin, p);
        if (web) putRival(out, point);
        int cx = point.x, cy = point.y;
        aim.at(cx, cy, target.getWindowId());
        cursorPress(cx, cy, longClick ? longPressMs() : TAP_MS);
        requireCompleted(tap(cx, cy, longClick, aim));
        out.put("outcome", BridgeException.SENT);
        out.put("method", web ? "gesture_web" : "gesture_bounds_fallback");
        out.put("x", cx);
        out.put("y", cy);
        finishClick(out, before, now(), p, target, cx, cy);
        return out;
    }

    /** How soon after an input that nothing waited for a click can miss a web page's button which that has moved. */
    private static final int RUSH_MS = 500;
    /** For each client the window and the time of its last input, if nothing waited for what that did. */
    private final Map<String, long[]> rushed = new ConcurrentHashMap<>();

    /** Where a browser has moved something Android hears only later: makes up for the wait that this client's last input left out. */
    private boolean settleRushed(AccessibilityNodeInfo target) {
        long[] last = rushed.get(InputPauseGuard.client());
        if (last == null || last[0] != target.getWindowId() || now() - last[1] > RUSH_MS || !isWebContentNode(target)) return false;
        settleForAction(last[1], SettleMode.FAST, true, watch(target.getWindowId()));
        return true;
    }

    /** A click, drag or pinch whose answer did not wait for what it brings late: a second tap could come, a map glides on. */
    private static final class Touched {
        final Snapshot before;
        /** Where it went, or -1 when the call named no window: it can have changed any. */
        final int window, x, y;
        final long liftedAt;
        /** tap: a single touch, which a tree waits for as well. Any other input only a picture does. */
        final boolean tap, settled;

        Touched(Snapshot before, int window, long liftedAt, int x, int y, boolean tap, boolean settled) {
            this.before = before;
            this.window = window;
            this.liftedAt = liftedAt;
            this.x = x;
            this.y = y;
            this.tap = tap;
            this.settled = settled;
        }
    }

    /** For each client its last input, if that was one: the client's next look at the screen makes up for the wait, once. */
    private final Map<String, Touched> unwaited = new ConcurrentHashMap<>();

    /** Takes the note of this client's touch when p looks at where it went while that can still be on its way; else null. */
    private Touched takeTouched(JSONObject p, boolean tree) throws BridgeException {
        String client = InputPauseGuard.client();
        Touched t = unwaited.get(client);
        if (t == null || tree && !t.tap || now() >= t.liftedAt + (tree ? LATE_TAP_MS : GLIDE_MS)) return null;
        try {
            AccessibilityWindowInfo w = targetWindow(p, false);
            // What stands for a window that the touch has closed counts as that one.
            if (w != null && t.window >= 0 && w.getId() != t.window && windowById(t.window) != null) return null;
        } catch (BridgeException e) {
            if (!tree) throw e; // the next page may not be there yet: the dispatcher looks again
            return null; // for the look to report
        }
        return unwaited.remove(client, t) ? t : null;
    }

    /**
     * A picture as late after a touch as the one that comes with it ({@link #finishClick}, {@link #finishMoved}).
     *
     * @return whether it waited, so that what was read of the screen before is too old
     */
    private boolean awaitTouched(JSONObject p) throws BridgeException {
        Touched t = takeTouched(p, false);
        if (t == null) return false;
        sleep(t.liftedAt + GLIDE_MS - now());
        refreshCache();
        beforeRead(); // it can have turned the phone
        guardPixels(); // the look before the wait is too old
        return true;
    }

    /** A tree as late after a tap as the one that comes with it. */
    private void awaitTapped(JSONObject p) throws BridgeException {
        Touched t = takeTouched(p, true);
        if (t == null) return;
        if (!t.settled) settleForAction(t.liftedAt, SettleMode.NORMAL, true, t.before.watch);
        awaitLateTap(t.before, t.liftedAt, t.x, t.y);
    }

    /** For each client its last submit in a web page, if the answer held no tree: the window, the page then, and when it went out. */
    private final Map<String, long[]> submits = new ConcurrentHashMap<>();

    /**
     * The tree that a client asks for right after such a submit is of the page that it leads to, as the one in the answer would be.
     *
     * @return whether the browser is still loading that page, and shows the old one
     */
    private boolean awaitSubmitted(JSONObject p) throws BridgeException {
        long[] last = submits.remove(InputPauseGuard.client());
        if (last == null) return false;
        long end = Math.min(last[2] + changeWaitMs(SettleMode.NORMAL), now() + Ask.left() - TREE_RESERVE_MS);
        if (now() >= end) return false;
        try {
            AccessibilityWindowInfo w = targetWindow(p, false);
            if (w != null && w.getId() != last[0]) return false;
        } catch (BridgeException e) {
            return false; // for the look to report
        }
        boolean loads = false;
        while (true) {
            refreshCache();
            AccessibilityNodeInfo root = rootOf((int) last[0]);
            if (root == null) return false;
            long[] is = ScreenTree.loading(root);
            // Between two pages it can show none.
            if (is[1] != 0 && is[1] != last[1]) return false;
            if (is[1] != 0 && is[0] == 0 && (loads || now() >= last[2] + LOAD_START_MS)) return false;
            loads |= is[0] != 0;
            if (now() >= end || InputPauseGuard.blocked(this) || !isScreenOn()) return is[1] != 0 && is[0] != 0;
            sleep(60);
        }
    }

    /** How long an input can take to show in what it adds or enables, and how long the next one looks for that. */
    private static final int RECENT_INPUT_MS = 2000, CATCH_UP_MS = 800;

    private static boolean recentInput(int windowId) {
        return InputPauseGuard.inputWithin(RECENT_INPUT_MS, windowId, InputPauseGuard.client());
    }

    /**
     * target, or node_disabled. Right after an input the control it has enabled can still look disabled, since
     * Android hears of a change in a web page a moment later.
     *
     * @param what the target in the error
     * @param again looks for target anew, should the page have put another control in its place; or null
     */
    private AccessibilityNodeInfo whenEnabled(AccessibilityNodeInfo target, String what, Callable<AccessibilityNodeInfo> again)
            throws Exception {
        if (target.isEnabled()) return target;
        boolean recent = recentInput(target.getWindowId());
        long end = now() + CATCH_UP_MS;
        for (int slept = 0; recent && slept < CATCH_UP_MS && now() < end && !InputPauseGuard.blocked(this); slept += 50) {
            sleep(50);
            refreshCache();
            if (again != null) target = again.call();
            else if (!Ask.refresh(target)) break;
            if (!target.isEnabled()) continue;
            recheckScreen();
            return target;
        }
        throw BridgeException.notSent("node_disabled", what + " is disabled.").withScreen();
    }

    /**
     * Whether to look once more for the field that has the focus: a screen that this client's last input opens gives it
     * to one a moment later. Waits that moment.
     *
     * @param win the window of the field, or null for the one in front
     * @param slept what the call has waited here so far
     */
    private boolean focusMayCome(AccessibilityWindowInfo win, int slept) {
        if (slept >= CATCH_UP_MS || !timeForAnother() || InputPauseGuard.blocked(this)) return false;
        AccessibilityNodeInfo root = win != null ? null : getActiveRoot();
        if (!recentInput(win != null ? win.getId() : root == null ? -1 : root.getWindowId())) return false;
        sleep(50);
        refreshCache();
        return true;
    }

    /** A slow refusal of a click is no proof that nothing happened; tapping as well could click twice. */
    private static void requireQuickRefusal(long took) throws BridgeException {
        if (took <= SLOW_ACTION_MS) return;
        throw BridgeException.unknown("action_timeout",
                "The app took " + took + "ms to refuse the click; it may still have registered.").withScreen();
    }

    /**
     * The control at a point that takes a press only as an action, or null. Android marks the touches of an
     * accessibility service as made by nothing known, and lists made with androidx recyclerview-selection hear only a
     * finger: in the Files app a tap opens nothing and a long press selects nothing. Such a row offers the long press
     * without being long-clickable. One as large as a page is none, since there the point counts.
     */
    private AccessibilityNodeInfo deafTo(int x, int y, boolean longClick) {
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (!windowContains(w, x, y)) continue;
            // A key of the keyboard hears the touch; its action opens the other letters and leaves them open.
            if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return null;
            AccessibilityNodeInfo n = isAccessoryBarWindow(w) ? null : TouchPoint.controlAt(Ask.root(w), x, y);
            if (n == null || n.isLongClickable() || !ScreenTree.longClickable(n) || isWebContentNode(n)) return null;
            if (!longClick && !n.isClickable()) return null;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            return (long) b.width() * b.height() > halfArea(n) ? null : n;
        }
        return null;
    }

    private boolean ofKeyboard(AccessibilityNodeInfo n) {
        AccessibilityWindowInfo w = windowById(n.getWindowId());
        return w != null && w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD;
    }

    /** Where a gesture touches target, or null when target is off the screen; see {@link TouchPoint}. */
    private TouchPoint touchPoint(AccessibilityNodeInfo target, AccessibilityNodeInfo label, boolean inside, boolean elsewhere) {
        Rect all = visibleBounds(target);
        if (all == null) return null;
        TouchPoint at = new TouchPoint(rootOf(target.getWindowId()), target, label, all, halfArea(target), inside, elsewhere);
        // No action can take the place of this touch. A second look begins with what the first has read.
        return at.unsure && elsewhere
                ? new TouchPoint(rootOf(target.getWindowId()), target, label, all, halfArea(target), inside, true) : at;
    }

    /** Refuses a gesture that another control of the app would get. */
    private void requireUncovered(TouchPoint point, AccessibilityWindowInfo targetWin, JSONObject p) throws Exception {
        if (!point.covered) return;
        JSONObject screen = captureScreen(p);
        Generation g = targetWin != null ? scopedCurrent.get(targetWin.getId()) : current;
        throw BridgeException.notSent("obscured",
                        "Another control of the app lies over the target at (" + point.x + "," + point.y + ").")
                .put("covered_by", candidateJson(point.other, null, g)).put("screen", screen);
    }

    /** Whether the topmost window at point is the one for the text selected in the window of target. */
    private boolean isUnderToolbar(TouchPoint point, AccessibilityNodeInfo target) {
        for (AccessibilityWindowInfo w : windowsSafe()) { // topmost first
            if (isAccessoryBarWindow(w) || !windowContains(w, point.x, point.y)) continue;
            // A dialog or a menu takes the focus, and what is below waits for its end.
            return w.getId() != target.getWindowId() && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !w.isFocused()
                    && !w.isActive() && isToolbar(w, str(target.getPackageName()), target.getWindowId());
        }
        return false;
    }

    /** Names the control of a web page that a gesture may have reached instead. */
    private void putRival(JSONObject out, TouchPoint point) throws Exception {
        if (point.other != null) out.put("maybe_covered_by", candidateJson(point.other, null, null));
        else if (point.unsure) out.put("maybe_covered_by", "unknown: the page was too slow to look");
    }

    /**
     * Whether node is a DOM node inside a WebView / Chrome Custom Tab / browser
     * engine (as opposed to the browser's own native toolbar or an Android view).
     */
    private static boolean isWebContentNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        try {
            Bundle extras = node.getExtras();
            if (extras != null && extras.containsKey("AccessibilityNodeInfo.chromeRole")) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        AccessibilityNodeInfo cur = node;
        for (int up = 0; up < 48 && cur != null; up++) {
            CharSequence cls = cur.getClassName();
            if (cls != null) {
                String c = cls.toString();
                if ("android.webkit.WebView".equals(c) || c.endsWith(".WebView") || c.endsWith(".GeckoView")) {
                    return up > 0;
                }
            }
            cur = Ask.parent(cur);
        }
        return false;
    }

    // ---------------------------------------------------------------- type

    private static String normalize(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFC);
        return n.replace("\r\n", "\n").replace('\u00a0', ' ').trim();
    }

    // A new identity for every start/restart. Android can return a new wrapper on
    // each getCurrentInputConnection(), even within the same session.
    private volatile ImeEditor currentEditor;

    @Override
    public InputMethod onCreateInputMethod() {
        return new InputMethod(this) {
            @Override public void onStartInput(EditorInfo info, boolean restarting) {
                ImeEditor was = currentEditor;
                ImeEditor is = getCurrentInputStarted() ? ImeEditor.start(info, getCurrentInputConnection(),
                        () -> InputPauseGuard.beforeInput(PhoneAccessibilityService.this)) : null;
                // A web page only restarts its input when the focus moves into a field.
                if (is != null && is.field && (!restarting || was == null || !was.field)) fieldOpenedAt = now();
                currentEditor = is;
            }

            @Override public void onFinishInput() {
                currentEditor = null;
            }
        };
    }

    /**
     * With apps side by side, makes the gestures and actions of other clients wait: they would
     * move the focus, and the keyboard with it, to their own window. Ends with
     * gestureLock.unlock(). False with a single app, where there is nothing to wait for.
     */
    private boolean takeTurn() throws BridgeException {
        int apps = 0;
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) apps++;
        }
        if (apps < 2) return false;
        if (!acquireGestureSlot(ACTION_TURN_WAIT_MS, null)) throw gestureQueueBusy();
        return true;
    }

    /** Whether target's app has a second window beside target's own, as in a split of one app with itself. */
    private boolean sameAppBeside(AccessibilityNodeInfo target) {
        AccessibilityWindowInfo own = windowById(target.getWindowId());
        if (own == null) return false;
        Rect here = new Rect(), there = new Rect();
        own.getBoundsInScreen(here);
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getId() == own.getId() || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            w.getBoundsInScreen(there);
            // A dialog of the app lies over its window and takes the focus from it, so it is no second editor.
            if (!Rect.intersects(here, there) && str(target.getPackageName()).equals(windowPackage(w))) return true;
        }
        return false;
    }

    private ImeEditor editorFor(AccessibilityNodeInfo target, ImeEditor previous, long waitMs) {
        // The editor names its app, not its window: with two of them it could be the other one's.
        if (Build.VERSION.SDK_INT < 33 || target.getPackageName() == null || sameAppBeside(target)) return null;
        long end = now() + waitMs;
        while (true) {
            ImeEditor e = currentEditor;
            if (e != null && e != previous && e.pkg != null && !e.pkg.isEmpty()
                    && e.pkg.contentEquals(target.getPackageName())) return e;
            if (now() >= end) return null;
            sleep(50);
        }
    }

    /**
     * The answer when ex stopped the submit. The text was already delivered: never invite a retry of the whole input.
     * The caller has given up its turn, since this waits for the screen to settle.
     *
     * @param how how to submit the text that is there
     */
    private JSONObject submitNotSent(JSONObject out, String text, BridgeException ex, String how, Snapshot before, long at,
            JSONObject p) throws Exception {
        if (text == null || !BridgeException.NOT_SENT.equals(ex.outcome)) throw ex;
        out.put("error_code", ex.code).put("error", ex.getMessage())
                .put("submit_sent", false).put("submit_reason", ex.code);
        if (ex.extra.has("retry_after_ms")) out.put("retry_after_ms", ex.extra.get("retry_after_ms"));
        finishAction(out, before, at, p, false);
        // A protection has its own advice.
        if (ex.code.equals(out.optString("error_code")) && !GUARD_STOPS.contains(ex.code)) {
            out.put("hint", "The text is in the field, only the submit did not go out. Do not send the text again: " + how);
        }
        return out;
    }

    /** Takes the focus back to the window of target when another client has moved it. The caller holds the turn. */
    private boolean fetchFocus(AccessibilityNodeInfo target) throws BridgeException {
        AccessibilityWindowInfo own = windowById(target.getWindowId());
        if (own == null || own.isFocused()) return false;
        act(target, AccessibilityNodeInfo.ACTION_FOCUS);
        return true;
    }

    /** The code of a refusal because the editor gave no text. */
    private static final String EDITOR_SILENT = "ime_text_unavailable";

    private interface EditorUse {
        void run(ImeEditor e) throws BridgeException;
    }

    /**
     * Runs use with the editor of target, and returns that editor, or null when the keyboard did not come.
     * Once another client had the keyboard, Android names the new window and the new editor one after the
     * other, and can still open the other client's in between. When use finds that out before anything was
     * sent, the next editor gets its turn. An editor that gives no text may be closed already, although nothing
     * says so yet: a field opens the keyboard anew when its text is set, too. That one gets a moment to be replaced.
     *
     * @param turn the caller holds the turn, so that the focus can be taken back from another client
     */
    private ImeEditor useEditor(AccessibilityNodeInfo target, ImeEditor previous, boolean turn, int waitMs, EditorUse use)
            throws BridgeException {
        if (Build.VERSION.SDK_INT < 33 || sameAppBeside(target)) return null;
        long end = now() + (turn ? EDITOR_BACK_MS : waitMs), fetched = 0, silentSince = 0;
        ImeEditor silent = null;
        while (true) {
            if (turn && now() - fetched > 300 && fetchFocus(target)) fetched = now();
            ImeEditor e = editorFor(target, previous, turn ? 0 : Math.max(0, end - now()));
            boolean last = now() >= end;
            if (e != null && (last || e.password || editorWindow(e, target.getWindowId(), false))) {
                try {
                    use.run(e);
                    return e;
                } catch (BridgeException ex) {
                    if (last || !BridgeException.NOT_SENT.equals(ex.outcome)) throw ex;
                    if (EDITOR_SILENT.equals(ex.code)) {
                        if (silent != e) silentSince = now();
                        silent = e;
                        if (now() - silentSince >= EDITOR_SILENT_MS) throw ex;
                    } else if (!"ime_changed".equals(ex.code)) {
                        throw ex;
                    }
                }
            }
            if (last) return null;
            sleep(30);
            refreshCache();
        }
    }

    /**
     * {@link #useEditor} for an editor action or a key, which a closed connection swallows without a word: the
     * editor has to answer right before it. One that never does, because its app gives no text, is used as it is.
     */
    private ImeEditor answeringEditor(AccessibilityNodeInfo target, ImeEditor previous, boolean turn, EditorUse check)
            throws BridgeException {
        EditorUse ask = e -> {
            check.run(e);
            if (!e.answers(isPasswordNode(target))) throw BridgeException.notSent(EDITOR_SILENT, "The editor does not answer.");
            if (currentEditor != e) throw editorChanged();
        };
        // Mostly the editor is there and open: ask it alone, and look for another one only when it is not.
        ImeEditor open = currentEditor;
        if (open != null && open != previous && !sameAppBeside(target)) {
            try {
                ask.run(open);
                return open;
            } catch (BridgeException ex) {
                if (!"ime_changed".equals(ex.code) && !EDITOR_SILENT.equals(ex.code)) throw ex;
            }
        }
        try {
            return useEditor(target, previous, turn, EDITOR_SILENT_MS + 200, ask);
        } catch (BridgeException ex) {
            if (!EDITOR_SILENT.equals(ex.code)) throw ex;
            return useEditor(target, previous, turn, 0, check);
        }
    }

    private void guardEditor(ImeEditor e) throws BridgeException {
        if (BridgeService.PACKAGE.equals(e.pkg)) {
            throw BridgeException.guarded("protected_ui", "DroidPod cannot be operated remotely.");
        }
        if (Prefs.sensitiveGuardEnabled(this) && Prefs.sensitiveApps(this).covers(e.pkg)) {
            throw BridgeException.blockedApp(e.pkg);
        }
    }

    /**
     * Never use the remembered foreground package as evidence of an input target.
     *
     * <p>The editor names its package, not its window. For direct input another app window,
     * such as the other half of a split screen, is allowed only when it is neither active
     * nor focused and shows a different package: a second window of the same app, or one
     * whose package cannot be read, could hold the editor. The little window with Cut and
     * Copy that a selected text opens over its own app holds none.
     */
    private boolean editorWindow(ImeEditor e, int windowId, boolean direct) throws BridgeException {
        guardEditor(e);
        if (e.pkg == null || e.pkg.isEmpty() || windowId < 0 || currentEditor != e) return false;
        if (direct && SYSTEM_UI.equals(e.pkg)) return false;
        List<AccessibilityWindowInfo> windows = windowsSafe();
        if (direct && imeBounds(windows) == null) return false;
        boolean found = false;
        for (AccessibilityWindowInfo w : windows) {
            if (w.getId() == windowId) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !w.isFocused()
                        || !e.pkg.equals(windowPackage(w)) || (direct && !w.isActive())) return false;
                found = true;
            } else if (w.isFocused() || (direct && (w.isActive()
                    || (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                    && !otherApp(w, e.pkg) && !isToolbar(w, e.pkg, windowId))))) {
                return false;
            }
        }
        return found;
    }

    /**
     * Whether w is a small window of pkg over its window windowId that has buttons and nothing to type into. One that
     * shows no button can be an editor the app draws itself, which the tree does not show.
     */
    private boolean isToolbar(AccessibilityWindowInfo w, String pkg, int windowId) {
        AccessibilityWindowInfo own = windowById(windowId);
        if (own == null || !pkg.equals(windowPackage(w))) return false;
        Rect over = new Rect(), below = new Rect();
        w.getBoundsInScreen(over);
        own.getBoundsInScreen(below);
        if (!Rect.intersects(over, below) || 3L * over.width() * over.height() > (long) below.width() * below.height()) return false;
        boolean[] button = {false};
        try {
            return walk(windowRoot(w), n -> {
                button[0] |= n.isClickable() && (!str(n.getText()).isEmpty() || !str(n.getContentDescription()).isEmpty());
                return !n.isEditable() && !isPasswordNode(n);
            }, now() + 200) && button[0];
        } catch (BridgeException e) {
            return false;
        }
    }

    /**
     * True for a window of an app other than {@code pkg}. The screen guard read the windows
     * a moment earlier, so a protected app or DroidPod itself showing up since is refused
     * here, with the package this check is about to trust.
     */
    private boolean otherApp(AccessibilityWindowInfo w, String pkg) throws BridgeException {
        String own = windowPackage(w);
        if (own == null || own.isEmpty() || own.equals(pkg)) return false;
        if (BridgeService.PACKAGE.equals(own)) {
            throw BridgeException.guarded("protected_ui",
                    "DroidPod's own screen cannot be operated or captured remotely.");
        }
        if (Prefs.sensitiveGuardEnabled(this) && Prefs.sensitiveApps(this).covers(own)) {
            throw BridgeException.blockedApp(own);
        }
        return true;
    }

    private static BridgeException editorChanged() {
        return BridgeException.notSent("ime_changed", "The editor is no longer available.");
    }

    private void checkEditor(ImeEditor e, int windowId, AccessibilityNodeInfo target, long deadline, boolean submitting)
            throws BridgeException {
        guardInput(false);
        recheckScreen();
        if (!editorWindow(e, windowId, target == null) || (target != null
                && (!Ask.refresh(target) || !target.isFocused() || !target.isEnabled() || !target.isVisibleToUser()
                || isProtectedNode(target) || (!submitting && isPasswordNode(target))
                || !e.pkg.equals(str(target.getPackageName()))))
                || currentEditor != e || now() >= deadline) {
            throw editorChanged();
        }
        ShadeRows.refuse(this, target);
    }

    /** The answer when the keyboard typed into an editor of which Android shows nothing. */
    private static final String UNSEEN_EDITOR = "The tree does not show this editor. A phone_screenshot shows what is in it now.";

    /** Whether around, the answer of e to a text it was given, comes back from it within a second. */
    private boolean showsSoon(ImeEditor e, String around, String text) {
        String was = EditorText.blank(text) ? null : e.was();
        long end = now() + 1000;
        SystemClock.sleep(ImeEditor.SETTLE_MS);
        for (; !e.shows(around, was); SystemClock.sleep(50)) if (now() >= end) return false;
        return true;
    }

    /** Types into an editor that the tree does not show, such as one that a page or a game draws itself. */
    private JSONObject typeDirect(JSONObject p, ImeEditor e, AccessibilityWindowInfo targetWin, int windowId, String text,
            boolean append, boolean atCursor, boolean submit, long deadline, SettleMode settleMode) throws Exception {
        if (e.password || !e.textEditor) {
            throw BridgeException.notSent(e.password ? "ime_password" : "ime_unsupported",
                    e.password ? "Direct input cannot edit passwords." : "Direct input requires a text editor.");
        }
        Snapshot before = snapshotFor(targetWin);
        if (targetWin == null) before.watch = watch(windowId);
        ImeEditor.Check check = () -> checkEditor(e, windowId, null, deadline, false);
        // An editor for code gives the keyboard only the lines around the cursor.
        boolean part = atCursor || append && e.web;
        boolean matches;
        boolean turn = takeTurn();
        long at = now();
        try {
            if (!part) matches = e.write(text, append, null, check);
            else {
                // Page 2 of a note is such an editor too, and takes a long piece for a paste.
                String around = !atCursor ? e.addAtEnd(text, null, check)
                        : e.web ? e.insert(text, null, check) : e.typeAtCursor(text, true, false, null, check);
                Ask.result(new JSONObject().put("outcome", BridgeException.SENT).put("method", "ime_direct").put("value_matches", JSONObject.NULL));
                matches = showsSoon(e, around, text);
            }
        } catch (BridgeException ex) {
            if (BridgeException.UNKNOWN.equals(ex.outcome)) {
                ex.put("method", "ime_direct").put("value_matches", JSONObject.NULL);
                if (submit) ex.put("submit_sent", false);
            }
            throw ex;
        } finally {
            if (turn) gestureLock.unlock();
        }
        if (!matches && !part) {
            BridgeException ex = BridgeException.unknown("ime_unverified", "The editor did not show the requested text.")
                    .put("method", "ime_direct").put("value_matches", false);
            if (submit) ex.put("submit_sent", false).put("submit_reason", "value_mismatch");
            throw ex;
        }
        JSONObject out = new JSONObject().put("outcome", BridgeException.SENT)
                .put("method", "ime_direct").put("value_matches", matches);
        if (!e.hint.isEmpty()) out.put("field", new JSONObject().put("hint", clip(e.hint, 80)));
        // Such an editor puts in brackets and spaces of its own.
        if (part) out.put("hint", matches ? UNSEEN_EDITOR : "The text went in, but the editor changed it. Do not type it again. " + UNSEEN_EDITOR);
        if (submit) out.put("submit_sent", false).put("submit_reason", matches ? "app_slow" : "value_mismatch");
        Ask.result(out);
        boolean settled = false;
        if (submit && matches) {
            out.put("ime_action", imeActionName(e.action));
            if (e.noEnter) out.put("ime_no_enter_action", true);
            if (!e.canSubmitDirect()) {
                out.put("submit_sent", false).put("submit_reason", "no_ime_action");
            } else {
                turn = false;
                BridgeException stopped = null;
                try {
                    try {
                        turn = takeTurn();
                        check.check();
                        if (!e.answers(false)) throw editorChanged();
                    } catch (BridgeException ex) {
                        stopped = ex;
                    }
                    if (stopped == null) at = now();
                    try {
                        if (stopped == null) e.submit();
                    } catch (BridgeException ex) {
                        throw ex.put("method", "ime_direct").put("value_matches", true)
                                .put("submit_sent", JSONObject.NULL);
                    }
                } finally {
                    if (turn) gestureLock.unlock();
                }
                if (stopped != null) {
                    return submitNotSent(out, text, stopped, "tap the app's send button.", before, at, p);
                }
                out.put("submit_sent", true).put("submit_method", "editor_action").remove("submit_reason");
                boolean wantLayout = p.optBoolean("return_tree", true) || hasExplicitSettle(p);
                settleForAction(at, settleMode, wantLayout, before.watch);
                if (!wantLayout) refreshCache();
                settled = true;
                String moved = movedOn(before, targetWin);
                out.put("submit_effect", moved != null ? moved
                        : imeBounds(windowsSafe()) == null ? "ime_hidden" : "none_observed");
            }
        }
        finishAction(out, before, at, p, settled);
        return out;
    }

    /**
     * What a submit led to when it left the window: app_changed, window_changed, or null. With a
     * window named only that one counts, since the app in front may be another client's.
     */
    private String movedOn(Snapshot before, AccessibilityWindowInfo targetWin) {
        if (targetWin == null) {
            Snapshot after = snapshot();
            return !eq(before.fgPkg, after.fgPkg) ? "app_changed" : !before.sameWindow(after) ? "window_changed" : null;
        }
        Snapshot after = snapshot(windowsSafe(), rootOf(targetWin.getId()), true);
        if (after.windowId < 0) return "window_changed";
        return !eq(before.rootPkg, after.rootPkg) ? "app_changed" : !before.sameWindow(after) ? "window_changed" : null;
    }

    private static String imeActionName(int action) {
        switch (action) {
            case EditorInfo.IME_ACTION_GO:
                return "go";
            case EditorInfo.IME_ACTION_SEARCH:
                return "search";
            case EditorInfo.IME_ACTION_SEND:
                return "send";
            case EditorInfo.IME_ACTION_NEXT:
                return "next";
            case EditorInfo.IME_ACTION_DONE:
                return "done";
            case EditorInfo.IME_ACTION_PREVIOUS:
                return "previous";
            case EditorInfo.IME_ACTION_NONE:
                return "none";
            default:
                return "unspecified";
        }
    }

    private static boolean isRealImeAction(int action) {
        return action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_SEARCH
                || action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_NEXT
                || action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_PREVIOUS;
    }

    static boolean hasAction(AccessibilityNodeInfo n, int actionId) {
        for (AccessibilityAction a : n.getActionList()) {
            if (a.getId() == actionId) return true;
        }
        return false;
    }

    private AccessibilityNodeInfo focusedInput() {
        AccessibilityNodeInfo f = null;
        try {
            f = Ask.focus(this);
        } catch (Exception ignored) {
        }
        if (f == null) {
            AccessibilityNodeInfo root = getActiveRoot();
            if (root != null) f = Ask.focus(root);
        }
        if (f != null && f.isEditable() && f.isVisibleToUser()) return f;
        return singleFocusedField();
    }

    /** What has the focus, a field or not. */
    private AccessibilityNodeInfo focusedView() {
        AccessibilityNodeInfo f = Ask.focus(this);
        AccessibilityNodeInfo root = f == null ? getActiveRoot() : null;
        return root == null ? f : Ask.focus(root);
    }

    /**
     * The field that has the focus inside one window. Views keep it while another window is in
     * front, so this works for the half of a split screen the keyboard does not belong to.
     */
    private static AccessibilityNodeInfo focusedInput(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo f = null;
        try {
            f = Ask.focus(root);
        } catch (Exception ignored) {
        }
        if (f != null && f.getWindowId() == root.getWindowId() && f.isEditable() && f.isVisibleToUser()) return f;
        return singleFocusedField(root);
    }

    /**
     * Android 9–12 do not always report FOCUS_INPUT for a field that is plainly focused on
     * screen. The field on screen is then the answer, but only while there is exactly one such
     * field: two of them leave it unknown which one a keystroke would reach, and putting text
     * in the wrong field goes unnoticed.
     */
    private AccessibilityNodeInfo singleFocusedField() {
        return singleFocusedField(getActiveRoot());
    }

    private static AccessibilityNodeInfo singleFocusedField(AccessibilityNodeInfo root) {
        if (root == null) return null;
        final AccessibilityNodeInfo[] found = {null};
        final int[] count = {0};
        boolean complete = walk(root, n -> {
            if (n.isEditable() && n.isFocused() && n.isVisibleToUser()) {
                count[0]++;
                found[0] = n;
            }
            return count[0] < 2;
        }, Long.MAX_VALUE);
        return complete && count[0] == 1 ? found[0] : null;
    }

    private static boolean waitFocused(AccessibilityNodeInfo n, long maxMs) {
        long end = now() + maxMs;
        while (true) {
            if (Ask.refresh(n) && n.isFocused()) return true;
            if (now() >= end) return false;
            sleep(40);
        }
    }

    /**
     * Waits until the keyboard is up and field has its place above it. A page that opens a list of choices before that
     * moves it once more, and Chrome goes on telling the first place, where a touch hits something else.
     */
    private void waitForKeyboard(AccessibilityNodeInfo field) {
        Rect was = null;
        long start = now();
        for (int same = 0; same < 2 && now() - start < 1800; sleep(60)) {
            Rect b = new Rect();
            if (Ask.refresh(field)) field.getBoundsInScreen(b);
            boolean up = imeBounds(windowsSafe()) != null || now() - start >= 1000;
            same = up && b.equals(was) ? same + 1 : 0;
            was = b;
        }
    }

    /** Which field that is. What it holds is in value. */
    private JSONObject fieldJson(AccessibilityNodeInfo n) throws Exception {
        JSONObject field = candidateJson(n, null, null);
        field.remove("text");
        // A field that holds something shows no hint any more, but it is still its name.
        String hint = str(n.getHintText());
        if (!field.has("hint") && !hint.isEmpty() && !isProtectedText(n, hint) && !ScreenTree.describe(n).hidden) {
            field.put("hint", clip(ownSafe(n, hint), 80));
        }
        return field;
    }

    /** The same call for the field that has the focus. */
    private static JSONObject withoutField(JSONObject p) throws JSONException {
        JSONObject same = new JSONObject(p.toString());
        same.remove("node_id");
        same.remove("target");
        return same;
    }

    /** Whether field is the number in the middle of a wheel to choose it from. */
    private static boolean isInWheel(AccessibilityNodeInfo field) {
        AccessibilityNodeInfo in = Ask.parent(field);
        // Once it is written in, nothing else is in there.
        return in != null && str(in.getClassName()).endsWith("NumberPicker") && in.getChildCount() > 1;
    }

    /** Waits for {@link #isDrawnAnew}; in vain where field just has the focus for a while and stays what it is. */
    private boolean waitDrawnAnew(AccessibilityNodeInfo field, Rect stood, long maxMs) {
        long start = now(), focused = 0;
        while (true) {
            if (isDrawnAnew(field, stood)) return true;
            if (focused == 0 && Ask.refresh(field) && field.isFocused()) focused = now();
            if (now() - start >= maxMs || focused != 0 && now() - focused >= 500) return false;
            sleep(40);
        }
    }

    /**
     * Whether the field became another view when it got the focus, and that one has the focus now: a number of a timer or
     * an alarm is a picker first and a field of its own from the first tap on.
     */
    private boolean isDrawnAnew(AccessibilityNodeInfo field, Rect stood) {
        // Android's copy of what has the focus can be older than the action.
        refreshCache();
        AccessibilityNodeInfo now = focusedInput(rootOf(field.getWindowId()));
        String id = str(field.getViewIdResourceName());
        if (now == null || now.equals(field) || id.isEmpty() || !id.equals(str(now.getViewIdResourceName()))
                || !str(field.getClassName()).equals(str(now.getClassName()))) return false;
        Rect at = new Rect();
        now.getBoundsInScreen(at);
        return at.left == stood.left && at.right == stood.right && at.contains(stood.centerX(), stood.centerY());
    }

    private static final String OTHER_FIELD_HINT = "Nothing was typed. This field only opens another one of the page, which has the cursor now:"
            + " type there, without a target.";

    /**
     * Whether field, a part of a web page, has given the focus to another field there: some pages show a search field that is
     * none.
     *
     * @param had what had the focus before, or null
     */
    private boolean opensAnother(AccessibilityNodeInfo field, AccessibilityNodeInfo had) {
        return isWebContentNode(field) && otherField(field, had) != null;
    }

    private AccessibilityNodeInfo otherField(AccessibilityNodeInfo field, AccessibilityNodeInfo had) {
        refreshCache();
        AccessibilityNodeInfo now = focusedView(field.getWindowId());
        // Until the spring of 2026 Chromium did not know the question: Android names the view that holds the page then. An
        // editable one is the address bar.
        if (now == null || !now.isEditable() || now.equals(field)) {
            if (Ask.refresh(field) && field.isFocused()) return null;
            now = focusedIn(pageOf(field.getWindowId()));
        }
        return now != null && now.isEditable() && now.isVisibleToUser() && !now.equals(field) && !now.equals(had)
                && isWebContentNode(now) && !isPasswordNode(now) && !isInside(now, field) ? now : null;
    }

    /** What has the focus in a window with a web page: the field, also where Android names the view around the page, see {@link #otherField}. */
    private AccessibilityNodeInfo focusedField(int windowId) {
        AccessibilityNodeInfo now = focusedView(windowId);
        // Without an editor no field has the focus, and a long page takes a while to look through.
        return now != null && now.isEditable() || Build.VERSION.SDK_INT >= 33 && currentEditor == null ? now : focusedIn(pageOf(windowId));
    }

    /** The field of a web page that says itself that it has the focus, which only one can; or null. */
    private static AccessibilityNodeInfo focusedIn(AccessibilityNodeInfo page) {
        AccessibilityNodeInfo[] found = {null};
        walk(page, n -> {
            if (n.isEditable() && n.isFocused() && n.isVisibleToUser()) found[0] = n;
            return found[0] == null;
        });
        return found[0];
    }

    /** The boxes of a code or a date can hold the same by chance. */
    private static final int MIN_TAKEN = 3;
    /** How long a page may take to open another field in the place of one. */
    private static final int OPENS_MS = 2000;
    private static final String MOVED_FIELD_HINT = "The page has opened another field, which has the cursor now. If your text is in it, submit it with"
            + " phone_type submit:true alone, without text and target. If it is empty, type there, without a target.";
    /** After a submit: what is empty by then can be for the next message, or for another part of a form. */
    private static final String TAKEN_ALONG_HINT = "The page has opened another field, which has the cursor and your text now. If the screen does not"
            + " show what the submit should lead to, submit there with phone_type submit:true alone, without text and target.";

    /** The field that a page has opened in the place of the one that a call names. */
    private static final class Instead {
        final AccessibilityNodeInfo field;
        /** What it held when it was found: once that or the focus is another, someone else is at work there. */
        final String text;
        /** Whether only a search may be submitted there: nobody named this field, or a submit went out already. */
        final boolean searches;

        Instead(AccessibilityNodeInfo field, String text, boolean searches) {
            this.field = field;
            this.text = text;
            this.searches = searches;
        }
    }

    /** The web page in a window, or null. */
    private AccessibilityNodeInfo pageOf(int windowId) {
        AccessibilityNodeInfo root = rootOf(windowId);
        return root == null ? null : webPage(root);
    }

    /**
     * The field that a web page has put in the place of the one just typed into, with the focus and the same text, or null. The
     * search field of a first page often opens one over the whole page, and takes the text along a moment later.
     *
     * @param page the web page of field, see {@link #pageOf}: what another one shows is no such field
     * @param holds whether field is there still, with the text
     * @param wait whether that moment is worth it: a form goes on to its next field by itself, too. A busy page can take half
     *     a second for a single look.
     */
    private AccessibilityNodeInfo takenAlong(AccessibilityNodeInfo field, AccessibilityNodeInfo page, boolean holds, boolean wait,
            AccessibilityNodeInfo had, String text) {
        if (page == null || holds && text.length() < MIN_TAKEN) return null;
        long start = now(), left = Ask.left() - 2 * TREE_RESERVE_MS;
        while (true) {
            // A page that is busy with itself may not show itself for a moment.
            AccessibilityNodeInfo shown = pageOf(field.getWindowId());
            if (shown != null && !shown.equals(page)) return null;
            AccessibilityNodeInfo other = otherField(field, had);
            String is = other == null ? "" : normalize(realText(other));
            if (shown != null && other != null && is.equals(text)) return other;
            if (now() - start >= Math.min(left, wait && is.isEmpty() ? OPENS_MS : 0) || InputPauseGuard.blocked(this)) return null;
            sleep(100);
        }
    }

    /** The empty field that field, which took no text, opens in its place on the same page, or null: the search field of a portal often does. */
    private Instead opensEmpty(AccessibilityNodeInfo field, AccessibilityNodeInfo page, AccessibilityNodeInfo had) {
        if (page == null) return null;
        long end = now() + Math.min(Ask.left() - 2 * TREE_RESERVE_MS, OPENS_MS);
        while (true) {
            AccessibilityNodeInfo other = otherField(field, had), shown = pageOf(field.getWindowId());
            if (shown != null && !shown.equals(page)) return null;
            if (shown != null && other != null) return EditorText.blank(realText(other)) ? new Instead(other, normalize(realText(other)), true) : null;
            if (Ask.refresh(field) && field.isFocused() || now() >= end || InputPauseGuard.blocked(this)) return null;
            sleep(100);
        }
    }

    /**
     * Submits out's text in the field that the page has put in the place of field, where the submit came to nothing, or returns
     * null when there is none.
     *
     * @param again whether a submit went out already
     */
    private JSONObject submitInstead(JSONObject p, long deadline, JSONObject out, AccessibilityNodeInfo field,
            AccessibilityNodeInfo page, AccessibilityNodeInfo had, String submitted, boolean again) throws Exception {
        boolean gone = !Ask.refresh(field);
        if (submitted.isEmpty() || !gone && field.isFocused()) return null;
        // A field goes with the results of its search as well: then nothing is waited for.
        AccessibilityNodeInfo other = takenAlong(field, page, !gone, !gone || !again, had, submitted);
        if (other == null) return null;
        JSONObject alone = withoutField(p);
        for (String key : new String[] {"text", "append", "replace"}) alone.remove(key);
        JSONObject done = typeText(alone, deadline, new boolean[1], new JSONObject(), new Instead(other, submitted, again));
        // What the first field got. All else is about the screen before the second submit.
        for (Iterator<String> keys = out.keys(); keys.hasNext(); ) {
            String key = keys.next();
            if (key.startsWith("value") || key.equals("method") || key.equals("touched") || key.equals("scrolled_into_view")) done.put(key, out.get(key));
        }
        return done;
    }

    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d+(?:[.,]\\d+)*");
    /** Commas that group thousands: elsewhere one stands before the cents, and "15,00 €" is not 1500. */
    private static final Pattern THOUSANDS = Pattern.compile("[-+]?[1-9]\\d{0,2}(?:,\\d{2,3})*,\\d{3}(?:\\.\\d+)?");

    /**
     * What stands before and after the one number in a field that says more to services than was typed, as in
     * "00, minutes" and "First number 1 square metres", and that number; nothing around it in an empty field. Or null.
     */
    private static String[] wordsAround(String value) {
        Matcher m = NUMBER.matcher(value);
        if (!m.find()) return value.isEmpty() || value.startsWith(", ") ? new String[] {"", value, ""} : null;
        String[] words = {value.substring(0, m.start()), value.substring(m.end()), m.group()};
        return m.find() ? null : words;
    }

    /** Whether shown is that number between the words: a picker writes 7 as "07, minutes", others 1234 as "1,234" or "1,234 m". */
    private static boolean isNumberWith(String[] words, String shown, String number) {
        // An empty field did not show yet what it adds to an amount: "₩1,500", "1,500원".
        if ((words[0] + words[1] + words[2]).isEmpty()) shown = shown.replaceFirst("^\\p{Sc}\\s?|\\s?(?:\\p{Sc}|원)$", "");
        int end = shown.length() - words[1].length();
        if (!NUMBER.matcher(number).matches() || end < words[0].length() || !shown.startsWith(words[0]) || !shown.endsWith(words[1])) return false;
        String is = shown.substring(words[0].length(), end);
        // Where "0,000 kg" stood, "1,234 kg" is a little more than one.
        boolean groups = words[2].indexOf(',') < 0 || THOUSANDS.matcher(words[2]).matches();
        if (groups && number.indexOf(',') < 0 && THOUSANDS.matcher(is).matches()) is = is.replace(",", "");
        // On its own a number can be a code, and 007 is not 7 then.
        return is.equals(number) || !(words[0] + words[1]).trim().isEmpty()
                && is.replaceFirst("^0+(?=\\d)", "").equals(number.replaceFirst("^0+(?=\\d)", ""));
    }

    private static BridgeException replaceUnsupported() {
        return BridgeException.notSent("replace_unsupported",
                "replace is not available on password fields, whose content cannot be read. Type the whole value.");
    }

    private static BridgeException notInPasswords(String option) {
        return BridgeException.notSent(option + "_unsupported",
                option + " is not available on password fields, whose content cannot be read.");
    }

    /** To change part of a field the whole text is written again: what cannot be read would be lost. */
    private static void requireWholeText(String text, String code) throws BridgeException {
        if (!LongText.mayBeCut(text)) return;
        throw BridgeException.notSent(code, "Android lets DroidPod read only the first 100,000 characters of a field, "
                + "and 10,000 of one in a web page. This text is probably longer, and the rest would be lost.")
                .put("hint", "Type the whole text without " + ("append_unsupported".equals(code) ? "append" : "replace")
                        + ", or set the cursor with a click and press keys with phone_key.");
    }

    /**
     * The one place in target's text that says old; with none, or more than one, nothing is typed.
     *
     * @param web the text is not written again, so it may be cut; the editor itself is asked then (null)
     */
    private static LongText.Found placeToReplace(AccessibilityNodeInfo target, String old, boolean web) throws BridgeException {
        if (isPasswordNode(target)) throw replaceUnsupported();
        String text = ScreenTree.describe(target).hidden ? "" : realText(target);
        if (web && LongText.mayBeCut(text)) return null;
        requireWholeText(text, "replace_unsupported");
        return onePlace(text, old);
    }

    /** The refusal of text for node, which what names and which takes none. */
    private static BridgeException noField(String what, AccessibilityNodeInfo node) {
        String cls = ScreenTree.shortClass(node.getClassName());
        if (!cls.equals("EditText")) return BridgeException.notSent("not_editable", what + " a " + cls + ", not a text field.");
        // A date field often looks like this, and the button of a search page.
        boolean opens = node.isEnabled() && node.isClickable();
        return BridgeException.notSent("not_editable", what + (node.isEnabled() ? " a read-only field: it takes no text." : " a disabled field: it takes no text now."))
                .put("hint", opens ? "Click it: it may open a picker or the field to type into. If not, look for the button that unlocks it."
                        : "Look for the field or button that sets or unlocks it.");
    }

    static LongText.Found onePlace(String text, String old) throws BridgeException {
        LongText.Found place = LongText.find(text, old);
        if (place.count == 1) return place;
        throw (place.count == 0
                ? BridgeException.notSent("no_match", "The field does not contain the text in replace.")
                        .put("hint", "replace must equal a part of the field letter for letter, and half of a combined character is no part. Read the field again, a long one with readField(target, {max_chars: 20000}).")
                : BridgeException.notSent("ambiguous_text",
                        "The text in replace occurs " + place.count + " times in the field; refusing to guess."))
                .withScreen();
    }

    /** For the body of a note, see {@link #noteBody}. */
    static BridgeException holdsNote() {
        return BridgeException.notSent("replace_unsupported",
                "This is a note that already holds text, perhaps also pictures and more pages. Nothing was typed.")
                .put("hint", "append:true adds text at its end, and replace changes one part of it. Elsewhere click the place, then call with at_cursor:true.");
    }

    /**
     * The one field inside focused, when focused is no field itself and that field has neither the focus nor
     * ACTION_SET_TEXT. Samsung Notes shows the body of a note like this: the keyboard types into the page, and
     * the field only shows the text of page 1. Null for everything else.
     */
    private static AccessibilityNodeInfo noteBody(AccessibilityNodeInfo focused) {
        if (Build.VERSION.SDK_INT < 33 || focused == null || focused.isEditable()) return null;
        AccessibilityNodeInfo[] field = {null};
        boolean one = walk(focused, n -> {
            if (!n.isEditable()) return true;
            boolean first = field[0] == null;
            field[0] = n;
            return first;
        }, Long.MAX_VALUE);
        AccessibilityNodeInfo f = field[0];
        return one && f != null && !f.isFocused() && f.isEnabled() && !isPasswordNode(f)
                && !hasAction(f, AccessibilityNodeInfo.ACTION_SET_TEXT) ? f : null;
    }

    /**
     * Whether the keyboard alone changes target, a field of an app that has the focus itself. A new note of Samsung Notes
     * is like this as long as nobody has tapped into it. All other text in it is better left alone, as in {@link #noteBody}.
     */
    private static boolean isOnlyTyped(AccessibilityNodeInfo target) {
        return Build.VERSION.SDK_INT >= 33 && target.isFocused() && target.isEnabled() && !isPasswordNode(target)
                && !hasAction(target, AccessibilityNodeInfo.ACTION_SET_TEXT) && !isWebContentNode(target);
    }

    /** What has the focus when target is the body of a note, see {@link #noteBody}; null when it is not. */
    private AccessibilityNodeInfo noteHolder(AccessibilityNodeInfo target) {
        if (target.isFocused() || hasAction(target, AccessibilityNodeInfo.ACTION_SET_TEXT)) return null;
        AccessibilityNodeInfo holder = focusedView(target.getWindowId());
        return target.equals(noteBody(holder)) ? holder : null;
    }

    /**
     * Whether the keyboard types into holder, see {@link #noteBody}. A Flutter app shows a field that nobody has
     * tapped yet just like the body of a note. That field needs the focus first, and ACTION_SET_TEXT works then.
     */
    private boolean keyboardIn(AccessibilityNodeInfo holder) throws BridgeException {
        boolean turn = takeTurn();
        try {
            return editorFor(holder, null, turn && fetchFocus(holder) ? 1000 : 200) != null;
        } finally {
            if (turn) gestureLock.unlock();
        }
    }

    /** The same after a click that may have opened the note: the focus gets there a moment later. */
    private AccessibilityNodeInfo waitNoteHolder(AccessibilityNodeInfo target, long maxMs) {
        long end = now() + maxMs;
        while (Build.VERSION.SDK_INT >= 33 && Ask.refresh(target) && !target.isFocused()
                && !hasAction(target, AccessibilityNodeInfo.ACTION_SET_TEXT)) {
            AccessibilityNodeInfo holder = noteHolder(target);
            if (now() >= end || (holder != null && editorFor(holder, null, 0) != null)) return holder;
            sleep(50);
            refreshCache();
        }
        return null;
    }

    /** What has the focus inside one window, a field or not. */
    private AccessibilityNodeInfo focusedView(int windowId) {
        try {
            AccessibilityNodeInfo f = focusedView();
            if (f != null && f.getWindowId() == windowId) return f;
            AccessibilityNodeInfo root = rootOf(windowId);
            return root == null ? null : Ask.focus(root);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Types through the keyboard into an editor that must not be given its text again, because Android shows
     * less of it than there is: a web page's field with several lines, or a note. Only the new text goes out,
     * at the end, in place of one part, or at the cursor: of a note, or of any field that has the focus (atCursor).
     *
     * @param holder what has the focus in place of target, see {@link #noteBody}; or null
     * @param words target is such a note, or {@link #isOnlyTyped}
     * @return the new text and what is around it, and what the editor gave before, for {@link ImeEditor#shows}; and
     *     what comes after the new text, for {@link EditorText#place}
     */
    private String[] typeByKeyboard(AccessibilityNodeInfo target, AccessibilityNodeInfo holder, boolean words, ImeEditor previous,
            String text, boolean append, boolean atCursor, String replace, String shown, long deadline, long[] sentAt)
            throws BridgeException {
        return typeByKeyboard(target, holder, words, previous, text, append, atCursor, replace, shown, deadline, sentAt, false, null);
    }

    /**
     * @param webOnly not into the address bar, which has no text either while the page still says that its field has the focus
     * @param over type over all that is there ({@link ImeEditor#typeOver}), and add here what was deleted for it; or null
     */
    private String[] typeByKeyboard(AccessibilityNodeInfo target, AccessibilityNodeInfo holder, boolean words, ImeEditor previous,
            String text, boolean append, boolean atCursor, String replace, String shown, long deadline, long[] sentAt, boolean webOnly, List<String> over)
            throws BridgeException {
        AccessibilityNodeInfo owner = holder != null ? holder : target;
        String[] around = {null, null, null};
        BridgeException why = BridgeException.notSent("ime_changed", "The keyboard is not in this field.");
        if (Build.VERSION.SDK_INT >= 33) {
            boolean turn = takeTurn();
            try {
                useEditor(owner, previous, turn, 1000, e -> {
                    if (e.password || !(e.textEditor || atCursor)) return;
                    if (webOnly && !e.web) throw BridgeException.notSent("ime_changed", "The keyboard is not in this field.");
                    ImeEditor.Check check = editorCheck(e, target, holder, deadline);
                    sentAt[0] = now();
                    if (over != null) {
                        try {
                            // The page can have put another editor in the place of the one whose text was deleted.
                            around[0] = e.typeOver(text, over.isEmpty() ? shown : "", check);
                        } finally {
                            over.addAll(e.deleted());
                        }
                    } else around[0] = words && replace == null ? e.typeAtCursor(text, append || atCursor, append, shown, check)
                            : atCursor ? e.insert(text, shown, check)
                            : append ? e.addAtEnd(text, shown, check)
                            // Chromium shows no parts of a textarea, and those of any other editor.
                            : e.replacePart(replace, text, shown, !words && target.getChildCount() == 0, words, check);
                    around[1] = e.was();
                    around[2] = e.behind();
                });
            } catch (BridgeException ex) {
                // Whatever stops it now, such as a pause: the old text is gone.
                if (over != null && !over.isEmpty() && !BridgeException.UNKNOWN.equals(ex.outcome)) throw onlyDeleted(ex);
                if (!BridgeException.NOT_SENT.equals(ex.outcome) || !(ex.code.startsWith("ime_")
                        || (ex.code.endsWith("_unsupported") && !ex.extra.has("hint")))) throw ex;
                why = ex;
            } finally {
                if (turn) gestureLock.unlock();
            }
        }
        if (around[0] != null) return around;
        if (over != null && !over.isEmpty()) throw onlyDeleted(why);
        throw keyboardOnly(target, append, atCursor, replace, why);
    }

    private static BridgeException onlyDeleted(BridgeException why) {
        return BridgeException.unknown(why.code, "The old text is deleted, and the new one did not go in: " + why.getMessage());
    }

    /**
     * Whether target can be an editor that a web page has made itself, such as that of a translator, a chat or a mail: Chromium says of
     * every input what kind it is, and nothing of these. Nor does it of a textarea, which takes both ways.
     */
    private static boolean isPageEditor(AccessibilityNodeInfo target) {
        return Build.VERSION.SDK_INT >= 33 && target.isEditable() && target.getInputType() == InputType.TYPE_NULL && TouchPoint.ofChrome(target);
    }

    /**
     * The editor in field that takes the text. Some pages put an element around their editor that calls itself a field, too: it shows
     * the same text, now and then a moment late, and takes none.
     */
    private AccessibilityNodeInfo innerEditor(AccessibilityNodeInfo field) {
        AccessibilityNodeInfo[] in = {null};
        int[] fields = {0};
        boolean all = walk(field, n -> {
            if (n.equals(field) || !n.isEditable()) return true;
            in[0] = n;
            return ++fields[0] < 2;
        }, now() + 500);
        if (!all || fields[0] != 1 || !in[0].isVisibleToUser() || isPasswordNode(in[0]) || !isPageEditor(in[0])) return field;
        String own = realText(field), its = realText(in[0]);
        if (EditorText.same(its, own)) return in[0];
        Rect b = new Rect(), part = new Rect();
        field.getBoundsInScreen(b);
        in[0].getBoundsInScreen(part);
        boolean fills = part.intersect(b) && 2L * part.width() * part.height() > (long) b.width() * b.height();
        // A real editor has the text of what is in it, such as a block of code, among its own.
        return fills && !EditorText.holds(own, its) ? in[0] : field;
    }

    /**
     * Types text over all that such an editor holds. ACTION_SET_TEXT shows the text in there as well, but tells the page nothing of
     * it: a translator translates nothing then, and others put back what they know. Null when the keyboard is not in it.
     */
    private String[] typeOver(AccessibilityNodeInfo target, ImeEditor previous, String text, String shown, SettleMode settleMode,
            long deadline, long[] sentAt, JSONObject touched, List<String> deleted) throws Exception {
        if (text.length() >= MAX_TYPED || sameAppBeside(target)) return null;
        try {
            if (!waitWebEditor(target, previous, 400)) {
                // The browser opens the keyboard's connection of a field that the page itself gave the focus only for a finger. No link or
                // button in it is touched.
                if (touched.length() > 0 || isTextarea(target)) return null;
                touchIn(target, target, settleMode, touched);
                if (!waitWebEditor(target, previous, 0)) return null;
            }
            return typeByKeyboard(target, null, false, previous, text, false, false, null, shown, deadline, sentAt, true, deleted);
        } catch (BridgeException e) {
            if (!BridgeException.NOT_SENT.equals(e.outcome)) throw e;
            // That took a while, and what stopped it may have been a protected app.
            guardInput(false);
            recheckScreen();
            return null;
        }
    }

    /** A longer text would keep the page busy for too long, letter by letter. */
    private static final int MAX_TYPED = 20000;

    private boolean waitWebEditor(AccessibilityNodeInfo target, ImeEditor previous, long maxMs) {
        for (long end = now() + maxMs; ; sleep(30)) {
            ImeEditor e = editorFor(target, previous, 0);
            if (e != null && e.web) return true;
            if (now() >= end) return false;
        }
    }

    /** Whether target is a textarea for sure: nothing else that takes text stands in a line unless its page says so. */
    private static boolean isTextarea(AccessibilityNodeInfo target) {
        return "inline-block".contentEquals(str(target.getExtras().getCharSequence("AccessibilityNodeInfo.cssDisplay")));
    }

    /**
     * Whether the field of a web page, which was empty and got a text by ACTION_SET_TEXT, is one that the page has made itself, no
     * input and no textarea, and is as empty as before. Such an editor, as that of a translator or a chat, keeps its own copy of
     * the text and puts back what it knows: only what the keyboard types gets through to it.
     */
    private static boolean putsBack(AccessibilityNodeInfo field, String value) {
        return value != null && EditorText.blank(value) && (!value.isEmpty() || field.getChildCount() > 0);
    }

    /** Whether the page shows text outside of field: it can have made a tag of it, as of an address in a mail, and emptied the field. */
    private boolean showsBeside(AccessibilityNodeInfo field, String text) {
        String tag = normalize(text).replaceAll("[\\s,;]+$", "");
        boolean[] there = {false};
        if (!tag.isEmpty()) walk(pageOf(field.getWindowId()), n -> {
            if (n.equals(field)) return true;
            there[0] = n.isVisibleToUser() && !isPasswordNode(n) && normalize(str(n.getText())).equals(tag) && !isInside(n, field);
            return !there[0];
        }, now() + 1000);
        return there[0];
    }

    /**
     * Types text with the keyboard into the empty target, see {@link #putsBack}. Some of these editors open the keyboard's connection
     * only for a finger: then the field is touched first. Null when the text did not go in.
     */
    private String[] typeKeys(AccessibilityNodeInfo target, ImeEditor previous, String text, String shown, SettleMode settleMode,
            long deadline, long[] sentAt, JSONObject touched) throws Exception {
        if (sameAppBeside(target)) return null;
        for (int tries = 0; tries < 2; tries++) {
            try {
                ImeEditor e = editorFor(target, previous, 0);
                if (tries > 0 || e == null || !e.web) {
                    if (touched.length() > 0) return null;
                    touchIn(target, target, settleMode, touched);
                }
                return typeByKeyboard(target, null, false, previous, text, false, true, null, shown, deadline, sentAt, true, null);
            } catch (BridgeException ex) {
                // The text that was set went out: what stops the keys now, such as a pause, is for the next call to say.
                if (!BridgeException.NOT_SENT.equals(ex.outcome)) throw ex;
            }
        }
        return null;
    }

    /** Whether nothing of a web page's field can be seen: it is cut off to nothing, or lies outside of what shows. */
    private static boolean hasNoPlace(AccessibilityNodeInfo field) {
        Rect b = new Rect();
        field.getBoundsInScreen(b);
        return b.isEmpty() || Visibility.isOffscreen(field);
    }

    /**
     * What a person touches to write into a field of a web page that has no place itself, or null. A page that draws a
     * formula keeps such a field in the formula, to catch the keys, and listens for touches on the formula: only one of
     * those brings the keyboard's connection. The place of a field that was only scrolled away is somewhere else.
     */
    private AccessibilityNodeInfo placeOfHidden(AccessibilityNodeInfo field) {
        if (!field.isEditable() || isPasswordNode(field) || !TouchPoint.ofChrome(field) || !hasNoPlace(field)) return null;
        Rect own = new Rect(), b = new Rect(), window = windowBounds(field.getWindowId());
        field.getBoundsInScreen(own);
        int right = own.right, bottom = Visibility.bottom(field, own);
        // Chromium gives a field without a size the rest of what it is in, to the right and down. One in a closed section keeps its own.
        boolean lent = false;
        AccessibilityNodeInfo n = Ask.parent(field);
        for (int up = 0; up < 16 && n != null && TouchPoint.ofChrome(n) && !n.isScrollable(); up++, n = Ask.parent(n)) {
            n.getBoundsInScreen(b);
            lent |= Math.abs(b.right - right) <= 2 && Math.abs(Visibility.bottom(n, b) - bottom) <= 2;
            if (!n.isClickable()) continue;
            int top = Visibility.top(n, b), end = Visibility.bottom(n, b), x = own.centerX(), y = (Visibility.top(field, own) + bottom) / 2;
            return lent && window != null && (end - top) * 2 <= window.height() && b.left <= x && x <= b.right && top <= y && y <= end ? n : null;
        }
        return null;
    }

    /**
     * The same, with the page scrolled to it when nothing of it shows. A field that is only out of view in a part of the page
     * that scrolls can look like one without a place, and has its own again once it is in view.
     *
     * @param scrolled gets whether the page took a scroll
     */
    private AccessibilityNodeInfo shownPlaceOf(AccessibilityNodeInfo field, boolean[] scrolled) throws BridgeException {
        AccessibilityNodeInfo place = placeOfHidden(field);
        if (place != null && Visibility.isCutOff(field) && bringIntoView(field)) {
            scrolled[0] = true;
            place = Ask.refresh(field) ? placeOfHidden(field) : null;
        }
        if (place != null && visibleBounds(place) == null && bringIntoView(place)) {
            scrolled[0] = true;
            Ask.refresh(place);
        }
        return place;
    }

    /** The middle of such a place, of which b is in view, or for i 1 and 2 of its right or left third; null when something of the page lies there. */
    private TouchPoint freePoint(AccessibilityNodeInfo place, Rect b, int i) {
        int third = b.width() / 3;
        Rect part = i == 0 ? null : i == 1 ? new Rect(b.right - third, b.top, b.right, b.bottom) : new Rect(b.left, b.top, b.left + third, b.bottom);
        TouchPoint point = new TouchPoint(rootOf(place.getWindowId()), place, null, b, part, halfArea(place), true, true);
        if (point.unsure) point = new TouchPoint(rootOf(place.getWindowId()), place, null, b, part, halfArea(place), true, true);
        return point.other != null || point.under && !point.unsure ? null : point;
    }

    private static BridgeException noFreePlace(boolean outOfView) {
        return BridgeException.notSent(outOfView ? "not_visible" : "obscured",
                "This field has no place of its own, and what the page draws around it " + (outOfView ? "is out of view." : "lies under something else.")
                        + " Nothing was touched.")
                .put("hint", "Scroll until all of it is clear, or click it by x and y, then call phone_type with at_cursor:true.").withScreen();
    }

    /**
     * Touches the place of a field that has none itself, so that the page gives it the focus as it does for a person. Where
     * that cannot be, nothing else is tried: some of these pages take no touch for one after a focus by an action.
     *
     * @param scrolled gets whether the page was scrolled
     * @param touched gets the point, once a touch went out
     */
    private void touchHidden(AccessibilityNodeInfo field, SettleMode settleMode, boolean[] scrolled, JSONObject touched) throws Exception {
        AccessibilityNodeInfo place = shownPlaceOf(field, scrolled);
        if (place != null) touchIn(place, field, settleMode, touched);
    }

    /** Touches place, where a person touches to write into field, and waits a little for the focus and the keyboard's connection. */
    private void touchIn(AccessibilityNodeInfo place, AccessibilityNodeInfo field, SettleMode settleMode, JSONObject touched) throws Exception {
        Rect b = visibleBounds(place);
        BridgeException covered = null;
        for (int i = 0; b != null && i < 3; i++) {
            TouchPoint point = freePoint(place, b, i);
            // In a text there can be a link.
            if (point == null || point.unsure && place.equals(field) && !EditorText.blank(realText(field))) continue;
            Aim aim;
            try {
                aim = new Aim(true, false).at(point.x, point.y, field.getWindowId());
            } catch (BridgeException e) {
                if (!"obscured".equals(e.code)) throw e;
                covered = e;
                continue;
            }
            aimCursor(point.x, point.y, waitCursor(settleMode));
            cursorPress(point.x, point.y, TAP_MS);
            ImeEditor was = currentEditor;
            requireCompleted(tap(point.x, point.y, false, aim));
            touched.put("x", point.x).put("y", point.y);
            waitFocused(field, 500);
            editorFor(field, was, 700);
            return;
        }
        throw covered != null ? covered : noFreePlace(b == null);
    }

    /** The refusal e of a text before which the place of its field was touched: that went out. */
    private static BridgeException afterTouch(BridgeException e, JSONObject touched) {
        e.put("touched", touched);
        if (!BridgeException.NOT_SENT.equals(e.outcome)) return e;
        return e.put("outcome", BridgeException.SENT)
                .put("error", e.getMessage().replaceFirst("\\.?$", ". The place around the field was touched, but no text was typed."));
    }

    /** What a field held of which shown was to be seen: an editor for code shows the next lines only when those before are deleted. */
    private static String allBefore(String shown, List<String> deleted) {
        return deleted.size() < 2 ? shown : shown + "\n" + String.join("\n", deleted.subList(1, deleted.size()));
    }

    /** Whether an editor of a page lies in something that scrolls, but not the page: one for code can hold more than it shows then. */
    private static boolean scrollsIn(AccessibilityNodeInfo field) {
        AccessibilityNodeInfo n = Ask.parent(field);
        for (int up = 0; up < 4 && n != null && TouchPoint.ofChrome(n) && !"rootWebArea".equals(TouchPoint.role(n)); up++, n = Ask.parent(n)) {
            if (n.isScrollable()) return true;
        }
        return false;
    }

    /** e, with what the field held when it stopped halfway: that is gone by then, and this is the only copy. */
    private static BridgeException withValueBefore(BridgeException e, String valueBefore, boolean part) throws Exception {
        if (!BridgeException.UNKNOWN.equals(e.outcome) || valueBefore.trim().isEmpty()) return e;
        JSONObject had = new JSONObject();
        putText(had, "value_before", valueBefore, part || LongText.mayBeCut(valueBefore), 20000, null);
        for (Iterator<String> k = had.keys(); k.hasNext(); ) {
            String key = k.next();
            e.put(key, had.get(key));
        }
        return e;
    }

    /** The refusal of an editor that {@link #typeByKeyboard} did not reach, or that did not do as it was told. */
    private BridgeException keyboardOnly(AccessibilityNodeInfo target, boolean append, boolean atCursor, String replace,
            BridgeException why) {
        String code = atCursor ? "at_cursor_unsupported" : append ? "append_unsupported" : replace != null ? "replace_unsupported" : "set_text_failed";
        String hint;
        if (Build.VERSION.SDK_INT < 33) {
            hint = atCursor ? "at_cursor needs Android 13. Pass the words at that place as replace, and the same words with the new ones as text."
                    : "Click the place and tap the keys of the on-screen keyboard.";
        } else if (sameAppBeside(target)) {
            hint = "The keyboard could reach the other window of the same app. Show this window alone, then repeat the call.";
        } else if (why != null && why.extra.has("hint")) {
            hint = why.extra.optString("hint");
        } else if (why != null && why.code.equals("append_unsupported")) {
            hint = "Pass the last words as replace, and the same words with the new ones after them as text.";
        } else if (why != null && why.code.equals("replace_unsupported")) {
            hint = "append:true adds text at the end, and at_cursor:true where you clicked.";
        } else {
            hint = "Click into the text so that the keyboard opens, then repeat the call.";
        }
        return BridgeException.notSent(code, (atCursor ? "Only the keyboard's connection types at the cursor. "
                : "Android may show less than this field holds, so only the keyboard can change it. ") + (why == null ? "Nothing was typed." : why.getMessage())).put("hint", hint).withScreen();
    }

    /** Whether a web editor holds text, or a picture, which a new text would remove as well. */
    private static boolean filled(AccessibilityNodeInfo editor) {
        if (!ScreenTree.numberState(editor).isEmpty()) return false; // a new number takes its place
        if (!EditorText.blank(realText(editor))) return true;
        boolean[] more = {false};
        walk(editor, n -> {
            more[0] = n != editor && (str(n.getClassName()).endsWith("Image") || !str(n.getContentDescription()).trim().isEmpty());
            return !more[0];
        }, Long.MAX_VALUE);
        return more[0];
    }

    /** {@link #checkEditor} for a field whose focus may be with holder. */
    private ImeEditor.Check editorCheck(ImeEditor e, AccessibilityNodeInfo target, AccessibilityNodeInfo holder, long deadline) {
        return () -> {
            checkEditor(e, target.getWindowId(), holder != null ? holder : target, deadline, false);
            if (holder == null) return;
            if (!Ask.refresh(target) || !target.isVisibleToUser() || isProtectedNode(target) || isPasswordNode(target)) throw editorChanged();
            ShadeRows.refuse(this, target);
        };
    }

    /** Longer than any code that a page spreads over several fields. */
    private static final int MAX_SPREAD = 64;

    /**
     * How many fields hold expected together, when first shows only the start of it: a page with one box per digit
     * moves the rest of a login code on to the next boxes. All fields from first on in its row count, so that what
     * was in one of them before is no match. 0 when it is not so, or with a password among them.
     */
    private int fieldsHolding(AccessibilityNodeInfo first, String shown, String expected) {
        if (shown.isEmpty() || expected.length() > MAX_SPREAD || !expected.startsWith(shown)) return 0;
        refreshCache();
        Rect row = new Rect(), b = new Rect();
        first.getBoundsInScreen(row);
        StringBuilder all = new StringBuilder();
        int[] fields = {0};
        boolean[] begun = {false};
        boolean done = walk(rootOf(first.getWindowId()), n -> {
            if (!begun[0] && !(begun[0] = n.equals(first))) return true;
            boolean secret = isPasswordNode(n);
            if (!n.isEditable() && !secret) return true;
            n.getBoundsInScreen(b);
            if (b.centerY() < row.top || b.centerY() > row.bottom) return true;
            String text = secret ? "" : normalize(realText(n));
            if (!text.isEmpty()) fields[0]++;
            return !secret && all.append(text).length() <= expected.length();
        }, Long.MAX_VALUE);
        return done && fields[0] > 1 && expected.contentEquals(all) ? fields[0] : 0;
    }

    private static final String SUBMIT_ALONE =
            "call phone_type with submit:true and no text for this field, or tap the app's send button.";

    public JSONObject typeText(JSONObject p, long deadline) throws Exception {
        boolean[] scrolled = {false};
        JSONObject touched = new JSONObject();
        try {
            return typeText(p, deadline, scrolled, touched);
        } catch (BridgeException e) {
            if (touched.length() > 0 && scrolled[0]) e.put("scrolled_into_view", true);
            throw touched.length() > 0 ? afterTouch(e, touched) : scrolled[0] ? afterScroll(e) : e;
        }
    }

    private JSONObject typeText(JSONObject p, long deadline, boolean[] scrolled, JSONObject touched) throws Exception {
        return typeText(p, deadline, scrolled, touched, null);
    }

    /** @param instead the field to use, for a p that names none, or null */
    private JSONObject typeText(JSONObject p, long deadline, boolean[] scrolled, JSONObject touched, Instead instead) throws Exception {
        validateOptions(p, TYPE_KEYS, true, "phone_type", TYPE_SELECTOR_HINT_KEYS);
        SettleMode settleMode = parseSettle(p, true);
        String text = null;
        if (hasValue(p, "text")) {
            Object rawText = p.opt("text");
            if (!(rawText instanceof String)) {
                throw BridgeException.notSent("invalid_args", "text must be a string.");
            }
            text = (String) rawText;
        }
        boolean submit = p.optBoolean("submit", false);
        boolean append = p.optBoolean("append", false);
        Integer nodeId = strictInt(p, "node_id", true);
        Selector targetSel = parseTargetSelector(p, "phone_type.target");
        if (nodeId != null && targetSel != null) {
            throw BridgeException.notSent("invalid_args", "Provide either node_id or target, not both.");
        }
        if (targetSel != null && Boolean.FALSE.equals(targetSel.editable)) {
            throw BridgeException.notSent("invalid_args", "phone_type target cannot use editable:false.");
        }
        if (append && text == null) {
            throw BridgeException.notSent("invalid_args", "append requires text.");
        }
        if (text == null && !submit) {
            throw BridgeException.notSent("invalid_args", "text is required unless submit is true.");
        }
        String replace = p.has("replace") ? p.getString("replace") : null;
        if (replace != null && (text == null || append || p.optBoolean("ime_fallback"))) {
            throw BridgeException.notSent("invalid_args", "replace needs text, and takes neither append nor ime_fallback.");
        }
        boolean atCursor = p.optBoolean("at_cursor", false);
        if (atCursor && (text == null || text.isEmpty() || append || replace != null || nodeId != null || targetSel != null || p.optBoolean("ime_fallback"))) {
            throw BridgeException.notSent("invalid_args", "at_cursor needs text, which goes into the field that has the focus: "
                    + "leave out node_id, target, replace, append and ime_fallback.");
        }
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        guardInput(false);

        AccessibilityNodeInfo found;
        if (instead != null) {
            found = instead.field;
            if (!waitFocused(found, 300) || !normalize(realText(found)).equals(instead.text)) {
                throw BridgeException.notSent("field_changed", "The page opened another field, which has changed since.")
                        .put("hint", "Read the screen before you go on.").withScreen();
            }
        } else if (targetSel != null) {
            found = inNamed(targetWin, resolveSelector(targetSel, false, true, p), false);
        } else if (nodeId != null) {
            found = inNamed(targetWin, resolveNode(nodeId, scrolled, targetWin), true);
            if (!found.isEditable()) {
                throw noField("node_id " + nodeId + " is", found).withScreen();
            }
        } else {
            // Typing into whichever field happens to come first would put text
            // in the wrong place without anyone noticing.
            boolean direct = Boolean.TRUE.equals(p.opt("ime_fallback"));
            boolean fetched = false;
            for (int slept = 0; ; slept += 50) {
                AccessibilityNodeInfo focused = targetWin == null ? focusedInput() : focusedInput(windowRoot(targetWin));
                AccessibilityNodeInfo page = focused != null ? null : targetWin == null ? focusedView() : focusedView(targetWin.getId());
                AccessibilityNodeInfo body = noteBody(page);
                // Only once: this takes the focus from another client's window, and counts as an input itself.
                boolean typed = body != null && (fetched ? editorFor(page, null, 0) != null : keyboardIn(page));
                fetched |= body != null;
                found = focused != null ? focused : typed ? body : null;
                if (found == null && !direct && focusMayCome(targetWin, slept)) continue;
                if (slept > 0) recheckScreen();
                break;
            }
            if (found == null) {
                JSONArray candidates = new JSONArray();
                List<AccessibilityNodeInfo> editables = new ArrayList<>();
                AccessibilityNodeInfo root = targetWin == null ? getActiveRoot() : windowRoot(targetWin);
                ImeEditor editor = currentEditor;
                boolean[] passwordVisible = {false}, focus = {false};
                boolean complete = walk(root, n -> {
                    if (isPasswordNode(n)) passwordVisible[0] = true;
                    if (!n.isEditable()) return true;
                    focus[0] |= n.isFocused();
                    if (editables.size() < 8) editables.add(n);
                    return true;
                }, deadline);
                // The keyboard could be in any field that the tree shows, except when it is in a page: that is not the address
                // bar, and a page says which of its own fields has the focus.
                boolean unseen = Build.VERSION.SDK_INT >= 33 && text != null && complete && !passwordVisible[0] && editor != null
                        && (editables.isEmpty() || editor.web && !focus[0]);
                if (unseen && (direct || atCursor) && editorWindow(editor, root.getWindowId(), true)
                        && editor.pkg.equals(str(root.getPackageName()))) {
                    return typeDirect(p, editor, targetWin, root.getWindowId(), text, append, atCursor, submit, deadline, settleMode);
                }
                JSONObject screen = capture(p, targetWin, p).screen;
                Generation g = targetWin == null ? current : scopedCurrent.get(targetWin.getId());
                for (AccessibilityNodeInfo e : editables) candidates.put(candidateJson(e, null, g));
                String hint = "Tap the intended field and check the keyboard and app before typing.";
                if (!editables.isEmpty()) {
                    hint = atCursor ? "Click the place in the intended field, then repeat the call."
                            : unseen && screen.optBoolean("ime_visible") && str(root.getPackageName()).equals(editor.pkg)
                                    && editorWindow(editor, root.getWindowId(), true)
                            ? "The keyboard is open for an editor that the tree does not show. at_cursor:true types there, where the cursor is."
                                    + " For one of the candidates pass its node_id."
                            : "Use a candidate's node_id only if it is the intended field. Otherwise tap the intended field.";
                } else if (targetWin != null && !targetWin.isFocused()) {
                    hint = "The keyboard belongs to another window. Tap the intended field in this window first.";
                } else if (Build.VERSION.SDK_INT >= 33 && complete && !passwordVisible[0]
                        && screen.optBoolean("ime_visible")) {
                    if (text == null) {
                        hint = "Direct input requires text. To submit an existing draft, check it and tap the app's action button.";
                    } else if (!direct && !atCursor) {
                        hint = "Confirm the intended non-password field and keyboard are active, then try ime_fallback:true with text and no node_id or target,"
                                + " or at_cursor:true to type where the cursor is.";
                    } else {
                        hint = "No unambiguous editor session. Check the app, dismiss overlapping windows and tap the intended field.";
                    }
                }
                throw BridgeException.notSent("no_focused_field",
                                targetWin == null ? "No input field is focused." : "No input field is focused in this window.")
                        .put("hint", hint).put("candidates", candidates)
                        .put("screen", screen);
            }
        }
        found = whenEnabled(found, "The field", targetSel != null
                ? () -> inNamed(targetWin, resolveSelector(targetSel, false, true, p), false) : null);
        AccessibilityNodeInfo target = text != null && !found.isFocused() && isPageEditor(found) ? innerEditor(found) : found;

        // Typing has no touch point; the cursor only goes to the field it is about to fill.
        aimCursorAt(target, true, waitCursor(settleMode));

        Snapshot before = snapshotFor(targetWin);
        if (targetWin == null) before.watch = watch(target.getWindowId());
        boolean imeBefore = imeBounds(windowsSafe()) != null;
        ShadeRows.refuse(this, target);
        if (isProtectedNode(target)) throw BridgeException.blockedApp(str(target.getPackageName()));
        if (BridgeService.PACKAGE.equals(str(target.getPackageName()))) {
            throw BridgeException.guarded("protected_ui", "DroidPod cannot be operated remotely.");
        }
        AccessibilityNodeInfo holder = noteHolder(target);
        if (holder != null && !keyboardIn(holder)) holder = null;
        // Android shows the text of such a field without its blank lines, or only the lines on screen.
        boolean web = holder == null && (append || replace != null) && !isPasswordNode(target)
                && (target.isMultiLine() || realText(target).indexOf('\n') >= 0) && isWebContentNode(target);
        // Before the field is touched, so that a refusal has sent nothing.
        if (web && filled(target) && (Build.VERSION.SDK_INT < 33 || sameAppBeside(target))) {
            throw keyboardOnly(target, append, false, replace, null);
        }
        if (atCursor) {
            if (isPasswordNode(target)) throw notInPasswords("at_cursor");
            // Giving it the focus would move the cursor.
            if (Build.VERSION.SDK_INT < 33 || (holder == null && !target.isFocused())) throw keyboardOnly(target, false, true, null, null);
        }
        if (holder != null && text != null && !append && !atCursor && replace == null && !EditorText.blank(realText(target))) throw holdsNote();
        if (replace != null) placeToReplace(target, replace, web);
        if (append && !web && holder == null && !isPasswordNode(target)) requireWholeText(realText(target), "append_unsupported");
        JSONObject out = new JSONObject();
        if (scrolled[0]) out.put("scrolled_into_view", true);
        if (nodeId == null && targetSel == null) {
            // Which field that was, for a caller who did not say.
            out.put("field", fieldJson(target));
        }
        long at = now();

        // A focus action can finish before onStartInput arrives for the new field.
        // Never use the previous field's session, even within the same package.
        ImeEditor previous = target.isFocused() || holder != null ? null : currentEditor;
        // Before any touch, which can open the field that the text belongs in.
        AccessibilityNodeInfo focusedBefore = !target.isFocused() && isWebContentNode(target) ? focusedField(target.getWindowId()) : null;
        if (Build.VERSION.SDK_INT >= 33 && holder == null && !atCursor && replace == null
                && (!target.isFocused() || editorFor(target, null, 0) == null)) touchHidden(target, settleMode, scrolled, touched);
        if (scrolled[0]) out.put("scrolled_into_view", true);
        if (touched.length() > 0) out.put("touched", touched);
        Rect stood = new Rect();
        target.getBoundsInScreen(stood);
        AccessibilityNodeInfo page = text != null && isWebContentNode(target) ? pageOf(target.getWindowId()) : null;
        if (!target.isFocused() && holder == null) {
            // One UI makes a field of the number in a wheel when it is clicked. The focus alone leaves the wheel as it is
            // for a while, says that it has the focus, and takes no text.
            boolean clicked = isInWheel(target) && act(target, AccessibilityNodeInfo.ACTION_CLICK);
            boolean anew = clicked && waitDrawnAnew(target, stood, 800);
            if (!anew && !(clicked && target.isFocused())) act(target, AccessibilityNodeInfo.ACTION_FOCUS);
            if (anew || !waitFocused(target, 300)) {
                anew = anew || isDrawnAnew(target, stood);
                if (!anew) {
                    if (!clicked) act(target, AccessibilityNodeInfo.ACTION_CLICK);
                    if (!waitFocused(target, 400)) {
                        anew = isDrawnAnew(target, stood);
                        if (!anew) holder = waitNoteHolder(target, 800);
                    }
                }
                if (anew) return typeText(withoutField(p), deadline, scrolled, touched);
            }
            if (text != null && isWebContentNode(target) && NodeFields.hasChoices(target)) waitForKeyboard(target);
            if (holder != null && text != null) {
                if (sameAppBeside(target)) throw keyboardOnly(target, append, false, replace, null);
                if (!append && replace == null && !EditorText.blank(realText(target))) throw holdsNote();
            }
        }

        ImeEditor fieldEditor = target.isFocused() || holder != null ? editorFor(target, previous, previous == null ? 0 : 200) : null;
        recheckScreen();
        boolean password = isPasswordNode(target) || (fieldEditor != null && fieldEditor.password);
        LongText.Found place = null;
        if (replace != null) {
            // The app may have changed the text when the field got the focus.
            Ask.refresh(target);
            if (password) throw replaceUnsupported();
            place = placeToReplace(target, replace, web);
        }
        String valueBefore = password ? "" : realText(target);
        boolean words = holder != null || (text != null && !password && isOnlyTyped(target));
        boolean byKeyboard = atCursor || holder != null || (web && !password && filled(target));
        // A page that draws a formula or code itself has a field without a place on the screen, which only catches the keys:
        // a text that is set there stays there and never gets into the formula, and to empty the field changes nothing in it.
        boolean drawn = holder == null && !password && text != null && replace == null
                && EditorText.blank(valueBefore) && isWebContentNode(target) && hasNoPlace(target);
        boolean catcher = drawn && !words && !text.isEmpty();
        boolean matches = true, unverified = password;
        boolean inWeb = holder == null && isWebContentNode(target);
        AccessibilityNodeInfo along = null;
        if (text != null) {
            if ((append || atCursor) && password) {
                throw notInPasswords(append ? "append" : "at_cursor");
            }
            String finalText = append ? valueBefore + text : place != null ? place.splice(valueBefore, text) : text;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText);
            long[] sentAt = new long[1];
            String[] around = null;
            boolean over = false, unheard = false, part = false;
            List<String> deleted = new ArrayList<>();
            if (byKeyboard) {
                around = typeByKeyboard(target, holder, words, previous, text, append, atCursor, replace, valueBefore, deadline, sentAt);
            } else if (catcher) {
                // The touch has put the cursor where it was, which nobody asked for.
                boolean atEnd = append || touched.length() > 0;
                try {
                    around = typeByKeyboard(target, null, false, previous, text, atEnd, !atEnd, null, valueBefore, deadline, sentAt);
                } catch (BridgeException e) {
                    if (!BridgeException.NOT_SENT.equals(e.outcome)) throw e;
                    guardInput(false);
                    recheckScreen();
                }
            } else if (words && (replace != null || !text.isEmpty() && (append || EditorText.blank(valueBefore)))) {
                try {
                    around = typeByKeyboard(target, null, true, previous, text, append, false, replace, valueBefore, deadline, sentAt);
                } catch (BridgeException e) {
                    // A field for numbers, say, gets all of it as one instead. So does an empty one: nothing in it can be lost.
                    // Beside another app the keyboard may have come to the field only now.
                    ImeEditor is = fieldEditor != null ? fieldEditor : editorFor(target, previous, 0);
                    if (!BridgeException.NOT_SENT.equals(e.outcome)
                            || !EditorText.blank(valueBefore) && (is == null || is.textEditor)) throw e;
                    // That took a while, and what stopped it may have been a protected app.
                    guardInput(false);
                    recheckScreen();
                }
            } else if (inWeb && (!append || EditorText.blank(valueBefore)) && place == null && !password && !drawn && !words && (text.isEmpty() || !EditorText.blank(text))
                    && target.isFocused() && isPageEditor(target)) {
                part = scrollsIn(target);
                try {
                    around = typeOver(target, previous, text, valueBefore, settleMode, deadline, sentAt, touched, deleted);
                } catch (BridgeException e) {
                    throw withValueBefore(e, allBefore(valueBefore, deleted), part);
                }
                over = around != null;
                unheard = !over && !isTextarea(target);
                if (touched.length() > 0) out.put("touched", touched);
            }
            boolean focused = target.isFocused();
            boolean ok = around != null || act(target, AccessibilityNodeInfo.ACTION_SET_TEXT, args, sentAt);
            at = sentAt[0];
            long took = now() - at;
            String method = around != null ? "ime_insert" : "set_text";
            if (!ok) {
                if (took > SLOW_ACTION_MS) {
                    throw BridgeException.unknown("action_timeout",
                            "The app took " + took + "ms to refuse the text; it may still have been set.")
                            .withScreen();
                }
                // It was a field for a moment longer than it took to look.
                if ((nodeId != null || targetSel != null) && !password && isDrawnAnew(target, stood)) {
                    return typeText(withoutField(p), deadline, scrolled, touched);
                }
                Instead real = (nodeId != null || targetSel != null) && inWeb && !password && !append && replace == null
                        && EditorText.blank(valueBefore) ? opensEmpty(target, page, focusedBefore) : null;
                if (real != null) return typeText(withoutField(p), deadline, scrolled, touched, real);
                at = now();
                // The keyboard follows the focus, which another client may have moved to its own app by now:
                // fetch it back, and hold the turn until the text is written.
                boolean turn = !password && Build.VERSION.SDK_INT >= 33 && takeTurn();
                try {
                    int windowId = target.getWindowId();
                    String all = place != null ? finalText : text;
                    ImeEditor editor = password || !target.isFocused() ? null : useEditor(target, previous, turn, 400, e -> {
                        if (e.password) return;
                        sentAt[0] = now();
                        e.write(all, append, words, valueBefore, () -> checkEditor(e, windowId, target, deadline, false));
                    });
                    if (editor != null && !editor.password) {
                        at = sentAt[0];
                        ok = true;
                        method = "ime_commit";
                    } else if (editor == null && turn) {
                        boolean twin = sameAppBeside(target);
                        throw BridgeException.notSent("set_text_failed", "The field refused ACTION_SET_TEXT, and the "
                                + (twin ? "keyboard could reach the other window of the same app instead."
                                : "keyboard is not in its window."))
                                .put("hint", twin ? "Nothing was typed. Show this window alone, then repeat the call."
                                : opensAnother(target, focusedBefore) ? OTHER_FIELD_HINT : "Nothing was typed. Tap the field and repeat the call.").withScreen();
                    }
                } catch (BridgeException e) {
                    throw append ? e : withValueBefore(e, valueBefore, false);
                } finally {
                    if (turn) gestureLock.unlock();
                }
            }
            if (!ok) {
                throw BridgeException.notSent("set_text_failed",
                        "The field accepted neither ACTION_SET_TEXT nor an input-connection commit.")
                        .put("hint", password ? "Nothing was typed. Ask the user to enter it on the phone."
                                : opensAnother(target, focusedBefore) ? OTHER_FIELD_HINT
                                : "Nothing was typed. Tap the field so that the keyboard opens, then repeat the call.")
                        .withScreen();
            }
            out.put("method", method);
            out.put("outcome", BridgeException.SENT).put("value_matches", JSONObject.NULL);
            if (submit) out.put("submit_sent", false).put("submit_reason", "app_slow");
            Ask.result(out);

            // The field updates asynchronously; give it a moment before judging.
            String expected = normalize(finalText), old = normalize(valueBefore);
            String[] beside = wordsAround(old);
            String value = null, last = null;
            boolean gone = false;
            // All that Android shows of a long text is right, but it does not show the end.
            boolean endUnseen = false, arrived = false, inTree = true, keys = false;
            int fields = 0, missed = 0;
            // Whether the keyboard's new text makes a difference that can be seen. Spaces do not count in that.
            boolean seen = replace != null ? !EditorText.same(replace, text) : !EditorText.blank(text);
            long end = now() + (around != null ? 1000 : 500);
            while (true) {
                gone = !Ask.refresh(target);
                if (gone) {
                    // A page can have nothing to show for a moment while the keyboard makes it smaller.
                    if (!inWeb || ++missed > 2) break;
                    sleep(50);
                    continue;
                }
                ImeEditor active = editorFor(target, previous, 0);
                if (password || isPasswordNode(target) || (active != null && active.password)) {
                    password = true;
                    // Preserve the node contract: compare only displayed length. Never
                    // copy, return or query surrounding text for a password.
                    CharSequence shown = target.getText();
                    int displayedLength = shown == null || target.isShowingHintText() ? 0
                            : Character.codePointCount(shown, 0, shown.length());
                    matches = displayedLength == finalText.codePointCount(0, finalText.length());
                } else {
                    value = realText(target);
                    String shown = normalize(value);
                    if (around == null) {
                        // The old text with the same number in it is no answer yet.
                        matches = shown.equals(expected) || beside != null && !shown.equals(old) && isNumberWith(beside, shown, expected);
                        // The cut can go through the last letter.
                        endUnseen = !matches && LongText.mayBeCut(value)
                                && expected.startsWith(shown.substring(0, Math.max(0, shown.length() - 2)));
                        if (!matches && !append && place == null) fields = fieldsHolding(target, shown, expected);
                    } else {
                        inTree = over ? EditorText.isAll(value, text, valueBefore) : EditorText.shows(value, around[0], seen ? valueBefore : null);
                        boolean still = value.equals(last);
                        last = value;
                        // Such an editor can throw away what the keyboard has typed, too.
                        if (keys || over) arrived = false;
                        arrived = arrived || inTree || active != null && (text.isEmpty() || !active.unsure()) && (over ? active.holds(text, valueBefore) : active.shows(around[0], seen ? around[1] : null));
                        boolean told = seen || (replace == null && text.isEmpty());
                        matches = arrived && told;
                        endUnseen = arrived && !told;
                        // The tree follows the editor a moment later, word by word in a note.
                        if (arrived && !inTree && (!still || value.equals(valueBefore)) && !LongText.mayBeCut(value) && now() < end) {
                            sleep(50);
                            continue;
                        }
                    }
                }
                if (matches || endUnseen || fields > 0) break;
                if (now() >= end) {
                    if (keys || around != null || !inWeb || drawn || password || place != null || !seen || !EditorText.blank(valueBefore)
                            || !target.isFocused() || !putsBack(target, value) || showsBeside(target, text)) break;
                    keys = true;
                    around = typeKeys(target, previous, text, value, settleMode, deadline, sentAt, touched);
                    if (touched.length() > 0) out.put("touched", touched);
                    // A page that is only slow can have the text by now.
                    if (around == null) continue;
                    at = sentAt[0];
                    out.put("method", "ime_insert");
                    end = now() + 1000;
                }
                sleep(50);
            }
            if (around == null && !password && !gone && beside != null && isNumberWith(beside, normalize(value), expected)) matches = true;
            if (inWeb && (around == null || over) && !password && !drawn && !text.isEmpty() && fields == 0 && (gone || !target.isFocused())) {
                along = takenAlong(target, page, !gone && matches, submit && (gone || focused || otherField(target, focusedBefore) != null),
                        focusedBefore, expected);
                if (along != null) {
                    gone = false;
                    matches = true;
                    endUnseen = false;
                    value = realText(along);
                    out.put("field", fieldJson(along));
                } else if (gone || !matches && !endUnseen) {
                    if (otherField(target, focusedBefore) != null) out.put("hint", MOVED_FIELD_HINT);
                    else if (gone) out.put("hint", "The page has changed while the text went in: read the screen before you type again.");
                }
            }
            // The next call may name the field by the text it just got, and nothing settles without a tree.
            refreshCache();
            // The page has taken the keys out of it. A text that was only set there may be all that the page makes of it.
            if ((catcher || drawn && text.isEmpty()) && !gone && (around != null ? !matches && EditorText.blank(value) : hasNoPlace(target))) endUnseen = true;
            if (gone) {
                matches = false;
                out.put("value_matches", JSONObject.NULL);
                out.put("field_gone", true);
            } else {
                if (password) out.put("value_masked", true).put("value_matches", matches);
                else {
                    if (fields > 0) out.put("value_in_fields", fields);
                    putText(out, "value", fields > 0 ? expected : value, LongText.mayBeCut(value), 500, null);
                    out.put("value_matches", endUnseen ? JSONObject.NULL : matches || fields > 0);
                    int changed = !matches ? -1 : around != null ? EditorText.place(value, around[0], text, around[2])
                            : append ? valueBefore.length() : place != null ? place.start : -1;
                    if (changed >= 0) out.put("value", LongText.around(value, changed, 500));
                    if (matches && !inTree && !LongText.mayBeCut(value) && !text.isEmpty()) {
                        out.put("hint", "The text is in, but the tree does not show it: it can be late, or show only the first page of a note."
                                + " Do not type it again. A phone_screenshot shows the rest.");
                    }
                }
            }
            boolean wrong = !gone && !password && !matches && !endUnseen && fields == 0 && seen && !out.has("hint");
            int takes = wrong && inWeb ? target.getInputType() & InputType.TYPE_MASK_CLASS : 0;
            if (takes == InputType.TYPE_CLASS_NUMBER || takes == InputType.TYPE_CLASS_DATETIME) {
                out.put("hint", takes == InputType.TYPE_CLASS_NUMBER ? "This field takes only a number, such as 12 or -3.5."
                        : "This field takes only a date or a time. Click it and choose one in the picker that opens.");
            } else if (wrong && EditorText.blank(value)) {
                out.put("hint", "The field shows nothing of the text. Look at the screen first: the page can have taken it already, as a tag or a code."
                        + (around != null ? "" : " If it is nowhere, click the field so that the keyboard opens, then call with at_cursor:true.")
                        + " Some fields take only numbers, or a date from a picker.");
            } else if (wrong && inWeb && (around == null || over) && place == null && !append && !EditorText.blank(valueBefore) && EditorText.same(value, valueBefore)) {
                out.put("hint", "The page has put its own text back." + (over ? "" : " To write over it, click into it, then phone_key select_all, phone_key backspace,"
                        + " and phone_type with at_cursor:true."));
            } else if (wrong && around != null) {
                out.put("hint", "The field does not show the text as it was given: the page can have changed it or left out a part. Compare value with it"
                        + " before you type more.");
            }
            if (unheard && around == null && !gone && matches && !out.has("hint")) {
                out.put("hint", "The keyboard did not reach this editor, so the text was set in it, and the page may not know of it. If the page does not"
                        + " react to the text, click into the field and repeat the call.");
            }
            // An ordinary field that was only out of view has its place by now.
            if (drawn && text.isEmpty() && endUnseen && !out.has("hint")) {
                out.put("hint", "This field has no place on the screen and was empty already. What the page draws there may be left: check with"
                        + " phone_screenshot. To remove it, click it, then phone_key select_all and backspace.");
            }
            if (catcher && !gone && !out.has("hint") && (!matches || hasNoPlace(target))) {
                out.put("hint", around != null ? "The page draws what is typed here itself: the text went to its cursor, and what was there before stays."
                        + " A phone_screenshot shows it."
                        : "This field has no place on the screen, and the page may not take a text that is set there: check with phone_screenshot."
                        + " If it is missing, click where the text belongs, then call with at_cursor:true.");
            }
            unverified = password || endUnseen;
            // After a replacement or an addition that worked the old text is still in the field. Otherwise this may
            // be the only copy left of what the call replaced.
            if (!password && (around == null || !deleted.isEmpty()) && !valueBefore.trim().isEmpty() && ((place == null && !append) || !matches)) {
                putText(out, "value_before", allBefore(valueBefore, deleted), part || LongText.mayBeCut(valueBefore), append ? 2000 : 20000, null);
            }
            out.put("outcome", BridgeException.SENT);
        }

        boolean settled = false;
        // Once its page is gone the field does not say any more that it was in one.
        boolean inPage = submit && inWeb;
        AccessibilityNodeInfo goal = along != null ? along : target;
        Callable<String> effect = null;
        String submitted = "";
        // The page before a submit, where no tree is asked for.
        long document = 0;
        if (submit) {
            String reason = null;
            String method = null;
            ImeEditor ime = null;
            if (text != null && (!matches || !password && unverified)) {
                reason = unverified ? "value_unverified" : out.has("value_in_fields") ? "value_in_fields" : "value_mismatch";
            } else if (holder != null) {
                reason = "no_ime_action";
            } else {
                Ask.refresh(goal);
                boolean turn = false;
                BridgeException stopped = null;
                try {
                    // Another client may have taken the keyboard since the text went in.
                    turn = !password && Build.VERSION.SDK_INT >= 33 && takeTurn();
                    long until = now() + 700;
                    while (true) {
                        ime = useEditor(goal, previous, turn, 500, e -> { });
                        // The keyboard can be at the field that opened this one for a moment longer.
                        if (instead == null || !instead.searches || ime != null && ime.action == EditorInfo.IME_ACTION_SEARCH || now() >= until) break;
                        sleep(50);
                    }
                } catch (BridgeException ex) {
                    stopped = ex;
                } finally {
                    if (turn) gestureLock.unlock();
                }
                if (stopped != null) return submitNotSent(out, text, stopped, SUBMIT_ALONE, before, at, p);
                boolean imeEnter = Build.VERSION.SDK_INT >= 30
                        && hasAction(goal, AccessibilityAction.ACTION_IME_ENTER.getId());
                // A multiline field (a chat box) turns "enter" into a newline;
                // only a real editor action counts as submit.
                boolean real = ime != null
                        ? isRealImeAction(ime.action) && !ime.noEnter
                        : imeEnter && !goal.isMultiLine();
                if (!real || instead != null && instead.searches && (ime == null || ime.action != EditorInfo.IME_ACTION_SEARCH)) reason = "no_ime_action";
                else if (imeEnter) method = "ime_enter";
                else if (ime != null) method = "editor_action";
                else reason = "no_ime_action";
            }
            if (ime != null) {
                out.put("ime_action", imeActionName(ime.action));
                if (ime.noEnter) out.put("ime_no_enter_action", true);
            }

            if (method == null) {
                out.put("submit_sent", false);
                out.put("submit_reason", reason);
                if (text == null) {
                    throw BridgeException.notSent("no_ime_action",
                            "This field has no IME submit action.").withScreen();
                }
            } else {
                if (isWebContentNode(goal)) {
                    notePageSubmit(goal, before, p);
                    Ask.refresh(goal);
                }
                if (inPage && before.click == null) document = ScreenTree.loading(rootOf(goal.getWindowId()))[1];
                String valueAtSubmit = password || isPasswordNode(goal) || (ime != null && ime.password)
                        ? "" : realText(goal);
                submitted = normalize(valueAtSubmit);
                boolean ok = true;
                boolean turn = false;
                BridgeException stopped = null;
                try {
                    try {
                        if ("ime_enter".equals(method)) {
                            long[] sentAt = new long[1];
                            ok = act(goal, AccessibilityAction.ACTION_IME_ENTER.getId(), null, sentAt);
                            at = sentAt[0];
                        } else {
                            turn = takeTurn();
                            int action = ime.action;
                            ime = answeringEditor(goal, previous, turn, e -> {
                                checkEditor(e, goal.getWindowId(), goal, deadline, true);
                                if (e.action != action || e.noEnter) throw editorChanged();
                            });
                            if (ime == null) throw editorChanged();
                            at = now();
                        }
                    } catch (BridgeException ex) {
                        stopped = ex;
                    }
                    if (stopped == null && !"ime_enter".equals(method)) ime.submit();
                } finally {
                    if (turn) gestureLock.unlock();
                }
                // Nothing comes of a submit that did not go out.
                if (stopped != null || !ok) before.click = null;
                if (stopped != null) return submitNotSent(out, text, stopped, SUBMIT_ALONE, before, at, p);
                long took = now() - at;
                if (!ok && took > SLOW_ACTION_MS) {
                    throw BridgeException.unknown("action_timeout",
                            "The app took " + took + "ms to refuse the submit; it may still have run.")
                            .withScreen();
                }
                out.put("submit_sent", ok).remove("submit_reason");
                if (ok) Ask.result(out.put("outcome", BridgeException.SENT));
                if (!ok) {
                    out.put("submit_reason", "ime_action_failed");
                    if (inPage && !password && text != null) {
                        try {
                            JSONObject done = submitInstead(p, deadline, out, goal, page, focusedBefore, submitted, false);
                            if (done != null) return done;
                        } catch (BridgeException ex) {
                            return submitNotSent(out, text, ex, SUBMIT_ALONE, before, at, p);
                        }
                    }
                    if (inPage && !password && otherField(goal, focusedBefore) != null) out.put("hint", MOVED_FIELD_HINT);
                    if (text == null) {
                        throw BridgeException.notSent("ime_action_failed",
                                "The field refused its IME action.").withScreen();
                    }
                } else {
                    out.put("submit_method", method);
                    out.put("outcome", BridgeException.SENT);
                    boolean wantLayout = p.optBoolean("return_tree", true) || hasExplicitSettle(p);
                    settleForAction(at, settleMode, wantLayout, before.watch);
                    if (!wantLayout) refreshCache();
                    settled = true;
                    AccessibilityNodeInfo field = goal;
                    boolean secret = password;
                    effect = () -> {
                        String moved = movedOn(before, targetWin);
                        if (moved != null) return moved; // the field is not on screen any more
                        if (!Ask.refresh(field) || !field.isVisibleToUser()) return "field_gone";
                        if (!secret && !isPasswordNode(field) && !valueAtSubmit.trim().isEmpty() && realText(field).trim().isEmpty()) return "field_cleared";
                        if (!field.isFocused()) return "focus_moved";
                        return imeBefore && imeBounds(windowsSafe()) == null ? "ime_hidden" : "none_observed";
                    };
                    out.put("submit_effect", effect.call());
                }
            }
        }

        Capture cap = finishAction(out, before, at, p, settled);
        if (effect != null && document != 0) submits.put(InputPauseGuard.client(), new long[] {goal.getWindowId(), document, at});
        if (effect != null && inPage) {
            // A page that has to ask its server shows only by now what came of it.
            if (before.click != null) out.put("submit_effect", effect.call());
            String is = out.getString("submit_effect");
            if (before.click != null && cap != null && cap.tree != null && (isPastPage(cap, before.click) || isNameless(cap, before.click))
                    && ("focus_moved".equals(is) || "none_observed".equals(is) || "ime_hidden".equals(is))) out.put("submit_effect", is = "field_gone");
            boolean open = !out.has("hint") || text != null && out.getString("hint").startsWith(UNCHANGED);
            // The page of the results can have a field with the focus, too: that is no other one of this page.
            boolean here = "focus_moved".equals(is) || "field_gone".equals(is) && (cap == null || cap.tree == null
                    ? document != 0 && document == ScreenTree.loading(rootOf(goal.getWindowId()))[1]
                    : before.click != null && !cap.tree.loads && isSameDocument(cap, before.click));
            // A page can take the Enter and forget it while it opens its real field. To search twice does no harm.
            if (text != null && here && "search".equals(out.optString("ime_action")) && !out.has("error_code")
                    && (cap != null && cap.tree != null ? !cap.tree.loads : ScreenTree.loading(rootOf(goal.getWindowId()))[0] == 0)) {
                try {
                    JSONObject done = submitInstead(p, deadline, out, goal, page, focusedBefore, submitted, true);
                    if (done != null) return done;
                } catch (BridgeException e) {
                    if (!BridgeException.NOT_SENT.equals(e.outcome)) {
                        return out.put("hint", "The page has opened another field, and it is not known what came of the submit there."
                                + " Read the screen before you do anything else, and do not submit again.");
                    }
                }
            }
            AccessibilityNodeInfo other = open && here && submitted.length() >= MIN_TAKEN ? otherField(goal, focusedBefore) : null;
            if (other != null && normalize(realText(other)).equals(submitted)) {
                out.put("hint", TAKEN_ALONG_HINT);
            } else if (open && ("focus_moved".equals(is) || "none_observed".equals(is))) {
                // A page can replace its search field while it loads the suggestions for it: the submit went to the old one.
                out.put("hint", "The field is still there. If the screen does not show what the submit should lead to, do not type it again:"
                        + " read the screen once more, then click a suggestion or its search or send button."
                        + " When there is none, click the field: on some pages that opens the real one.");
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- scroll

    private static int specificScrollAction(String dir) {
        switch (dir) {
            case "up":
                return android.R.id.accessibilityActionScrollUp;
            case "left":
                return android.R.id.accessibilityActionScrollLeft;
            case "right":
                return android.R.id.accessibilityActionScrollRight;
            default:
                return android.R.id.accessibilityActionScrollDown;
        }
    }

    private static int genericScrollAction(String dir) {
        return ("up".equals(dir) || "left".equals(dir))
                ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
    }

    private static boolean hasAnyScrollAction(AccessibilityNodeInfo n) {
        for (AccessibilityAction a : n.getActionList()) {
            int id = a.getId();
            if (id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    || id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    || id == android.R.id.accessibilityActionScrollUp
                    || id == android.R.id.accessibilityActionScrollDown
                    || id == android.R.id.accessibilityActionScrollLeft
                    || id == android.R.id.accessibilityActionScrollRight) {
                return true;
            }
        }
        return false;
    }

    /** TRUE vertical, FALSE horizontal, null when it scrolls both ways. */
    private static Boolean scrollsVertically(AccessibilityNodeInfo n) {
        boolean v = hasAction(n, android.R.id.accessibilityActionScrollDown)
                || hasAction(n, android.R.id.accessibilityActionScrollUp);
        boolean h = hasAction(n, android.R.id.accessibilityActionScrollLeft)
                || hasAction(n, android.R.id.accessibilityActionScrollRight);
        if (v && h) return null;
        if (v) return Boolean.TRUE;
        if (h) return Boolean.FALSE;
        // Lists only offer forward/backward, which a horizontal pager would
        // happily take for "down".
        AccessibilityNodeInfo.CollectionInfo ci = n.getCollectionInfo();
        if (ci != null && ci.getRowCount() <= 1 && ci.getColumnCount() > 1) return Boolean.FALSE;
        // Not one row: that may be one page of a pager, which tells no row or one.
        if (ci != null && ci.getColumnCount() == 1 && (ci.getRowCount() > 1 || ci.getRowCount() < 0)) return Boolean.TRUE;
        String cls = n.getClassName() == null ? "" : n.getClassName().toString();
        if (cls.contains("ViewPager") || cls.contains("HorizontalScrollView")) return Boolean.FALSE;
        // The pages of Android's launcher call themselves a ScrollView, too, and turn sideways.
        if (cls.endsWith("ScrollView") && !hasAction(n, android.R.id.accessibilityActionPageLeft)
                && !hasAction(n, android.R.id.accessibilityActionPageRight)) return Boolean.TRUE;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        // In the upper half of a split or half-folded phone a list of rows is as wide as this, too.
        if (b.width() > b.height() * 2) return hasRowsBelowEachOther(n, b);
        return Boolean.TRUE;
    }

    /**
     * Whether the children of n, which lies at b, go down: rows below each other, a grid with all its columns in view, or
     * one row that is higher than n. Android tells the views of a grid line by line also where it goes sideways, so that
     * one below another says nothing by itself.
     */
    @SuppressWarnings("deprecation") // the bounds on screen are cut off
    private static boolean hasRowsBelowEachOther(AccessibilityNodeInfo n, Rect b) {
        int count = n.getChildCount();
        AccessibilityNodeInfo only = null;
        // A line that has just gone over the edge can still be there, without a size: more than the first few.
        List<Rect> seen = new ArrayList<>();
        for (AccessibilityNodeInfo kid : Ask.children(n, 0, Math.min(count, 16))) {
            if (kid == null) continue;
            Rect kb = new Rect();
            kid.getBoundsInScreen(kb);
            if (kb.isEmpty() || !kb.intersect(b)) continue;
            if (seen.isEmpty()) only = kid;
            seen.add(kb);
        }
        if (seen.isEmpty()) return false;
        if (seen.size() == 1) {
            Rect row = new Rect(), list = new Rect();
            only.getBoundsInParent(row);
            n.getBoundsInParent(list);
            return !list.isEmpty() && row.height() > list.height();
        }
        Rect first = seen.get(0), second = seen.get(1);
        AccessibilityNodeInfo.CollectionInfo all = n.getCollectionInfo();
        long width = Math.max(first.width(), second.width());
        // As many as there are lines: that may be one column of several, as wide as n.
        if (second.top >= first.bottom) return width * 10 >= b.width() * 6L && (all == null || all.getRowCount() != count);
        int columns = all == null ? 0 : all.getColumnCount();
        // What goes sideways shows all its lines, and has columns beyond its edge. A pixel for each: they are not all of one width.
        if (columns > 1) return count < all.getRowCount()
                || (columns - 1) * Math.max(width, Math.abs(second.left - first.left)) + width <= b.width() + columns;
        return columns < 1 && leavesTheEdges(n, b, seen);
    }

    /**
     * Whether what is seen of n, a list that tells no numbers and starts with two views side by side, are columns of a grid
     * that goes down. What goes sideways goes on beyond an edge, so that its views reach that, but for a gap as between two.
     */
    private static boolean leavesTheEdges(AccessibilityNodeInfo n, Rect b, List<Rect> seen) {
        Rect first = seen.get(0), second = seen.get(1);
        int left = b.right, right = b.left, bottom = first.bottom, narrow = first.width(), wide = narrow;
        for (Rect kb : seen) {
            left = Math.min(left, kb.left);
            right = Math.max(right, kb.right);
            bottom = Math.max(bottom, kb.bottom);
            narrow = Math.min(narrow, kb.width());
            wide = Math.max(wide, kb.width());
        }
        // A few pixels more: what is left over when the width is shared out.
        int gap = Math.max(0, Math.max(second.left - first.right, first.left - second.right)) + 4;
        boolean atLeft = left - b.left <= gap, atRight = b.right - right <= gap;
        boolean bothWays = hasAction(n, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) && hasAction(n, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        if (bothWays ? !atLeft || !atRight : !atLeft && !atRight) return true;
        // From edge to edge: lines of views of one width, none of them cut off at a side.
        return atLeft && atRight && bottom > first.bottom && wide - narrow <= 2;
    }

    private static int scrollActionFor(AccessibilityNodeInfo n, String dir) {
        if (hasAction(n, specificScrollAction(dir))) return specificScrollAction(dir);
        if (hasAction(n, genericScrollAction(dir))) return genericScrollAction(dir);
        return 0;
    }

    /**
     * Picks what to scroll when the caller named no node: the largest container
     * that can still move in this direction. Nested scrolling is common (a
     * collapsing header around a list), and the outer container runs out long
     * before the list inside it does.
     */
    private static AccessibilityNodeInfo pickScrollable(AccessibilityNodeInfo root, final String dir) {
        return pickScrollable(root, dir, null, new Look(now() + patience()));
    }

    /** @param passed gets a larger container beside the picked one that is at its end this way; or null */
    private static AccessibilityNodeInfo pickScrollable(AccessibilityNodeInfo root, final String dir,
            AccessibilityNodeInfo[] passed, Look look) {
        if (root == null) return null;
        final boolean vertical = dir.equals("down") || dir.equals("up");
        // [0] can scroll this way, [1] offers no scroll actions at all (gesture only), [2] exhausted
        final AccessibilityNodeInfo[] best = new AccessibilityNodeInfo[3];
        final long[] bestArea = new long[3];
        final Rect b = new Rect();
        root.getBoundsInScreen(b);
        final long third = (long) b.width() * b.height() / 3;
        look.walk(root, n -> {
            if (!n.isScrollable() || !n.isEnabled()) return true;
            Boolean v = scrollsVertically(n);
            if (v != null && v != vertical) return true;
            int slot = scrollActionFor(n, dir) != 0 ? 0 : hasAnyScrollAction(n) ? 2 : 1;
            n.getBoundsInScreen(b);
            long area = (long) b.width() * b.height();
            // A box to write in is not what moves a page. A page that fits the screen does not say that it scrolls, also
            // while the keyboard covers half of it and it does.
            if (area < third && n.isEditable() && isWebContentNode(n)) return true;
            // On a tie the inner container wins: it is the one holding the content.
            if (area >= bestArea[slot]) {
                bestArea[slot] = area;
                best[slot] = n;
            }
            return true;
        });
        int slot = best[0] != null ? 0 : best[1] != null ? 1 : 2;
        if (passed != null && slot < 2 && bestArea[2] > bestArea[slot] && !isInside(best[slot], best[2])) {
            passed[0] = best[2];
        }
        return best[slot];
    }

    /**
     * The largest list of root that does not scroll because all of it fits: one by class or by what it says, with its
     * rows one below the other and a third of the window at least, so no bar of tabs. Or null.
     */
    private static AccessibilityNodeInfo stillList(AccessibilityNodeInfo root, Look look) {
        final AccessibilityNodeInfo[] best = new AccessibilityNodeInfo[1];
        final Rect b = new Rect();
        root.getBoundsInScreen(b);
        final long third = (long) b.width() * b.height() / 3;
        final long[] bestArea = {0};
        look.walk(root, n -> {
            if (!isStillList(n)) return true;
            n.getBoundsInScreen(b);
            long area = (long) b.width() * b.height();
            // A list that fills the only page of a pager is the one with the rows.
            boolean page = best[0] != null && best[0].getChildCount() == 1 && area * 2 >= bestArea[0] && isInside(n, best[0]);
            if (area >= third && (area > bestArea[0] || page)) {
                best[0] = n;
                bestArea[0] = area;
            }
            return true;
        });
        return best[0];
    }

    private static boolean isStillList(AccessibilityNodeInfo n) {
        String cls = str(n.getClassName());
        if (!isListLike(n) || n.isScrollable() || cls.endsWith("ScrollView") || cls.contains("ViewPager")) return false;
        AccessibilityNodeInfo.CollectionInfo all = n.getCollectionInfo();
        // One row of several, or of a number the app does not tell.
        return all == null || all.getRowCount() > 1 || all.getColumnCount() == 1 || all.getRowCount() < 1 && all.getColumnCount() < 1;
    }

    /**
     * What a call that scrolls again and again goes on with: the list it
     * began with, or one inside it once that has run out (under a header that
     * collapsed first). Never one beside it. Null when the list is gone, also
     * when the app put another one in its place.
     *
     * @param orAround whether what holds the list will do as well, once nothing in it can move
     */
    private static AccessibilityNodeInfo sameList(final AccessibilityNodeInfo list, AccessibilityNodeInfo root,
            String dir, boolean orAround) {
        final AccessibilityNodeInfo[] same = new AccessibilityNodeInfo[1];
        walk(root, n -> {
            if (n.isScrollable() && n.equals(list)) same[0] = n;
            return same[0] == null;
        });
        // What a web page offers does not tell whether it has run out, see WebScroll.
        if (same[0] == null || scrollActionFor(same[0], dir) != 0 || isWebContentNode(same[0])) return same[0];
        AccessibilityNodeInfo inner = pickScrollable(same[0], dir);
        if (inner != null && scrollActionFor(inner, dir) != 0) return inner;
        AccessibilityNodeInfo holder = orAround ? movingHolder(same[0], dir) : null;
        return holder != null ? holder : same[0];
    }

    /** What node lies in that can still scroll this way, or null. */
    private static AccessibilityNodeInfo movingHolder(AccessibilityNodeInfo node, String dir) {
        return holder(node, dir, false);
    }

    /** @param ended one that has run out this way and nothing else, in place of one that can still scroll */
    private static AccessibilityNodeInfo holder(AccessibilityNodeInfo node, String dir, boolean ended) {
        Boolean across = dir.equals("left") || dir.equals("right");
        AccessibilityNodeInfo cur = Ask.parent(node);
        for (int up = 0; up < 32 && cur != null; up++) {
            if (cur.isScrollable() && (ended ? hasAnyScrollAction(cur) : scrollActionFor(cur, dir) != 0)
                    && !across.equals(scrollsVertically(cur))) {
                return cur;
            }
            cur = Ask.parent(cur);
        }
        return null;
    }

    /**
     * {@link #movingHolder} of a list that is higher than the part of it on
     * screen, or null. Such a list can stand still, laid out in full, in
     * something that scrolls, as in Android's Settings.
     */
    @SuppressWarnings("deprecation") // the bounds on screen are cut off
    private static AccessibilityNodeInfo holderOfCutList(AccessibilityNodeInfo list, String dir) {
        return holderOfCutList(list, dir, false);
    }

    /** @param orEnded when nothing that holds the list can scroll this way: what holds it and has run out */
    @SuppressWarnings("deprecation")
    private static AccessibilityNodeInfo holderOfCutList(AccessibilityNodeInfo list, String dir, boolean orEnded) {
        Rect whole = new Rect(), seen = new Rect();
        list.getBoundsInParent(whole);
        list.getBoundsInScreen(seen);
        if (whole.height() <= seen.height() || isWebContentNode(list)) return null;
        AccessibilityNodeInfo moving = movingHolder(list, dir);
        return moving != null || !orEnded ? moving : holder(list, dir, true);
    }

    /** Whether list has a view for every row. What it offers does not tell then whether it scrolls. */
    private static boolean isLaidOutInFull(AccessibilityNodeInfo list) {
        AccessibilityNodeInfo.CollectionInfo all = list.getCollectionInfo();
        return all != null && all.getRowCount() > 0
                && list.getChildCount() >= (long) all.getRowCount() * Math.max(1, all.getColumnCount());
    }

    /**
     * What to scroll to move node: a list laid out in full hands a scroll of
     * its own, far larger height to what holds it, past rows nobody has seen.
     * Where that has run out the list has, too, whatever it offers: Settings
     * offers to go back from its first row.
     */
    private static AccessibilityNodeInfo moverOf(AccessibilityNodeInfo node, String dir) {
        AccessibilityNodeInfo holder = node != null && isLaidOutInFull(node) ? holderOfCutList(node, dir, true) : null;
        return holder != null ? holder : node;
    }

    /**
     * Whether row is the first (or last) of all the rows of list, by the
     * number the list gives it. Rows without a height do not count: Settings
     * starts with two, and offers to go back to them for ever.
     */
    @SuppressWarnings("deprecation") // the bounds on screen of a row that is out of sight are empty, too
    private static boolean isOutermost(ListRow row, AccessibilityNodeInfo list, boolean last) {
        return isOutermost((AccessibilityNodeInfo) row.view, list, last);
    }

    @SuppressWarnings("deprecation")
    private static boolean isOutermost(AccessibilityNodeInfo n, AccessibilityNodeInfo list, boolean last) {
        AccessibilityNodeInfo.CollectionItemInfo at = n.getCollectionItemInfo();
        AccessibilityNodeInfo.CollectionInfo all = list.getCollectionInfo();
        if (at == null || all == null || isWebContentNode(list)) return false;
        int beyond = last ? all.getRowCount() - 1 - at.getRowIndex() : at.getRowIndex();
        int count = list.getChildCount();
        if (beyond < 0 || beyond > 8 || beyond >= count) return false;
        Rect r = new Rect();
        for (int i = 0; i <= beyond; i++) {
            AccessibilityNodeInfo c = Ask.child(list, last ? count - 1 - i : i);
            if (c == null) return false;
            if (i == beyond) return c.equals(n);
            c.getBoundsInParent(r);
            if (r.height() > 0) return false;
        }
        return false;
    }

    /** Whether that row of the list is on screen, all of it: a scroll that way which moves nothing is at the end then. */
    @SuppressWarnings("deprecation")
    private static boolean showsOutermost(AccessibilityNodeInfo list, String dir) {
        boolean last = dir.equals("down");
        if (list == null || !last && !dir.equals("up") || list.getCollectionInfo() == null) return false;
        int count = list.getChildCount();
        Rect b = new Rect();
        for (int i = 0; i < Math.min(count, 9); i++) {
            AccessibilityNodeInfo c = Ask.child(list, last ? count - 1 - i : i);
            if (c == null) return false;
            c.getBoundsInParent(b);
            if (b.height() <= 0) continue;
            int height = b.height();
            // Cut off at the edges of the list. A row higher than that can look the same after a scroll, and go on.
            c.getBoundsInScreen(b);
            return c.isVisibleToUser() && b.height() >= height && isOutermost(c, list, last);
        }
        return false;
    }

    private static final class Scan {
        AccessibilityNodeInfo match;
        String matched;
        int fingerprint = 17;
        /** The time ran out: see {@link Look#cut}. */
        boolean cut;
    }

    private static Scan scan(AccessibilityNodeInfo root, String needle, boolean exact) {
        return scan(root, needle, exact, true, true, null);
    }

    private static Scan scan(AccessibilityNodeInfo root, String needle, boolean exact, boolean hiddenToo) {
        return scan(root, needle, exact, hiddenToo, null);
    }

    /** @param but what does not count, though it calls itself visible; or null */
    private static Scan scan(AccessibilityNodeInfo root, String needle, boolean exact, boolean hiddenToo, AccessibilityNodeInfo but) {
        return scan(root, needle, exact, hiddenToo, false, but);
    }

    /**
     * One pass that both looks for text and fingerprints what is visible.
     * Editable nodes never match: a search box holding the query is not a result.
     * When exact is false, an exact match still wins over an earlier substring match.
     *
     * @param hiddenToo whether what a scrolling area of a web page hides matches as well
     * @param titleToo whether the title of a web page does, which no scroll brings into view
     */
    private static Scan scan(AccessibilityNodeInfo root, String needle, boolean exact, boolean hiddenToo, boolean titleToo, AccessibilityNodeInfo but) {
        final Scan s = new Scan();
        final String q = needle == null ? null : Selector.norm(needle.trim());
        final Rect r = new Rect();
        final boolean[] exactHit = {false};
        Look look = new Look(now() + CAPTURE_BUDGET_MS);
        look.walk(root, n -> {
            CharSequence t = n.getText();
            CharSequence d = n.getContentDescription();
            n.getBoundsInScreen(r);
            int h = s.fingerprint;
            h = 31 * h + (t == null ? 0 : t.toString().hashCode());
            h = 31 * h + (d == null ? 0 : d.toString().hashCode());
            h = 31 * h + r.left;
            h = 31 * h + r.top;
            h = 31 * h + r.right;
            h = 31 * h + r.bottom;
            s.fingerprint = h;
            if (q != null && !exactHit[0] && !n.isEditable() && (titleToo || !isPage(n)) && !n.equals(but)) {
                String[] td = shownText(n);
                int text = Selector.rate(Selector.norm(td[0]), q);
                int best = Math.max(text, Selector.rate(Selector.norm(td[1]), q));
                if ((best == Selector.EXACT || best == Selector.PARTIAL && !exact && s.match == null)
                        && (hiddenToo || Visibility.clip(n, r))) {
                    s.match = n;
                    s.matched = td[best == text ? 0 : 1];
                    exactHit[0] = best == Selector.EXACT;
                }
            }
            return true;
        });
        s.cut = look.cut;
        // No node says it: it can be all labels of a row in one, as a tree shows them.
        if (s.match != null || s.cut || !Selector.joinsLabels(q)) return s;
        look = new Look(now() + CAPTURE_BUDGET_MS);
        List<ScreenTree.N> rows = look.foldedRows(root);
        s.cut = look.cut;
        for (ScreenTree.N n : rows) {
            String label = ScreenTree.label(n);
            int rated = Selector.rate(Selector.norm(label), q);
            if (rated == Selector.EXACT || rated == Selector.PARTIAL && !exact && s.match == null) {
                n.node.getBoundsInScreen(r);
                if (n.node.equals(but) || !hiddenToo && !Visibility.clip(n.node, r)) continue;
                s.match = n.node;
                s.matched = label;
                if (rated == Selector.EXACT) break;
            }
        }
        return s;
    }

    private static final int AHEAD_NODES = 30_000;
    /** A long article has some ten thousand nodes. */
    private static final long AHEAD_MS = 4000;

    /**
     * Where a search down or up a web page would end, when that is more than one screen away: the browser tells of the whole
     * page at once, and goes to any place in it in one step. Null where scrolling is as good, or where it cannot be told in time.
     *
     * @param limit the uptime until when it may look
     * @return what to bring into view: the start of what says text, not the middle of a section that is named so
     */
    private AccessibilityNodeInfo farAhead(AccessibilityNodeInfo page, String text, boolean exact, boolean down, long limit) {
        String q = Selector.norm(text.trim());
        Rect view = new Rect();
        page.getBoundsInScreen(view);
        long until = Math.min(now() + AHEAD_MS, limit);
        ArrayDeque<AccessibilityNodeInfo> left = new ArrayDeque<>(), passed = new ArrayDeque<>();
        left.push(page);
        NodeBlocks nodes = new NodeBlocks(page);
        AccessibilityNodeInfo found = null;
        // Beside a long column stands what comes after it in the tree: the place tells which is the next.
        int best = 0;
        // How long it may look behind the view for boxes that something runs out of.
        long behind = AHEAD_MS / 8;
        for (int reads = 0; !left.isEmpty(); reads++) {
            if (reads == AHEAD_NODES || now() >= until) {
                if (found == null || !down) return null;
                break;
            }
            AccessibilityNodeInfo n = left.pop();
            int top = n.getExtras().getInt(WebScroll.TOP, Integer.MIN_VALUE);
            if (!n.equals(page) && !n.isVisibleToUser() && !n.isEditable() && isKeptFrom(n, view, down) && (found == null || (down ? top < best : top >= best))) {
                String[] td = shownText(n);
                int rated = Math.max(Selector.rate(Selector.norm(td[0]), q), Selector.rate(Selector.norm(td[1]), q));
                if (rated == Selector.EXACT || rated == Selector.PARTIAL && !exact) {
                    found = n;
                    best = top;
                }
            }
            if (!(down && found != null && top >= best)) {
                int last = n.getChildCount() - 1;
                for (int i = last; i >= 0; i--) {
                    AccessibilityNodeInfo k = nodes.child(n, i);
                    if (k == null || isProtectedNode(k)) continue;
                    // What does not fit into a box of a set height goes on below it, which is most often the last one.
                    (isKeptFrom(k, view, !down) && !(down && i == last) ? passed : left).push(k);
                }
            }
            if (!left.isEmpty() || passed.isEmpty()) continue;
            if (found == null) {
                // What starts below the view does not end above it.
                if (!down) return null;
                // They are the outer ones, most often. What goes on ahead of the view still has all the time.
                for (long at = now(); left.isEmpty() && !passed.isEmpty() && behind > 0; behind -= now() - at, at = now()) {
                    AccessibilityNodeInfo in = passed.pollLast();
                    // From the start: when the time ends, what is left out is the far end, and no nearer match.
                    for (int i = 0; i < in.getChildCount() && now() - at < behind; i++) {
                        AccessibilityNodeInfo k = nodes.child(in, i);
                        if (k == null || isProtectedNode(k)) continue;
                        if (isKeptFrom(k, view, false)) passed.push(k);
                        else left.addLast(k);
                    }
                }
                continue;
            }
            if (down) {
                // What floats in a section goes on below its end, and may be the next one all the same.
                until = Math.min(until, now() + AHEAD_MS / 8);
                for (AccessibilityNodeInfo in : passed) {
                    for (int i = 0; i < in.getChildCount() && now() < until; i++) {
                        AccessibilityNodeInfo k = nodes.child(in, i);
                        if (k != null && !isProtectedNode(k) && k.getExtras().getInt(WebScroll.BOTTOM) > view.top) left.push(k);
                    }
                }
            }
            passed.clear();
        }
        if (found == null) return null;
        Bundle at = found.getExtras();
        int away = down ? at.getInt(WebScroll.TOP) - view.bottom : view.top - at.getInt(WebScroll.BOTTOM);
        if (away < view.height()) return null;
        for (AccessibilityNodeInfo in = Ask.parent(found); in != null && !in.equals(page); in = Ask.parent(in)) {
            // A closed section has no height, and what is in it keeps its own.
            if (in.isScrollable() && !ScreenTree.isSideways(in) || fullHeightOf(in) <= 0) return null;
        }
        if (fullHeightOf(found) * 2 <= view.height()) return found;
        left.clear();
        left.push(found);
        for (until += AHEAD_MS / 8; !left.isEmpty() && now() < until; ) {
            AccessibilityNodeInfo n = left.pop();
            String[] td = shownText(n);
            if (!(td[0].isEmpty() && td[1].isEmpty()) && fullHeightOf(n) * 2 <= view.height() && isKeptFrom(n, view, down)) return n;
            for (int i = n.getChildCount() - 1; i >= 0; i--) {
                AccessibilityNodeInfo k = nodes.child(n, i);
                if (k != null && !isProtectedNode(k)) left.push(k);
            }
        }
        return null;
    }

    /** Whether a part of a web page is out of view only because the page stands elsewhere: it has a place, below the view or above it. */
    private static boolean isKeptFrom(AccessibilityNodeInfo n, Rect view, boolean down) {
        Bundle at = n.getExtras();
        if (!at.containsKey(WebScroll.TOP) || at.getInt(WebScroll.RIGHT) <= view.left || at.getInt(WebScroll.LEFT, view.right) >= view.right) return false;
        return fullHeightOf(n) > 0 && (down ? at.getInt(WebScroll.TOP) >= view.bottom : at.getInt(WebScroll.BOTTOM) <= view.top);
    }

    /** How high the browser says that n is, also beyond the edges of the view. */
    private static int fullHeightOf(AccessibilityNodeInfo n) {
        Bundle at = n.getExtras();
        if (at.containsKey(WebScroll.TOP) && at.containsKey(WebScroll.BOTTOM)) return at.getInt(WebScroll.BOTTOM) - at.getInt(WebScroll.TOP);
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return b.height();
    }

    private static final class Step {
        /** False when the list had already run out in this direction and nothing was sent. */
        boolean delivered;
        /** Whether content moved; null when only a tree comparison can tell. */
        Boolean moved;
        String method;
        /** The window that was scrolled, or -1. */
        int window = -1;
        /** The list and its first row before a page up by row, or -1; see {@link #settleStep}. */
        AccessibilityNodeInfo list;
        int from = -1;
        /** Went by {@link WebScroll}, which the next step of the call then does as well. */
        boolean shown;
        /** What was on screen before it, to tell whether it went too far; or null. */
        LastSeen seen;
        /** How it joins what was on screen before, see {@link LastSeen}; known once it has settled. */
        int joint = ListMerge.UNKNOWN;
        /** A web page that was seen to move, though in a long text the screen may look the same. */
        boolean went;
    }

    /**
     * Whether the container, read anew, still offers to scroll this way, so
     * that a scroll that moved nothing is not its end. On a web page
     * something has to be left beyond the edge.
     *
     * @param shown the last step went by {@link WebScroll}
     */
    private static boolean offersMore(AccessibilityNodeInfo node, String dir, boolean shown) {
        if (node == null) return false;
        // Taken off the screen meanwhile: nobody knows whether it had ended.
        if (!Ask.refresh(node)) return true;
        return isWebContentNode(node) ? WebScroll.beyond(node, dir).goesOn(shown) : scrollActionFor(node, dir) != 0;
    }

    /** How long a list may take to load more once its end is on screen. */
    private static final long MORE_ROWS_MS = 1500;

    /**
     * The patient look before the end of a list is claimed: many load their next rows only when their end comes on
     * screen. Where nothing has happened for twice that time, it was on screen long enough before.
     *
     * @param end when the call has to be done
     * @return whether it goes on now; null when there is no time to wait for it
     */
    private Boolean loadsMore(AccessibilityNodeInfo node, String dir, boolean shown, long end, Watch watch) {
        if (!mayLoadMore(node, dir)) return false;
        long until = restsAt(MORE_ROWS_MS, watch);
        if (until > end) return null;
        while (now() < until) {
            sleep(100);
            refreshCache();
            if (offersMore(node, dir, shown)) return true;
        }
        return false;
    }

    /** When it was waited for more rows long enough: in ms, or earlier where the window rests for twice as long already. */
    private long restsAt(long ms, Watch watch) {
        long last = lastEvent(false, watch);
        return last <= 0 ? now() + ms : Math.min(now() + ms, Math.max(now(), last + 2 * ms));
    }

    /** Not when an app says that its last row this way is on screen, or that it scrolls no rows. */
    private static boolean mayLoadMore(AccessibilityNodeInfo node, String dir) {
        if (node == null || isWebContentNode(node)) return node != null;
        AccessibilityNodeInfo.CollectionInfo all = node.getCollectionInfo();
        if (all == null) return false;
        boolean across = dir.equals("left") || dir.equals("right");
        int last = dir.equals("up") || dir.equals("left") ? 0 : (across ? all.getColumnCount() : all.getRowCount()) - 1;
        for (int i = 0; last >= 0 && i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = Ask.child(node, i);
            AccessibilityNodeInfo.CollectionItemInfo at = c == null ? null : c.getCollectionItemInfo();
            if (at != null && (across ? at.getColumnIndex() : at.getRowIndex()) == last) return false;
        }
        return true;
    }

    /** Whether the web page in root goes on past its edge though nothing in it scrolls: many lock it under a dialog. */
    private static boolean isLocked(AccessibilityNodeInfo root, String dir) {
        AccessibilityNodeInfo page = webPage(root);
        return page != null && WebScroll.beyond(page, dir).holdsMore();
    }

    private static AccessibilityNodeInfo webPage(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo[] page = new AccessibilityNodeInfo[1];
        walk(root, n -> {
            if (TouchPoint.ofChrome(n)) page[0] = n;
            return page[0] == null;
        });
        return page[0];
    }

    /**
     * Waits for a scroll to settle. A page up by row counts rows, and rows
     * above may be higher than those on screen: when the row that was first is
     * out of sight, the list goes back until the rows join again. So does a
     * web page that went further than its view is high, see {@link LastSeen}.
     *
     * @param end when to have stopped trying that again
     * @return false when the list did not go back: rows were passed that no screen has shown
     */
    private boolean settleStep(Step step, long at, SettleMode mode, boolean loop, long end, Watch watch) {
        settleScrollStep(step.window, at, mode, loop, watch);
        if (mode == SettleMode.NONE && !loop) return true;
        if (step.from < 1) {
            if (Boolean.TRUE.equals(step.moved) && step.seen != null && step.seen.awaitMove(Math.min(end, at + WebScroll.MOVE_MS))) {
                settleScrollStep(step.window, now(), mode, loop, watch);
            }
            return joinStep(step, mode, loop, end, watch);
        }
        boolean back = backToRow(step, mode, loop, end, watch);
        step.joint = back ? step.seen.look() : ListMerge.PASSED;
        return back;
    }

    private boolean backToRow(Step step, SettleMode mode, boolean loop, long end, Watch watch) {
        boolean went = false;
        for (int tries = 0; ; tries++) {
            if (!Ask.refresh(step.list)) return true;
            int[] rows = ListScroll.rows(step.list);
            if (rows == null || rows[1] >= (went ? step.from - 1 : step.from)) return true;
            if (tries == 3 || tries > 0 && now() + ACTION_TURN_WAIT_MS > end || stepStop() != null) return false;
            if (tries > 0 && !went) sleep(SCROLL_SETTLE_QUIET_MS);
            try {
                long[] sentAt = new long[1];
                went = act(step.list, android.R.id.accessibilityActionScrollToPosition, ListScroll.to(step.from - 1), sentAt);
                if (went) settleScrollStep(step.window, sentAt[0], mode, loop, watch);
            } catch (BridgeException e) {
                // The scroll itself went out; whatever stops inputs for good stops the caller's next one.
                went = false;
                Log.i(TAG, "scroll not brought back: " + e.code);
            }
        }
    }

    /** Whether step passed nothing unseen. A page that did is asked to show what was seen last, and so half a screen more. */
    private boolean joinStep(Step step, SettleMode mode, boolean loop, long end, Watch watch) {
        if (step.seen == null) return true;
        for (int tries = 0; ; tries++) {
            step.seen.await();
            step.joint = step.seen.look();
            if (step.joint != ListMerge.PASSED) return true;
            AccessibilityNodeInfo back = step.seen.wayBack();
            if (back == null || tries == 3 || tries > 0 && now() + ACTION_TURN_WAIT_MS > end || stepStop() != null) return false;
            try {
                long[] sentAt = new long[1];
                if (!act(back, android.R.id.accessibilityActionShowOnScreen, null, sentAt)) continue;
                WebScroll.moves(step.window);
                settleScrollStep(step.window, sentAt[0], mode, loop, watch);
            } catch (BridgeException e) {
                // As above: the scroll itself went out.
                Log.i(TAG, "page not brought back: " + e.code);
            }
        }
    }

    /**
     * @param again the last scroll moved nothing: go the other way there is, see {@link ListScroll} and {@link WebScroll}
     * @param shown the last one went by {@link WebScroll}: keep to that as long as it takes no more than a screen
     */
    private Step scrollStep(AccessibilityNodeInfo node, String dir, boolean waitForCursor, boolean again, boolean shown)
            throws BridgeException {
        return scrollStep(node, dir, waitForCursor, again, shown, false);
    }

    /** @param little a web page moves by less than half of what is in view */
    private Step scrollStep(AccessibilityNodeInfo node, String dir, boolean waitForCursor, boolean again, boolean shown, boolean little)
            throws BridgeException {
        return scrollStep(node, dir, waitForCursor, again, shown, little, null);
    }

    /** @param seen what the list showed when it was last read, if that was looked at then; or null */
    private Step scrollStep(AccessibilityNodeInfo node, String dir, boolean waitForCursor, boolean again, boolean shown, boolean little,
            LastSeen seen) throws BridgeException {
        Step step = new Step();
        if (node != null) {
            step.window = node.getWindowId();
            int action = scrollActionFor(node, dir);
            // An older read of the node may be from before the last scroll.
            if (action == 0 && hasAnyScrollAction(node) && Ask.refresh(node)) action = scrollActionFor(node, dir);
            boolean tooFar = action != 0 && isWebContentNode(node) && WebScroll.goesTooFarBack(node, dir);
            WebScroll page = (again || shown || tooFar || action == 0 && hasAnyScrollAction(node)) && isWebContentNode(node)
                    ? WebScroll.beyond(node, dir) : null;
            AccessibilityNodeInfo next = page == null || shown && !again && !tooFar && action != 0 && !page.isNear() ? null : page.next;
            if (action != 0 || next != null) {
                aimCursorAt(node, false, waitForCursor);
                long[] sentAt = new long[1];
                int[] rows = "up".equals(dir) && !again ? ListScroll.rows(node) : null;
                int row = ListScroll.pageUp(rows);
                WebScroll.Pace pace = next == null && !little ? WebScroll.Pace.of(node, dir, getResources().getDisplayMetrics().density) : null;
                if (pace != null) action = pace.first(action);
                step.seen = seen != null ? seen : LastSeen.of(node, dir);
                boolean ok = row >= 0 && act(node, android.R.id.accessibilityActionScrollToPosition,
                        ListScroll.to(row), sentAt);
                if (ok) {
                    step.list = node;
                    step.from = rows[0];
                }
                if (next != null) {
                    ok = step.shown = act(next, android.R.id.accessibilityActionShowOnScreen, null, sentAt);
                    if (ok) WebScroll.moves(step.window);
                }
                // Refused at once. A late refusal may have scrolled: that is told below, not followed by another scroll.
                if (!ok && action != 0 && (sentAt[0] == 0 || now() - sentAt[0] <= SLOW_ACTION_MS)) {
                    ok = act(node, action, null, sentAt);
                }
                long took = now() - sentAt[0];
                if (ok && pace != null) step.went = goOn(node, action, pace, step.seen);
                if (ok) cursorNudgeNode(node, dir);
                if (!ok && took > SLOW_ACTION_MS) {
                    throw BridgeException.unknown("action_timeout",
                            "The app took " + took + "ms to refuse the scroll; it may still have moved.")
                            .withScreen();
                }
                step.delivered = true;
                step.moved = ok;
                step.method = "accessibility_scroll";
                return step;
            }
            if (hasAnyScrollAction(node)) {
                // The view drops the action for a direction it cannot scroll any further.
                step.delivered = false;
                step.moved = false;
                step.method = "accessibility_scroll";
                return step;
            }
        }

        // Gesture fallback, kept inside the scrolling area and off the keyboard:
        // a swipe across Gboard would glide-type.
        Aim aim = new Aim(true, false);
        List<AccessibilityWindowInfo> ws = windowsSafe();
        int[] size = screenSize();
        Rect area = new Rect();
        int windowId = -1;
        AccessibilityNodeInfo root = node;
        if (node != null) {
            node.getBoundsInScreen(area);
            windowId = node.getWindowId();
        } else {
            root = getActiveRoot();
            if (root != null) {
                root.getBoundsInScreen(area);
                windowId = root.getWindowId();
            } else {
                area.set(0, 0, size[0], size[1]);
            }
        }
        if (!area.intersect(0, 0, size[0], size[1])) area.setEmpty();
        Rect free = new Rect(area);
        PinchArea.cutKeyboard(free, imeBounds(ws), null);
        boolean cut = !free.equals(area), upright = "up".equals(dir) || "down".equals(dir);
        area = free;
        // A wheel to choose a number from is narrow, a row of chips low.
        if (area.width() < (node != null && upright ? 60 : 200) || area.height() < (node != null && !upright ? 60 : 240)) {
            throw BridgeException.notSent("no_scroll_area", cut ? "There is no room to swipe outside the keyboard."
                    : "This area is too small to swipe in.").withScreen();
        }
        int x1 = area.centerX(), x2 = area.centerX(), y1 = area.centerY(), y2 = area.centerY();
        int near = 28, far = 72;
        switch (dir) {
            case "up":
                y1 = area.top + area.height() * near / 100;
                y2 = area.top + area.height() * far / 100;
                break;
            case "left":
                x1 = area.left + area.width() * 20 / 100;
                x2 = area.left + area.width() * 80 / 100;
                break;
            case "right":
                x1 = area.left + area.width() * 80 / 100;
                x2 = area.left + area.width() * 20 / 100;
                break;
            default:
                y1 = area.top + area.height() * far / 100;
                y2 = area.top + area.height() * near / 100;
        }
        if (x1 == x2 && root != null && !root.isScrollable()) x1 = x2 = besideField(root, x1, y1, y2, area);
        aimCursor(x1, y1, waitForCursor);
        aim.at(x1, y1, windowId).at(x2, y2, windowId);
        cursorDrag(x1, y1, x2, y2, 350);
        requireCompleted(swipe(x1, y1, x2, y2, 350, aim));
        step.delivered = true;
        step.moved = null;
        step.method = "gesture_swipe";
        return step;
    }

    /**
     * Where a swipe from x, y1 to y2 does not begin on a text field of an app, which would put the cursor there and may
     * open the keyboard: just beside the field, in the closest layout around it that has room there, and on nothing that
     * would take it for a click. x itself when there is no field or no such place, or when the swipe may move something
     * that it would miss there: a field with more text than it shows scrolls without saying so, some layouts do, too.
     */
    private int besideField(AccessibilityNodeInfo root, int x, int y1, int y2, Rect area) {
        AccessibilityNodeInfo[] touched = new AccessibilityNodeInfo[1];
        List<Rect> controls = new ArrayList<>();
        Look look = new Look(now() + CAPTURE_BUDGET_MS);
        look.walk(root, n -> {
            if (!n.isEditable() && !n.isClickable() && !n.isLongClickable() && n.getRangeInfo() == null) return true;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.contains(x, y1)) touched[0] = n;
            controls.add(r);
            return true;
        });
        AccessibilityNodeInfo field = touched[0];
        if (look.cut || look.many || field == null || !field.isEditable() || isWebContentNode(field) || !showsAllText(field)) return x;
        Rect f = new Rect(), in = new Rect();
        field.getBoundsInScreen(f);
        int gap = Math.round(8 * getResources().getDisplayMetrics().density), inside = heightOf(field);
        AccessibilityNodeInfo around = Ask.parent(field);
        for (int up = 0; up < 48 && around != null; up++, around = Ask.parent(around)) {
            around.getBoundsInScreen(in);
            if (!in.intersect(area)) return x;
            int left = f.left - in.left, right = in.right - f.right;
            for (int at : new int[] {left < gap ? x : f.left - Math.min(gap, left / 2), right < gap ? x : f.right + Math.min(gap, right / 2)}) {
                if (at != x && controls.stream().noneMatch(r -> r.contains(at, y1)) && isOpen(at, y1, y2, root.getWindowId())) return at;
            }
            // It holds more than it has room for.
            if (heightOf(around) < inside) return x;
            inside = heightOf(around);
        }
        return x;
    }

    /** The height of a view, whatever part of it is in sight. */
    @SuppressWarnings("deprecation")
    private static int heightOf(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInParent(r);
        return r.height();
    }

    private boolean isOpen(int x, int y1, int y2, int windowId) {
        try {
            rejectIfCovered(x, y1, windowId, false);
            rejectIfCovered(x, y2, windowId, false);
            return true;
        } catch (BridgeException e) {
            return false;
        }
    }

    /** Whether all the text of a field is on screen, so that nothing in it can scroll. False when the field does not say. */
    private static boolean showsAllText(AccessibilityNodeInfo field) {
        String text = realText(field);
        if (text.isEmpty()) return true;
        RectF first = characterAt(field, 0), last = first == null ? null : characterAt(field, text.length() - 1);
        if (last == null) return false;
        Rect f = new Rect();
        field.getBoundsInScreen(f);
        // An empty last line has no character of its own.
        return first.top >= f.top && last.bottom + (text.endsWith("\n") ? last.height() : 0) <= f.bottom;
    }

    /** Where a character of a field is on screen; null when it is out of sight or nobody knows. */
    private static RectF characterAt(AccessibilityNodeInfo field, int index) {
        String key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY;
        Bundle which = new Bundle();
        which.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, index);
        which.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1);
        // Android may answer with what it has just read ahead for another question, and that says nothing about it.
        for (int tries = 0; tries < 3 && Ask.refresh(field, key, which); tries++) {
            Parcelable[] at = field.getExtras().getParcelableArray(key);
            if (at != null) return at.length == 0 ? null : (RectF) at[0];
        }
        return null;
    }

    /** Repeats the scroll of a web page that went a part of the way only, see {@link WebScroll.Pace}; whether it moved. */
    private boolean goOn(AccessibilityNodeInfo page, int action, WebScroll.Pace pace, LastSeen seen) {
        try {
            for (int again = pace.next(action, seen); again != 0; again = pace.next(action, seen)) {
                if (stepStop() != null) break;
                if (act(page, again)) continue;
                AccessibilityNodeInfo rest = pace.rest();
                if (rest != null && act(rest, android.R.id.accessibilityActionShowOnScreen)) WebScroll.moves(page.getWindowId());
                break;
            }
        } catch (BridgeException e) {
            // The first one went out; whatever stops inputs for good stops the caller's next one.
            Log.i(TAG, "page not scrolled on: " + e.code);
        } catch (Ask.AppSlow e) {
            // The same: the scroll is the answer, and the next question to the app ends the call.
            Log.i(TAG, "page not scrolled on: app slow");
        }
        return pace.went();
    }

    /** What to do with a node that does not say that it scrolls: a page can have boxes that do, and only a finger moves them. */
    private String swipeHint(AccessibilityNodeInfo node, String dir) {
        String hint = "Without node_id the largest list of the screen is scrolled.";
        Rect b = visibleBounds(node), keys = imeBounds(windowsSafe());
        if (b == null) return hint;
        if (keys != null && Rect.intersects(keys, b)) b.bottom = Math.max(b.top, keys.top);
        boolean across = dir.equals("left") || dir.equals("right"), onward = dir.equals("down") || dir.equals("right");
        int from = across ? b.left + b.width() * 4 / 5 : b.top + b.height() * 4 / 5;
        int to = across ? b.left + b.width() / 5 : b.top + b.height() / 5;
        if (from - to < MIN_SWIPE_PX) return hint;
        if (!onward) {
            int start = to;
            to = from;
            from = start;
        }
        return hint + " If this part moves under a finger all the same, swipe in it: phone_scroll {"
                + (across ? "\"x1\":" + from + ",\"y1\":" + b.centerY() + ",\"x2\":" + to + ",\"y2\":" + b.centerY()
                : "\"x1\":" + b.centerX() + ",\"y1\":" + from + ",\"x2\":" + b.centerX() + ",\"y2\":" + to) + "}.";
    }

    /** A shorter swipe is hardly one. */
    private static final int MIN_SWIPE_PX = 60;

    public JSONObject scroll(JSONObject p, long deadline) throws Exception {
        validateOptions(p, SCROLL_KEYS, true, "phone_scroll", null);
        boolean hasSwipe = hasValue(p, "x1") || hasValue(p, "y1") || hasValue(p, "x2") || hasValue(p, "y2");
        if (hasSwipe) {
            if (hasValue(p, "direction") || hasValue(p, "node_id") || hasValue(p, "until_text")
                    || hasValue(p, "exact") || hasValue(p, "max_scrolls")) {
                throw BridgeException.notSent("invalid_args",
                        "Do not combine coordinate swipe (x1, y1, x2, y2) with direction, node_id, until_text, exact or max_scrolls.");
            }
            return coordinateSwipe(p);
        }
        SettleMode settleMode = parseSettle(p, true);
        if (hasValue(p, "coord_space") || hasValue(p, "screenshot_id") || hasValue(p, "duration_ms")) {
            throw BridgeException.notSent("invalid_args", "Coordinate swipes need x1, y1, x2 and y2.");
        }

        String dir = p.optString("direction", "down");
        if (!dir.equals("down") && !dir.equals("up") && !dir.equals("left") && !dir.equals("right")) {
            throw BridgeException.notSent("invalid_args", "direction must be down, up, left or right.");
        }
        String untilText = optQuery(p, "until_text", true);
        boolean exact = p.optBoolean("exact", false);
        int maxScrolls = boundedInt(p, "max_scrolls", untilText != null ? 8 : 1, 1, READ_LIST_MAX_SCROLLS, true);
        if (untilText == null && p.has("exact")) {
            throw BridgeException.notSent("invalid_args", "exact requires until_text.");
        }
        Integer nodeId = strictInt(p, "node_id", true);
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        guardInput(false);

        AccessibilityNodeInfo root = targetWin != null ? windowRoot(targetWin) : getActiveRoot();
        AccessibilityNodeInfo node;
        // The list that until_text stays in; null with node_id, or while there is none.
        AccessibilityNodeInfo list = null;
        AccessibilityNodeInfo[] passed = new AccessibilityNodeInfo[1];
        if (nodeId != null) {
            node = inNamed(targetWin, resolveNode(nodeId), true);
            if (!node.isScrollable()) {
                throw BridgeException.notSent("not_scrollable", "node_id " + nodeId + " is not scrollable.")
                        .put("hint", swipeHint(node, dir)).withScreen();
            }
        } else {
            node = list = moverOf(pickScrollable(root, dir, passed, new Look(now() + patience())), dir);
        }

        Snapshot before = snapshotFor(targetWin);
        JSONObject out = new JSONObject();
        long loopEnd = Math.min(now() + SCROLL_LOOP_BUDGET_MS, deadline - TREE_RESERVE_MS);
        // Of a node in another window than the one in front nothing is said by which is in front: the scroll itself can change it.
        int window = root == null || nodeId != null && node.getWindowId() != root.getWindowId() ? -1 : root.getWindowId();
        long at = now();
        int scrolls = 0;
        boolean reachedEnd = false;
        boolean budgetExhausted = false;
        String method = null;
        String stoppedBy = null;
        String stoppedMsg = null;

        Scan seen = scan(root, untilText, exact, false);
        // Of some screen only a part was searched.
        boolean partly = seen.cut;
        boolean found = untilText != null && seen.match != null;
        int rounds = maxScrolls;
        // Such a page may take the swipe and stay, and one that fits the screen has no more: the short answer waits for that
        // and says it, too. So it does for what
        // offers no scroll to services, as the frame around a list that is at its end: nothing else tells who goes on.
        // And for a list that shows its last row and offers to go on all the same, as the one of the settings does.
        boolean held = untilText == null && !p.optBoolean("return_tree", true)
                && (node == null ? settleMode == SettleMode.NORMAL && webPage(root) != null || isLocked(root, dir)
                : settleMode == SettleMode.NORMAL && !hasAnyScrollAction(node)
                || settleMode != SettleMode.NONE && showsOutermost(node, dir));
        boolean settledAfterScroll = false;
        // The last scroll moved nothing although the container offers more that way.
        boolean stuck = false;
        boolean shown = false;
        boolean skipped = false;
        // Nothing is left that way, as far as the last step could tell; and whether that was waited for.
        boolean ended = false;
        boolean looked = false;
        // Who wants no waiting gets none for one scroll either.
        boolean quick = settleMode != SettleMode.NORMAL && untilText == null && maxScrolls == 1;

        AccessibilityNodeInfo far = untilText == null || found || partly || maxScrolls == 1 || node == null || !WebScroll.isPage(node)
                || !dir.equals("down") && !dir.equals("up") ? null : farAhead(node, untilText, exact, dir.equals("down"), loopEnd - AHEAD_MS);
        // Closed on the page, and called visible since that was scrolled to it.
        AccessibilityNodeInfo closed = null;
        if (far != null) {
            boolean went = false;
            try {
                went = bringIntoView(far);
            } catch (BridgeException e) {
                if (BridgeException.UNKNOWN.equals(e.outcome)) throw e.put("scrolls", scrolls);
            }
            if (went) {
                scrolls++;
                at = now();
                method = "accessibility_scroll";
                sentSoFar(out.put("found", false).put("scrolls", scrolls).put("method", method));
                settledAfterScroll = true;
                try {
                    root = currentRoot(p, true);
                    seen = scan(root, untilText, exact, false);
                    if (seen.match != null && inClosedSection(seen.match)) seen = scan(root, untilText, exact, false, closed = seen.match);
                    partly |= seen.cut;
                    found = seen.match != null;
                } catch (BridgeException e) {
                    stoppedBy = e.code;
                }
            }
        }

        while (stoppedBy == null && (ended || !found && scrolls < rounds)) {
            if (ended) {
                Boolean more = looked || quick ? Boolean.FALSE : loadsMore(node, dir, shown, loopEnd, before.watch);
                looked = true;
                ended = false;
                if (Boolean.TRUE.equals(more)) continue;
                if (more == null) budgetExhausted = true;
                else reachedEnd = true;
                break;
            }
            // One more round costs a glide, the swipe and the settle after it.
            if (scrolls > 0 && now() + 1500 > loopEnd) {
                budgetExhausted = true;
                break;
            }
            if (scrolls > 0 || looked) {
                // The screen may have changed under the earlier swipes, or while more rows were waited for.
                String stop = stepStop();
                if (stop != null) {
                    stoppedBy = stop;
                    break;
                }
                if (nodeId == null) {
                    node = moverOf(list == null ? pickScrollable(root, dir) : sameList(list, root, dir, true), dir);
                    if (node == null && list != null) {
                        stoppedBy = "list_gone";
                        break;
                    }
                    if (list == null || isInside(node, list)) list = node;
                } else if (node == null || !Ask.refresh(node) || !node.isVisibleToUser()
                        || root == null || root.getWindowId() != node.getWindowId()) {
                    stoppedBy = "stale_node";
                    break;
                } else if (!node.isScrollable() && !hasAnyScrollAction(node)) {
                    stoppedBy = "not_scrollable";
                    break;
                }
            }
            // Anew for each round: what is beside it can have changed.
            before.watch = watch(targetWin != null && root != null ? root.getWindowId() : nodeId != null ? node.getWindowId() : -1);
            Step step;
            try {
                // Without a list to swipe on, stay inside the window that was asked for.
                step = scrollStep(node != null || targetWin == null ? node : root, dir,
                        scrolls == 0 && waitCursor(settleMode), stuck, shown);
                shown = step.shown;
            } catch (BridgeException e) {
                // A step whose delivery is unknown makes the whole call unknown,
                // however many scrolls went out before it.
                if (failsWholeLoop(scrolls, e)) throw e.put("scrolls", scrolls);
                // Earlier scrolls already moved the screen; report where it stopped.
                stoppedBy = e.code;
                stoppedMsg = e.getMessage();
                break;
            }
            method = step.method;
            if (!step.delivered) {
                ended = true;
                continue;
            }
            scrolls++;
            at = now();
            if (untilText != null) out.put("found", false);
            sentSoFar(out.put("scrolls", scrolls).put("method", method));
            settledAfterScroll = false;
            boolean again = stuck;
            stuck = false;
            boolean last = untilText == null && scrolls >= rounds;
            if (last && !held && !p.optBoolean("return_tree", true)) {
                if (Boolean.FALSE.equals(step.moved)) {
                    stuck = offersMore(node, dir, shown);
                    Boolean more = stuck || looked || quick ? Boolean.valueOf(stuck) : loadsMore(node, dir, shown, loopEnd, before.watch);
                    budgetExhausted = more == null;
                    reachedEnd = Boolean.FALSE.equals(more);
                }
                if ((hasExplicitSettle(p) || step.from > 0 || step.shown) && settleMode != SettleMode.NONE) {
                    skipped = !settleStep(step, at, settleMode, false, loopEnd, before.watch);
                    settledAfterScroll = true;
                }
                break;
            }
            if (!settleStep(step, at, settleMode, !last, loopEnd, before.watch)) skipped = true;
            settledAfterScroll = true;
            try {
                root = currentRoot(p, true);
            } catch (BridgeException e) {
                // The scroll went out and closed its window.
                stoppedBy = e.code;
                break;
            }
            Scan after = scan(root, untilText, exact, false, closed);
            partly |= after.cut;
            if (untilText != null && after.match != null) {
                seen = after;
                found = true;
                break;
            }
            boolean refused = Boolean.FALSE.equals(step.moved);
            if (refused && node != null && !Ask.refresh(node)) {
                // The app took the list away: neither its end nor a reason to swipe over what is there now.
                stoppedBy = "list_gone";
                break;
            }
            if (refused && !offersMore(node, dir, shown)) {
                ended = true;
                continue;
            }
            if (refused || after.fingerprint == seen.fingerprint && !step.went) {
                if (settleMode == SettleMode.NONE && last && !refused) break;
                // A slow app draws the first frame of the scroll only now: look once more.
                settleLayout(now(), SCROLL_SETTLE_QUIET_MS, SCROLL_SETTLE_CHURN_MS, SCROLL_SETTLE_MAX_MS, true, before.watch);
                if (step.from < 1 && !joinStep(step, settleMode, true, loopEnd, before.watch)) skipped = true;
                try {
                    root = currentRoot(p, true);
                } catch (BridgeException e) {
                    stoppedBy = e.code;
                    break;
                }
                after = scan(root, untilText, exact, false, closed);
                partly |= after.cut;
                if (untilText != null && after.match != null) {
                    seen = after;
                    found = true;
                    break;
                }
                if (after.fingerprint == seen.fingerprint) {
                    if (!(node == null ? isLocked(root, dir) : offersMore(node, dir, shown) && !showsOutermost(node, dir))) {
                        ended = true;
                        continue;
                    }
                    // Not the end. Once more, then say that nothing moves.
                    stuck = true;
                    if (again) break;
                    if (untilText == null && maxScrolls == 1) rounds++;
                    continue;
                }
            }
            seen = after;
            looked = false;
        }
        if (stuck && stoppedBy == null && node != null && WebScroll.standsAtEnd(node, dir, shown)) {
            // What seems to be left there is kept off the page. That the time was up before a second try changes nothing in it.
            stuck = budgetExhausted = false;
            reachedEnd = true;
        }
        if (reachedEnd && scrolls > 0 && isElsewhere(p, window)) {
            // Behind another app a list takes no scroll either.
            reachedEnd = false;
            stoppedBy = "list_gone";
        }
        if (untilText != null && !found && reachedEnd) {
            // It lies in another list, or the other way: it is there, and no further scroll brings it into view.
            seen = scan(root, untilText, exact, true, closed);
            found = seen.match != null;
        }

        // Then it has an end that nobody can tell.
        boolean blank = untilText != null && !found && !partly && root != null && showsEmptyPage(root);
        boolean atEnd = reachedEnd;
        if (blank) reachedEnd = false;
        // The list that was scrolled can have it the other way. Only said: whoever asked knows whether that is the one.
        String otherWay = untilText == null || found || partly || !reachedEnd || node == null || !Ask.refresh(node) ? null
                : notSeen(node, new Selector(untilText, null, null, null, null, null, null, null), exact, false, PAST_EDGE_MS);

        // It is there, but may lie under a bar of its page or show a few lines of itself at the edge.
        boolean covered = false;
        // Something fixed on the page comes no nearer, whatever moves under it: then the page goes back the steps it stayed for.
        String back = null;
        int stayed = 0;
        for (int tries = 0; found && node != null && ("up".equals(dir) || "down".equals(dir)); tries++) {
            String way = back != null ? back : Ask.refresh(seen.match) ? PageBars.hides(seen.match, node) : null;
            if (back == null) covered = way != null;
            if (way == null || back == null && tries == 2 || now() + 1500 > loopEnd || stepStop() != null) break;
            boolean cutOnly = back == null && !PageBars.hasBar(node, way);
            int[] was = PageBars.place(seen.match);
            try {
                Step step = scrollStep(node, way, false, false, false, true);
                if (step.delivered) {
                    scrolls++;
                    at = now();
                    method = step.method;
                    settleStep(step, at, settleMode, true, loopEnd, before.watch);
                    settledAfterScroll = true;
                    if (back != null && --stayed == 0) break;
                    if (!cutOnly || step.seen == null || step.seen.moved() <= 0 || !PageBars.stays(seen.match, was)) continue;
                    // The head of a section stays at the top, too, but only until its section starts.
                    if (++stayed == 1 && "up".equals(way)) continue;
                }
                if (!cutOnly) break;
                covered = false;
                if (stayed == 0) break;
                back = "up".equals(way) ? "down" : "up";
            } catch (BridgeException e) {
                if (failsWholeLoop(scrolls, e)) throw e.put("scrolls", scrolls);
                break;
            }
        }

        // The edge of an app's own list may cut its row: Android leaves out what is beyond, such as the value under a title.
        AccessibilityNodeInfo cut = found && node != null && ("up".equals(dir) || "down".equals(dir)) && now() + 1500 <= loopEnd
                ? cutRow(root, seen.match, node) : null;
        if (cut != null && stepStop() == null) {
            long[] sentAt = {now()};
            boolean went = false;
            try {
                // A late refusal may have scrolled.
                went = act(cut, android.R.id.accessibilityActionShowOnScreen, null, sentAt) || now() - sentAt[0] > SLOW_ACTION_MS;
            } catch (BridgeException e) {
                if (BridgeException.UNKNOWN.equals(e.outcome)) throw e.put("scrolls", scrolls);
            }
            if (went) {
                scrolls++;
                at = sentAt[0];
                method = "accessibility_scroll";
                sentSoFar(out.put("found", true).put("scrolls", scrolls).put("method", method));
                settleScrollStep(cut.getWindowId(), at, settleMode, true, before.watch);
                settledAfterScroll = true;
                try {
                    root = currentRoot(p, true);
                    Scan after = scan(root, untilText, exact, false, closed);
                    if (after.match != null) seen = after;
                    else if (!after.cut) found = false;
                } catch (BridgeException e) {
                    found = false;
                    stoppedBy = e.code;
                }
            }
        }

        // So many steps, or fewer, that way: none is left where it stands at that end already.
        boolean atMost = untilText == null && hasValue(p, "max_scrolls");
        if (scrolls == 0 && reachedEnd && !found && !atMost) {
            // Already at the end: no input went out, and saying "sent" would be a lie.
            throw BridgeException.notSent("reached_end",
                            (untilText == null ? "Nothing scrolled" : "\"" + RpcDispatcher.shorten(untilText) + "\" not found")
                                    + ": the content is already at its " + dir + " end." + (otherWay == null ? "" : " " + otherWay))
                    .put("reached_end", true)
                    .put("scrolls", 0)
                    .withScreen();
        }
        if (blank && scrolls == 0) {
            throw BridgeException.notSent("no_match", "\"" + RpcDispatcher.shorten(untilText) + "\" not found.")
                    .put("hint", blankPageHint(latestOf(root.getWindowId()))).withScreen();
        }
        out.remove("stopped_by");
        out.put("outcome", scrolls > 0 ? BridgeException.SENT : BridgeException.NOT_SENT);
        out.put("scrolls", scrolls);
        if (blank) out.put("hint", blankPageHint(latestOf(root.getWindowId())));
        else if (otherWay != null) out.put("hint", otherWay);
        else if (reachedEnd && scrolls == 1 && node == null && untilText == null) out.put("hint", "Nothing here offers to scroll, and the tree is the same after"
                + " the swipe. A map, a canvas or a game may have moved all the same: phone_screenshot shows it.");
        else if (untilText != null && !found && budgetExhausted) out.put("hint", "The time for one call is up, not the list: the same call goes on from here.");
        if (method != null) out.put("method", method);
        if (scrolls > 0 && passed[0] != null) out.put("scrolled_instead", containerJson(list));
        if (reachedEnd) out.put("reached_end", true);
        else if (stuck) out.put("moved", false);
        if (skipped && !found) out.put("rows_skipped", true);
        if (budgetExhausted) out.put("budget_exhausted", true);
        if (stoppedBy != null) putStop(out, stoppedBy, stoppedMsg);
        if (untilText != null) {
            out.put("found", found);
            if (!found && partly) out.put("app_slow", true);
            if (!found && scrolls >= rounds && !atEnd && !stuck && !budgetExhausted && stoppedBy == null) {
                out.put("max_scrolls_reached", true);
            }
        }

        AccessibilityNodeInfo match = found ? seen.match : null;
        String matched = found ? seen.matched : null;
        if (p.optBoolean("return_tree", true)) {
            finishAction(out, before, at, p, scrolls == 0 || settledAfterScroll);
        } else if (match != null) {
            // The match needs an id from a live generation to be clickable.
            if (captureAfterInput(out, before, p) == null) match = null;
        }
        if (match != null && Ask.refresh(match)) {
            Generation gOut = targetWin != null ? scopedCurrent.get(targetWin.getId()) : current;
            JSONObject m = matchJson(match, matched, gOut);
            if (covered) m.put("covered", true);
            out.put("match", m);
        }
        return out;
    }

    /**
     * The row that match is in, when the upper or lower edge of its list cuts it off and it can come out in full; or null.
     * A row that takes no click is what the list holds; on a page in one piece it is the smallest part with more than the
     * match, since a larger one can be a whole section.
     *
     * @param moving what scrolls; a match beside it, in another list, is left alone
     */
    @SuppressWarnings("deprecation") // the bounds on screen are cut off
    private AccessibilityNodeInfo cutRow(AccessibilityNodeInfo root, AccessibilityNodeInfo match, AccessibilityNodeInfo moving) {
        if (!Ask.refresh(match) || isWebContentNode(match) || match.equals(moving)) return null;
        AccessibilityNodeInfo clickable = actionableAncestor(match, false), row = clickable != null ? clickable : match;
        AccessibilityNodeInfo inner = null, up = Ask.parent(row);
        List<AccessibilityNodeInfo> holders = new ArrayList<>();
        for (int i = 0; i < 32 && up != null && !up.equals(moving); i++, up = Ask.parent(up)) {
            if (inner == null && up.isScrollable()) inner = up;
            // One that holds nothing else has nothing more to show.
            if (inner == null && clickable == null && (!holders.isEmpty() || up.getChildCount() > 1)) holders.add(up);
        }
        if (up == null || !up.equals(moving)) return null;
        AccessibilityNodeInfo list = inner != null ? inner : up;
        if (!holders.isEmpty()) {
            Rect b = new Rect(), room = new Rect();
            AccessibilityNodeInfo holder = holders.get(holders.size() - 1);
            holder.getBoundsInParent(b);
            list.getBoundsInScreen(room);
            AccessibilityNodeInfo cut = cutOff(root, b.height() > room.height() ? holders.get(0) : holder, list, up);
            if (cut != null) return cut;
        }
        return cutOff(root, row, list, up);
    }

    /**
     * row, when an edge of its list cuts it off and it can come out in full; or null. Not one that would come out under
     * something: a header that stays at the top of the list, or a bar laid over it.
     *
     * @param up what scrolls: the list, or what holds it
     */
    @SuppressWarnings("deprecation") // the bounds on screen are cut off
    private AccessibilityNodeInfo cutOff(AccessibilityNodeInfo root, AccessibilityNodeInfo row, AccessibilityNodeInfo list, AccessibilityNodeInfo up) {
        Rect whole = new Rect(), seen = new Rect(), edge = new Rect(), room = new Rect();
        row.getBoundsInParent(whole);
        row.getBoundsInScreen(seen);
        list.getBoundsInScreen(edge);
        up.getBoundsInScreen(room);
        int full = whole.height(), slack = 4;
        if (full <= seen.height() + slack || full > room.height()) return null;
        boolean below = seen.bottom >= edge.bottom - slack;
        if (!below && seen.top > edge.top + slack) return null;
        Rect to = new Rect(seen), b = new Rect();
        if (below) to.top = to.bottom - full;
        else to.bottom = to.top + full;
        boolean[] under = {false};
        walk(root, n -> {
            n.getBoundsInScreen(b);
            // A round button leaves the row beside it in view, and what is higher is no bar: see PageBars.
            if (b.width() * 2 < seen.width() || b.height() > room.height() / 3 || !Rect.intersects(b, to)) return true;
            under[0] = (Boolean.TRUE.equals(drawnOver(n, list)) || Rect.intersects(b, seen) && Boolean.TRUE.equals(drawnOver(n, row)))
                    && (n.getChildCount() > 0 || !String.join("", shownText(n)).isEmpty());
            return !under[0];
        });
        return under[0] ? null : row;
    }

    /** Whether what p is about is no longer the window it was at first: another app is in front, or in its place. */
    private boolean isElsewhere(JSONObject p, int window) {
        if (window < 0) return false;
        try {
            AccessibilityNodeInfo now = currentRoot(p, true);
            return now != null && now.getWindowId() != window;
        } catch (BridgeException e) {
            return true;
        }
    }

    private static JSONObject containerJson(AccessibilityNodeInfo n) throws Exception {
        JSONObject o = new JSONObject().put("class", ScreenTree.shortClass(n.getClassName()));
        String resId = shortResId(n.getViewIdResourceName());
        if (!resId.isEmpty()) o.put("res_id", resId);
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return o.put("bounds", boundsJson(b));
    }

    /**
     * Refusals by a protection that a loop of inputs (scroll, read_list) can
     * run into after its first input. Besides stopped_by they are reported as
     * the call's error_code, the way a refusal before any input is, so no
     * client takes the partial result for a clean one.
     */
    static final Set<String> GUARD_STOPS = new HashSet<>(Arrays.asList(
            "blocked_app", "blocked_notification", "protected_ui", "paused", "server_paused", "device_locked"));

    /**
     * Whether a step that failed after done earlier ones fails the whole
     * call: when nothing went out yet (it is the call's own refusal), and when
     * the step's own delivery is unknown (the call can then only be unknown).
     * Otherwise the loop stops there and reports it.
     */
    static boolean failsWholeLoop(int done, BridgeException e) {
        return done == 0 || BridgeException.UNKNOWN.equals(e.outcome);
    }

    /** What a loop of inputs has done is its answer when an app does not answer from here on. */
    private static void sentSoFar(JSONObject out) throws Exception {
        Ask.result(out.put("outcome", BridgeException.SENT).put("stopped_by", "app_slow"));
    }

    /** Records why a loop stopped; a guard refusal also becomes the call's error_code. */
    static void putStop(JSONObject out, String stoppedBy, String message) throws Exception {
        out.put("stopped_by", stoppedBy);
        if (GUARD_STOPS.contains(stoppedBy)) {
            out.put("error_code", stoppedBy);
            out.put("error", message != null ? message : "Stopped by a protection on the phone: " + stoppedBy + ".");
        }
        if ("device_locked".equals(stoppedBy) && instance != null) {
            out.put("credential_required", LockScreen.needsCredential(instance));
        }
    }

    // ---------------------------------------------------------------- read_list

    private static final int READ_LIST_MAX_SCROLLS = 30; // phone_scroll takes as many
    private static final int READ_LIST_MAX_ITEMS = 500;
    /** One more round costs the scroll, its settle and a read. */
    private static final long READ_LIST_ROUND_MS = 1800;
    /** How long read_list waits for a list that showed nothing new to load more. */
    private static final long READ_LIST_RECHECK_MS = 600;
    /** So often it waits for more rows at an end that shows something new but does not scroll on. */
    private static final int READ_LIST_MAX_WAITS = 3;

    /** within / group_selector given as a string ("#id" or a text) or an object. */
    private static Selector selectorValue(Object v, String key) throws Exception {
        if (v == null || v == JSONObject.NULL) return null;
        Selector sel;
        if (v instanceof String) {
            if (Selector.blank((String) v)) {
                throw BridgeException.notSent("invalid_args", key + " is blank.");
            }
            try {
                sel = Selector.ofString((String) v);
            } catch (Selector.InvalidRegex e) {
                throw BridgeException.notSent("invalid_regex", e.getMessage());
            }
        } else if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            validateOptions(o, SELECTOR_BASE_KEYS, true, key, null);
            sel = selectorFrom(o);
        } else {
            throw BridgeException.notSent("invalid_args", key + " must be a string or an object.");
        }
        if (sel == null || sel.isEmpty()) {
            throw BridgeException.notSent("invalid_args",
                    key + " needs a key: text, desc, hint, text_regex, res_id, class, editable or clickable.");
        }
        return sel;
    }

    /**
     * The rows of a list: item_res_id nodes when given, else the list's
     * children. With item_res_id and group_selector both given, the group
     * headers are collected too, in document order between the items, so
     * every item still gets its group; a header inside an item is that
     * item's own text and is not collected again.
     *
     * @param sections what was opened so far; see {@link #expandRows}
     * @param partly gets true when the time ran out before all of the list was searched for items
     */
    private List<ListRow> readRows(AccessibilityNodeInfo scope, AccessibilityNodeInfo body, final Selector item,
            final Selector group, boolean up, ListSections sections, final long limit, boolean[] partly) {
        final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        Map<AccessibilityNodeInfo, ListSections.Child> maybe = new HashMap<>();
        final long half = group != null && group.clickable != null ? halfArea(scope) : 0L;
        if (item != null) {
            final boolean[] first = {true};
            final Rect lastItem = new Rect();
            final Rect b = new Rect();
            Walked end = walked(scope, n -> {
                if (first[0]) {
                    first[0] = false;
                    if (n.equals(scope)) return true;
                }
                n.getBoundsInScreen(b);
                if (item.resIdMatches(str(n.getViewIdResourceName()))) {
                    nodes.add(n);
                    lastItem.set(b);
                } else if (group != null && !(lastItem.contains(b) && !lastItem.isEmpty())) {
                    String[] td = shownText(n);
                    if (group.match(td[0], td[1], "", str(n.getViewIdResourceName()), str(n.getClassName()),
                            n.isEditable(), () -> isEffectivelyClickable(n, half))
                            != Selector.NONE) {
                        nodes.add(n);
                    }
                }
                return nodes.size() < 300;
            }, Math.min(now() + patience(), limit), null);
            partly[0] |= end == Walked.LATE;
            addCovered(body, item, group, half, nodes, limit);
        } else {
            nodes.addAll(listRows(body, sections, maybe, limit));
        }
        List<ListRow> rows = rowsOf(nodes, body, group, limit);
        if (item == null && now() < limit && TouchPoint.ofChrome(body)) noteUnread(nodes, rows, body, up, sections, limit);
        if (item == null && WebScroll.isPage(body)) noteInner(body, sections, limit);
        order(rows, body, up);
        for (int i = 0; i < rows.size() && now() < limit && isCut(rows.get(i)); i++) rows.set(i, asWhole(rows.get(i), body, group, limit));
        for (int i = rows.size() - 1; i > 0 && now() < limit && isCut(rows.get(i)); i--) rows.set(i, asWhole(rows.get(i), body, group, limit));
        AccessibilityNodeInfo.CollectionInfo all = body.getCollectionInfo();
        for (ListRow r : rows) if (all != null && r.place != null) r.number = up ? ListSections.placeOf((AccessibilityNodeInfo) r.view, all.getRowCount()) : r.place;
        for (int i = 0; item == null && i < rows.size(); i++) {
            ListRow r = rows.get(i);
            AccessibilityNodeInfo node = (AccessibilityNodeInfo) r.view;
            r.asSection = maybe.get(node);
            if (r.asSection == null && !r.atEnd || node.isClickable()) continue;
            mayOpen(r, node, body, up, group, limit, 1);
        }
        return rows;
    }

    /** Notes the large lists in a web page that scroll by themselves and hold more than they show: the page moves on, and they do not. */
    private void noteInner(AccessibilityNodeInfo page, ListSections sections, long limit) {
        Rect view = new Rect(), window = windowBounds(page.getWindowId());
        page.getBoundsInScreen(view);
        Map<AccessibilityNodeInfo, Boolean> found = new LinkedHashMap<>();
        walk(page, n -> {
            if (n.isScrollable() && !n.equals(page) && !sections.inner.containsKey(n) && !Visibility.isOffscreen(n)
                    && isLarge(n, view, window) && !ScreenTree.isSideways(n)) {
                Boolean more = WebScroll.holdsMore(n);
                if (more != null) found.put(n, more);
            }
            return true;
        }, limit);
        if (found.isEmpty()) return;
        // The first thing on the screen that a selector fits is what within takes: all that comes before the list counts.
        Set<String> before = new HashSet<>();
        walk(rootOf(page.getWindowId()), n -> {
            Boolean midway = found.remove(n);
            if (midway != null) sections.inner.put(n, nameInner(n, midway, before, limit));
            before.add("#" + ScreenTree.shortResId(str(n.getViewIdResourceName())));
            before.add("." + ScreenTree.shortClass(n.getClassName()));
            for (String s : shownText(n)) before.add(Selector.norm(s));
            return !found.isEmpty();
        }, limit);
    }

    /** What names the list n in a page, where before is all that the window says ahead of it. */
    private static ListSections.Inner nameInner(AccessibilityNodeInfo n, boolean midway, Set<String> before, long limit) {
        ListSections.Inner in = new ListSections.Inner();
        in.midway = midway;
        String id = ScreenTree.shortResId(str(n.getViewIdResourceName())), cls = ScreenTree.shortClass(n.getClassName());
        if (!id.isEmpty() && !before.contains("#" + id)) in.within = selectorJson("res_id", id);
        else if (!before.contains("." + cls)) in.within = selectorJson("class", cls);
        int[] texts = {0};
        walk(n, k -> {
            if (k.equals(n)) return true;
            String[] td = shownText(k);
            String text = td[0].isEmpty() ? td[1] : td[0];
            if (text.isEmpty()) return true;
            Rect b = new Rect();
            k.getBoundsInScreen(b);
            // Rows that the list hides call themselves visible, but no scroll of the page finds them.
            if (k.isVisibleToUser() && Visibility.clip(k, b)) {
                if (in.text.isEmpty()) in.text = text;
                // Any text in a list stands for it, see listAround.
                if (in.within == null && text.length() > 1 && text.length() <= 60 && text.indexOf('\n') < 0 && !before.contains(Selector.norm(text))
                        && saysOneThing(k) && n.equals(listAround(k))) in.within = selectorJson("text", text);
                texts[0]++;
            }
            for (String s : td) before.add(Selector.norm(s));
            return in.text.isEmpty() || in.within == null && texts[0] < 12;
        }, limit);
        return in;
    }

    private static String selectorJson(String key, String value) {
        try {
            return new JSONObject().put(key, value).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether n is no more than one text: a label, or the cell or line around it. */
    private static boolean saysOneThing(AccessibilityNodeInfo n) {
        Set<String> says = new HashSet<>();
        walk(n, k -> {
            for (String s : shownText(k)) if (!s.isEmpty()) says.add(Selector.norm(s));
            return says.size() < 2;
        });
        return says.size() == 1;
    }

    /** The list that n is a text in, where it scrolls by itself; null for none, and for a web page. */
    private static AccessibilityNodeInfo listAround(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = Ask.parent(n);
        for (int up = 0; up < 32 && cur != null; up++) {
            if (cur.isScrollable() && !ScreenTree.isSideways(cur)) return WebScroll.isPage(cur) ? null : cur;
            cur = Ask.parent(cur);
        }
        return null;
    }

    /** Names what {@link #noteInner} found. */
    private static void putInner(JSONObject out, Map<AccessibilityNodeInfo, ListSections.Inner> lists) throws JSONException {
        if (lists.isEmpty()) return;
        JSONArray inner = new JSONArray();
        String within = null;
        boolean midway = false, byText = false;
        for (Map.Entry<AccessibilityNodeInfo, ListSections.Inner> e : lists.entrySet()) {
            if (inner.length() == 3) break;
            ListSections.Inner in = e.getValue();
            String id = ScreenTree.shortResId(str(e.getKey().getViewIdResourceName()));
            JSONObject list = new JSONObject().put("class", ScreenTree.shortClass(e.getKey().getClassName()));
            if (!id.isEmpty()) list.put("res_id", id);
            list.put("text", clip(in.text, 80));
            if (in.within != null) list.put("within", new JSONObject(in.within));
            if (in.midway) list.put("starts_midway", true);
            midway |= in.midway;
            byText |= in.midway && in.within != null && in.within.startsWith("{\"text\"");
            if (within == null) within = in.within;
            inner.put(list);
        }
        String hint = "A list in this page scrolls by itself, and only what it showed was read: see inner_lists. For all of it, phone_scroll to its"
                + " text (until_text) if it is out of view, then phone_read_list with "
                + (within == null ? "the whole text of one label or cell as within, that stands only in this list." : "its within, here " + within + ".")
                + (midway ? " One with starts_midway has rows above, too: read it with direction up as well." : "")
                + (byText ? " Give a text that the list shows then as within for the second read." : "");
        out.put("inner_lists", inner).put("hint", out.has("hint") ? out.getString("hint") + " " + hint : hint);
    }

    /** Notes the large parts of a web page that say nothing: a browser at times leaves the text of one out, and nothing else tells. */
    private void noteUnread(List<AccessibilityNodeInfo> nodes, List<ListRow> rows, AccessibilityNodeInfo page, boolean up,
            ListSections sections, long limit) {
        Rect view = new Rect(), window = windowBounds(page.getWindowId());
        page.getBoundsInScreen(view);
        // What has its text by now, or is gone, is on this screen as it is.
        sections.unread.keySet().removeIf(n -> !Ask.refresh(n) || n.isVisibleToUser() && isRead(n, view, up));
        Map<Object, ListRow> read = new HashMap<>();
        for (ListRow r : rows) read.put(r.view, r);
        String after = up ? "" : sections.lastSaid;
        for (AccessibilityNodeInfo n : nodes) {
            ListRow row = read.get(n);
            if (row == null) {
                if (isLarge(n, view, window) && holds(n) == NOTHING) sections.noteUnread(n, after, up);
                continue;
            }
            // A section with a heading and nothing below it reads as a row.
            if (n.getChildCount() > 0 && isLarge(n, view, window)) noteUnreadIn(n, after, view, window, up, sections, limit);
            // One text of many, such as "The" before a link, would be found anywhere.
            after = Collections.max(row.labels(), Comparator.comparingInt(String::length));
        }
        if (!up) sections.lastSaid = after;
        // What was uppermost, or below something without words, comes after the last text of the next screen that has any.
        for (Map.Entry<AccessibilityNodeInfo, String> e : sections.unread.entrySet()) {
            if (up && e.getValue().isEmpty() && !e.getKey().isVisibleToUser()) e.setValue(after);
        }
    }

    /** The same for what is in row, unless the row has something else at that place: a card can have an empty layer over its words. */
    private void noteUnreadIn(AccessibilityNodeInfo row, String above, Rect view, Rect window, boolean up, ListSections sections, long limit) {
        Map<AccessibilityNodeInfo, String> empty = new LinkedHashMap<>();
        List<Rect> says = new ArrayList<>();
        String[] said = {null};
        walk(row, k -> {
            String[] td = shownText(k);
            String text = td[0].isEmpty() ? td[1] : td[0];
            boolean leaf = k.getChildCount() == 0;
            if (text.isEmpty() ? leaf && (k.isEditable() || ScreenTree.isDrawn(ScreenTree.shortClass(k.getClassName()))) : leaf || k.isClickable()) {
                Rect b = new Rect();
                k.getBoundsInScreen(b);
                says.add(b);
            } else if (text.isEmpty() && leaf && isLarge(k, view, window)) {
                empty.put(k, said[0] == null ? above : said[0]);
            }
            // The last text before it, but no scrap such as a full stop after a link.
            if (!text.isEmpty() && (said[0] == null || text.length() >= Math.min(20, said[0].length()))) said[0] = text;
            return true;
        }, limit);
        Rect b = new Rect();
        for (Map.Entry<AccessibilityNodeInfo, String> e : empty.entrySet()) {
            e.getKey().getBoundsInScreen(b);
            b.inset(3, 3); // the browser rounds up
            if (says.stream().noneMatch(s -> Rect.intersects(s, b))) sections.noteUnread(e.getKey(), e.getValue(), up);
        }
    }

    /** Whether all that a part of a page holds by now could be read on this screen: nothing of its text went past before it came. */
    private static boolean isRead(AccessibilityNodeInfo part, Rect view, boolean up) {
        int holds = holds(part);
        if (holds != WORDS) return holds == PICTURE;
        Rect b = new Rect();
        part.getBoundsInScreen(b);
        return (Visibility.bottom(part, b) - Visibility.top(part, b)) * 2 <= view.height() || !saysBefore(part, view, up);
    }

    /** Whether a text in this part lies wholly beyond the edge that the list came from. */
    private static boolean saysBefore(AccessibilityNodeInfo part, Rect view, boolean up) {
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(part);
        Rect b = new Rect();
        for (int seen = 0; !stack.isEmpty(); seen++) {
            AccessibilityNodeInfo n = stack.pop();
            if (seen == ROW_LABELS) return true;
            String[] td = shownText(n);
            n.getBoundsInScreen(b);
            if (!(td[0] + td[1]).isEmpty() && (up ? Visibility.top(n, b) >= view.bottom - 2 : Visibility.bottom(n, b) <= view.top + 2)) return true;
            for (int i = 0; i < Math.min(n.getChildCount(), ROW_LABELS); i++) {
                AccessibilityNodeInfo k = Ask.child(n, i);
                if (k != null && !isProtectedNode(k)) stack.push(k);
            }
        }
        return false;
    }

    /** As wide as half of the list, and as high as several lines of text on this screen, however low the list is. */
    private static boolean isLarge(AccessibilityNodeInfo n, Rect view, Rect window) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return Visibility.clip(n, b) && ScreenTree.isLargePart(b, view) && (window == null || b.height() * 8 >= window.height());
    }

    /** What {@link #holds} finds; a picture is one without a name, or whatever else gives no reason to say something of the part. */
    private static final int NOTHING = 0, PICTURE = 1, WORDS = 2;

    /** What a part of a web page holds, in view or not. */
    private static int holds(AccessibilityNodeInfo part) {
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(part);
        int holds = NOTHING;
        for (int seen = 0; !stack.isEmpty(); seen++) {
            AccessibilityNodeInfo n = stack.pop();
            if (seen == ROW_LABELS || isProtectedNode(n)) return PICTURE;
            String[] td = shownText(n);
            if (!td[0].isEmpty() || !td[1].isEmpty() || n.isEditable()) return WORDS;
            if (ScreenTree.isDrawn(ScreenTree.shortClass(n.getClassName()))) holds = PICTURE;
            for (int i = Math.min(n.getChildCount(), ROW_LABELS) - 1; i >= 0; i--) {
                AccessibilityNodeInfo k = Ask.child(n, i);
                if (k != null) stack.push(k);
            }
        }
        return holds;
    }

    /** Tells of the parts that said nothing while they were on the screen; some may have got their text since, too late for the list. */
    private void putUnread(JSONObject out, Map<AccessibilityNodeInfo, String> parts) throws JSONException {
        if (parts.isEmpty()) return;
        refreshCache();
        int empty = 0, late = 0;
        boolean first = false;
        JSONArray after = new JSONArray();
        try {
            for (Map.Entry<AccessibilityNodeInfo, String> e : parts.entrySet()) {
                int holds = Ask.refresh(e.getKey()) ? holds(e.getKey()) : PICTURE;
                if (holds == PICTURE) continue;
                if (holds == NOTHING) empty++;
                else late++;
                if (after.length() < 5) after.put(clip(e.getValue(), 80));
                first |= e.getValue().isEmpty();
            }
        } catch (Ask.AppSlow e) {
            // What was counted so far will do.
        }
        if (empty + late == 0) return;
        out.put("unread_parts", empty + late).put("unread_after", after);
        out.put("hint", (empty > 0 ? "The page has large parts with nothing to read in them: empty, a picture, or text that the browser left out."
                + " To look at one, phone_scroll back to the text in unread_after (until_text, exact:true), then phone_screenshot."
                + " If there is text, reload the page and read it again."
                : "") + (empty > 0 && late > 0 ? " " : "") + (late > 0 ? "Parts of the page got their text only after the list was past them: phone_scroll back"
                + " to the text in unread_after (until_text, exact:true) and read on from there." : "")
                + (first ? " Where that is empty, the part comes before every text that was read." : ""));
    }

    /** Adds the items and headings of list that lie wholly behind another window, each at its place among those in view. */
    private void addCovered(AccessibilityNodeInfo list, Selector item, Selector group, long half, List<AccessibilityNodeInfo> nodes, long limit) {
        if (list.getCollectionInfo() == null || isWebContentNode(list)) return;
        Rect view = new Rect(), b = new Rect(), other = new Rect();
        list.getBoundsInScreen(view);
        for (int i = 0; i < list.getChildCount() && now() < limit; i++) {
            AccessibilityNodeInfo c = Ask.child(list, i);
            if (c == null || isProtectedNode(c) || !isCovered(c, list, view)) continue;
            ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
            stack.push(c);
            for (int visited = 0; visited < ROW_LABELS && !stack.isEmpty(); visited++) {
                AccessibilityNodeInfo n = stack.pop();
                String[] td = group == null ? null : shownText(n);
                if (item.resIdMatches(str(n.getViewIdResourceName())) || group != null && group.match(td[0], td[1], "", str(n.getViewIdResourceName()),
                        str(n.getClassName()), n.isEditable(), () -> isEffectivelyClickable(n, half)) != Selector.NONE) {
                    if (!isCovered(n, list, view)) continue;
                    n.getBoundsInScreen(b);
                    int at = 0;
                    for (; at < nodes.size(); at++) {
                        nodes.get(at).getBoundsInScreen(other);
                        if (other.top > b.top || other.top == b.top && other.left > b.left) break;
                    }
                    nodes.add(at, n);
                    continue;
                }
                for (int k = n.getChildCount() - 1; k >= 0; k--) {
                    AccessibilityNodeInfo in = Ask.child(n, k);
                    if (in != null && !isProtectedNode(in)) stack.push(in);
                }
            }
        }
    }

    /** Whether c, a row of an app's own list, lies wholly behind another window, such as a taskbar. Android calls it not visible then. */
    private boolean isCovered(AccessibilityNodeInfo c, AccessibilityNodeInfo list, Rect view) {
        if (c.isVisibleToUser() || isTableOrList(c)) return false;
        Rect b = new Rect();
        c.getBoundsInScreen(b);
        // One that the app folded away has no height.
        return !b.isEmpty() && Rect.intersects(b, view) && isCutOff(b, view, list.getWindowId());
    }

    /** Notes the rows in r, and in those of them that go on past the edge as well: a page can hold a heading and its list in one. */
    private void mayOpen(ListRow r, AccessibilityNodeInfo node, AccessibilityNodeInfo list, boolean up, Selector group, long limit, int depth) {
        r.asWrapper = ListSections.wrapper(node);
        r.parts = partsOf(node, list, up, group, limit);
        for (ListRow in : r.parts == null || depth == LIST_WRAPPER_DEPTH ? Collections.<ListRow>emptyList() : r.parts) {
            AccessibilityNodeInfo n = (AccessibilityNodeInfo) in.view;
            if (in.atEnd && n.getChildCount() > 0 && !n.isClickable()) mayOpen(in, n, list, up, group, limit, depth + 1);
        }
    }

    private List<ListRow> rowsOf(List<AccessibilityNodeInfo> nodes, AccessibilityNodeInfo list, Selector group, long limit) {
        long half = group != null && group.clickable != null && !nodes.isEmpty() ? halfArea(nodes.get(0)) : 0L;
        List<ListRow> rows = new ArrayList<>();
        for (AccessibilityNodeInfo node : nodes) {
            if (now() >= limit) break;
            ListRow r = rowOf(node, group, half, limit);
            if (r == null) r = coveredRow(node, list, group, limit);
            if (r != null) rows.add(r);
        }
        return rows;
    }

    /**
     * Rows that stand one below the other, in that order: a web table that reuses its rows has them anywhere in the page.
     * Not when some are side by side or over one another, where only the page knows which comes first.
     */
    private static void sort(List<ListRow> rows, Rect view) {
        boolean mixed = false;
        int near = view.top + view.height() / 4;
        for (int i = 1; i < rows.size(); i++) {
            int top = rows.get(i - 1).bounds[1], next = rows.get(i).bounds[1];
            // One heading that sticks to the edge of the list, or below a bar there, comes before the rows gone past it.
            mixed |= next < top && (top > near || i > 1 && next < rows.get(i - 2).bounds[1]);
        }
        if (!mixed) return;
        List<ListRow> sorted = new ArrayList<>(rows);
        // Of two that start at the edge of the list, the one that ends there comes first.
        Collections.sort(sorted, (a, b) -> Integer.compare(a.bounds[1] + a.bounds[3], b.bounds[1] + b.bounds[3]));
        for (int i = 1; i < sorted.size(); i++) {
            int[] a = sorted.get(i - 1).bounds, b = sorted.get(i).bounds;
            // A browser rounds places outwards, so neighbours can share a pixel or two.
            if (b[1] < a[3] - 3 || b[0] >= a[2] || a[0] >= b[2]) return;
        }
        rows.clear();
        rows.addAll(sorted);
    }

    /** Puts rows in scroll order and marks those at the edges of the list, where they may be cut off. */
    private static void order(List<ListRow> rows, AccessibilityNodeInfo list, boolean up) {
        Rect view = new Rect();
        list.getBoundsInScreen(view);
        sort(rows, view);
        for (ListRow r : rows) {
            boolean top = r.bounds[1] <= view.top;
            boolean bottom = r.bounds[3] >= view.bottom;
            r.atStart = up ? bottom : top;
            r.atEnd = up ? top : bottom;
        }
        // Another window, a taskbar, can lie over the edge of the list: what it hides of a row is not read either.
        if (!rows.isEmpty()) {
            ListRow first = rows.get(0), last = rows.get(rows.size() - 1);
            boolean top = hidesLabel(first), bottom = hidesLabel(last);
            first.atStart |= top && !up;
            first.atEnd |= top && up;
            last.atStart |= bottom && up;
            last.atEnd |= bottom && !up;
        }
        // For "up" the rows nearest the start come last on screen.
        if (up) Collections.reverse(rows);
    }

    /**
     * The same row with what it says beyond the edge of the list or behind the keyboard, which it is cut off by. A list that
     * goes on by exactly what it shows cuts the same row on the next screen as well: that screen would show only the rest of
     * it, or a rest whose start was on none. Not for a row that is high, which may hold rows of its own.
     */
    private ListRow asWhole(ListRow row, AccessibilityNodeInfo list, Selector group, long limit) {
        AccessibilityNodeInfo node = (AccessibilityNodeInfo) row.view;
        Rect view = new Rect(), all = new Rect(row.bounds[0], row.bounds[1], row.bounds[2], row.bounds[3]), b = new Rect();
        list.getBoundsInScreen(view);
        if (all.height() * 2 > view.height()) return row;
        List<AccessibilityNodeInfo> labels = new ArrayList<>(), beyond = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(node);
        while (!stack.isEmpty()) {
            AccessibilityNodeInfo n = stack.pop();
            if (labels.size() == ROW_LABELS || now() >= limit) return row;
            boolean seen = n.equals(node) || n.isVisibleToUser();
            if (!seen) {
                n.getBoundsInScreen(b);
                b.set(b.left, Visibility.top(n, b), b.right, Visibility.bottom(n, b));
                seen = isCutOff(b, view, node.getWindowId());
                if (seen) beyond.add(n);
                if (seen) all.set(all.left, Math.min(all.top, Math.min(b.top, b.bottom)), all.right, Math.max(all.bottom, Math.max(b.top, b.bottom)));
            }
            if (seen) labels.add(n);
            for (int i = n.getChildCount() - 1; i >= 0; i--) {
                AccessibilityNodeInfo c = Ask.child(n, i);
                if (c != null && !isProtectedNode(c)) stack.push(c);
            }
        }
        if (beyond.isEmpty() || all.height() * 2 > view.height()) return row;
        ListRow r = rowOf(node, labels, group, group != null && group.clickable != null ? halfArea(node) : 0L, limit);
        if (r == null) return row;
        r.bounds = row.bounds;
        r.atStart = row.atStart;
        r.atEnd = row.atEnd;
        return r;
    }

    /**
     * A row that says nothing because all that it says lies behind another window, a taskbar; else null. On the next
     * screen it can be behind the status bar.
     */
    private ListRow coveredRow(AccessibilityNodeInfo node, AccessibilityNodeInfo list, Selector group, long limit) {
        Rect view = new Rect(), b = new Rect();
        list.getBoundsInScreen(view);
        boolean covered = false;
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(node);
        for (int visited = 0; !covered && visited < ROW_LABELS && !stack.isEmpty() && now() < limit; visited++) {
            AccessibilityNodeInfo n = stack.pop();
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = Ask.child(n, i);
                if (c == null || isProtectedNode(c)) continue;
                stack.push(c);
                String[] td = c.isVisibleToUser() ? null : shownText(c);
                if (td == null || td[0].isEmpty() && td[1].isEmpty()) continue;
                c.getBoundsInScreen(b);
                covered |= !b.isEmpty() && Rect.intersects(b, view) && isCutOff(b, view, node.getWindowId());
            }
        }
        if (!covered) return null;
        node.getBoundsInScreen(b);
        ListRow r = asWhole(new ListRow(new ArrayList<>(), new ArrayList<>(), "", "", b.left, b.top, b.right, b.bottom).at(node), list, group, limit);
        return r.labels().isEmpty() ? null : r;
    }

    /** Whether something with these bounds is out of view because of where it is: beyond the edge of the list, or behind another window. */
    private boolean isCutOff(Rect b, Rect list, int window) {
        // Of what is beyond an edge, Android cuts the bounds off there: the lower end is above the upper one then.
        if (b.top >= list.bottom || b.bottom <= list.top) return true;
        Rect in = new Rect(b);
        if (!in.intersect(list)) return false;
        for (AccessibilityWindowInfo w : windowsSafe()) { // topmost first
            if (w.getId() == window) break;
            if (boundsOf(w).contains(in)) return true;
        }
        return false;
    }

    /** A taskbar over the edge of a list can hide what several rows say, one of them wholly on screen. */
    private static boolean isCut(ListRow row) {
        return row.atStart || row.atEnd || hidesLabel(row);
    }

    /** Whether something in the row that says something is out of sight. */
    private static boolean hidesLabel(ListRow row) {
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push((AccessibilityNodeInfo) row.view);
        for (int visited = 0; visited < 40 && !stack.isEmpty(); visited++) {
            AccessibilityNodeInfo n = stack.pop();
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = Ask.child(n, i);
                if (c == null || isProtectedNode(c)) continue;
                String[] td = c.isVisibleToUser() ? null : shownText(c);
                if (td != null && !(td[0].isEmpty() && td[1].isEmpty())) return true;
                stack.push(c);
            }
        }
        return false;
    }

    /** The rows in one that may be a wrapper of which only a part shows, in scroll order; else null. */
    private List<ListRow> partsOf(AccessibilityNodeInfo node, AccessibilityNodeInfo list, boolean up, Selector group,
            long limit) {
        Rect view = new Rect();
        list.getBoundsInScreen(view);
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        AccessibilityNodeInfo all = onlyList(node, 1);
        expandRows(all != null ? all : node, view, 1, new ListSections(), new HashMap<>(), nodes, limit);
        List<ListRow> parts = rowsOf(nodes, list, group, limit);
        order(parts, list, up);
        return parts.isEmpty() ? null : parts;
    }

    /**
     * The visible children of n, in order. One that is not visible but holds
     * visible nodes ({@link Visibility#opens}) is replaced by those.
     */
    static List<AccessibilityNodeInfo> visibleChildren(AccessibilityNodeInfo n) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        addVisibleChildren(n, out, 0, Visibility.looks());
        return out;
    }

    /** The same with the rows of an app's own list that {@link #isCovered}; not with one that holds rows itself. */
    private List<AccessibilityNodeInfo> childrenIn(AccessibilityNodeInfo n, Rect view, ListSections sections) {
        if (n.getCollectionInfo() == null || isWebContentNode(n)) return visibleChildren(n);
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        NodeBlocks nodes = new NodeBlocks();
        Visibility.Looks looks = Visibility.looks();
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = nodes.child(n, i);
            if (c == null || isProtectedNode(c)) continue;
            if (c.isVisibleToUser() || isCovered(c, n, view) && !sections.isOpened(c)) out.add(c);
            else if (Visibility.opens(n, i, c, looks)) addVisibleChildren(c, out, 1, looks);
        }
        return out;
    }

    private static void addVisibleChildren(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth, Visibility.Looks looks) {
        NodeBlocks nodes = new NodeBlocks();
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = nodes.child(n, i);
            if (c == null || isProtectedNode(c)) continue;
            if (c.isVisibleToUser()) {
                out.add(c);
            } else if (depth < LIST_WRAPPER_DEPTH && Visibility.opens(n, i, c, looks)) {
                addVisibleChildren(c, out, depth + 1, looks);
            }
        }
    }

    /** How many wrapper levels read_list opens on its way from the list to its rows. */
    private static final int LIST_WRAPPER_DEPTH = 5;
    private static final int LIST_MAX_ROWS = 300;
    /** So many nodes of a row that is cut off are looked at for the rest of it. */
    private static final int ROW_LABELS = 40;
    /** So many texts one card of a web page has, such as its author, what they say and when. */
    private static final int CARD_LABELS = 4;

    /**
     * The rows of a list when no item_res_id names them. They come from the
     * list itself: a vertical scrolling list inside the container when there
     * is one (Settings: app_bar + content_frame > RecyclerView), not the
     * container's own children. list is that list (listBody), the same node
     * read_list scrolls. On the way down, wrappers are opened: an only child
     * holding the rest (a WebView's document, the LinearLayout of a
     * ScrollView), and a child much taller than the visible list or nearly as
     * tall holding several rows, which is structure rather than a row. A list
     * too short to scroll is gone to at once from the page around it (onlyList).
     *
     * <p>How much of a child is on screen changes with every scroll, so a
     * child that was opened once is opened each time, see {@link ListSections}.
     *
     * @param maybe gets the rows that may turn out to be sections
     */
    private List<AccessibilityNodeInfo> listRows(AccessibilityNodeInfo list, ListSections sections,
            Map<AccessibilityNodeInfo, ListSections.Child> maybe, long limit) {
        Rect view = new Rect();
        list.getBoundsInScreen(view);
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        expandRows(list, view, 0, sections, maybe, out, limit);
        return out;
    }

    private void expandRows(AccessibilityNodeInfo parent, Rect view, int depth, ListSections sections,
            Map<AccessibilityNodeInfo, ListSections.Child> maybe, List<AccessibilityNodeInfo> out, long limit) {
        List<AccessibilityNodeInfo> kids = childrenIn(parent, view, sections);
        int viewport = Math.max(1, view.height());
        // What scrolls by itself and holds several things, a title that folds or a sheet with buttons. Further in, and in a
        // list, a list may be a part of a card.
        boolean page = depth == 0 && parent.getCollectionInfo() == null && !isWebContentNode(parent);
        List<ListSections.Child> held = depth < LIST_WRAPPER_DEPTH ? ListSections.look(parent, kids, view.top) : null;
        boolean[] opens = new boolean[kids.size()];
        for (int i = 0; held != null && i < opens.length; i++) {
            AccessibilityNodeInfo kid = kids.get(i);
            ListSections.Child c = held.get(i);
            // Asked for each of them, so that a section is found before its sisters are read.
            opens[i] = c != null && sections.isSection(c, isNearlyFull(kid, viewport));
            opens[i] |= isListWrapper(kid, parent, opens.length == 1, viewport)
                    || sections.isOpened(kid) && !visibleChildren(kid).isEmpty();
        }
        for (int i = 0; i < opens.length; i++) {
            if (out.size() >= LIST_MAX_ROWS || now() >= limit) return;
            AccessibilityNodeInfo kid = kids.get(i);
            ListSections.Child c = held == null ? null : held.get(i);
            AccessibilityNodeInfo all = page ? onlyList(kid, sections.isOpened(kid) ? 1 : 2) : null;
            if (all != null) {
                sections.open(kid);
                expandRows(all, view, depth + 1, sections, maybe, out, limit);
            } else if (opens[i] || c != null && sections.isSister(c)) {
                sections.open(kid);
                expandRows(kid, view, depth + 1, sections, maybe, out, limit);
            } else {
                out.add(kid);
                if (c != null && c.mayBeSection()) maybe.put(kid, c);
            }
        }
    }

    /**
     * The list that is all there is in n, however many views lie between them (five on the pages of Settings, as many as
     * expandRows opens), when it is too short to scroll and shows so many rows at least. Or null.
     */
    private static AccessibilityNodeInfo onlyList(AccessibilityNodeInfo n, int least) {
        AccessibilityNodeInfo cur = n;
        for (int depth = 0; depth < 10; depth++) {
            if (cur.isClickable() || cur.isScrollable() || cur.getCollectionItemInfo() != null || isWebContentNode(cur)) return null;
            List<AccessibilityNodeInfo> kids = visibleChildren(cur);
            if (isStillList(cur)) return rowLike(cur, kids) >= least ? cur : null;
            String[] said = shownText(cur);
            if (kids.size() != 1 || !said[0].isEmpty() || !said[1].isEmpty()) return null;
            cur = kids.get(0);
        }
        return null;
    }

    private static boolean isNearlyFull(AccessibilityNodeInfo n, int viewport) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return b.height() * 4L >= viewport * 3L;
    }

    private static boolean isListWrapper(AccessibilityNodeInfo n, AccessibilityNodeInfo parent, boolean onlyChild, int viewport) {
        List<AccessibilityNodeInfo> kids = visibleChildren(n);
        if (kids.isEmpty()) return false;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        int h = b.height();
        // Taller than 1.5 screens of the list, or what is in it is. A browser cuts the bounds off at the edge of the page.
        int whole = Visibility.bottom(n, b) - Visibility.top(n, b);
        if (h * 2L > viewport * 3L) return true;
        if ((whole * 2L > viewport * 3L || Visibility.isFrame(n, viewport)) && !isCard(n, parent)) return true;
        boolean nearlyFull = h * 4L >= viewport * 3L;
        int rowLike = rowLike(n, kids);
        if (onlyChild) {
            // A single short row that does something is a row, not a wrapper.
            if (n.isClickable() && !nearlyFull) return false;
            // Something that only passes one view through.
            if (kids.size() == 1) return kids.get(0).getChildCount() > 0;
            // Only open when its children look like rows themselves: plain
            // labels (sender, long body, timestamp) belong to one card.
            // What says that it is a list may have rows of plain text.
            return rowLike >= 2 || nearlyFull && isTableOrList(n);
        }
        boolean list = isTableOrList(n);
        if (n.isClickable() || !nearlyFull && !list) return false;
        // What says that it is a list may have rows of plain text.
        return rowLike >= 2 || nearlyFull && (list || holdsList(n, kids, viewport));
    }

    /** Whether n is one thing among others, a comment with its author and time, however high it is. An article alone on its page is none. */
    private static boolean isCard(AccessibilityNodeInfo n, AccessibilityNodeInfo parent) {
        if (n.getCollectionItemInfo() != null) return true;
        String role = role(n);
        int parts = n.getChildCount();
        if (!n.isClickable() && !role.equals("article") && !role.equals("listItem")) {
            if (parts > CARD_LABELS) return false;
            for (int i = 0; i < parts; i++) {
                AccessibilityNodeInfo c = Ask.child(n, i);
                if (c != null && c.getChildCount() > 0) return false;
            }
        }
        // Often it is the only one in view.
        for (int i = 0; i < Math.min(parent.getChildCount(), 40); i++) {
            AccessibilityNodeInfo c = Ask.child(parent, i);
            if (c != null && !c.equals(n) && c.getChildCount() > 0 && role.equals(role(c))
                    && (!n.isClickable() || c.isClickable() || role.equals("article") || role.equals("listItem"))
                    && str(n.getClassName()).equals(str(c.getClassName()))) return true;
        }
        return false;
    }

    /** What a browser says that n is. */
    private static String role(AccessibilityNodeInfo n) {
        return String.valueOf(n.getExtras().get("AccessibilityNodeInfo.chromeRole"));
    }

    /** Whether n is a part of a page with a list in it, such as a heading and the rows below it. A row of a list is none. */
    private static boolean holdsList(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> kids, int viewport) {
        String role = role(n);
        if (n.getCollectionItemInfo() != null || role.equals("article") || role.equals("listItem")) return false;
        for (AccessibilityNodeInfo kid : kids) {
            if (kid.isClickable() || kid.getChildCount() == 0) continue;
            boolean list = isTableOrList(kid), full = isNearlyFull(kid, viewport);
            if (list && full || (list || full) && rowLike(kid, visibleChildren(kid)) >= 2) return true;
        }
        return false;
    }

    /**
     * How many of kids are rows themselves (most of the width of n, and they
     * hold views or do something), as opposed to the labels and icons of one
     * row, or an avatar beside a message.
     */
    private static int rowLike(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> kids) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        int rowLike = 0;
        Rect kb = new Rect();
        for (AccessibilityNodeInfo k : kids) {
            k.getBoundsInScreen(kb);
            if (kb.width() * 10L < b.width() * 6L) continue;
            if (k.getChildCount() > 0 || k.isClickable() || k.isCheckable()) rowLike++;
        }
        return rowLike;
    }

    /** It says itself that it holds rows, such as a table on a web page. */
    private static boolean isTableOrList(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo.CollectionInfo c = n.getCollectionInfo();
        return c != null && c.getRowCount() > 1;
    }

    /**
     * The list read_list reads rows from: the container, or the vertical
     * scrolling list inside it that covers most of it (down to the innermost
     * such list, a few levels deep).
     */
    private static AccessibilityNodeInfo listBody(AccessibilityNodeInfo container, long limit) {
        AccessibilityNodeInfo cur = container;
        for (int depth = 0; depth < 4; depth++) {
            AccessibilityNodeInfo inner = innerList(cur, limit);
            if (inner == null) break;
            cur = inner;
        }
        return cur;
    }

    private static AccessibilityNodeInfo innerList(final AccessibilityNodeInfo outer, long limit) {
        Rect ob = new Rect();
        outer.getBoundsInScreen(ob);
        final long outerArea = (long) ob.width() * ob.height();
        final AccessibilityNodeInfo[] best = new AccessibilityNodeInfo[1];
        final long[] bestArea = {0};
        final Rect b = new Rect();
        walk(outer, n -> {
            if (n.equals(outer) || !n.isScrollable() || !n.isEnabled()) return true;
            if (Boolean.FALSE.equals(scrollsVertically(n))) return true;
            n.getBoundsInScreen(b);
            long area = (long) b.width() * b.height();
            // At least 40% of the container: a small inner scroller is part of a row.
            if (area * 10 < outerArea * 4) return true;
            if (area > bestArea[0]) {
                bestArea[0] = area;
                best[0] = n;
            }
            return true;
        }, limit);
        return best[0];
    }

    /** A paragraph of a web page has one for every link and for what is between them. */
    private static final int ROW_MAX_TEXTS = 200;

    /** A row's labels, joined in reading order; null for a row that shows nothing. */
    private ListRow rowOf(AccessibilityNodeInfo node, Selector group, long half, long limit) {
        return rowOf(node, null, group, half, limit);
    }

    /** @param labels the nodes in it that count, in order; null for all that are visible */
    private ListRow rowOf(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> labels, final Selector group, final long half, long limit) {
        final List<String> texts = new ArrayList<>();
        final Set<String> different = new HashSet<>();
        final List<String> descs = new ArrayList<>();
        final boolean[] header = {false}, cut = {false};
        Visitor reads = n -> {
            String[] td = shownText(n);
            if (!td[0].isEmpty()) {
                if (different.contains(td[0])) {
                    // A name that comes again further down is said again; a view and the one in it say it once.
                    if (!isSaidAround(n, node, td[0])) texts.add(td[0]);
                } else if (different.size() < ROW_MAX_TEXTS) {
                    different.add(td[0]);
                    texts.add(td[0]);
                } else {
                    cut[0] = true;
                    return false;
                }
            }
            if (!td[1].isEmpty() && !descs.contains(td[1]) && !texts.contains(td[1])) descs.add(td[1]);
            if (group != null && !header[0] && group.match(td[0], td[1], "",
                    str(n.getViewIdResourceName()), str(n.getClassName()),
                    n.isEditable(), () -> isEffectivelyClickable(n, half)) != Selector.NONE) {
                header[0] = true;
            }
            return true;
        };
        if (labels == null) walk(node, reads, limit);
        else for (int i = 0; i < labels.size() && reads.visit(labels.get(i)); ) i++;
        if (texts.isEmpty() && descs.isEmpty()) return null;
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        // Then the first text is what the row says itself, and the cells of a table's row are in it.
        boolean own = node.getChildCount() > 0 && !texts.isEmpty() && texts.get(0).equals(shownText(node)[0]);
        ListRow r = new ListRow(own, texts, descs, shortResId(node.getViewIdResourceName()),
                ScreenTree.shortClass(node.getClassName()), b.left, b.top, b.right, b.bottom);
        r.header = header[0];
        r.view = node;
        r.place = ListSections.placeOf(node);
        r.cut = cut[0];
        return r;
    }

    /** Whether something that holds n, up to row, says text as well. */
    private static boolean isSaidAround(AccessibilityNodeInfo n, AccessibilityNodeInfo row, String text) {
        AccessibilityNodeInfo cur = n;
        for (int up = 0; up < 32 && cur != null && !cur.equals(row); up++) {
            cur = Ask.parent(cur);
            if (cur != null && text.equals(shownText(cur)[0])) return true;
        }
        return false;
    }

    /** The rows on both sides of where others may be missing, as they follow each other in the answer; the first few of them. */
    private static JSONArray gapsJson(List<String[]> gaps, boolean up) {
        JSONArray out = new JSONArray();
        for (String[] g : gaps.subList(0, Math.min(5, gaps.size()))) {
            out.put(new JSONArray(Arrays.asList(clip(g[up ? 1 : 0], 80), clip(g[up ? 0 : 1], 80))));
        }
        return out;
    }

    /** How much of a row's text read_list gives: a paragraph of an article whole, until all of them have come to LONG_ROWS. */
    private static final int ROW_TEXT = 1000, LONG_ROW_TEXT = 5000, ROW_DESC = 500, LONG_ROWS = 60_000;

    /** Puts at most max characters of s, and says how many there are when that is not all; whether it was all. */
    private static boolean putPart(JSONObject o, String key, String s, int max) throws JSONException {
        o.put(key, LongText.cut(s, max));
        if (s.length() <= max) return true;
        o.put(key + "_length", s.length());
        return false;
    }

    private static boolean stopMatches(ListRow r, String stopText, boolean exact, java.util.regex.Pattern stopRe) {
        String text = r.text(), desc = r.desc();
        if (stopText != null) {
            String q = Selector.norm(stopText.trim());
            String t = Selector.norm(text);
            String d = Selector.norm(desc);
            if (exact) {
                if (t.equals(q) || d.equals(q)) return true;
                for (String part : t.split(" \\| ")) if (part.equals(q)) return true;
                for (String part : d.split(" \\| ")) if (part.equals(q)) return true;
            } else if (t.contains(q) || d.contains(q)) {
                return true;
            }
        }
        return stopRe != null && (Selector.findInLong(stopRe, clip(text, LONG_ROW_TEXT)) || Selector.find(stopRe, clip(desc, ROW_DESC)));
    }

    /** Whether node is ancestor itself or sits below it in the view tree. */
    private static boolean isInside(AccessibilityNodeInfo node, AccessibilityNodeInfo ancestor) {
        AccessibilityNodeInfo cur = node;
        for (int up = 0; up < 32 && cur != null; up++) {
            if (cur.equals(ancestor)) return true;
            cur = Ask.parent(cur);
        }
        return false;
    }

    private static boolean isHeldStill(AccessibilityNodeInfo root) {
        return isLocked(root, "down") || isLocked(root, "up");
    }

    private BridgeException noList(AccessibilityNodeInfo root) {
        boolean still = isHeldStill(root);
        // Under it an app may have no room for its list, and lay out no row of it.
        Rect keys = still ? null : imeBounds(windowsSafe()), own = keys == null ? null : windowBounds(root.getWindowId());
        boolean covered = own != null && Rect.intersects(keys, own);
        boolean empty = !still && showsBarePage(root), untold = !still && !empty && drawsUntoldPage(root);
        return BridgeException.notSent("no_list", still
                ? "No list on screen scrolls now: something, often a dialog, holds the page still."
                : empty ? "The web page has nothing to read so far."
                : untold ? "The web page is not in the tree yet."
                : covered ? "No list on screen." : "No list on screen: what the attached screen shows is all there is.")
                .put("hint", empty ? blankPageHint(latestOf(root.getWindowId())) : untold ? LATE_PAGE_HINT : covered ? KEYBOARD_OVER_LIST_HINT : null).withScreen();
    }

    private static final String KEYBOARD_OVER_LIST_HINT = "The keyboard covers part of this window, and the app may have no room left"
            + " for its list. Close it with phone_global_action back if no other client is typing, then try again.";

    /** The node read_list scrolls: the container itself, a list inside it, or one around it. */
    private static AccessibilityNodeInfo scrollTarget(AccessibilityNodeInfo container, String dir) {
        if (container == null) return null;
        if (container.isScrollable()) return container;
        AccessibilityNodeInfo inner = pickScrollable(container, dir);
        if (inner != null) return inner;
        AccessibilityNodeInfo cur = Ask.parent(container);
        for (int up = 0; up < 8 && cur != null; up++) {
            if (cur.isScrollable()) return cur;
            cur = Ask.parent(cur);
        }
        return null;
    }

    /**
     * Collects the rows of a scrolling list: reads the visible rows, scrolls,
     * and merges each new screen with the last one (ListMerge) until the
     * list ends, a limit or stop condition is reached, or the foreground app
     * changes. It never scrolls or reads another app: the package is checked
     * after every scroll, before anything is read. Pause and the deadline are
     * checked every round.
     */
    public JSONObject readList(JSONObject p, long deadline) throws Exception {
        validateOptions(p, READ_LIST_KEYS, true, "phone_read_list", null);
        SettleMode settleMode = parseSettle(p, true);
        String dir = p.optString("direction", "down");
        if (!dir.equals("down") && !dir.equals("up")) {
            throw BridgeException.notSent("invalid_args", "direction must be down or up.");
        }
        int maxScrolls = boundedInt(p, "max_scrolls", 10, 0, READ_LIST_MAX_SCROLLS, true);
        int maxItems = boundedInt(p, "max_items", 100, 1, READ_LIST_MAX_ITEMS, true);
        if (p.has("exact") && !p.has("stop_on_text")) {
            throw BridgeException.notSent("invalid_args", "exact requires stop_on_text.");
        }
        String stopText = optQuery(p, "stop_on_text", true);
        boolean exact = p.optBoolean("exact", false);
        java.util.regex.Pattern regex;
        try {
            regex = Selector.compile(optStr(p, "stop_regex"));
        } catch (Selector.InvalidRegex e) {
            throw BridgeException.notSent("invalid_regex", e.getMessage().replace("text_regex", "stop_regex"));
        }
        java.util.regex.Pattern stopRe = regex;
        Selector within = selectorValue(p.opt("within"), "within");
        Selector group = selectorValue(p.opt("group_selector"), "group_selector");
        Selector item = null;
        if (p.has("item_res_id") && !p.isNull("item_res_id")) {
            Object rawItem = p.opt("item_res_id");
            if (!(rawItem instanceof String) || Selector.blank((String) rawItem)) {
                throw BridgeException.notSent("invalid_args", "item_res_id is blank.");
            }
            item = new Selector(null, null, null, null, (String) rawItem, null, null, null);
            if (item.isEmpty()) {
                throw BridgeException.notSent("invalid_args", "item_res_id is blank.");
            }
        }
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        // One window from start to end, also when its place on the screen changes.
        int windowId = targetWin == null ? -1 : targetWin.getId();
        guardInput(false);

        steadyScreen(settleMode, watch(windowId));
        Snapshot before = snapshotFor(targetWin);
        String startPkg = targetWin == null ? before.fgPkg : before.rootPkg;
        long loopEnd = deadline - TREE_RESERVE_MS;

        boolean up = dir.equals("up");
        Predicate<ListRow> stops = r -> stopMatches(r, stopText, exact, stopRe);
        ListAnswer answer = new ListAnswer(up, maxItems, stops);
        // The list being read, from the first screen on; null where none lies inside the container.
        AccessibilityNodeInfo list = null;
        ListSections sections = new ListSections();
        boolean shown = false;
        // 0: the last scroll brought new rows; 1: it did not, and the list
        // was read again after a pause; 2: one more scroll went out since.
        int stall = 0;
        // It was waited for more rows at this end; and how often since the list last moved: a row there may say something else each time.
        boolean looked = false;
        int waits = 0;
        // Until when a list that does not scroll may still get rows; 0 before the first look at it.
        long stillUntil = 0;
        int scrolls = 0;
        boolean reachedEnd = false;
        boolean truncated = false;
        // How the screen to be read joins the one read before it, see LastSeen.
        int joint = ListMerge.JOINED;
        // The last scroll moved the page, though it may show nothing new: a row can be higher than the screen.
        boolean wentOn = false;
        // The list went back once, to look between two screens that share no row; how often it may; and whether that was tried here.
        boolean wentBack = false, tried = false;
        int backs = 3;
        Step last = null;
        // It goes by exactly what it shows: going back brought the last screen again.
        boolean even = false;
        // The list offers to scroll and does not: what holds it does, see holderOfCutList.
        boolean standsStill = false;
        Object startsMidway = false;
        // It was waited for a page that was drawn already.
        boolean late = false;
        boolean[] partly = {false};
        boolean settledAfterScroll = true;
        String stoppedBy = null;
        String method = null;
        long at = now();

        String stoppedMsg = null;
        try {
            while (true) {
                if (Prefs.isPaused(this)) {
                    stoppedBy = "paused";
                    break;
                }
                if (scrolls > 0 && now() >= loopEnd) {
                    stoppedBy = "budget";
                    break;
                }
                // Another app came up (the list's row opened something, a call
                // came in): stop before reading or scrolling it.
                String moved = scrolls == 0 && !late ? null : listAppStop(startPkg, windowId);
                if (moved != null) {
                    stoppedBy = moved;
                    break;
                }
                String blocked = sensitiveOnScreen();
                if (blocked != null) {
                    if (scrolls == 0) throw BridgeException.blockedApp(blocked);
                    stoppedBy = "blocked_app";
                    break;
                }

                AccessibilityNodeInfo root = windowId < 0 ? getActiveRoot() : rootOf(windowId);
                if (root == null) {
                    if (scrolls == 0) {
                        if (windowId >= 0) windowRoot(targetWin);
                        throw BridgeException.notSent("no_active_window", "No active window to read.").withScreen();
                    }
                    stoppedBy = "no_active_window";
                    break;
                }
                AccessibilityNodeInfo container;
                if (list != null) {
                    container = sameList(list, root, dir, false);
                    if (container == null) {
                        stoppedBy = "list_gone";
                        break;
                    }
                } else if (within != null) {
                    Look look = look(root, within);
                    List<Hit> c = bestQuality(look.hits);
                    container = c.isEmpty() ? null : c.get(0).node;
                    if (container == null) {
                        if (look.cut) throw new Ask.AppSlow(windowId);
                        if (scrolls == 0) throw noMatch(within, "no container matches within");
                        stoppedBy = "list_gone";
                        break;
                    }
                    // Every table and every bulleted list has the class of one that scrolls.
                    if (within.onlyClass() && !container.isScrollable() && TouchPoint.ofChrome(container)) {
                        for (Hit h : c) {
                            if (!h.node.isScrollable() || WebScroll.isPage(h.node) || ScreenTree.isSideways(h.node)) continue;
                            container = h.node;
                            break;
                        }
                    }
                    if (within.words() && !container.isScrollable() && saysOneThing(container)) {
                        AccessibilityNodeInfo around = listAround(container);
                        if (around != null) container = around;
                    }
                } else {
                    Look look = new Look(now() + patience());
                    container = pickScrollable(root, dir, null, look);
                    if (container == null && !look.cut) {
                        container = item != null ? root : isHeldStill(root) ? null : stillList(root, look = new Look(now() + patience()));
                    }
                    if (container == null && look.cut) throw new Ask.AppSlow(windowId);
                    if (container == null && scrolls == 0 && !late && drawsUntoldPage(root)) {
                        late = true;
                        awaitUntoldPage(windowId, startPkg, Math.min(LATE_PAGE_MS, loopEnd - now() - LATE_PAGE_MS));
                        continue;
                    }
                    if (container == null) {
                        if (scrolls == 0) throw noList(root);
                        stoppedBy = "list_gone";
                        break;
                    }
                }

                // One list per round, both read and scrolled: pick the inner
                // list first, then the scroller; when the scroller sits inside
                // container (e.g. a small inner list), read from that same
                // list so reading and scrolling never disagree.
                // A list that is being read is not left for one inside it before it has run out.
                AccessibilityNodeInfo body = container.equals(list) ? container : listBody(container, loopEnd);
                AccessibilityNodeInfo scroller = scrollTarget(body, dir);
                AccessibilityNodeInfo readScope = container;
                AccessibilityNodeInfo readBody = body;
                if (scroller != null && isInside(scroller, container)) {
                    readBody = scroller;
                    readScope = scroller;
                    list = scroller;
                    if (standsStill || scrollActionFor(list, dir) == 0 || isLaidOutInFull(list)) {
                        AccessibilityNodeInfo holder = holderOfCutList(list, dir);
                        if (holder != null) scroller = holder;
                    }
                }
                // Before the rows are read, and the last scroll is judged after: a page may go on by itself at any time,
                // as when more rows have come, and what it passes then is to be noticed like what a scroll passed.
                AccessibilityNodeInfo goes = scroller != null || windowId < 0 ? scroller : root;
                // Not of a slow app: the rows come first there, and the scroll asks for itself.
                LastSeen ahead = goes == null || scrolls >= maxScrolls || Ask.isSlow() ? null : LastSeen.of(goes, dir);
                List<ListRow> rows = readRows(readScope, readBody, item, group, up, sections, loopEnd, partly);
                if (last != null && last.from < 1 && last.seen != null && joint != ListMerge.PASSED) joint = Math.max(joint, last.seen.look());
                if (scrolls == 0 && scroller != null) {
                    String back = up ? "down" : "up";
                    // A web page offers every direction, always. Other lists may offer to go back from their first row, too.
                    startsMidway = isWebContentNode(scroller) ? JSONObject.NULL
                            : (Object) ((scrollActionFor(scroller, back) != 0 || list != null && (scrollActionFor(list, back) != 0
                                    || holderOfCutList(list, back) != null))
                                    && (rows.isEmpty() || !isOutermost(rows.get(0), readBody, up)));
                }
                boolean recycles = readBody.getCollectionInfo() != null, turn = false;
                if (joint == ListMerge.PASSED && answer.surelyMeets(rows, recycles) || even && joint == ListMerge.UNKNOWN) joint = ListMerge.JOINED;
                boolean mayTurn = backs > 0 && scrolls + 1 < maxScrolls && now() + 2 * READ_LIST_ROUND_MS < loopEnd;
                if (wentBack) {
                    // Between the two screens, or the one before again. Either way it goes on from here.
                    boolean meets = answer.meets(rows, recycles);
                    if (!meets && joint == ListMerge.PASSED && mayTurn) {
                        turn = true;
                        backs--;
                    } else {
                        answer.add(rows, recycles, sections::opens, meets ? ListMerge.UNKNOWN : joint);
                        even = meets && !answer.progress;
                        joint = ListMerge.JOINED;
                    }
                } else if (joint != ListMerge.JOINED && !tried && mayTurn && (joint == ListMerge.PASSED || !answer.meets(rows, recycles))) {
                    turn = tried = true;
                    backs--;
                } else {
                    answer.add(rows, recycles, sections::opens, joint);
                    if (answer.progress) joint = ListMerge.JOINED;
                    tried = false;
                }
                if (answer.full) {
                    truncated = true;
                    stoppedBy = "max_items";
                    break;
                }
                if (answer.stopped) {
                    stoppedBy = stopText != null ? "stop_on_text" : "stop_regex";
                    break;
                }
                if (scroller == null && item == null && isStillList(body) && !isHeldStill(root)) {
                    // All of it is on screen. Only its rows may still be loading.
                    before.watch = watch(windowId);
                    if (stillUntil == 0) stillUntil = restsAt(mayLoadMore(body, dir) ? MORE_ROWS_MS : READ_LIST_RECHECK_MS, before.watch);
                    if (now() < stillUntil && stillUntil < loopEnd) {
                        while (now() < stillUntil) sleep(Math.min(100, stillUntil - now()));
                        refreshCache();
                        answer = new ListAnswer(up, maxItems, stops);
                        sections = new ListSections();
                        continue;
                    }
                    if (rows.isEmpty() && within == null) throw noList(root);
                    reachedEnd = !rows.isEmpty();
                    stoppedBy = reachedEnd ? "end" : "no_progress";
                    break;
                }
                boolean retryScroll = false;
                if (turn || wentBack || wentOn && !answer.progress) {
                    stall = 0;
                } else if (!answer.progress) {
                    // The scroll showed nothing new: the end of the list, a
                    // list still loading (older messages), or a read cut
                    // short. Only a list seen unchanged after a second look
                    // (and one more scroll when there is room) is its end,
                    // and not while it still offers to scroll on.
                    if (now() >= loopEnd) {
                        stoppedBy = "budget";
                        break;
                    }
                    if (stall == 0) {
                        if (now() + READ_LIST_RECHECK_MS + 100 >= loopEnd) {
                            stoppedBy = "budget";
                            break;
                        }
                        String stop = listStop(startPkg, windowId);
                        if (stop != null) {
                            stoppedBy = stop;
                            break;
                        }
                        stall = 1;
                        long until = now() + READ_LIST_RECHECK_MS;
                        while (now() < until) sleep(Math.min(50, until - now()));
                        refreshCache();
                        if (last != null && last.from < 1) {
                            // The last scroll may have moved it only now.
                            joinStep(last, settleMode, true, loopEnd, before.watch);
                            joint = Math.max(joint, last.joint);
                        }
                        continue;
                    }
                    if (stall == 1 && scrolls < maxScrolls && now() + READ_LIST_ROUND_MS > loopEnd) {
                        // No time for the one more scroll that would tell.
                        stoppedBy = "budget";
                        break;
                    }
                    if (stall == 1 && scrolls < maxScrolls) {
                        stall = 2;
                        retryScroll = true;
                        AccessibilityNodeInfo holder = list == null ? null : holderOfCutList(list, dir);
                        if (holder != null) {
                            standsStill = true;
                            scroller = holder;
                        }
                    } else {
                        if (rows.isEmpty() || offersMore(scroller, dir, shown) && !WebScroll.standsAtEnd(scroller, dir, shown)
                                && !isOutermost(rows.get(rows.size() - 1), readBody, !up)) {
                            // Nothing readable, or a list that says it goes on: no proof that it ended.
                            stoppedBy = "no_progress";
                        } else {
                            reachedEnd = true;
                            stoppedBy = "end";
                        }
                        break;
                    }
                } else {
                    stall = 0;
                    looked = false;
                }
                if (!retryScroll && scrolls >= maxScrolls) {
                    if (scrolls > 0 && !answer.fresh && scroller != null && hasAnyScrollAction(scroller)
                            && !offersMore(scroller, dir, shown)
                            && (looked || Boolean.FALSE.equals(loadsMore(scroller, dir, shown, loopEnd, before.watch)))) {
                        reachedEnd = true;
                        stoppedBy = "end";
                        break;
                    }
                    // The list may well go on: the rows are a part of it.
                    stoppedBy = "max_scrolls";
                    truncated = true;
                    break;
                }
                if (now() + READ_LIST_ROUND_MS > loopEnd) {
                    stoppedBy = "budget";
                    break;
                }
                // Checked again right before the gesture: the read above took
                // time, and the swipe must not land on another app, a
                // protected one, or a phone paused meanwhile.
                String stop = listStop(startPkg, windowId);
                if (stop != null) {
                    stoppedBy = stop;
                    break;
                }
                // Anew for each round: what is beside it can have changed.
                before.watch = watch(windowId);

                Step step;
                try {
                    // Without a list to swipe on, stay inside the window that was asked for.
                    AccessibilityNodeInfo node = scroller != null || windowId < 0 ? scroller : root;
                    step = scrollStep(node, turn ? up ? "down" : "up" : dir,
                            scrolls == 0 && waitCursor(settleMode), retryScroll && !looked, shown, false, turn || node != goes ? null : ahead);
                    shown = step.shown;
                } catch (BridgeException e) {
                    if (failsWholeLoop(scrolls, e)) throw e.put("scrolls", scrolls);
                    stoppedBy = e.code;
                    stoppedMsg = e.getMessage();
                    break;
                }
                method = step.method;
                if (step.delivered) {
                    scrolls++;
                    at = now();
                    settledAfterScroll = false;
                }
                boolean stays = !step.delivered || Boolean.FALSE.equals(step.moved);
                wentOn = false;
                // It does not go back: read what is there now, and say that something may be missing.
                if (turn && stays) continue;
                wentBack = turn;
                if (!step.delivered || stays && !offersMore(scroller, dir, shown)) {
                    if (!looked && waits++ < READ_LIST_MAX_WAITS && mayLoadMore(scroller, dir)) {
                        // Read again after that, and scroll once more.
                        looked = true;
                        stall = 1;
                        if (loadsMore(scroller, dir, shown, loopEnd, before.watch) != null) continue;
                        stoppedBy = "budget";
                        break;
                    }
                    reachedEnd = true;
                    stoppedBy = "end";
                    break;
                }
                settleStep(step, at, settleMode, true, loopEnd, before.watch);
                settledAfterScroll = true;
                waits = 0;
                last = step;
                joint = Math.max(joint, step.joint);
                tried |= step.from > 0 && step.joint == ListMerge.PASSED; // by backToRow
                wentOn = step.seen != null && step.seen.moved() > 0;
            }
        } catch (Selector.RegexTimeout e) {
            if (scrolls == 0) throw BridgeException.notSent("invalid_regex", e.getMessage() + "; simplify the pattern.");
            stoppedBy = "invalid_regex";
        } catch (Ask.AppSlow e) {
            if (scrolls == 0 && answer.rows.isEmpty()) throw e;
            stoppedBy = "app_slow";
        }

        // Checked once more before anything read leaves the phone.
        if (Prefs.isPaused(this)) stoppedBy = "paused";
        // The rows were read from the list's own app before any change; what
        // came up after them is never captured (see return_tree below).
        String endStop;
        try {
            endStop = "paused".equals(stoppedBy) ? null : listStop(startPkg, windowId);
        } catch (Ask.AppSlow e) {
            endStop = "app_slow";
        }
        if (endStop != null && GUARD_STOPS.contains(endStop) && !GUARD_STOPS.contains(stoppedBy)) {
            stoppedBy = endStop;
        }
        JSONObject out = new JSONObject();
        out.put("outcome", scrolls > 0 ? BridgeException.SENT : BridgeException.NOT_SENT);
        out.put("scrolls", scrolls);
        if (method != null) out.put("method", method);
        if ("paused".equals(stoppedBy)) {
            // Nothing read leaves the phone once it is paused.
            out.put("error_code", "paused");
            out.put("error", "DroidPod was paused on the phone while the list was being read.");
            out.put("items", new JSONArray());
            out.put("count", 0);
            return out;
        }
        if (up) Collections.reverse(answer.rows);
        JSONArray arr = new JSONArray();
        String currentGroup = null;
        int length = 0;
        for (ListRow r : answer.rows) {
            truncated |= r.cut;
            String text = r.text();
            String desc = r.desc();
            if (r.header) {
                currentGroup = clip(text.isEmpty() ? desc : text, ROW_TEXT);
                continue;
            }
            JSONObject o = new JSONObject();
            int max = length < LONG_ROWS ? LONG_ROW_TEXT : ROW_TEXT;
            truncated |= !putPart(o, "text", text, max);
            length += Math.min(text.length(), max);
            if (!desc.isEmpty()) truncated |= !putPart(o, "desc", desc, ROW_DESC);
            if (!r.resId.isEmpty()) o.put("res_id", r.resId);
            o.put("class", r.cls);
            // Where a row was read; after a scroll another one is there.
            if (scrolls == 0) {
                Rect b = new Rect(r.bounds[0], r.bounds[1], r.bounds[2], r.bounds[3]);
                AccessibilityNodeInfo row = (AccessibilityNodeInfo) r.view;
                Visibility.clip(row, b);
                // A tap on one behind the taskbar would open another app.
                ScreenTree.putBounds(o, b, Visibility.isOffscreen(row) || !row.isVisibleToUser());
            }
            if (currentGroup != null) o.put("group", currentGroup);
            arr.put(o);
        }
        out.put("items", arr);
        out.put("count", arr.length());
        out.put("reached_end", reachedEnd);
        if (!Boolean.FALSE.equals(startsMidway)) out.put("starts_midway", startsMidway);
        putStop(out, stoppedBy, stoppedMsg);
        out.put("truncated", truncated || !answer.gaps.isEmpty() || partly[0]);
        if (!answer.gaps.isEmpty()) out.put("rows_skipped", true).put("skipped_between", gapsJson(answer.gaps, up));
        if (partly[0]) out.put("app_slow", true);
        if (!GUARD_STOPS.contains(stoppedBy)) {
            putUnread(out, sections.unread);
            putInner(out, sections.inner);
        }
        out.put("package", startPkg);
        if (p.optBoolean("return_tree", false)) {
            if (endStop != null || "app_changed".equals(stoppedBy) || "window_gone".equals(stoppedBy) || GUARD_STOPS.contains(stoppedBy)) {
                // Never capture what came up instead of the list: another
                // app, a protected one, or DroidPod's own screen.
                out.put("screen_skipped", endStop != null ? endStop : stoppedBy);
            } else {
                JSONObject tp = new JSONObject(p.toString());
                tp.put("return_tree", true);
                finishAction(out, before, at, tp, settledAfterScroll);
            }
        }
        return out;
    }

    /**
     * Why read_list must not touch or capture the screen now, or null: the
     * phone was paused, another app came up, a protected app or DroidPod's
     * own screen is showing.
     */
    private String listStop(String startPkg, int windowId) {
        if (Prefs.isPaused(this)) return "paused";
        String moved = listAppStop(startPkg, windowId);
        return moved != null ? moved : stepStop();
    }

    /** Whether the list's app is still where it was: in the window with this id, or in front without one (-1). */
    private String listAppStop(String startPkg, int windowId) {
        if (!isScreenOn()) return "screen_off"; // a system bar is all that is in front then
        if (windowId < 0) return eq(foregroundPackage(), startPkg) ? null : "app_changed";
        AccessibilityWindowInfo w = windowById(windowId);
        return w == null ? "window_gone" : hasContent(w) && eq(windowPackage(w), startPkg) ? null : "app_changed";
    }

    /** Why the next input of a loop must not go out (paused, locked, a protected screen), or null. */
    private String stepStop() {
        if (Prefs.isPaused(this)) return "paused";
        try {
            guardInput(false);
            guardScreen(true);
        } catch (BridgeException e) {
            return e.code;
        }
        return null;
    }

    private JSONObject coordinateSwipe(JSONObject p) throws Exception {
        SettleMode settleMode = parseSettle(p, true);
        Integer x1 = strictInt(p, "x1", true), y1 = strictInt(p, "y1", true),
                x2 = strictInt(p, "x2", true), y2 = strictInt(p, "y2", true);
        if (x1 == null || y1 == null || x2 == null || y2 == null) {
            throw BridgeException.notSent("invalid_args", "A coordinate swipe needs x1, y1, x2 and y2.");
        }
        int duration = boundedInt(p, "duration_ms", 300, 50, 3000, true);
        guardInput(true);
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        Screenshot.ScreenContext ctx = screenContextFor(targetWin);
        Aim aim = new Aim(false, false);
        aim.coordinatesOf(p);
        String space = inputSpace(p, targetWin);
        if ("window".equals(space)) {
            if (hasValue(p, "screenshot_id")) {
                throw BridgeException.notSent("invalid_args", "screenshot_id requires coord_space \"screenshot\".");
            }
            int[] a = windowPoint(targetWin, x1, y1);
            int[] b = windowPoint(targetWin, x2, y2);
            x1 = a[0]; y1 = a[1]; x2 = b[0]; y2 = b[1];
        } else {
            Screenshot shot = Screenshot.forCoordinates(lastScreenshotFor(p), p, p, ctx);
            if (shot != null) {
                int[] start = shot.map(x1, y1);
                int[] end = shot.map(x2, y2);
                x1 = start[0];
                y1 = start[1];
                x2 = end[0];
                y2 = end[1];
            }
            for (int[] pt : new int[][] {{x1, y1}, {x2, y2}}) {
                if (pt[0] < 0 || pt[1] < 0 || pt[0] >= ctx.width || pt[1] >= ctx.height) {
                    throw BridgeException.notSent("out_of_bounds", "(" + pt[0] + "," + pt[1]
                            + ") is outside the " + ctx.width + "x" + ctx.height + " screen.");
                }
                requireInsideWindow(targetWin, pt[0], pt[1]);
            }
        }
        aimCursor(x1, y1, waitCursor(settleMode));
        aim.given(x1, y1).at(x1, y1, targetWin != null ? targetWin.getId() : -1);
        Snapshot before = snapshotFor(targetWin);
        cursorDrag(x1, y1, x2, y2, duration);
        long at = now();
        requireCompleted(swipe(x1, y1, x2, y2, duration, aim));
        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("method", "gesture_swipe_xy");
        out.put("duration_ms", duration);
        finishAction(out, before, now(), p);
        return out;
    }

    // ---------------------------------------------------------------- drag & pinch

    static int boundedInt(JSONObject p, String key, int def, int min, int max, boolean input)
            throws BridgeException {
        Integer n = strictInt(p, key, input);
        if (n == null) return def;
        if (n >= min && n <= max) return n;
        String msg = key + " must be an integer from " + min + " to " + max + ".";
        throw input ? BridgeException.notSent("invalid_args", msg) : BridgeException.failed("invalid_args", msg);
    }

    /** The target that end ("from" or "to") names. phone_drag has a node_id for each end, which the general hint does not know. */
    private AccessibilityNodeInfo dragTarget(Selector sel, String end, JSONObject p) throws Exception {
        try {
            return resolveSelector(sel, false, false, p);
        } catch (BridgeException e) {
            if ("ambiguous_selector".equals(e.code)) {
                e.put("hint", "Several match the " + ("from".equals(end) ? "start" : "end") + " (" + end + "). Call again with "
                        + end + "_node_id set to one of candidates[].node_id.");
            }
            throw e;
        }
    }

    private Selector dragSelector(JSONObject p, String key) throws BridgeException {
        if (!p.has(key)) return null;
        if (p.isNull(key)) {
            throw BridgeException.notSent("invalid_args",
                    key + " must be a selector object or non-blank text.");
        }
        Object v = p.opt(key);
        if (v instanceof JSONObject) {
            JSONObject vo = (JSONObject) v;
            validateOptions(vo, SELECTOR_KEYS, true, "phone_drag." + key, null);
            Selector s = selectorFrom(vo, true);
            if (s == null) {
                throw BridgeException.notSent("invalid_args",
                        key + " needs a key: text, desc, hint, text_regex, res_id, class, editable or clickable.");
            }
            return s;
        }
        if (v instanceof String && !Selector.blank((String) v)) {
            try {
                return selectorFrom(new JSONObject().put("text", v));
            } catch (BridgeException e) {
                throw e;
            } catch (Exception e) {
                throw BridgeException.notSent("invalid_args", key + " is invalid.");
            }
        }
        throw BridgeException.notSent("invalid_args",
                key + " must be a selector object or non-blank text.");
    }

    public JSONObject drag(JSONObject p) throws Exception {
        validateOptions(p, DRAG_KEYS, true, "phone_drag", null);
        SettleMode settleMode = parseSettle(p, true);
        Integer fromNodeId = strictInt(p, "from_node_id", true);
        Selector fromSel = dragSelector(p, "from");
        Integer x1 = strictInt(p, "x1", true), y1 = strictInt(p, "y1", true);
        boolean fromByNode = fromNodeId != null || fromSel != null;
        if ((fromNodeId != null && fromSel != null) || (fromByNode && (x1 != null || y1 != null))) {
            throw BridgeException.notSent("invalid_args",
                    "Specify drag start using one of from_node_id, from, or x1/y1.");
        }
        if (!fromByNode && (x1 == null || y1 == null)) {
            throw BridgeException.notSent("invalid_args",
                    "Provide a drag start: from_node_id, from selector, or x1 and y1.");
        }

        Integer toNodeId = strictInt(p, "to_node_id", true);
        Selector toSel = dragSelector(p, "to");
        Integer x2 = strictInt(p, "x2", true), y2 = strictInt(p, "y2", true);
        boolean toByNode = toNodeId != null || toSel != null;
        if ((toNodeId != null && toSel != null) || (toByNode && (x2 != null || y2 != null))) {
            throw BridgeException.notSent("invalid_args",
                    "Specify drag end using one of to_node_id, to, or x2/y2.");
        }
        if (!toByNode && (x2 == null || y2 == null)) {
            throw BridgeException.notSent("invalid_args",
                    "Provide a drag end: to_node_id, to selector, or x2 and y2.");
        }

        boolean usesCoords = !fromByNode || !toByNode;
        if (!usesCoords && (!p.isNull("coord_space") || !p.isNull("screenshot_id"))) {
            throw BridgeException.notSent("invalid_args",
                    "Use coord_space and screenshot_id only with x1/y1 or x2/y2.");
        }
        int[][] way = wayPoints(p);
        if (way.length > 0 && (fromByNode || toByNode)) {
            throw BridgeException.notSent("invalid_args", "via needs x1, y1, x2 and y2.");
        }
        int holdMs = boundedInt(p, "hold_ms", dragHoldMs(), 0, 3000, true);
        int durationMs = boundedInt(p, "duration_ms", 500, 50, 5000, true);
        guardInput(false);
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        Screenshot.ScreenContext ctx = screenContextFor(targetWin);
        Aim aim = new Aim(!usesCoords, false);
        aim.coordinatesOf(p);
        String space = usesCoords ? inputSpace(p, targetWin) : null;
        if (usesCoords && "window".equals(space) && hasValue(p, "screenshot_id")) {
            throw BridgeException.notSent("invalid_args", "screenshot_id requires coord_space \"screenshot\".");
        }
        Screenshot shot = usesCoords && !"window".equals(space)
                ? Screenshot.forCoordinates(lastScreenshotFor(p), p, p, ctx) : null;

        JSONObject out = new JSONObject();
        int sx, sy, fromWinId = -1;
        if (fromByNode) {
            AccessibilityNodeInfo fromNode = inNamed(targetWin, fromNodeId != null
                    ? resolveNode(fromNodeId)
                    : dragTarget(fromSel, "from", p), fromNodeId != null);
            fromNode = whenEnabled(fromNode, "The drag start target", null);
            TouchPoint from = touchPoint(fromNode, null, TouchPoint.ofChrome(fromNode), true);
            if (from == null) {
                throw BridgeException.notSent("not_visible", "The drag start target is off screen.").withScreen();
            }
            requireUncovered(from, targetWin, p);
            if (isWebContentNode(fromNode)) putRival(out, from);
            sx = from.x;
            sy = from.y;
            fromWinId = fromNode.getWindowId();
        } else {
            if ("window".equals(space)) {
                int[] mapped = windowPoint(targetWin, x1, y1);
                sx = mapped[0];
                sy = mapped[1];
            } else if (shot != null) {
                int[] mapped = shot.map(x1, y1);
                sx = mapped[0];
                sy = mapped[1];
            } else {
                sx = x1;
                sy = y1;
            }
            if (sx < 0 || sy < 0 || sx >= ctx.width || sy >= ctx.height) {
                throw BridgeException.notSent("out_of_bounds",
                        "(" + sx + "," + sy + ") is outside the " + ctx.width + "x" + ctx.height + " screen.");
            }
            requireInsideWindow(targetWin, sx, sy);
            if (targetWin != null) fromWinId = targetWin.getId();
        }

        // The handle of a pop-up window has a small window of its own, and the way to go is longer than that.
        boolean pullsWindow = targetWin != null && !fromByNode && targetWin.getType() != AccessibilityWindowInfo.TYPE_APPLICATION;
        int ex, ey, toWinId = -1;
        if (toByNode) {
            AccessibilityNodeInfo toNode = inNamed(targetWin, toNodeId != null
                    ? resolveNode(toNodeId)
                    : dragTarget(toSel, "to", p), toNodeId != null);
            Rect r = visibleBounds(toNode);
            if (r == null) {
                throw BridgeException.notSent("not_visible", "The drag end target is off screen.").withScreen();
            }
            ex = r.centerX();
            ey = r.centerY();
            toWinId = toNode.getWindowId();
        } else {
            if ("window".equals(space)) {
                int[] mapped = pullsWindow ? new int[] {boundsOf(targetWin).left + x2, boundsOf(targetWin).top + y2} : windowPoint(targetWin, x2, y2);
                ex = mapped[0];
                ey = mapped[1];
            } else if (shot != null) {
                int[] mapped = shot.map(x2, y2);
                ex = mapped[0];
                ey = mapped[1];
            } else {
                ex = x2;
                ey = y2;
            }
            if (ex < 0 || ey < 0 || ex >= ctx.width || ey >= ctx.height) {
                throw BridgeException.notSent("out_of_bounds",
                        "(" + ex + "," + ey + ") is outside the " + ctx.width + "x" + ctx.height + " screen.");
            }
            if (!pullsWindow) requireInsideWindow(targetWin, ex, ey);
            if (targetWin != null) toWinId = pullsWindow ? ANYWHERE : targetWin.getId();
        }

        List<int[]> via = new ArrayList<>();
        int[] last = {sx, sy};
        double length = 0;
        for (int[] point : way) {
            int[] at = "window".equals(space) && !pullsWindow ? windowPoint(targetWin, point[0], point[1])
                    : "window".equals(space) ? new int[] {boundsOf(targetWin).left + point[0], boundsOf(targetWin).top + point[1]}
                    : shot != null ? shot.map(point[0], point[1]) : point;
            if (at[0] < 0 || at[1] < 0 || at[0] >= ctx.width || at[1] >= ctx.height) {
                throw BridgeException.notSent("out_of_bounds",
                        "(" + at[0] + "," + at[1] + ") is outside the " + ctx.width + "x" + ctx.height + " screen.");
            }
            if (!pullsWindow) requireInsideWindow(targetWin, at[0], at[1]);
            if (Arrays.equals(at, last)) continue;
            via.add(at);
            length += Math.hypot(at[0] - last[0], at[1] - last[1]);
            last = at;
        }
        if (via.isEmpty() && sx == ex && sy == ey) {
            throw BridgeException.notSent("invalid_args",
                    "Start and end points must differ; use phone_click with long_click:true to press in place.");
        }
        // Android tells the app of a finger about every 10 ms: a long way that is quick loses its corners.
        if (!via.isEmpty() && !hasValue(p, "duration_ms")) {
            durationMs = (int) Math.max(500, Math.min(3000, length + Math.hypot(ex - last[0], ey - last[1])));
        }

        aimCursor(sx, sy, waitCursor(settleMode));
        if (!fromByNode) aim.given(sx, sy);
        if (!toByNode) aim.given(ex, ey);
        int divider = !fromByNode && (targetWin == null || targetWin.getType() == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER)
                ? dividerAt(sx, sy) : -1;
        if (divider >= 0) {
            // A quicker one is a throw to Android: the divider stays or stops elsewhere.
            if (!hasValue(p, "duration_ms")) durationMs = 2000;
            aim.at(sx, sy, divider);
            toWinId = ANYWHERE;
        } else if (toWinId == ANYWHERE) {
            aim.at(sx, sy, fromWinId);
        } else {
            aim.at(sx, sy, fromWinId).at(ex, ey, toWinId);
        }
        Snapshot before = snapshotFor(targetWin);
        if (targetWin == null && fromWinId == toWinId) before.watch = watch(fromWinId);
        String places = divider < 0 ? null : AppWindows.list(appWindows(windowsSafe()));
        dragGesture(sx, sy, via, ex, ey, toWinId, holdMs, durationMs, aim);
        out.put("outcome", BridgeException.SENT);
        out.put("method", holdMs > 0 ? "gesture_long_drag" : "gesture_drag");
        out.put("x1", sx);
        out.put("y1", sy);
        out.put("x2", ex);
        out.put("y2", ey);
        out.put("hold_ms", holdMs);
        out.put("duration_ms", durationMs);
        if (places != null && wantsSettle(p, settleMode)) {
            Ask.result(out); // it went out, whatever an app that is slow to take its new size does now
            awaitPlaces(places, settleMode);
        }
        finishMoved(out, before, p);
        return out;
    }

    /** The points of {@code via} as the caller gave them. */
    private static int[][] wayPoints(JSONObject p) throws BridgeException {
        if (!p.has("via")) return new int[0][];
        JSONArray list = p.optJSONArray("via");
        if (list == null || list.length() == 0 || list.length() > 100) {
            throw BridgeException.notSent("invalid_args", "via must be an array of 1 to 100 points {x,y}.");
        }
        int[][] out = new int[list.length()][];
        for (int i = 0; i < out.length; i++) {
            JSONObject at = list.optJSONObject(i);
            Integer x = at == null ? null : strictInt(at, "x", true), y = at == null ? null : strictInt(at, "y", true);
            if (x == null || y == null) throw BridgeException.notSent("invalid_args", "via[" + i + "] must be a point {x,y}.");
            out[i] = new int[] {x, y};
        }
        return out;
    }

    /**
     * Android gives the two apps of a split screen their new places only after the finger has left the divider, and later
     * still beside a heavy page. One that jumps back to where it was changes nothing.
     */
    private void awaitPlaces(String before, SettleMode mode) {
        long end = now() + Math.min(changeWaitMs(mode), Ask.left() - TREE_RESERVE_MS);
        refreshCache();
        while (now() < end && before.equals(AppWindows.list(appWindows(windowsSafe())))) {
            sleep(50);
            refreshCache();
        }
    }

    public JSONObject pinch(JSONObject p) throws Exception {
        validateOptions(p, PINCH_KEYS, true, "phone_pinch", null);
        SettleMode settleMode = parseSettle(p, true);
        Object scaleObj = p.opt("scale");
        double scale = scaleObj instanceof Number ? ((Number) scaleObj).doubleValue() : Double.NaN;
        if (Double.isNaN(scale) || Double.isInfinite(scale) || scale < 0.1 || scale > 10.0
                || scale == 1.0) {
            throw BridgeException.notSent("invalid_args",
                    "scale must be a number from 0.1 to 10.0 and not equal to 1.0 (>1 zooms in, <1 zooms out).");
        }
        int durationMs = boundedInt(p, "duration_ms", 400, 100, 2000, true);
        Integer nodeId = strictInt(p, "node_id", true);
        Integer centerX = strictInt(p, "center_x", true);
        Integer centerY = strictInt(p, "center_y", true);
        boolean hasCenter = centerX != null || centerY != null;
        if (nodeId != null && hasCenter) {
            throw BridgeException.notSent("invalid_args", "Use either node_id or center_x/center_y, not both.");
        }
        if (hasCenter && (centerX == null || centerY == null)) {
            throw BridgeException.notSent("invalid_args", "Provide both center_x and center_y.");
        }
        if (!hasCenter && (!p.isNull("coord_space") || !p.isNull("screenshot_id"))) {
            throw BridgeException.notSent("invalid_args",
                    "Use coord_space and screenshot_id only with center_x and center_y.");
        }
        guardInput(false);
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        Screenshot.ScreenContext ctx = screenContextFor(targetWin);
        Aim aim = new Aim(!hasCenter, false);
        aim.coordinatesOf(p);
        Rect usable = new Rect(0, 0, ctx.width, ctx.height);
        if (targetWin != null && !usable.intersect(boundsOf(targetWin))) usable.setEmpty();
        List<AccessibilityWindowInfo> ws = windowsSafe();
        for (AccessibilityWindowInfo w : ws) {
            Rect b = boundsOf(w);
            if (PinchArea.isBar(w.getType(), b, ctx.width, ctx.height)) PinchArea.cutBar(usable, b, ctx.height);
        }
        Rect ime = imeBounds(ws);

        int cx, cy, winId = targetWin != null ? targetWin.getId() : -1;
        if (nodeId != null) {
            AccessibilityNodeInfo node = inNamed(targetWin, resolveNode(nodeId), true);
            Rect r = visibleBounds(node);
            boolean there = r != null && r.intersect(usable);
            if (there) PinchArea.cutKeyboard(r, ime, null);
            if (!there || r.width() < 40 || r.height() < 40) {
                throw BridgeException.notSent("no_pinch_area",
                        "Not enough visible space inside node_id " + nodeId + " to pinch.").withScreen();
            }
            usable.set(r);
            cx = usable.centerX();
            cy = usable.centerY();
            winId = node.getWindowId();
        } else if (hasCenter) {
            String space = inputSpace(p, targetWin);
            if ("window".equals(space)) {
                if (hasValue(p, "screenshot_id")) {
                    throw BridgeException.notSent("invalid_args", "screenshot_id requires coord_space \"screenshot\".");
                }
                int[] mapped = windowPoint(targetWin, centerX, centerY);
                cx = mapped[0];
                cy = mapped[1];
            } else {
                Screenshot shot = Screenshot.forCoordinates(lastScreenshotFor(p), p, p, ctx);
                if (shot != null) {
                    int[] mapped = shot.map(centerX, centerY);
                    cx = mapped[0];
                    cy = mapped[1];
                } else {
                    cx = centerX;
                    cy = centerY;
                }
                if (cx < 0 || cy < 0 || cx >= ctx.width || cy >= ctx.height) {
                    throw BridgeException.notSent("out_of_bounds",
                            "(" + cx + "," + cy + ") is outside the " + ctx.width + "x" + ctx.height + " screen.");
                }
                requireInsideWindow(targetWin, cx, cy);
            }
            PinchArea.cutKeyboard(usable, ime, cy);
        } else {
            // The app in use: the middle of a split screen is its divider, with one finger in each app.
            for (AccessibilityWindowInfo w : ws) {
                if (targetWin != null || !w.isActive() || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                if (!usable.intersect(boundsOf(w))) usable.setEmpty();
            }
            PinchArea.cutKeyboard(usable, ime, null);
            if (!PinchArea.fits(usable)) {
                throw BridgeException.notSent("no_pinch_area",
                        "There is no room to pinch outside the keyboard.").withScreen();
            }
            cx = usable.centerX();
            cy = usable.centerY();
        }

        if (nodeId == null) {
            Rect zoomed = pinchedPart(targetWin, ws, cx, cy, usable);
            // A point the caller chose stays: at the edge of a map there is no room, whatever is beside it.
            if (hasCenter || PinchArea.hasRoom(zoomed, cx, cy)) usable = zoomed;
        }
        if (!PinchArea.hasRoom(usable, cx, cy)) {
            throw BridgeException.notSent("no_pinch_area", "Not enough unobstructed space around (" + cx + "," + cy
                    + ") to pinch.").put("area", boundsJson(usable)).withScreen();
        }

        int maxAxis = PinchArea.maxAxis(usable, cx, cy);
        int minAxis = PinchArea.minAxis(usable);
        int anchor = Math.min(maxAxis, Math.max(minAxis, Math.min(usable.width(), usable.height()) * 14 / 100));
        int startAxis, endAxis;
        if (scale > 1.0) {
            startAxis = Math.max(minAxis, Math.min(anchor, (int) Math.round(maxAxis / scale)));
            endAxis = Math.min(maxAxis, Math.max(startAxis + 12, (int) Math.round(startAxis * scale)));
        } else {
            double inv = 1.0 / scale;
            endAxis = Math.max(minAxis, Math.min(anchor, (int) Math.round(maxAxis / inv)));
            startAxis = Math.min(maxAxis, Math.max(endAxis + 12, (int) Math.round(endAxis * inv)));
        }

        int f1x1 = cx - startAxis, f1y1 = cy - startAxis;
        int f1x2 = cx - endAxis, f1y2 = cy - endAxis;
        int f2x1 = cx + startAxis, f2y1 = cy + startAxis;
        int f2x2 = cx + endAxis, f2y2 = cy + endAxis;

        aimCursor(cx, cy, waitCursor(settleMode));
        if (hasCenter) aim.given(cx, cy);
        for (int[] pt : new int[][] {{f1x1, f1y1}, {f1x2, f1y2}, {f2x1, f2y1}, {f2x2, f2y2}}) {
            aim.at(pt[0], pt[1], winId);
        }
        aim.around(cx, cy);
        Snapshot before = snapshotFor(targetWin);
        if (targetWin == null) before.watch = watch(winId);
        cursorPress(cx, cy, durationMs);
        requireCompleted(pinchGesture(f1x1, f1y1, f1x2, f1y2, f2x1, f2y1, f2x2, f2y2, durationMs, aim));

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("method", "gesture_pinch");
        out.put("direction", scale > 1.0 ? "zoom_in" : "zoom_out");
        out.put("scale", scale);
        double reached = (double) endAxis / startAxis;
        boolean other = Math.abs(reached / scale - 1) > 0.1;
        if (other) out.put("reached_scale", Math.round(reached * 100) / 100.0);
        out.put("center_x", cx);
        out.put("center_y", cy);
        out.put("fingers", new JSONArray().put(new JSONArray().put(f1x1).put(f1y1)).put(new JSONArray().put(f2x1).put(f2y1)));
        out.put("duration_ms", durationMs);
        finishMoved(out, before, p);
        // In a small view the least movement can also be more than was asked for.
        if (other && (scale > 1.0 ? reached < scale : reached > scale) && !out.has("window_gone")
                && (!out.has("hint") || Arrays.asList(UNCHANGED_HINT, BLANK_PAGE_HINT, HIDDEN_PAGE_HINT).contains(out.opt("hint")))) {
            out.put("hint", "The fingers had no room for more: pinch again to go on, or center farther from the edge.");
        }
        return out;
    }

    /** The part of area that belongs to the app window under a pinch at (x, y), and in it to the view that is zoomed. */
    private Rect pinchedPart(AccessibilityWindowInfo target, List<AccessibilityWindowInfo> ws, int x, int y, Rect area) {
        AccessibilityWindowInfo under = target;
        for (AccessibilityWindowInfo w : ws) { // topmost first
            if (under != null) break;
            if (!isAccessoryBarWindow(w) && windowContains(w, x, y)) under = w;
        }
        if (under == null || under.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return area;
        Rect part = boundsOf(under);
        if (!part.intersect(area) || !PinchArea.fits(part)) return area;
        Rect view = PinchArea.viewAt(Ask.root(under), x, y, part);
        return view != null ? view : part;
    }

    // ---------------------------------------------------------------- special keys

    private static int editorKeyCode(String key) {
        switch (key) {
            case "enter": return KeyEvent.KEYCODE_ENTER;
            case "backspace": return KeyEvent.KEYCODE_DEL;
            case "delete": return KeyEvent.KEYCODE_FORWARD_DEL;
            case "tab": return KeyEvent.KEYCODE_TAB;
            case "escape": return KeyEvent.KEYCODE_ESCAPE;
            case "move_home": return KeyEvent.KEYCODE_MOVE_HOME;
            case "move_end": return KeyEvent.KEYCODE_MOVE_END;
            case "page_up": return KeyEvent.KEYCODE_PAGE_UP;
            case "page_down": return KeyEvent.KEYCODE_PAGE_DOWN;
            case "dpad_up": return KeyEvent.KEYCODE_DPAD_UP;
            case "dpad_down": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "dpad_left": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "dpad_right": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "undo": case "redo": return KeyEvent.KEYCODE_Z;
            default: return 0;
        }
    }

    /** What is held down with it: text fields, browsers and editors in web pages all know these two. */
    private static int editorKeyMeta(String key) {
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        return "undo".equals(key) ? ctrl : "redo".equals(key) ? ctrl | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON : 0;
    }

    private static int globalDpadAction(String key) {
        if (Build.VERSION.SDK_INT < 33) return 0;
        switch (key) {
            case "dpad_up": return GLOBAL_ACTION_DPAD_UP;
            case "dpad_down": return GLOBAL_ACTION_DPAD_DOWN;
            case "dpad_left": return GLOBAL_ACTION_DPAD_LEFT;
            case "dpad_right": return GLOBAL_ACTION_DPAD_RIGHT;
            case "dpad_center": return GLOBAL_ACTION_DPAD_CENTER;
            default: return 0;
        }
    }

    /** The window of the text editor that takes the keys, once that is certain and it is no password field; else -1. */
    private int verifiedEditor(AccessibilityNodeInfo focused, ImeEditor editor, AccessibilityWindowInfo targetWin, long deadline)
            throws BridgeException {
        if (focused != null) {
            if (isPasswordNode(focused)) {
                throw BridgeException.notSent("ime_password", "Cannot send keys to a password field.");
            }
            ShadeRows.refuse(this, focused);
            if (isProtectedNode(focused)) throw BridgeException.blockedApp(str(focused.getPackageName()));
            if (BridgeService.PACKAGE.equals(str(focused.getPackageName()))) {
                throw BridgeException.guarded("protected_ui", "DroidPod cannot be operated remotely.");
            }
            // The keyboard may be in another window now, and is brought here right before the keys.
            if (targetWin != null) return targetWin.getId();
            if (editor == null) return -1;
            if (editor.password) {
                throw BridgeException.notSent("ime_password", "Cannot send keys to a password field.");
            }
            return editor.pkg != null && editor.pkg.equals(str(focused.getPackageName()))
                    && editorWindow(editor, focused.getWindowId(), false) ? focused.getWindowId() : -1;
        }
        AccessibilityNodeInfo root = targetWin == null ? getActiveRoot() : windowRoot(targetWin);
        boolean[] passwordVisible = {false};
        boolean complete = walk(root, n -> {
            if (isPasswordNode(n)) passwordVisible[0] = true;
            return true;
        }, deadline);
        if (editor != null && editor.password && targetWin == null) {
            throw BridgeException.notSent("ime_password", "Cannot send keys to a password field.");
        }
        return complete && !passwordVisible[0] && editor != null && root != null
                && editorWindow(editor, root.getWindowId(), true)
                && editor.pkg.equals(str(root.getPackageName())) ? root.getWindowId() : -1;
    }

    public JSONObject pressKey(JSONObject p, long deadline) throws Exception {
        validateOptions(p, KEY_KEYS, true, "phone_key", null);
        parseSettle(p, true);
        String key = p.optString("key", "");
        boolean selectAll = "select_all".equals(key), selectText = "select_text".equals(key);
        String part = optStr(p, "text");
        Integer index = strictInt(p, "index", true);
        int keyCode = editorKeyCode(key);
        int dpadAction = globalDpadAction(key);
        boolean isDpad = "dpad_up".equals(key) || "dpad_down".equals(key)
                || "dpad_left".equals(key) || "dpad_right".equals(key) || "dpad_center".equals(key);
        if (!selectAll && !selectText && keyCode == 0 && !isDpad) {
            throw BridgeException.notSent("invalid_args", "Unsupported key: " + key);
        }
        if (selectText ? part == null || part.isEmpty() : part != null || index != null) {
            throw BridgeException.notSent("invalid_args", "select_text needs text, the part to select. Other keys take neither text nor index: use phone_type to enter text.");
        }
        int repeat = boundedInt(p, "repeat", 1, 1, 20, true);
        if ((selectAll || selectText) && repeat != 1) {
            throw BridgeException.notSent("invalid_args", key + " cannot be repeated.");
        }
        AccessibilityWindowInfo targetWin = targetWindow(p, true);
        if (targetWin != null && "dpad_center".equals(key)) {
            throw BridgeException.notSent("invalid_args", "dpad_center works on the whole screen and takes no window.");
        }
        guardInput(false);
        if (Build.VERSION.SDK_INT < 33) {
            // Android 13 is the first version with an IME connection to send keys through.
            // Below it, the field and the keyboard carry what they can: enter through the
            // field's own IME action, backspace by rewriting the field's text.
            return pressKeyInField(p, key, repeat, targetWin, deadline);
        }

        AccessibilityNodeInfo field;
        ImeEditor editor;
        int editorWindowId;
        for (int slept = 0; ; slept += 50) {
            field = targetWin == null ? focusedInput() : focusedInput(windowRoot(targetWin));
            editor = currentEditor;
            editorWindowId = verifiedEditor(field, editor, targetWin, deadline);
            // Without a field a d-pad key moves the focus of the screen.
            if (editorWindowId < 0 && !isDpad && focusMayCome(targetWin, slept)) continue;
            if (slept > 0) recheckScreen();
            break;
        }
        AccessibilityNodeInfo focused = field;
        boolean verifiedEditor = editorWindowId >= 0;

        Snapshot before = snapshotFor(targetWin);
        long at = now();
        int sent = 0;
        String stoppedBy = null;
        String stoppedMsg = null;
        String method;

        if ("dpad_center".equals(key) || (isDpad && !verifiedEditor && targetWin == null)) {
            method = "global_dpad";
            for (int i = 0; i < repeat; i++) {
                if (i > 0) {
                    String stop = stepStop();
                    if (stop != null) {
                        stoppedBy = stop;
                        break;
                    }
                    if (now() >= deadline) {
                        stoppedBy = "budget";
                        break;
                    }
                }
                at = now();
                // It presses whatever the other d-pad keys moved the focus to.
                if ("dpad_center".equals(key)) {
                    try {
                        ShadeRows.refuse(this, focusedView());
                    } catch (BridgeException ex) {
                        if (sent == 0) throw ex;
                        stoppedBy = ex.code;
                        stoppedMsg = ex.getMessage();
                        break;
                    }
                }
                InputPauseGuard.beforeInput(this);
                if (!performGlobalAction(dpadAction)) {
                    if (sent == 0) {
                        throw BridgeException.notSent("global_action_failed",
                                "The system refused the " + key + " action.");
                    }
                    stoppedBy = "global_action_failed";
                    stoppedMsg = "The system refused the " + key + " action.";
                    break;
                }
                sent++;
                if (i + 1 < repeat) {
                    sentSoFar(new JSONObject().put("key", key).put("method", method).put("sent_count", sent));
                    sleep(30);
                }
            }
        } else {
            if (!verifiedEditor) {
                throw BridgeException.notSent("no_focused_field",
                                "No active text editor is ready for key input.")
                        .put("hint", isDpad ? "Without a text field, this key moves the focus of the whole screen: call without window."
                                + " If that is busy, click what you need instead."
                                : focused != null ? "The field has the focus, but its keyboard is closed: click the field, then repeat the call."
                                        + ("enter".equals(key) ? " phone_type with submit:true types and presses Enter in one call." : "")
                                : "Focus a non-password text field and wait for the keyboard before sending editor keys.")
                        .withScreen();
            }
            boolean byKeys = selectAll && focused != null && TouchPoint.ofChrome(focused) && hasNoPlace(focused) && EditorText.blank(realText(focused));
            method = selectAll && !byKeys ? "ime_context_action" : selectText ? "ime_select" : "ime_key";
            // The session names only its app: the text tells that it is this field.
            AccessibilityNodeInfo shows = !selectText ? null : focused != null ? focused
                    : noteBody(targetWin == null ? focusedView() : focusedView(targetWin.getId()));
            boolean turn = targetWin != null && takeTurn(), checked = false;
            try {
                if (focused != null) {
                    // Right after phone_type the app may have closed the connection that Android still names.
                    int windowId = editorWindowId;
                    ImeEditor open = answeringEditor(focused, null, turn, e -> checkEditor(e, windowId, focused, deadline, false));
                    if (open != null) {
                        editor = open;
                        checked = true;
                    } else if (targetWin != null) {
                        throw BridgeException.notSent("no_focused_field", "The keyboard is not in this window.")
                                .put("hint", sameAppBeside(focused)
                                        ? "The keys could reach the other window of the same app. Show this window alone, then repeat the call."
                                        : "Tap the field in this window so that the keyboard opens, then repeat the call.")
                                .withScreen();
                    }
                }
                // In a field of several lines it is a new line, which the tree need not show, unless the field names an action for it.
                boolean submits = !editor.multiline || isRealImeAction(editor.action) && !editor.noEnter;
                if ("enter".equals(key) && repeat == 1 && submits && focused != null && isWebContentNode(focused)) {
                    notePageSubmit(focused, before, p);
                    checked = false;
                }
                for (int i = 0; i < repeat; i++) {
                    try {
                        if (i > 0 || !checked) checkEditor(editor, editorWindowId, focused, deadline, false);
                    } catch (BridgeException ex) {
                        if (sent == 0) throw ex;
                        stoppedBy = ex.code;
                        stoppedMsg = ex.getMessage();
                        break;
                    }
                    at = now();
                    try {
                        // What a page draws itself is not in the field: the page selects that, when it hears of the keys.
                        if (selectAll && byKeys) editor.sendKey(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
                        else if (selectAll) editor.selectAllOnly();
                        else if (selectText) {
                            ImeEditor e = editor;
                            int windowId = editorWindowId;
                            e.selectPart(part, index, shows == null ? null : realText(shows), () -> checkEditor(e, windowId, focused, deadline, false));
                        } else editor.sendKey(keyCode, editorKeyMeta(key));
                    } catch (BridgeException ex) {
                        if (sent > 0) ex.put("sent_count", sent);
                        throw ex;
                    }
                    sent++;
                    if (i + 1 < repeat) {
                        sentSoFar(new JSONObject().put("key", key).put("method", method).put("sent_count", sent));
                        sleep(30);
                    }
                }
            } finally {
                if (turn) gestureLock.unlock();
            }
        }

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("key", key);
        out.put("method", method);
        if (selectText) out.put("selected", clip(part, 200));
        else out.put("sent_count", sent);
        if (stoppedBy != null) putStop(out, stoppedBy, stoppedMsg);
        Capture cap = finishAction(out, before, at, p, false);
        if (before.click != null) tellUnchanged(out, before, cap, p);
        return out;
    }

    /**
     * phone_key on Android 9–12, where there is no IME connection to send keys through.
     *
     * Only the two keys the field itself can carry are offered: `enter`, through the field's
     * own ACTION_IME_ENTER (API 30+), and `backspace`, by writing the shortened text back. A
     * backspace removes what a keyboard would: the selection when there is one, and otherwise
     * the code points before the cursor. Every other key fails with the version that has it.
     */
    private JSONObject pressKeyInField(JSONObject p, String key, int repeat, AccessibilityWindowInfo targetWin, long deadline)
            throws Exception {
        boolean enter = "enter".equals(key);
        boolean backspace = "backspace".equals(key);
        if (!enter && !backspace) {
            throw BridgeException.notSent("unsupported",
                    "phone_key " + key + " requires Android 13+ (API 33).")
                    .put("hint", "On Android 9–12, phone_key sends enter and backspace only.");
        }
        AccessibilityNodeInfo field = targetWin == null ? focusedInput() : focusedInput(windowRoot(targetWin));
        if (field == null) {
            throw BridgeException.notSent("no_focused_field", "No input field is focused.")
                    .put("hint", "Tap the intended text field and wait for the keyboard before sending keys.")
                    .withScreen();
        }
        if (isPasswordNode(field)) {
            throw BridgeException.notSent("ime_password", "Cannot send keys to a password field.");
        }
        if (isProtectedNode(field)) throw BridgeException.blockedApp(str(field.getPackageName()));
        if (BridgeService.PACKAGE.equals(str(field.getPackageName()))) {
            throw BridgeException.guarded("protected_ui", "DroidPod cannot be operated remotely.");
        }
        if (enter) {
            // A second submit would send what the first one already sent: one press, one submit.
            if (Build.VERSION.SDK_INT < 30) {
                throw BridgeException.notSent("unsupported",
                        "phone_key enter requires Android 11+ (API 30).")
                        .put("hint", "Tap the app's own send, search or done button on this Android version.")
                        .withScreen();
            }
            if (repeat != 1) {
                throw BridgeException.notSent("invalid_args",
                        "enter submits once on Android 9–12; repeat needs Android 13+ (API 33).");
            }
            if (!hasAction(field, AccessibilityAction.ACTION_IME_ENTER.getId())) {
                throw BridgeException.notSent("no_ime_action", "This field has no IME submit action.")
                        .put("hint", "Tap the app's own send, search or done button instead.")
                        .withScreen();
            }
        }

        // Read the backspace target before taking the snapshot: if it changes by the time
        // the snapshot is done, the newer edit wins and nothing is written.
        String textBefore = null;
        int selectionStartBefore = -1;
        int selectionEndBefore = -1;
        if (backspace) {
            if (!Ask.refresh(field)) throw fieldChanged("the field is gone");
            textBefore = realText(field);
            selectionStartBefore = field.getTextSelectionStart();
            selectionEndBefore = field.getTextSelectionEnd();
        }

        Snapshot before = snapshotFor(targetWin);
        JSONObject out = new JSONObject();
        long at = now();
        String method;
        if (backspace) {
            revalidateKeyField(field, deadline);
            if (!textBefore.equals(realText(field))
                    || selectionStartBefore != field.getTextSelectionStart()
                    || selectionEndBefore != field.getTextSelectionEnd()) {
                throw fieldChanged("its text or selection changed");
            }
            method = "set_text";
            out.put("sent_count", deleteAtCursor(field, repeat, out));
        } else {
            revalidateKeyField(field, deadline);
            if (!hasAction(field, AccessibilityAction.ACTION_IME_ENTER.getId())) {
                throw BridgeException.notSent("no_ime_action", "This field has no IME submit action.")
                        .put("hint", "Tap the app's own send, search or done button instead.")
                        .withScreen();
            }
            method = "ime_enter";
            long[] sentAt = new long[1];
            boolean ok = act(field, AccessibilityAction.ACTION_IME_ENTER.getId(), null, sentAt);
            at = sentAt[0];
            if (!ok) {
                long took = now() - at;
                if (took > SLOW_ACTION_MS) {
                    throw BridgeException.unknown("action_timeout",
                            "The app took " + took + "ms to refuse the submit; it may still have run.")
                            .withScreen();
                }
                throw BridgeException.notSent("ime_action_failed",
                        "The field refused its IME action.").withScreen();
            }
            out.put("sent_count", 1);
        }

        out.put("outcome", BridgeException.SENT);
        out.put("key", key);
        out.put("method", method);
        finishAction(out, before, at, p);
        return out;
    }

    private static BridgeException fieldChanged(String why) {
        return BridgeException.notSent("field_changed",
                "The focused field changed before the key was sent: " + why + ".")
                .put("hint", "Nothing was sent. Read the screen again and tap the intended field before retrying.")
                .withScreen();
    }

    /**
     * Refreshes the target right before a key is sent, after the snapshot: it must still be the
     * focused, editable, visible field in the active window, not a password or protected field,
     * and the request must still have time left. Anything else is refused before touching it.
     */
    private void revalidateKeyField(AccessibilityNodeInfo field, long deadline) throws BridgeException {
        recheckScreen();
        guardInput(false);
        if (!Ask.refresh(field)) throw fieldChanged("the field is gone");
        AccessibilityNodeInfo root = getActiveRoot();
        if (root == null || root.getWindowId() != field.getWindowId()
                || !field.isFocused() || !field.isEditable() || !field.isEnabled()
                || !field.isVisibleToUser()) {
            throw fieldChanged("it is no longer the focused field in the active window");
        }
        if (isPasswordNode(field)) {
            throw BridgeException.notSent("ime_password", "Cannot send keys to a password field.");
        }
        if (isProtectedNode(field)) throw BridgeException.blockedApp(str(field.getPackageName()));
        if (BridgeService.PACKAGE.equals(str(field.getPackageName()))) {
            throw BridgeException.guarded("protected_ui", "DroidPod cannot be operated remotely.");
        }
        if (now() >= deadline) {
            throw BridgeException.notSent("deadline_exceeded",
                    "The request ran out of time before the key was sent.")
                    .put("hint", "Nothing was sent. Retry the call.").withScreen();
        }
    }

    /**
     * Types backspace into a field by writing its text back without what the key would remove:
     * the selection, else `repeat` code points before the cursor. Returns how many code points
     * went (0 when there is nothing before the cursor; nothing is written back then). The cursor
     * is put where the deletion ended: some fields (a standard EditText) ignore the selection in
     * the set-text bundle and move it to the end, so it is checked and, when needed, set with
     * ACTION_SET_SELECTION. `caret_restored` in out says whether it was verified there; when the
     * text changed but the cursor could not be restored, that is reported instead of failing the
     * call as unsent, so the caller does not delete again.
     */
    private int deleteAtCursor(AccessibilityNodeInfo field, int repeat, JSONObject out) throws Exception {
        String text = realText(field);
        int length = text.length();
        int selectionStart = field.getTextSelectionStart();
        int selectionEnd = field.getTextSelectionEnd();
        boolean known = ScreenTree.numberState(field).isEmpty() && selectionStart >= 0 && selectionEnd >= 0
                && selectionStart <= length && selectionEnd <= length;
        if (!known) {
            if (length > 0) {
                throw BridgeException.notSent("unknown_selection",
                        "The field did not report a usable cursor or selection (got "
                                + selectionStart + ", " + selectionEnd + " for " + length + " characters).")
                        .put("hint", "Tap inside the text to place the cursor, then try again.")
                        .withScreen();
            }
            // An empty field has nothing to delete, whichever way a missing cursor is read.
            out.put("caret_restored", true);
            return 0;
        }
        int from = Math.min(selectionStart, selectionEnd);
        int to = Math.max(selectionStart, selectionEnd);
        int presses = repeat;
        if (from != to) presses--;  // the first press takes the selection itself
        while (presses > 0 && from > 0) {
            from -= Character.charCount(text.codePointBefore(from));
            presses--;
        }
        int deleted = text.codePointCount(from, to);
        if (deleted == 0) {
            out.put("caret_restored", true);
            return 0;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text.substring(0, from) + text.substring(to));
        // Without this, the cursor would land at the end of the text instead of where it was.
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from);
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, from);
        long at = now();
        if (!act(field, AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            long took = now() - at;
            if (took > SLOW_ACTION_MS) {
                throw BridgeException.unknown("action_timeout",
                        "The app took " + took + "ms to refuse the text change; it may still have been set.")
                        .withScreen();
            }
            throw BridgeException.notSent("set_text_failed",
                    "The field refused the text change.").withScreen();
        }
        // The text is changed from here on. The cursor may not be where the bundle asked:
        // check it, and move it with ACTION_SET_SELECTION if the field put it elsewhere.
        Ask.result(out.put("outcome", BridgeException.SENT).put("sent_count", deleted).put("caret_restored", JSONObject.NULL));
        boolean caretRestored = caretAt(field, from);
        if (!caretRestored) {
            Bundle selection = new Bundle();
            selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from);
            selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, from);
            act(field, AccessibilityNodeInfo.ACTION_SET_SELECTION, selection);
            caretRestored = caretAt(field, from);
        }
        out.put("caret_restored", caretRestored);
        if (!caretRestored) {
            out.put("hint", "The text changed, but the cursor could not be moved back to the deletion point. "
                    + "Inspect the field before sending another key.");
        }
        return deleted;
    }

    /** Refreshes the field and reports whether its cursor is at index, collapsed. */
    private static boolean caretAt(AccessibilityNodeInfo field, int index) {
        if (!Ask.refresh(field)) return false;
        return field.getTextSelectionStart() == index && field.getTextSelectionEnd() == index;
    }

    // ---------------------------------------------------------------- wait

    /**
     * The first visible node (reading order) a wait selector matches, as a
     * Scan; with exact, only exact matches count. Input fields count only
     * when fieldsCount.
     */
    private Scan selectorScan(AccessibilityNodeInfo root, Selector sel, boolean exact, boolean fieldsCount, Look look)
            throws BridgeException {
        Scan s = new Scan();
        if (root == null) return s;
        List<Hit> hits = collectMatches(root, sel, look);
        if (hits == null) return s;
        List<Hit> pool = new ArrayList<>();
        for (Hit h : hits) {
            if (!fieldsCount && h.node.isEditable()) continue;
            if (exact && h.quality != Selector.EXACT) continue;
            pool.add(h);
        }
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        for (Hit h : bestQuality(pool)) nodes.add(h.node);
        if (nodes.isEmpty()) return s;
        sortReading(nodes);
        int i = sel.index == null ? 0 : sel.index;
        if (i >= nodes.size()) return s;
        s.match = nodes.get(i);
        for (Hit h : pool) if (h.node == s.match) s.matched = h.words();
        return s;
    }

    private boolean showsWindow(String pkg) {
        for (AccessibilityWindowInfo w : windowsSafe()) if (pkg.equals(windowPackage(w)) && !isProtectedBar(w)
                && !(isAccessoryBarWindow(w) && pkg.equals(homePackage()))) return true;
        return false;
    }

    /** Keys that turn phone_wait's text into a selector condition (see {@link #waitFor}). */
    private static final String[] WAIT_SELECTOR_KEYS = {
            "desc", "hint", "text_regex", "res_id", "class", "editable", "clickable", "within"};

    /** A window that is missing for longer is not just between two screens. */
    private static final long STAYS_AWAY_MS = 1000;

    /** {@link #waitFor}, and on when an app did not answer: it may do so again before the wait is over. */
    public JSONObject waitPatiently(JSONObject p, long deadline) throws Exception {
        long start = now() - p.optLong("waited_ms");
        while (true) {
            try {
                return waitFor(p, deadline);
            } catch (Ask.AppSlow e) {
                if (Ask.result() != null) throw e;
                long waited = now() - start;
                if (waited >= p.optLong("timeout_ms", WAIT_MS) || now() + UNANSWERED_MS > deadline) {
                    return new JSONObject().put("matched", false).put("budget_exhausted", true).put("app_slow", true)
                            .put("waited_ms", waited);
                }
                p.put("waited_ms", waited);
                Ask.goOn();
            }
        }
    }

    public JSONObject waitFor(JSONObject p, long deadline) throws Exception {
        validateOptions(p, WAIT_KEYS, false, "phone_wait", null);
        SettleMode settleMode = parseSettle(p, false);
        String text = optQuery(p, "text", false);
        String textGone = optQuery(p, "text_gone", false);
        String pkg = optStr(p, "package");
        boolean exact = p.optBoolean("exact", false);
        boolean gone = p.optBoolean("gone", false);
        // With a selector key, text joins the selector (it matches the way
        // phone_click's does); without one, text keeps its plain meaning.
        boolean selectorMode = false;
        for (String k : WAIT_SELECTOR_KEYS) {
            if (p.has(k) && (!p.isNull(k) || "editable".equals(k) || "clickable".equals(k) || "within".equals(k))) {
                selectorMode = true;
            }
        }
        Selector sel = selectorMode ? selectorFrom(p, false) : null;
        if (selectorMode && sel == null) {
            throw BridgeException.failed("invalid_args",
                    "within needs another key: text, desc, hint, text_regex, res_id, class, editable or clickable.");
        }
        if (text == null && textGone == null && pkg == null && sel == null) {
            throw BridgeException.failed("invalid_args",
                    "Provide text, text_gone, package or a selector (desc, hint, text_regex, res_id, class, editable, clickable, within).");
        }
        if (gone && sel == null && text == null) {
            throw BridgeException.failed("invalid_args", "gone needs text or a selector key.");
        }
        if (gone && textGone != null) {
            throw BridgeException.failed("invalid_args", "Use either gone or text_gone, not both.");
        }
        // Input fields count when editable:true is given, or when editable is
        // omitted and a key can name a field (hint/res_id/class). Explicit
        // editable:false always excludes input fields (also enforced by sel.match).
        boolean fieldsCount = sel != null && (Boolean.TRUE.equals(sel.editable)
                || (sel.editable == null && (sel.hint != null || sel.resId != null || sel.cls != null)));
        long timeout = boundedInt(p, "timeout_ms", WAIT_MS, 0, WAIT_MAX_MS, false);
        // tsfunnel may have waited for the window already, to tell it from another client's (sameWindow).
        long start = now() - p.optLong("waited_ms");
        long end = Math.min(start + timeout, deadline - TREE_RESERVE_MS);

        // What is to go from a window that stays away is never seen to go.
        boolean onlyGone = gone || textGone != null && text == null && sel == null && pkg == null;
        long missingSince = 0;
        boolean matched = false;
        Scan hit = null;
        // The last look did not get to see the whole screen, and did not find it; whether it was one more after the end.
        boolean slow, extra = false;
        // A page that came back after the end was looked at once.
        boolean back = false;
        // It lacked what is to be there, not only something else the call asks for.
        boolean absent;
        AccessibilityNodeInfo seen = null;
        while (true) {
            slow = absent = false;
            // The one look more goes on from what the app has answered.
            if (!extra) refreshCache();
            if (InputPauseGuard.blocked(this)) throw BridgeException.guarded("paused", "DroidPod was paused on the phone.");
            // A wait can outlast the app it started in; matching text inside a
            // protected app would leak its screen one guess at a time.
            guardScreen(false);
            AccessibilityWindowInfo target = null;
            AccessibilityNodeInfo root = null;
            BridgeException missing = null;
            try {
                target = targetWindow(p, false);
                root = target != null ? windowRoot(target) : getActiveRoot();
            } catch (BridgeException e) {
                // Between two screens of an app its place is empty for a moment. A window named by id never comes back.
                if (!"window_not_found".equals(e.code) || parseWindow(p, false).id != null) throw e;
                missing = e;
            }
            if (missing == null) missingSince = 0;
            else if (missingSince == 0) missingSince = now();
            seen = root;
            boolean ok = missing == null;
            if (gone || textGone != null) {
                // What cannot be read is not gone. With the display off the active root is often that of a system bar.
                requireLitWindows();
                if (root == null) ok = false;
            }
            Scan s = null;
            if (ok && pkg != null && !pkg.equals(target != null ? windowPackage(target) : foregroundPackage())) ok = false;
            boolean present = false;
            if (ok && sel != null) {
                // Only a whole scan tells that something is gone, so that one may run past the wait's end.
                long scanLimit = timeout == 0 || extra
                        ? now() + CAPTURE_BUDGET_MS
                        : Math.min(now() + CAPTURE_BUDGET_MS,
                                Math.max(now() + 1, gone ? deadline - TREE_RESERVE_MS : end));
                Look look = new Look(scanLimit);
                long from = now();
                s = selectorScan(root, sel, exact, fieldsCount, look);
                present = s.match != null;
                // Near its end a wait looks only as long as it has left, which says nothing about the app.
                slow = !present && look.cut && now() - from >= STALL_MS;
                // A scan that ran out of time saw only part of the screen: that
                // is no proof the match is gone.
                if (gone && !present && look.cut) ok = false;
            } else if (ok && text != null) {
                s = scan(root, text, exact);
                present = s.match != null;
                slow = !present && s.cut;
                if (gone && slow) ok = false;
            }
            if (gone) {
                if (present) ok = false;
                s = null;
            } else if ((sel != null || text != null) && !present) {
                absent = ok;
                ok = false;
            }
            if (ok && textGone != null) {
                Scan there = scan(root, textGone, exact);
                slow = there.match == null && there.cut;
                if (there.match != null || slow) ok = false;
            }
            // What a web page that shows nothing yet has on it, nobody knows. A wait for something looks again by itself.
            if ((ok ? gone || textGone != null : absent && timeout == 0 && !slow) && !back && awaitPageBack(root)) {
                back = now() >= end;
                continue;
            }
            if (ok) {
                matched = true;
                hit = s;
                break;
            }
            // Behind a dark display it may be there, and nothing comes up until somebody wakes the phone.
            requireLitWindows();
            if (slow && !extra && now() >= end && deadline - TREE_RESERVE_MS - now() > UNANSWERED_MS) {
                extra = true;
                continue;
            }
            if (extra || now() >= end || onlyGone && missing != null && now() - missingSince >= STAYS_AWAY_MS) {
                if (missing != null) {
                    throw afterWait(missing).put("waited_ms", now() - start);
                }
                break;
            }
            long pollMs = (now() - start) < 800 ? 80 : 150;
            sleep(Math.min(pollMs, Math.max(1, end - now())));
        }

        JSONObject out = new JSONObject();
        out.put("matched", matched);
        if (!matched) out.put("budget_exhausted", true);
        if (slow) out.put("app_slow", true);
        else if (absent) {
            String where = notSeen(seen, sel != null ? sel : new Selector(text, null, null, null, null, null, null, null), exact, fieldsCount, PAST_EDGE_MS);
            out.put("hint", where != null || timeout == 0 || !lacksPage(seen) ? where : isBlankPage(seen) ? STILL_BLANK_HINT : NEVER_PAGE_HINT);
        }
        else if (matched && (gone || textGone != null)) out.put("hint", behindLock(seen));
        else if (!matched && pkg != null && !hasWindowParam(p) && !pkg.equals(foregroundPackage()) && showsWindow(pkg)) {
            out.put("hint", "The app shows a window, but another app is in front, as when a timer rings. Wait for something in it, with"
                    + " the app as window instead of package: {\"window\":\"" + pkg + "\",\"clickable\":true}.");
        }
        out.put("waited_ms", now() - start);
        if (gone) out.put("gone", matched);
        if (matched) Ask.result(out);
        // Another read of an app that does not answer would outlast the call.
        boolean returnTree = p.optBoolean("return_tree", true) && !(slow && deadline - now() <= UNANSWERED_MS);
        boolean wantSettle = (returnTree || hasExplicitSettle(p)) && settleMode != SettleMode.NONE;
        if (wantSettle) {
            steadyScreen(settleMode, watch(p));
        }
        if (returnTree) {
            out.put("screen", captureScreen(p));
        } else if (hit != null) {
            captureScreen(p);
        }
        if (hit != null && hit.match != null && Ask.refresh(hit.match)) {
            AccessibilityWindowInfo tw = targetWindow(p, false);
            Generation gOut = tw != null ? scopedCurrent.get(tw.getId()) : current;
            out.put("match", matchJson(hit.match, hit.matched, gOut));
        }
        return out;
    }

    // ---------------------------------------------------------------- global actions

    public JSONObject performGlobal(JSONObject p) throws Exception {
        validateOptions(p, GLOBAL_ACTION_KEYS, true, "phone_global_action", null);
        SettleMode settleMode = parseSettle(p, true);
        String a = p.optString("action", "");
        if (hasWindowParam(p) && !"back".equals(a)) throw BridgeException.notSent("invalid_args", "window is only used with action back.");
        JSONObject out = new JSONObject();
        if ("wake".equals(a)) {
            boolean wasOn = isScreenOn();
            boolean on = wasOn || wakeScreen(this);
            if (!on) {
                throw BridgeException.notSent("wake_failed",
                        "The screen stayed off: this device does not let a background service wake it.")
                        .put("screen_on", false);
            }
            out.put("outcome", BridgeException.SENT);
            out.put("screen_on", true);
            if (wasOn) out.put("already_on", true);
            ScreenLayout.reads(null, false); // it neither shows nor opens anything: its client knows what it knew
            openLockScreen();
            LockScreen.describe(this, out);
            return out;
        }
        if ("lock".equals(a)) return lockPhone();
        int code;
        if ("back".equals(a)) code = GLOBAL_ACTION_BACK;
        else if ("home".equals(a)) code = GLOBAL_ACTION_HOME;
        else if ("recents".equals(a)) code = GLOBAL_ACTION_RECENTS;
        else if ("notifications".equals(a)) code = GLOBAL_ACTION_NOTIFICATIONS;
        else if ("quick_settings".equals(a)) code = GLOBAL_ACTION_QUICK_SETTINGS;
        else if ("dismiss_notifications".equals(a)) {
            if (Build.VERSION.SDK_INT < 31) {
                throw BridgeException.notSent("unsupported",
                        "dismiss_notifications requires Android 12+ (API 31).");
            }
            code = GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE;
        }
        else throw BridgeException.notSent("invalid_args", "Unsupported global action: " + a);

        if (!isScreenOn()) throw BridgeException.notSent("screen_off", "The screen is off.");
        AccessibilityWindowInfo target = targetWindow(p, true);
        Snapshot before = target == null ? snapshot() : snapshotForBack(target, p);
        // Home leaves a protected app and closing the shade only uncovers one. Back
        // on DroidPod's own screen cancels at most, and is a way out of it.
        if (code != GLOBAL_ACTION_HOME && !"dismiss_notifications".equals(a)) {
            guardInput(false);
            guardScreen(false);
            // Back is for getting out of an app that hangs. Its name is known when it has ever said it, and the guard
            // above knows it then. One that never has may be the app that Android last reported to be in front.
            SensitiveApps apps = Prefs.sensitiveApps(this);
            if (Prefs.sensitiveGuardEnabled(this) && isAnyoneThere(windowsSafe()) && apps.covers(lastPackage)) {
                throw BridgeException.blockedApp(lastPackage);
            }
            if (target != null && isUnnamed(target) && Prefs.sensitiveGuardEnabled(this)) throw silentTarget();
        }
        if (code == GLOBAL_ACTION_BACK) notePageBack(before, p);
        boolean typing;
        long at;
        boolean turn = target != null && takeTurn(), slipped;
        Map<Integer, String> others = null;
        try {
            if (target != null) {
                giveFocus(target, before);
                others = othersThan(before);
            }
            // The keyboard takes a back first.
            typing = code == GLOBAL_ACTION_BACK && p.optBoolean("return_tree", true) && imeBounds(windowsSafe()) != null;
            at = now();
            InputPauseGuard.beforeInput(this);
            if (!performGlobalAction(code)) {
                throw BridgeException.notSent("global_action_failed", "The system refused the " + a + " action.");
            }
            out.put("outcome", BridgeException.SENT);
            out.put("action", a);
            Ask.result(out);
            slipped = target != null && losesFocus(before);
        } finally {
            if (turn) gestureLock.unlock();
        }
        if (slipped && staysOpen(before)) mayHaveSlipped(out, "The focus went to another app");
        else slipped = false;
        Ask.takeTime();
        if ((code == GLOBAL_ACTION_NOTIFICATIONS || code == GLOBAL_ACTION_QUICK_SETTINGS) && wantsSettle(p, settleMode)
                && waitForShade(changeWaitMs(settleMode))) {
            at = now();
        }
        Capture cap = finishAction(out, before, at, p, false);
        if (typing && cap != null && !cap.screen.optBoolean("ime_visible", true) && !out.has("hint")
                && !out.optBoolean("window_changed") && !out.optBoolean("app_changed")) {
            out.put("hint", "This back closed the keyboard. Send back again only if you meant to leave the page and it is still there.");
        }
        if (code == GLOBAL_ACTION_BACK) tellUnchanged(out, before, cap, p);
        if (target != null && !slipped && anotherCloses(others, before, at + LEAVES_MS)) mayHaveSlipped(out, "Another app closed");
        JSONObject screen = out.optJSONObject("screen");
        if (code == GLOBAL_ACTION_BACK && Build.VERSION.SDK_INT >= 31 && screen != null
                && SYSTEM_UI.equals(screen.optString("tree_package"))) {
            out.put("hint", "The notification shade is still open; dismiss_notifications closes it and quick settings in one step.");
        }
        return out;
    }

    /** The keyboard of the app that had the focus closes when another one gets it, and takes every back until then. */
    private void awaitNoKeyboard() {
        for (long end = now() + KEYBOARD_LEAVES_MS; imeBounds(windowsSafe()) != null && now() < end; refreshCache()) sleep(40);
    }

    private static final long KEYBOARD_LEAVES_MS = 800;

    /** The code when back would go, or may have gone, to another app than the one that was named. */
    private static final String OTHER_APP = "other_app";
    /** How long the focus may take to come to a window, and how long after a back it is watched for having left. */
    private static final long FOCUS_COMES_MS = 700, FOCUS_WATCH_MS = 150;
    /** The longest wait for a frame. By then the focus has had its time as well. */
    private static final long FRAME_MAX_MS = 500;
    /** An app that back has closed stays listed until it has left the screen: about how long that takes, and at most. */
    private static final long LEAVES_MS = 800, CLOSES_MS = 1200;

    /** {@link #snapshotFor}, also of a window whose app does not answer: back is a way out of that one. */
    private Snapshot snapshotForBack(AccessibilityWindowInfo target, JSONObject p) throws BridgeException {
        Snapshot s = snapshot(windowsSafe(), Ask.root(target), true);
        if (s.windowId < 0) {
            s.windowId = target.getId();
            s.rootPkg = s.fgPkg = str(windowPackage(target));
            s.title = str(target.getTitle());
            target.getBoundsInScreen(s.bounds);
        }
        s.watch = watch(target.getId());
        String seen = p.optString(RpcDispatcher.PARAM_COORDS_APPS, "");
        WindowQuery q = parseWindow(p, true);
        if (!seen.isEmpty() && q.id == null && q.pkg == null && seenApps.isOther(seen, appWindow(s.windowId, s.rootPkg, s.bounds),
                p.optString(RpcDispatcher.PARAM_CALLER_ID, ""), now())) {
            throw BridgeException.notSent(OTHER_APP, "Another app is at this place now, unlike in the last screen you were given.")
                    .put("hint", "If back is meant for this app, repeat the call. Else name yours by its package.").withScreen();
        }
        return s;
    }

    /**
     * Android sends back to the window that has the focus: the one touched last, by whomever. This gives it to target
     * first, as a touch in it would, and sends nothing if it does not get there. The caller holds the turn.
     */
    private void giveFocus(AccessibilityWindowInfo target, Snapshot before) throws Exception {
        refreshCache();
        if (windowById(target.getId()) == null) throw BridgeException.notSent("window_not_found", "The window closed before back was sent.");
        if (hasFocus(before, true)) {
            awaitKeyFocus();
            refreshCache();
            if (hasFocus(before, true)) return;
        }
        if (BridgeService.PACKAGE.equals(before.rootPkg)) throw BridgeException.guarded("protected_ui", "DroidPod cannot be operated remotely.");
        if (target.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
            AccessibilityNodeInfo root = Ask.root(target);
            if (root == null && Ask.passed().contains(target.getId())) throw silentTarget();
            if (root != null) {
                ShadeRows.refuse(this, root);
                boolean earlier = Ask.inputWent();
                InputPauseGuard.beforeInput(this);
                Ask.inputWent(earlier); // the focus alone changes nothing in the app
                Ask.focusWindow(root);
            }
            for (long slept = 0; slept < FOCUS_COMES_MS; slept += 40) {
                refreshCache();
                if (hasFocus(before, true)) {
                    // The keys follow a little later than the list of windows. By then the owner may have tapped beside it.
                    sleep(FOCUS_MOVE_MS);
                    awaitKeyFocus();
                    refreshCache();
                    if (!hasFocus(before, true)) break;
                    awaitNoKeyboard();
                    if (!hasFocus(before, true)) break;
                    guardInput(false);
                    guardScreen(false);
                    return;
                }
                sleep(40);
            }
        }
        guardInput(false);
        throw BridgeException.notSent(OTHER_APP, "Another window keeps the focus, so back would go there and not to the window you named.")
                .put("windows", windowsJson(windowsSafe(), 5));
    }

    /**
     * Keys go by the focus the input side knows, and that one hears of a new focus with a frame of the screen. On a busy
     * phone it has taken 140 ms longer than the list of windows, and back went to the app beside. The second frame
     * is there because the first one is reported before it is passed on.
     */
    private static void awaitKeyFocus() {
        if (Build.VERSION.SDK_INT < 31) return;
        SurfaceControl none = new SurfaceControl.Builder().setName("DroidPod back").build();
        try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
            for (int i = 0; i < 2; i++) {
                CountDownLatch shown = new CountDownLatch(1);
                t.setVisibility(none, false).addTransactionCommittedListener(Runnable::run, shown::countDown).apply();
                if (!shown.await(FRAME_MAX_MS, TimeUnit.MILLISECONDS)) return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            none.release();
        }
    }

    private static BridgeException silentTarget() {
        return BridgeException.notSent("app_slow", "The app in this window does not answer, and back could reach another one.")
                .put("hint", "Wait a moment, then repeat the call.");
    }

    /** Whether the focus is in the window of before or a dialog or menu of its app over it, or else in another one. For a moment none has it. */
    private boolean hasFocus(Snapshot before, boolean own) {
        for (AccessibilityWindowInfo w : windowsSafe()) if (w.isFocused()) return isPartOf(w, before) == own;
        return false;
    }

    /** Not a second window of the same app beside it. */
    private boolean isPartOf(AccessibilityWindowInfo w, Snapshot before) {
        return w.getId() == before.windowId || w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !wasBeside(before, w)
                && Rect.intersects(boundsOf(w), before.bounds) && !before.rootPkg.isEmpty() && before.rootPkg.equals(windowPackage(w));
    }

    /** Whether another app gets the focus right after a back to the window of before: that one closed, or somebody tapped beside it. */
    private boolean losesFocus(Snapshot before) {
        for (long slept = 0; slept < FOCUS_WATCH_MS; slept += 25) {
            sleep(25);
            refreshCache();
            if (hasFocus(before, false)) return true;
        }
        return false;
    }

    private void mayHaveSlipped(JSONObject out, String what) throws JSONException {
        out.put("outcome", BridgeException.UNKNOWN).put("error_code", OTHER_APP)
                .put("error", what + " just as back was sent, so that one may have got it.")
                .put("hint", "Look at your window and at the one beside it before you send back again.")
                .put("windows", windowsJson(windowsSafe(), 5));
    }

    /** The windows of apps that are not part of that of before, with their packages. */
    private Map<Integer, String> othersThan(Snapshot before) {
        Map<Integer, String> others = new HashMap<>();
        for (AccessibilityWindowInfo w : windowsSafe()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !isPartOf(w, before)) others.put(w.getId(), windowPackage(w));
        }
        return others;
    }

    /**
     * Whether one of the other apps leaves the screen by end while that of before stays. An app that is touched just
     * before the back and closed by it has the focus too shortly for the list of windows to show it.
     */
    private boolean anotherCloses(Map<Integer, String> others, Snapshot before, long end) {
        while (!others.isEmpty()) {
            boolean same = false, open = false;
            Map<Integer, String> left = new HashMap<>(others);
            for (AccessibilityWindowInfo w : windowsSafe()) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                same |= w.getId() == before.windowId;
                open |= isPartOf(w, before);
                String pkg = windowPackage(w);
                left.values().removeIf(other -> eq(other, pkg));
                left.remove(w.getId());
            }
            if (open && !left.isEmpty()) return true;
            if (!same || now() >= end) return false;
            sleep(40);
            refreshCache();
        }
        return false;
    }

    /**
     * Whether the app of before is still at its place after the time it takes to close. Its next page there does not
     * count: only back leads to that. A menu also closes when somebody touches beside it.
     */
    private boolean staysOpen(Snapshot before) {
        for (long slept = 0; slept < CLOSES_MS; slept += 40) {
            boolean open = false, same = windowById(before.windowId) != null;
            for (AccessibilityWindowInfo w : windowsSafe()) open |= isPartOf(w, before) && (same || !boundsOf(w).equals(before.bounds));
            if (!open) return false;
            sleep(40);
            refreshCache();
        }
        return true;
    }

    /** Polls until the notification shade is the window in front and shows something: it takes a moment to open. */
    private boolean waitForShade(long maxMs) {
        for (long end = now() + maxMs; ; sleep(40)) {
            AccessibilityNodeInfo root = Ask.active(this);
            if (root != null && ShadeRows.isSystemUi(root) && showsMore(root)) return true;
            if (now() >= end) return false;
            refreshCache();
        }
    }

    /**
     * Turns the screen off and locks, as the power button does. The system says
     * yes whatever comes of it, so the answer is the state afterwards: a phone
     * whose screen lock is None only goes dark.
     */
    private JSONObject lockPhone() throws Exception {
        // Nothing that keeps or marks the screen for an agent belongs on a locked phone.
        screenHold.cancel();
        InputPauseGuard.beforeInput(this);
        if (!performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) {
            throw BridgeException.notSent("global_action_failed", "The system refused the lock action.");
        }
        hideIndicator(); // a black screen goes when the display is off
        long end = now() + 2000;
        while (isScreenOn() && now() < end) sleep(50);
        LockScreen.waitLocked(this, 800);
        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("action", "lock");
        ScreenLayout.reads(null, false); // as for wake
        out.put("screen_on", isScreenOn());
        LockScreen.describe(this, out);
        return out;
    }

    /**
     * Tries to turn the screen on and reports whether it actually came on.
     * ACQUIRE_CAUSES_WAKEUP is gated by the TURN_SCREEN_ON app-op since Android 13.
     */
    @SuppressWarnings("deprecation")
    public static boolean wakeScreen(Context ctx) throws BridgeException {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return false;
        if (pm.isInteractive()) return true;
        try {
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK
                            | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE,
                    "DroidPod:WakeLock");
            InputPauseGuard.beforeInput(ctx);
            displayTurned(false);
            wl.acquire(3000);
            long end = now() + 1500;
            while (!pm.isInteractive() && now() < end) sleep(50);
            try {
                wl.release();
            } catch (RuntimeException ignored) {
            }
        } catch (BridgeException e) {
            throw e;
        } catch (Exception ignored) {
        }
        return pm.isInteractive();
    }
}
