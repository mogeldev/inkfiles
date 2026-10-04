package com.dsh.inkfiles.android;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import com.dsh.inkfiles.R;

/**
 * One place that decides how a dialog looks.
 *
 * <p>Every dialog in this app is built through here, and the chrome is applied to the views the
 * dialog turns out to have rather than left to the theme. That is not belt and braces, it is what
 * the target device needed. On the reader a dialog comes up as a card the ROM assembles itself -
 * a {@code parentPanel} with its own layered background, its own white panels inside it, and two
 * {@code ImageView} rules above and below the list - and none of it reads the theme attributes
 * that are supposed to style it. Setting {@code android:alertDialogTheme} on the builder, whose
 * compiled {@code android:windowBackground} is the frame, changed nothing: three screenshots
 * before and after were pixel for pixel identical, and the window came up with a plain
 * {@code ColorDrawable}.</p>
 *
 * <p>What that card looked like on the panel: a soft grey edge that e-paper renders as four
 * disconnected hooks, and rules whose shaded nine-patch ends land as a hook at either side. A list
 * of actions floated on the page with nothing to say where it began or ended.</p>
 *
 * <p>The work happens after {@code show()}. Touching the window earlier forces the decor to be
 * built, and {@code AlertController.installContent}, which runs from the dialog's
 * {@code onCreate}, then throws {@code requestFeature() must be called before adding content}.</p>
 */
public final class AppDialogs {

    private AppDialogs() {
    }

    /** A builder for a dialog in the app's monochrome dialog theme. */
    public static AlertDialog.Builder builder(final Context context) {
        return new AlertDialog.Builder(context, R.style.AppDialog) {
            @Override
            public AlertDialog show() {
                AlertDialog dialog = create();
                dialog.show();
                applyChrome(context, dialog);
                return dialog;
            }
        };
    }

    private static void applyChrome(Context context, AlertDialog dialog) {
        Resources resources = context.getResources();
        Window window = dialog.getWindow();
        if (window != null) {
            // The window itself stays plain paper: the frame belongs on the card, and a frame on
            // both would draw two rectangles whenever the card is inset from the window edge.
            window.setBackgroundDrawable(new ColorDrawable(resources.getColor(R.color.paper)));
        }

        View card = find(dialog, "parentPanel");
        if (card != null) {
            card.setBackgroundDrawable(resources.getDrawable(R.drawable.dialog_frame));
        }
        // These carry the same card fill as the panel and sit on top of it, so they would cover
        // the frame's edge.
        String[] panels = {"topPanel", "contentPanel", "buttonPanel"};
        for (String name : panels) {
            View panel = find(dialog, name);
            if (panel != null) {
                panel.setBackgroundDrawable(null);
            }
        }
        // The two rules the platform puts under the title and above the buttons.
        String[] rules = {"titleDivider", "titleDivider2"};
        for (String name : rules) {
            View rule = find(dialog, name);
            if (rule instanceof ImageView) {
                ImageView image = (ImageView) rule;
                image.setImageDrawable(resources.getDrawable(R.drawable.dialog_list_divider));
                image.setScaleType(ImageView.ScaleType.FIT_XY);
                image.setBackgroundDrawable(null);
            }
        }
        // And the dividers between the rows of a list dialog.
        ListView list = dialog.getListView();
        if (list != null) {
            list.setDivider(resources.getDrawable(R.drawable.dialog_list_divider));
            list.setDividerHeight(Math.max(1, Math.round(resources.getDisplayMetrics().density)));
        }
        // The title, in the same weight and colour as the header of the screen behind it.
        View title = find(dialog, "alertTitle");
        if (title instanceof TextView) {
            TextView text = (TextView) title;
            text.setTypeface(text.getTypeface(), Typeface.BOLD);
            text.setTextColor(resources.getColor(R.color.ink));
        }
    }

    /**
     * Finds one of the dialog's own views by the name the framework gives it.
     *
     * <p>{@code parentPanel} and the two rules are not in {@code android.R.id}, so they are looked
     * up by name. A name that this ROM does not have returns null and is simply skipped, which is
     * what keeps a dialog on some other Android from breaking.</p>
     */
    private static View find(AlertDialog dialog, String name) {
        int id = dialog.getContext().getResources().getIdentifier(name, "id", "android");
        return id == 0 ? null : dialog.findViewById(id);
    }
}
