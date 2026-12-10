package de.danoeh.antennapod.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class SkipSegment {
    private final long startMs;
    private final long endMs;
    @NonNull
    private final String label;
    @NonNull
    private final String summary;

    public SkipSegment(long startMs, long endMs, @NonNull String label, @NonNull String summary) {
        this.startMs = startMs;
        this.endMs = endMs;
        this.label = label;
        this.summary = summary;
    }

    public long getStartMs() {
        return startMs;
    }

    public long getEndMs() {
        return endMs;
    }

    @NonNull
    public String getLabel() {
        return label;
    }

    @NonNull
    public String getSummary() {
        return summary;
    }

    public long getDurationMs() {
        return Math.max(0L, endMs - startMs);
    }

    public boolean contains(long positionMs) {
        return positionMs >= startMs && positionMs < endMs;
    }

    @Nullable
    public SkipSegment adjusted(long startAdjustmentMs, long endAdjustmentMs, long durationMs) {
        long adjustedStart = Math.max(0L, startMs - startAdjustmentMs);
        long adjustedEnd = Math.max(0L, endMs + endAdjustmentMs);
        if (durationMs > 0L) {
            adjustedEnd = Math.min(durationMs, adjustedEnd);
        }
        if (adjustedEnd <= adjustedStart) {
            return null;
        }
        if (adjustedStart == startMs && adjustedEnd == endMs) {
            return this;
        }
        return new SkipSegment(adjustedStart, adjustedEnd, label, summary);
    }

    @NonNull
    public static List<SkipSegment> adjustList(@Nullable List<SkipSegment> segments,
                                               long startAdjustmentMs, long endAdjustmentMs, long durationMs) {
        if (segments == null || segments.isEmpty()) {
            return Collections.emptyList();
        }
        if (startAdjustmentMs == 0L && endAdjustmentMs == 0L && durationMs <= 0L) {
            return segments;
        }
        List<SkipSegment> result = new ArrayList<>(segments.size());
        for (SkipSegment segment : segments) {
            SkipSegment adjusted = segment.adjusted(startAdjustmentMs, endAdjustmentMs, durationMs);
            if (adjusted != null) {
                result.add(adjusted);
            }
        }
        return result;
    }
}
