package de.danoeh.antennapod.ui.screen.episode;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.ui.common.ThemeUtils;

import java.util.List;

public class SkipTimelineView extends View {
    private final Paint paintTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paintProgress = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paintSkip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final Path clipPath = new Path();
    private float density;
    private float progressRatio = 0.0f;
    private float[] skipRanges;

    public SkipTimelineView(Context context) {
        super(context);
        init(context);
    }

    public SkipTimelineView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public SkipTimelineView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        paintTrack.setColor(ThemeUtils.getColorFromAttr(context, R.attr.colorSurfaceVariant));
        paintTrack.setAlpha(128);
        paintProgress.setColor(ThemeUtils.getColorFromAttr(context, R.attr.colorPrimary));
        paintSkip.setColor(ThemeUtils.getColorFromAttr(context, R.attr.icon_yellow));
    }

    public void setTimeline(@Nullable List<SkipSegment> segments, long positionMs, long durationMs) {
        if (durationMs <= 0L) {
            progressRatio = 0.0f;
            skipRanges = null;
        } else {
            progressRatio = Math.max(0.0f, Math.min(1.0f, positionMs / (float) durationMs));
            if (segments == null || segments.isEmpty()) {
                skipRanges = null;
            } else {
                skipRanges = new float[segments.size() * 2];
                for (int i = 0; i < segments.size(); i++) {
                    SkipSegment segment = segments.get(i);
                    float start = Math.max(0.0f, Math.min(1.0f, segment.getStartMs() / (float) durationMs));
                    float end = Math.max(start, Math.min(1.0f, segment.getEndMs() / (float) durationMs));
                    skipRanges[i * 2] = start;
                    skipRanges[i * 2 + 1] = end;
                }
            }
        }
        invalidate();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float left = getPaddingLeft();
        float top = getPaddingTop();
        float right = getWidth() - getPaddingRight();
        float bottom = getHeight() - getPaddingBottom();
        float width = right - left;
        float height = bottom - top;
        if (width <= 0.0f || height <= 0.0f) {
            return;
        }

        float radius = height / 2.0f;
        trackRect.set(left, top, right, bottom);
        clipPath.reset();
        clipPath.addRoundRect(trackRect, radius, radius, Path.Direction.CW);

        final int saveCount = canvas.save();
        canvas.clipPath(clipPath);
        canvas.drawRect(trackRect, paintTrack);

        if (progressRatio > 0.0f) {
            canvas.drawRect(left, top, left + width * progressRatio, bottom, paintProgress);
        }

        if (skipRanges != null) {
            float minWidth = density * 2.5f;
            for (int i = 0; i < skipRanges.length; i += 2) {
                float segLeft = left + skipRanges[i] * width;
                float segRight = Math.min(right, Math.max(left + skipRanges[i + 1] * width, segLeft + minWidth));
                if (segRight > segLeft) {
                    canvas.drawRect(segLeft, top, segRight, bottom, paintSkip);
                }
            }
        }
        canvas.restoreToCount(saveCount);
    }
}
