package de.danoeh.antennapod.model.feed;

import androidx.annotation.NonNull;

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
}
