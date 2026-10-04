package com.dsh.inkfiles.android;

import android.app.Activity;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.Locale;

/**
 * Full-screen repaint for e-paper panels.
 *
 * <p><b>Why this works everywhere.</b> An e-paper controller chooses an update waveform from how
 * much of the panel changed. Redraw a small region and it does a fast partial update, which leaves
 * a faint copy of what was there before; redraw the entire panel and it does a full update, which
 * clears the panel first and comes back clean. That decision belongs to the panel, not to the app,
 * so simply painting the whole window black, then white, then letting the UI draw again is enough
 * to force a full update - on this ROM, on any other Android e-reader, and harmlessly on an LCD.</p>
 *
 * <p><b>Why not the vendor API.</b> Several readers ship one: this ROM has
 * {@code ntx.fb.Screen} and {@code ntx.epd.WindowManagerServiceEx}, Onyx has
 * {@code EpdController}. They are not used here. On the Tolino those classes end up in
 * {@code /dev/graphics/fb0}, which is owned by {@code root:graphics} with mode 0660 and is
 * therefore closed to an application, and their update-mode constants are undocumented. Rather
 * than call into them blind, the flash above goes through the ordinary window path. A vendor
 * adapter could be added later behind {@link #describePanel()} if a device ever needs one.</p>
 */
public final class EinkRefresh {

    private static final String TAG = "Inkfiles";

    /** How long the panel is held black and then white. Two frames is all the controller needs. */
    private static final long INK_HOLD_MS = 60L;
    private static final long PAPER_HOLD_MS = 60L;

    private static Boolean einkDevice;
    private static String panelDescription;
    private static boolean running;

    private EinkRefresh() {
    }

    /**
     * Whether this looks like an e-paper device. Used only to pick the default for the flash
     * preference, so a wrong answer costs nothing but a setting.
     */
    public static boolean isEinkDevice() {
        if (einkDevice != null) {
            return einkDevice;
        }
        boolean eink = false;
        try {
            if (property("ro.hw.epd_resolution").length() > 0
                    || property("ro.hw.epd_waveform").length() > 0) {
                eink = true;
            }
            if (property("ro.product.display").toLowerCase(Locale.US).contains("eink")) {
                eink = true;
            }
        } catch (Throwable ignored) {
            // No readable properties: fall back to the class probe below.
        }
        if (!eink) {
            eink = classPresent("ntx.fb.Screen")
                    || classPresent("ntx.epd.WindowManagerServiceEx")
                    || classPresent("com.onyx.android.sdk.device.EpdController");
        }
        einkDevice = eink;
        return eink;
    }

    /** A short phrase naming the panel this build found, for the settings screen. */
    public static String describePanel() {
        if (panelDescription == null) {
            if (classPresent("ntx.fb.Screen")) {
                panelDescription = "Tolino / Kobo NTX panel (ntx.fb)";
            } else if (classPresent("com.onyx.android.sdk.device.EpdController")) {
                panelDescription = "Onyx panel (EpdController)";
            } else if (isEinkDevice()) {
                panelDescription = "e-paper panel, vendor unknown";
            } else {
                panelDescription = "no e-paper panel detected";
            }
        }
        return panelDescription;
    }

    /** Repaints the whole window black, then white, then as the app's own UI. */
    public static void flash(final Activity activity) {
        if (activity == null || activity.isFinishing() || running) {
            return;
        }
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (!(decor instanceof ViewGroup)) {
            return;
        }
        final ViewGroup root = (ViewGroup) decor;
        final View overlay = new View(activity);
        overlay.setBackgroundColor(0xff000000);
        // Swallows taps for the duration so a queued press cannot land on a hidden button.
        overlay.setClickable(true);
        try {
            root.addView(overlay, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        } catch (Throwable t) {
            Log.w(TAG, "screen refresh: cannot add the overlay", t);
            return;
        }
        running = true;
        Log.i(TAG, "screen refresh: painting the window black, then white, then the UI");
        root.postDelayed(new Runnable() {
            @Override
            public void run() {
                overlay.setBackgroundColor(0xffffffff);
                root.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            root.removeView(overlay);
                        } catch (Throwable t) {
                            Log.w(TAG, "screen refresh: cannot remove the overlay", t);
                        }
                        running = false;
                    }
                }, PAPER_HOLD_MS);
            }
        }, INK_HOLD_MS);
    }

    /**
     * Flashes after the next layout pass, so the panel is cleared once the new content exists
     * rather than before it. Called after a listing has been shown.
     */
    public static void flashWhenEnabled(final Activity activity, boolean enabled) {
        if (!enabled) {
            return;
        }
        View decor = activity == null || activity.getWindow() == null
                ? null : activity.getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        decor.post(new Runnable() {
            @Override
            public void run() {
                flash(activity);
            }
        });
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String property(String name) {
        try {
            Class<?> type = Class.forName("android.os.SystemProperties");
            Object value = type.getMethod("get", String.class).invoke(null, name);
            return value == null ? "" : value.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
