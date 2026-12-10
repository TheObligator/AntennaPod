package de.danoeh.antennapod.playback.service.internal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.storage.preferences.UserPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class AiSkipController {
    private static final long MIN_REMAINING_TO_SKIP_MS = 1000L;

    private long currentMediaId = -1L;
    private List<SkipSegment> segments = Collections.emptyList();
    private final Set<Long> skippedSegmentStarts = new HashSet<>();

    public synchronized void setSegments(long mediaId, @NonNull List<SkipSegment> newSegments) {
        if (mediaId != currentMediaId) {
            currentMediaId = mediaId;
            skippedSegmentStarts.clear();
        }
        segments = new ArrayList<>(newSegments);
    }

    public synchronized void clear() {
        currentMediaId = -1L;
        segments = Collections.emptyList();
        skippedSegmentStarts.clear();
    }

    @Nullable
    public synchronized SkipSegment findSegmentToSkip(long positionMs, long durationMs) {
        if (!UserPreferences.isAiSkipEnabled()) {
            return null;
        }
        return findSegmentToSkipUnchecked(positionMs, durationMs);
    }

    @Nullable
    public synchronized SkipSegment findSegmentToSkipUnchecked(long positionMs, long durationMs) {
        if (segments.isEmpty() || durationMs <= 0L) {
            return null;
        }
        for (SkipSegment segment : segments) {
            if (skippedSegmentStarts.contains(segment.getStartMs())) {
                continue;
            }
            long clampedEnd = Math.min(segment.getEndMs(), durationMs);
            if (positionMs >= segment.getStartMs() && positionMs < clampedEnd - MIN_REMAINING_TO_SKIP_MS) {
                skippedSegmentStarts.add(segment.getStartMs());
                return segment;
            }
        }
        return null;
    }
}
