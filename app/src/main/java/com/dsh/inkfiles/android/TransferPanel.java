package com.dsh.inkfiles.android;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.dsh.inkfiles.R;
import com.dsh.inkfiles.core.Format;

import java.util.Locale;

/**
 * The page a transfer runs on, laid out like the one Cx File Explorer shows: what is being moved,
 * from where to where, how far along it is, how fast, and how much time is left.
 *
 * <p>It covers the whole window rather than floating in a dialog. A transfer on this device can
 * run for minutes, and a dialog would either block the browser or sit over it half drawn; a page
 * that owns the screen has room for the two paths and the numbers, which is exactly what the user
 * wants to see while waiting.</p>
 *
 * <p>Repaints are throttled. Every update repaints a region of an e-paper panel, and the progress
 * callback fires far more often than a person can read; a few updates a second is smooth enough
 * and leaves the panel alone the rest of the time. A new file in the batch always paints at once,
 * so the name and the counter never lag behind.</p>
 */
public class TransferPanel extends LinearLayout {

    /** How long between two repaints of the numbers. */
    private static final long REFRESH_MS = 400L;

    private TextView title;
    private TextView percent;
    private TextView fromLabel;
    private TextView from;
    private TextView toLabel;
    private TextView to;
    private TextView bytes;
    private TextView rate;
    private TextView items;
    private TextView remaining;
    private TextView elapsed;
    private ProgressBar bar;

    private long startedAt;
    private long itemStartedAt;
    private long lastAt;
    private long lastBytes;
    private long lastRefreshAt;
    private int lastIndex = -1;
    private long ratePerSecond = -1L;

    public TransferPanel(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /**
     * The child views are looked up here rather than in the constructor.
     *
     * <p>A view named as the root of a layout is constructed by the inflater before any of its
     * children exist, so {@code findViewById} in the constructor returns null for every one of
     * them - which is exactly how the first build of this page threw a NullPointerException the
     * moment a paste started.</p>
     */
    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        title = (TextView) findViewById(R.id.transfer_title);
        percent = (TextView) findViewById(R.id.transfer_percent);
        fromLabel = (TextView) findViewById(R.id.transfer_from_label);
        from = (TextView) findViewById(R.id.transfer_from);
        toLabel = (TextView) findViewById(R.id.transfer_to_label);
        to = (TextView) findViewById(R.id.transfer_to);
        bytes = (TextView) findViewById(R.id.transfer_bytes);
        rate = (TextView) findViewById(R.id.transfer_rate);
        items = (TextView) findViewById(R.id.transfer_items);
        remaining = (TextView) findViewById(R.id.transfer_remaining);
        elapsed = (TextView) findViewById(R.id.transfer_elapsed);
        bar = (ProgressBar) findViewById(R.id.transfer_bar);
    }

    public void setCancelListener(OnClickListener listener) {
        ((Button) findViewById(R.id.transfer_cancel)).setOnClickListener(listener);
    }

    /**
     * Puts the page on screen and resets every figure.
     *
     * @param toText the destination as "Location /path", or null for an operation that has none,
     *               such as deleting
     */
    public void begin(int titleRes, String fromText, String toText, int itemCount) {
        long now = System.currentTimeMillis();
        startedAt = now;
        itemStartedAt = now;
        lastAt = now;
        lastBytes = 0L;
        lastRefreshAt = 0L;
        lastIndex = -1;
        ratePerSecond = -1L;

        title.setText(titleRes);
        percent.setText(percentText(0d));
        boolean hasSource = fromText != null && fromText.length() > 0;
        fromLabel.setVisibility(hasSource ? VISIBLE : GONE);
        from.setVisibility(hasSource ? VISIBLE : GONE);
        from.setText(hasSource ? fromText : "");
        boolean hasTarget = toText != null && toText.length() > 0;
        toLabel.setVisibility(hasTarget ? VISIBLE : GONE);
        to.setVisibility(hasTarget ? VISIBLE : GONE);
        to.setText(hasTarget ? toText : "");
        bytes.setText(getContext().getString(R.string.transfer_bytes, "0 B", "--"));
        rate.setText("");
        items.setText(getContext().getString(R.string.transfer_progress, 0, itemCount));
        remaining.setText(getContext().getString(R.string.transfer_remaining)
                + " " + getContext().getString(R.string.transfer_preparing));
        elapsed.setText(getContext().getString(R.string.transfer_elapsed) + " " + hms(0L));
        bar.setProgress(0);
        setVisibility(VISIBLE);
    }

    /** One progress callback from a transfer. Safe to call far more often than it repaints. */
    public void progress(int index, int total, long transferred, long totalBytes) {
        if (getVisibility() != VISIBLE) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean newItem = index != lastIndex;
        if (newItem) {
            lastIndex = index;
            itemStartedAt = now;
            lastAt = now;
            lastBytes = 0L;
            lastRefreshAt = 0L;
        }

        long sinceSample = now - lastAt;
        if (sinceSample >= REFRESH_MS) {
            long delta = transferred - lastBytes;
            if (delta > 0) {
                long sample = delta * 1000L / sinceSample;
                // A little smoothing: one slow socket read should not swing the estimate.
                ratePerSecond = ratePerSecond <= 0 ? sample : (ratePerSecond * 3 + sample) / 4;
            }
            lastAt = now;
            lastBytes = transferred;
        }

        double pct = totalBytes > 0
                ? Math.min(100d, transferred * 100d / (double) totalBytes) : 0d;
        boolean due = lastRefreshAt == 0L || now - lastRefreshAt >= REFRESH_MS || pct >= 100d;
        if (!due) {
            return;
        }
        lastRefreshAt = now;

        percent.setText(percentText(pct));
        bar.setProgress((int) pct);
        bytes.setText(getContext().getString(R.string.transfer_bytes,
                Format.bytes(transferred), totalBytes > 0 ? Format.bytes(totalBytes) : "--"));
        rate.setText(ratePerSecond > 0
                ? getContext().getString(R.string.transfer_rate, Format.bytes(ratePerSecond)) : "");
        items.setText(getContext().getString(R.string.transfer_progress, index + 1, total));
        if (ratePerSecond > 0 && totalBytes > transferred) {
            long rest = (totalBytes - transferred) * 1000L / ratePerSecond;
            remaining.setText(getContext().getString(R.string.transfer_remaining) + " " + hms(rest));
        } else {
            remaining.setText(getContext().getString(R.string.transfer_remaining) + " --");
        }
        elapsed.setText(getContext().getString(R.string.transfer_elapsed) + " " + hms(now - startedAt));
    }

    /** Takes the page off screen. The last figure stays behind for the listing underneath. */
    public void hide() {
        setVisibility(GONE);
    }

    private String percentText(double pct) {
        return getContext().getString(R.string.transfer_percent,
                String.format(Locale.US, "%.1f", pct));
    }

    /** h:mm:ss, the shape Cx uses for both clocks on this page. */
    static String hms(long millis) {
        long seconds = Math.max(0L, millis) / 1000L;
        return String.format(Locale.US, "%d:%02d:%02d", seconds / 3600L,
                (seconds % 3600L) / 60L, seconds % 60L);
    }
}
