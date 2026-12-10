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
    private static final long ADJACENT_SEGMENT_GAP_MS = 5000L;

    private long currentMediaId = -1L;
    private List<SkipSegment> segments = Collections.emptyList();
    private final Set<Long> skippedSegmentStarts = new HashSet<>();

    public synchronized void setSegments(long mediaId, @NonNull List<SkipSegment> newSegments) {
        if (mediaId != currentMediaId) {
            currentMediaId = mediaId;
            skippedSegmentStarts.clear();
        }
        List<SkipSegment> sorted = new ArrayList<>(newSegments);
        Collections.sort(sorted, (a, b) -> Long.compare(a.getStartMs(), b.getStartMs()));
        segments = sorted;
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
        for (int i = 0; i < segments.size(); i++) {
            SkipSegment segment = segments.get(i);
            if (skippedSegmentStarts.contains(segment.getStartMs())) {
                continue;
            }
            long clampedEnd = Math.min(segment.getEndMs(), durationMs);
            if (positionMs >= segment.getStartMs() && positionMs < clampedEnd - MIN_REMAINING_TO_SKIP_MS) {
                skippedSegmentStarts.add(segment.getStartMs());
                long mergedEnd = clampedEnd;
                StringBuilder summaryBuilder = new StringBuilder(segment.getSummary());
                for (int j = i + 1; j < segments.size(); j++) {
                    SkipSegment next = segments.get(j);
                    if (skippedSegmentStarts.contains(next.getStartMs())) {
                        continue;
                    }
                    if (next.getStartMs() > mergedEnd + ADJACENT_SEGMENT_GAP_MS) {
                        break;
                    }
                    skippedSegmentStarts.add(next.getStartMs());
                    long nextEnd = Math.min(next.getEndMs(), durationMs);
                    if (nextEnd > mergedEnd) {
                        mergedEnd = nextEnd;
                    }
                    if (!next.getSummary().isEmpty() && summaryBuilder.indexOf(next.getSummary()) < 0) {
                        if (summaryBuilder.length() > 0) {
                            summaryBuilder.append("; ");
                        }
                        summaryBuilder.append(next.getSummary());
                    }
                }
                if (mergedEnd == clampedEnd) {
                    return segment;
                }
                return new SkipSegment(segment.getStartMs(), mergedEnd,
                        segment.getLabel(), summaryBuilder.toString());
            }
        }
        return null;
    }
}
