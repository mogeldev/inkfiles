package com.dsh.inkfiles.android;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.dsh.inkfiles.R;
import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.fs.FileSystem;

import java.util.ArrayList;
import java.util.List;

/**
 * The path row under the header: a home button, a chip naming what kind of place this is, then one
 * entry per folder, the way Cx File Explorer lays it out.
 *
 * <p>Drawn as a scrolling row of labels rather than as a single path string, because a WebDAV
 * collection nests deeply and the useful action is jumping to one of the parts, not reading the
 * whole path. Each entry is a tap target of its own, and the row scrolls to its end whenever the
 * path changes so the folder that is actually open is always the one on screen.</p>
 */
public class CrumbBar extends HorizontalScrollView {

    /** Told which part of the path was tapped. */
    public interface Listener {
        /** The home button: leave the volume and show the list of locations. */
        void onHomeClicked();

        /** One folder in the path, where {@code path} is the absolute path it stands for. */
        void onCrumbClicked(String path);
    }

    private final LinearLayout row;
    private Listener listener;

    public CrumbBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        setHorizontalScrollBarEnabled(false);
        setFillViewport(true);
        row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Rebuilds the row for a location. A null file system empties it. */
    public void setPath(FileSystem fs, String path) {
        row.removeAllViews();
        if (fs == null) {
            return;
        }
        row.addView(homeButton());
        row.addView(chevron());
        row.addView(kindChip(fs));

        List<String> segments = segmentsOf(path);
        String running = "/";
        for (int i = 0; i < segments.size(); i++) {
            running = JvmNames.join(running, segments.get(i));
            row.addView(chevron());
            row.addView(crumb(segments.get(i), running, i == segments.size() - 1));
        }
        // The end of the path is what the user is looking at, so scroll it into view.
        post(new Runnable() {
            @Override
            public void run() {
                fullScroll(View.FOCUS_RIGHT);
            }
        });
    }

    private static List<String> segmentsOf(String path) {
        List<String> out = new ArrayList<>();
        String normalized = JvmNames.normalize(path);
        if ("/".equals(normalized)) {
            return out;
        }
        for (String part : normalized.substring(1).split("/")) {
            if (part.length() > 0) {
                out.add(part);
            }
        }
        return out;
    }

    private View homeButton() {
        ImageView view = new ImageView(getContext());
        view.setImageResource(R.drawable.ic_home);
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setBackgroundResource(R.drawable.button_flat);
        view.setContentDescription(getContext().getString(R.string.action_home));
        view.setClickable(true);
        int size = (int) getResources().getDimension(R.dimen.crumb_icon);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, LinearLayout.LayoutParams.MATCH_PARENT));
        view.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onHomeClicked();
                }
            }
        });
        return view;
    }

    private View chevron() {
        ImageView view = new ImageView(getContext());
        view.setImageResource(R.drawable.ic_chevron);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int width = (int) getResources().getDimension(R.dimen.crumb_chevron);
        view.setLayoutParams(new LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.MATCH_PARENT));
        return view;
    }

    /**
     * Names the kind of place this is - a WebDAV collection, a Windows share, a phone, a card -
     * the way Cx prints a DAV badge at the start of the path. It is a label, not a button.
     */
    private View kindChip(FileSystem fs) {
        TextView view = new TextView(getContext());
        view.setText(kindOf(fs));
        view.setTextSize(12f);
        view.setTextColor(getResources().getColor(R.color.ink));
        view.setBackgroundResource(R.drawable.badge_background);
        view.setSingleLine(true);
        int padH = (int) getResources().getDimension(R.dimen.screen_margin) / 4;
        view.setPadding(padH, 2, padH, 2);
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        params.leftMargin = padH;
        params.rightMargin = padH;
        view.setLayoutParams(params);
        return view;
    }

    private static int kindOf(FileSystem fs) {
        if (fs instanceof com.dsh.inkfiles.fs.SmbFileSystem) {
            return R.string.kind_smb;
        }
        return fs.isRemote() ? R.string.kind_dav : kindOfLocal(fs);
    }

    private static int kindOfLocal(FileSystem fs) {
        if (fs instanceof com.dsh.inkfiles.fs.LocalFileSystem) {
            return "sdcard".equals(((com.dsh.inkfiles.fs.LocalFileSystem) fs).getKind())
                    ? R.string.kind_sdcard : R.string.kind_device;
        }
        return R.string.kind_device;
    }

    private View crumb(String label, final String path, boolean current) {
        TextView view = new TextView(getContext());
        view.setText(label);
        view.setSingleLine(true);
        view.setTextSize(14f);
        view.setTextColor(getResources().getColor(R.color.ink));
        if (current) {
            view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        }
        view.setBackgroundResource(R.drawable.button_flat);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setClickable(true);
        int padH = (int) getResources().getDimension(R.dimen.screen_margin) / 2;
        view.setPadding(padH, 0, padH, 0);
        view.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT));
        view.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onCrumbClicked(path);
                }
            }
        });
        return view;
    }
}
