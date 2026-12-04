package io.github.virresh.matvt.engine.impl;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import io.github.virresh.matvt.services.MouseEventService;
import android.content.Context;
import android.graphics.Point;
import android.graphics.PointF;
import android.os.CountDownTimer;
import android.os.Handler;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.Toast;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import io.github.virresh.matvt.helper.AppPreferences;
import io.github.virresh.matvt.helper.UinputTouchController;
import io.github.virresh.matvt.view.MouseCursorView;
import io.github.virresh.matvt.view.OverlayView;

public abstract class BaseEngine implements MouseEmulationEngine {

    public enum OperatingMode {
        DPAD,
        MOUSE,
        SCROLL
    }

    private boolean DPAD_SELECT_PRESSED = false;
    private static String LOG_TAG = "MOUSE_EMULATION";
    protected Handler timerHandler;

    protected Runnable previousRunnable;
    CountDownTimer waitToChange;

    CountDownTimer disappearTimer;

    public OperatingMode operatingMode = OperatingMode.DPAD;

    // service which started this engine
    protected AccessibilityService mService;
    protected final AppPreferences appPreferences;

    protected final PointerControl mPointerControl;

    protected int momentumStack;

    public int bossKey;

    public int confirmKey;

    protected int scrollSpeed;

    public boolean isBossKeyDisabled;

    public boolean isBossKeySetToToggle;

    private Point DPAD_Center_Init_Point = new Point();
    private CountDownTimer confirmLongPressTimer;
    private boolean dragStarted = false;
    private boolean uinputTouchDown = false;
    private UinputTouchController uinputController;

    // One authenticated root shell is reused for all Shell-method taps.
    // This avoids spawning a new su process (and Magisk authorization check)
    // for every click.
    private final Object rootShellLock = new Object();
    private Process rootShellProcess;
    private BufferedWriter rootShellInput;

    // tells which keycodes correspond to which pointer movement in scroll and movement mode
    // scroll directions don't match keycode instruction because that's how swiping works
    protected static final Map<Integer, Integer> scrollCodeMap;
    static {
        Map<Integer, Integer> integerMap = new HashMap<>();
        integerMap.put(KeyEvent.KEYCODE_DPAD_UP, PointerControl.DOWN);
        integerMap.put(KeyEvent.KEYCODE_DPAD_DOWN, PointerControl.UP);
        integerMap.put(KeyEvent.KEYCODE_DPAD_LEFT, PointerControl.RIGHT);
        integerMap.put(KeyEvent.KEYCODE_DPAD_RIGHT, PointerControl.LEFT);
        integerMap.put(KeyEvent.KEYCODE_PROG_GREEN, PointerControl.DOWN);
        integerMap.put(KeyEvent.KEYCODE_PROG_RED, PointerControl.UP);
        integerMap.put(KeyEvent.KEYCODE_PROG_BLUE, PointerControl.RIGHT);
        integerMap.put(KeyEvent.KEYCODE_PROG_YELLOW, PointerControl.LEFT);
        scrollCodeMap = Collections.unmodifiableMap(integerMap);
    }

    protected static final Map<Integer, Integer> movementCodeMap;
    static {
        Map<Integer, Integer> integerMap = new HashMap<>();
        integerMap.put(KeyEvent.KEYCODE_DPAD_UP, PointerControl.UP);
        integerMap.put(KeyEvent.KEYCODE_DPAD_DOWN, PointerControl.DOWN);
        integerMap.put(KeyEvent.KEYCODE_DPAD_LEFT, PointerControl.LEFT);
        integerMap.put(KeyEvent.KEYCODE_DPAD_RIGHT, PointerControl.RIGHT);
        movementCodeMap = Collections.unmodifiableMap(integerMap);
    }

    protected static final Set<Integer> actionableKeyMap;
    static {
        Set<Integer> integerSet = new HashSet<>();
        integerSet.add(KeyEvent.KEYCODE_DPAD_UP);
        integerSet.add(KeyEvent.KEYCODE_DPAD_DOWN);
        integerSet.add(KeyEvent.KEYCODE_DPAD_LEFT);
        integerSet.add(KeyEvent.KEYCODE_DPAD_RIGHT);
        integerSet.add(KeyEvent.KEYCODE_PROG_GREEN);
        integerSet.add(KeyEvent.KEYCODE_PROG_YELLOW);
        integerSet.add(KeyEvent.KEYCODE_PROG_BLUE);
        integerSet.add(KeyEvent.KEYCODE_PROG_RED);
        actionableKeyMap = Collections.unmodifiableSet(integerSet);
    }

    protected static final Set<Integer> colorSet;
    static {
        Set<Integer> integerSet = new HashSet<>();
        integerSet.add(KeyEvent.KEYCODE_PROG_GREEN);
        integerSet.add(KeyEvent.KEYCODE_PROG_YELLOW);
        integerSet.add(KeyEvent.KEYCODE_PROG_BLUE);
        integerSet.add(KeyEvent.KEYCODE_PROG_RED);
        colorSet = Collections.unmodifiableSet(integerSet);
    }

    public BaseEngine (AppPreferences appPreferences, OverlayView ov, MouseCursorView mCursorView) {
        this.appPreferences = appPreferences;
        momentumStack = 0;
        ov.addFullScreenLayer(mCursorView);
        mPointerControl = new PointerControl(ov, mCursorView);
        mPointerControl.disappear();
        Log.i(LOG_TAG, "X, Y: " + mPointerControl.getPointerLocation().x + ", " + mPointerControl.getPointerLocation().y);
    }

    abstract protected int scroll(KeyEvent ke);
    abstract protected int click(KeyEvent ke);

    /**
     * Dispatch a normal click using the independently selected click strategy.
     * The strategy is shared by every mouse engine.
     */
    protected void dispatchConfiguredClick() {
        if (mService == null) return;
        PointF originalPoint = mPointerControl.getPointerLocation();
        PointF screenPoint = mPointerControl.getPointerScreenLocation();
        String method = appPreferences.getClickMethod();
        Log.i(LOG_TAG, "Selected click method: " + method + " at " + screenPoint.x + "," + screenPoint.y);

        if ("uinput".equals(method)) {
            try { getUinputController().tap(Math.round(screenPoint.x), Math.round(screenPoint.y)); }
            catch (IOException exception) { Log.e(LOG_TAG, "UINPUT tap failed", exception); }
        } else if ("original".equals(method)) {
            dispatchClickGesture(originalPoint, false);
        } else if ("modified".equals(method)) {
            dispatchClickGesture(screenPoint, true);
        } else if ("accessibility".equals(method)) {
            dispatchAccessibilityClick(screenPoint);
        } else if ("shell".equals(method)) {
            dispatchShellTap(screenPoint);
        } else if ("combined".equals(method)) {
            dispatchClickGesture(originalPoint, false);
            dispatchClickGesture(screenPoint, true);
            dispatchAccessibilityClick(screenPoint);
            dispatchShellTap(screenPoint);
        } else {
            dispatchClickGesture(originalPoint, false);
        }
    }

    private void dispatchClickGesture(PointF point, boolean modified) {
        Path path = new Path();
        path.moveTo(point.x, point.y);
        // Match the upstream MATVT click stroke: moveTo-only, 2 ms.
        // Modified remains an independent, explicit short movement gesture.
        long duration = 2L;
        if (modified) {
            path.lineTo(point.x + 1f, point.y + 1f);
            duration = 40L;
        }
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, duration);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        boolean accepted = mService.dispatchGesture(gesture, null, null);
        Log.i(LOG_TAG, (modified ? "Modified" : "Original") + " gesture accepted=" + accepted);
    }

    private void dispatchAccessibilityClick(PointF point) {
        if (mService instanceof MouseEventService) {
            boolean result = ((MouseEventService) mService).clickAccessibilityNodeAt(point.x, point.y);
            Log.i(LOG_TAG, "Accessibility click result=" + result);
        } else {
            Log.w(LOG_TAG, "Accessibility click unavailable for this service instance");
        }
    }

    private void dispatchShellTap(PointF point) {
        dispatchRootShellCommand("input tap " + Math.round(point.x) + " " + Math.round(point.y),
                "MATVT-RootShellTap");
    }

    /**
     * Dispatch a swipe through the same persistent root shell used for taps.
     * Android's input command injects a complete DOWN/MOVE/UP swipe sequence.
     */
    protected void dispatchRootShellSwipe(PointF start, PointF end, int durationMs) {
        int safeDuration = Math.max(40, Math.min(durationMs, 1000));
        String command = "input swipe " + Math.round(start.x) + " " + Math.round(start.y)
                + " " + Math.round(end.x) + " " + Math.round(end.y) + " " + safeDuration;
        dispatchRootShellCommand(command, "MATVT-RootShellSwipe");
    }

    private void dispatchRootShellCommand(String command, String threadName) {
        // Write directly to the already-authenticated persistent shell. Creating a
        // fresh Java thread for every key-up added avoidable scheduling latency.
        synchronized (rootShellLock) {
            try {
                ensureRootShellLocked();
                rootShellInput.write(command);
                rootShellInput.newLine();
                rootShellInput.flush();
                Log.d(LOG_TAG, "Dispatched root shell command: " + command);
            } catch (IOException exception) {
                Log.e(LOG_TAG, "Persistent root shell command failed; resetting session", exception);
                closeRootShellLocked();
            }
        }
    }

    private void ensureRootShellLocked() throws IOException {
        if (rootShellProcess != null && rootShellInput != null && rootShellProcess.isAlive()) {
            return;
        }
        closeRootShellLocked();
        rootShellProcess = new ProcessBuilder("su").start();
        rootShellInput = new BufferedWriter(
                new OutputStreamWriter(rootShellProcess.getOutputStream()));

        // Drain both streams so a full pipe can never block the root shell.
        drainRootShellStream(rootShellProcess.getInputStream(), "MATVT-RootShell-stdout");
        drainRootShellStream(rootShellProcess.getErrorStream(), "MATVT-RootShell-stderr");
        Log.i(LOG_TAG, "Persistent root shell started");
    }

    private void drainRootShellStream(java.io.InputStream stream, String threadName) {
        Thread drainThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream))) {
                while (reader.readLine() != null) {
                    // Root shell output is intentionally drained; command failures
                    // are detected through process/session errors and logcat.
                }
            } catch (IOException exception) {
                Log.d(LOG_TAG, threadName + " closed: " + exception.getMessage());
            }
        }, threadName);
        drainThread.setDaemon(true);
        drainThread.start();
    }

    private void closeRootShellLocked() {
        if (rootShellInput != null) {
            try {
                rootShellInput.close();
            } catch (IOException ignored) { }
            rootShellInput = null;
        }
        if (rootShellProcess != null) {
            rootShellProcess.destroy();
            rootShellProcess = null;
        }
    }

    protected void onDragStart(PointF point) {}
    protected void onDragMove(PointF point) {}
    protected void onDragEnd(PointF point) {}

    private void attachTimer (final int direction) {
        if (previousRunnable != null) {
            detachPreviousTimer();
        }
        previousRunnable = new Runnable() {
            @Override
            public void run() {
                mPointerControl.reappear();
                mPointerControl.move(direction, momentumStack);
                if (dragStarted) onDragMove(mPointerControl.getPointerLocation());
                momentumStack += 1;
                timerHandler.postDelayed(this, 30);
            }
        };
        timerHandler.postDelayed(previousRunnable, 0);
    }


    /**
     * Auto Disappear mouse after some duration and reset momentum
     */
    protected void detachPreviousTimer () {
        if (disappearTimer != null) {
            disappearTimer.cancel();
        }
        if (previousRunnable != null) {
            timerHandler.removeCallbacks(previousRunnable);
            momentumStack = 0;
            disappearTimer = new CountDownTimer(10000, 10000) {
                @Override
                public void onTick(long l) { }

                @Override
                public void onFinish() {
                    mPointerControl.disappear();
                }
            };
            disappearTimer.start();
        }
    }

    @Override public void init(@NonNull AccessibilityService s) {
        // Called only once, during service initialisation.
        this.mService = s;
        mPointerControl.reset();
        timerHandler = new Handler();
        operatingMode = OperatingMode.DPAD;
    }

    @Override
    public void updateFromPreferences() {
        // Can be called multiple times, please avoid all side-effects / static hacks.
        scrollSpeed = appPreferences.getScrollSpeed();
        isBossKeyDisabled = appPreferences.isBossKeyDisabled();
        isBossKeySetToToggle = appPreferences.isBossKeySetToToggle();
        bossKey = appPreferences.getBossKeyValue();
        confirmKey = appPreferences.getConfirmKeyValue();
        boolean isBordered = appPreferences.getMouseBordered();

        mPointerControl.setIsBordered(isBordered);
        mPointerControl.updateCursorViewPreferences();

        Log.i(LOG_TAG, "Configuration -- Scroll Speed " + scrollSpeed);
        Log.i(LOG_TAG, "Configuration -- Boss Key Disabled " + isBossKeyDisabled);
        Log.i(LOG_TAG, "Configuration -- Boss Key Toggleable " + isBossKeySetToToggle);
        Log.i(LOG_TAG, "Configuration -- Is Bordered " + isBordered);
        Log.i(LOG_TAG, "Configuration -- Boss Key value " + bossKey);
        Log.i(LOG_TAG, "Configuration -- Confirm Key value " + confirmKey);
    }

    @Override
    public void destroy() {
        synchronized (rootShellLock) {
            closeRootShellLocked();
        }
        if (uinputController != null) {
            uinputController.close();
            uinputController = null;
        }
        uinputTouchDown = false;
        this.mService = null;
    }

    private UinputTouchController getUinputController() throws IOException {
        if (uinputController == null) {
            if (mService == null) throw new IOException("Accessibility service is not connected");
            uinputController = new UinputTouchController(mService);
        }
        return uinputController;
    }

    protected boolean handleBossKey(KeyEvent keyEvent) {
        if (isBossKeyDisabled) {
            return false;
        }

        if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
            if (isBossKeySetToToggle) {
                // 3-way toggle: DPAD -> MOUSE -> SCROLL -> DPAD
                switch (operatingMode) {
                    case DPAD:
                        setOperatingMode(OperatingMode.MOUSE);
                        break;
                    case MOUSE:
                        setOperatingMode(OperatingMode.SCROLL);
                        break;
                    case SCROLL:
                        setOperatingMode(OperatingMode.DPAD);
                        break;
                }
            } else {
                // Long-press to toggle between DPAD and MOUSE/SCROLL
                waitToChange();
                if (operatingMode != OperatingMode.DPAD) {
                    setOperatingMode(operatingMode == OperatingMode.MOUSE ? OperatingMode.SCROLL : OperatingMode.MOUSE);
                }
            }
            return true; // Consume the event
        } else if (keyEvent.getAction() == KeyEvent.ACTION_UP) {
            if (!isBossKeySetToToggle && waitToChange != null) {
                waitToChange.cancel();
                return operatingMode != OperatingMode.DPAD;
            }
        }

        return !isBossKeySetToToggle;
    }

    @Override public boolean perform (KeyEvent keyEvent) {
        // toggle mouse mode if going via bossKey
        if (keyEvent.getKeyCode() == bossKey) {
            return handleBossKey(keyEvent);
        }

        // keep full functionality on full size remotes
        if (keyEvent.getAction() == KeyEvent.ACTION_DOWN && keyEvent.getKeyCode() == KeyEvent.KEYCODE_INFO) {
            setOperatingMode(operatingMode == OperatingMode.DPAD ? OperatingMode.MOUSE : OperatingMode.DPAD);
            return true;
        }

        if (operatingMode == OperatingMode.DPAD) {
            // mouse is disabled, don't do anything and let the system consume this event
            return false;
        }
        boolean consumed = false;
        if (keyEvent.getAction() == KeyEvent.ACTION_DOWN){
            if (scrollCodeMap.containsKey(keyEvent.getKeyCode())) {
                if (operatingMode == OperatingMode.SCROLL || colorSet.contains(keyEvent.getKeyCode()))
                    scroll(keyEvent);
                else if (operatingMode == OperatingMode.MOUSE && mPointerControl.isStuckAtSide() != 0 && keyEvent.getKeyCode() == mPointerControl.isStuckAtSide())
                    click(keyEvent);
                else if (movementCodeMap.containsKey(keyEvent.getKeyCode()))
                    attachTimer(movementCodeMap.get(keyEvent.getKeyCode()));
                consumed = true;
            } else if(keyEvent.getKeyCode() == confirmKey) {
                // just consume this event to prevent propagation
                DPAD_Center_Init_Point = new Point((int) mPointerControl.getPointerLocation().x, (int) mPointerControl.getPointerLocation().y);
                DPAD_SELECT_PRESSED = true;
                dragStarted = false;
                if (confirmLongPressTimer != null) confirmLongPressTimer.cancel();
                confirmLongPressTimer = new CountDownTimer(500, 500) {
                    @Override public void onTick(long millisUntilFinished) {}
                    @Override public void onFinish() {
                        if (DPAD_SELECT_PRESSED && operatingMode == OperatingMode.MOUSE) {
                            if ("uinput".equals(appPreferences.getClickMethod())) {
                                PointF screen = mPointerControl.getPointerScreenLocation();
                                try {
                                    getUinputController().down(Math.round(screen.x), Math.round(screen.y));
                                    uinputTouchDown = true;
                                    Log.i(LOG_TAG, "UINPUT touch DOWN sent");
                                } catch (IOException exception) {
                                    Log.e(LOG_TAG, "UINPUT touch DOWN failed", exception);
                                }
                            } else {
                                dragStarted = true;
                                onDragStart(mPointerControl.getPointerLocation());
                            }
                        }
                    }
                }.start();
                consumed = true;
            }
        } else if (keyEvent.getAction() == KeyEvent.ACTION_UP) {
            // key released, cancel any ongoing effects and clean-up
            if (actionableKeyMap.contains(keyEvent.getKeyCode()) || keyEvent.getKeyCode() == bossKey) {
                detachPreviousTimer();
                consumed = true;
            } else if (keyEvent.getKeyCode() == confirmKey) {
                DPAD_SELECT_PRESSED = false;
                if (confirmLongPressTimer != null) confirmLongPressTimer.cancel();
                detachPreviousTimer();
                Point pInt = new Point((int) mPointerControl.getPointerLocation().x, (int) mPointerControl.getPointerLocation().y);
                if (uinputTouchDown) {
                    try {
                        getUinputController().up();
                        Log.i(LOG_TAG, "UINPUT touch UP sent");
                    } catch (IOException exception) {
                        Log.e(LOG_TAG, "UINPUT touch UP failed", exception);
                    }
                    uinputTouchDown = false;
                } else if (dragStarted) {
                    onDragEnd(mPointerControl.getPointerLocation());
                    dragStarted = false;
                } else if (DPAD_Center_Init_Point.equals(pInt)) {
                    click(keyEvent);
                }
            }
        }
        return consumed;
    }

    public void setOperatingMode(OperatingMode newMode) {
        if (operatingMode == newMode) return;

        operatingMode = newMode;
        switch (newMode) {
            case DPAD:
                mPointerControl.disappear();
                showToast("D-Pad Mode");
                break;
            case MOUSE:
                mPointerControl.reset();
                mPointerControl.reappear();
                showToast("Mouse Mode");
                break;
            case SCROLL:
                showToast("Scroll Mode");
                break;
        }
    }

    private void showToast(String message) {
        if (mService != null && !appPreferences.isHideToastOptionEnabled()) {
            Toast.makeText(mService, message, Toast.LENGTH_SHORT).show();
        } else {
            Log.i(LOG_TAG, message);
        }
    }

    /**
     * Simple count down timer for checking keypress duration
     */
    private void waitToChange() {
        waitToChange = new CountDownTimer(800, 800) {
            @Override
            public void onTick(long l) { }
            @Override
            public void onFinish() {
                setOperatingMode(operatingMode == OperatingMode.DPAD ? OperatingMode.MOUSE : OperatingMode.DPAD);
            }
        };
        waitToChange.start();
    }
}