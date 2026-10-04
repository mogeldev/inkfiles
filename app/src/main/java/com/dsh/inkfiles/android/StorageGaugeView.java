package com.dsh.inkfiles.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import com.dsh.inkfiles.R;

/**
 * The storage gauge at the top of the location list, the way Cx File Explorer has one: a ring that
 * fills as the volume does, with the figure, the volume's name and its used / total size inside it.
 *
 * <p>Drawn rather than composed from views, so it stays crisp at any size and the three lines can
 * be centred as one block. Monochrome by necessity - an e-paper panel cannot show a coloured arc,
 * and a gradient would be dithered into a banded mess - so the ring is two flat tones and the
 * filled part carries the meaning on its own.</p>
 */
public class StorageGaugeView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint figurePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint detailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Rect figureBounds = new Rect();
    private final Rect labelBounds = new Rect();
    private final Rect detailBounds = new Rect();

    private float fraction = -1f;
    private String figure = "--";
    private String label = "";
    private String detail = "";

    // getResources().getColor(int) is deprecated from API 23 in favour of the themed overload,
    // which does not exist on API 19. This build has to run there.
    @SuppressWarnings("deprecation")
    public StorageGaugeView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().scaledDensity;
        float stroke = getResources().getDimension(R.dimen.gauge_stroke);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(stroke);
        trackPaint.setColor(getResources().getColor(R.color.rule_soft));

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(stroke);
        arcPaint.setStrokeCap(Paint.Cap.BUTT);
        arcPaint.setColor(getResources().getColor(R.color.ink));

        figurePaint.setColor(getResources().getColor(R.color.ink));
        figurePaint.setTextAlign(Paint.Align.CENTER);
        figurePaint.setFakeBoldText(true);
        figurePaint.setTextSize(34f * density);

        labelPaint.setColor(getResources().getColor(R.color.ink));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(15f * density);

        detailPaint.setColor(getResources().getColor(R.color.ink_soft));
        detailPaint.setTextAlign(Paint.Align.CENTER);
        detailPaint.setTextSize(13f * density);

        updateContentDescription();
    }

    /**
     * @param usedFraction how much of the volume is in use, 0..1, or a negative value when the
     *                     size is unknown - the ring is then drawn empty rather than lying
     */
    public void setUsage(String figure, String label, String detail, float usedFraction) {
        this.figure = figure == null ? "" : figure;
        this.label = label == null ? "" : label;
        this.detail = detail == null ? "" : detail;
        this.fraction = usedFraction;
        updateContentDescription();
        invalidate();
    }

    private void updateContentDescription() {
        // Keeps the gauge readable in a UI dump, which is how it gets checked on the device.
        setContentDescription(figure + " " + label + " " + detail);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Always square: a ring in a stretched box is an ellipse.
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        int size = Math.min(width > 0 ? width : height, height > 0 ? height : width);
        if (size <= 0) {
            size = (int) getResources().getDimension(R.dimen.gauge_size);
        }
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float stroke = arcPaint.getStrokeWidth();
        float inset = stroke / 2f + 1f;
        oval.set(inset, inset, getWidth() - inset, getHeight() - inset);

        canvas.drawArc(oval, 0f, 360f, false, trackPaint);
        if (fraction > 0f) {
            canvas.drawArc(oval, -90f, Math.min(360f, fraction * 360f), false, arcPaint);
        }

        // Centre the ink, not the baselines. Stacking lines by font size puts the block low in the
        // ring, because a figure sits entirely above its baseline while a caption sits almost
        // entirely above its own. Measuring the drawn bounds of each line and centring that block
        // is what makes the gauge look centred.
        float centreX = getWidth() / 2f;
        float centreY = getHeight() / 2f;
        boolean hasLabel = label.length() > 0;
        boolean hasDetail = detail.length() > 0;
        figurePaint.getTextBounds(figure, 0, figure.length(), figureBounds);
        if (hasLabel) {
            labelPaint.getTextBounds(label, 0, label.length(), labelBounds);
        }
        if (hasDetail) {
            detailPaint.getTextBounds(detail, 0, detail.length(), detailBounds);
        }
        float gap = figurePaint.getTextSize() * 0.18f;
        float block = figureBounds.height()
                + (hasLabel ? gap + labelBounds.height() : 0f)
                + (hasDetail ? gap + detailBounds.height() : 0f);
        float top = centreY - block / 2f;

        canvas.drawText(figure, centreX, top - figureBounds.top, figurePaint);
        float cursor = top + figureBounds.height();
        if (hasLabel) {
            cursor += gap;
            canvas.drawText(label, centreX, cursor - labelBounds.top, labelPaint);
            cursor += labelBounds.height();
        }
        if (hasDetail) {
            cursor += gap;
            canvas.drawText(detail, centreX, cursor - detailBounds.top, detailPaint);
        }
    }
}
