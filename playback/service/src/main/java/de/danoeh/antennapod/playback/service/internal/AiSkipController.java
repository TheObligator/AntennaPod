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
    private static final long DEFAULT_ADJACENT_SEGMENT_GAP_MS = UserPreferences.DEFAULT_AI_SKIP_CHAIN_GAP_MS;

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
        return findSegmentToSkipUnchecked(positionMs, durationMs,
                UserPreferences.getAiSkipStartAdjustmentMs(),
                UserPreferences.getAiSkipEndAdjustmentMs(),
                UserPreferences.getAiSkipChainGapMs());
    }

    @Nullable
    public synchronized SkipSegment findSegmentToSkipUnchecked(long positionMs, long durationMs) {
        return findSegmentToSkipUnchecked(positionMs, durationMs, 0L, 0L, DEFAULT_ADJACENT_SEGMENT_GAP_MS);
    }

    @Nullable
    public synchronized SkipSegment findSegmentToSkipUnchecked(long positionMs, long durationMs,
                                                               long startAdjustmentMs, long endAdjustmentMs,
                                                               long chainGapMs) {
        if (segments.isEmpty() || durationMs <= 0L) {
            return null;
        }
        long effChainGap = Math.max(0L, chainGapMs);
        for (int i = 0; i < segments.size(); i++) {
            SkipSegment segment = segments.get(i);
            if (skippedSegmentStarts.contains(segment.getStartMs())) {
                continue;
            }
            long clampedEnd = Math.min(segment.getEndMs(), durationMs);
            long rawMergedEnd = clampedEnd;
            List<Integer> chainedIndices = new ArrayList<>();
            chainedIndices.add(i);
            for (int j = i + 1; j < segments.size(); j++) {
                SkipSegment next = segments.get(j);
                if (skippedSegmentStarts.contains(next.getStartMs())) {
                    continue;
                }
                long currentEffectiveEnd = Math.min(durationMs, Math.max(0L, rawMergedEnd + endAdjustmentMs));
                long nextEffectiveStart = Math.max(0L, next.getStartMs() - startAdjustmentMs);
                if (next.getStartMs() > rawMergedEnd + effChainGap && nextEffectiveStart > currentEffectiveEnd) {
                    break;
                }
                chainedIndices.add(j);
                long nextEnd = Math.min(next.getEndMs(), durationMs);
                if (nextEnd > rawMergedEnd) {
                    rawMergedEnd = nextEnd;
                }
            }
            long adjustedStart = Math.max(0L, segment.getStartMs() - startAdjustmentMs);
            long adjustedEnd = Math.min(durationMs, Math.max(0L, rawMergedEnd + endAdjustmentMs));
            if (positionMs >= adjustedStart && positionMs < adjustedEnd - MIN_REMAINING_TO_SKIP_MS) {
                StringBuilder summaryBuilder = new StringBuilder();
                for (int idx : chainedIndices) {
                    SkipSegment chained = segments.get(idx);
                    skippedSegmentStarts.add(chained.getStartMs());
                    if (!chained.getSummary().isEmpty() && summaryBuilder.indexOf(chained.getSummary()) < 0) {
                        if (summaryBuilder.length() > 0) {
                            summaryBuilder.append("; ");
                        }
                        summaryBuilder.append(chained.getSummary());
                    }
                }
                if (chainedIndices.size() == 1
                        && adjustedStart == segment.getStartMs()
                        && adjustedEnd == clampedEnd) {
                    return segment;
                }
                return new SkipSegment(adjustedStart, adjustedEnd,
                        segment.getLabel(), summaryBuilder.toString());
            }
        }
        return null;
    }
}
