package de.danoeh.antennapod.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.UUID;

public final class SkipAnalysisStatus {
    public enum State {
        NONE,
        QUEUED,
        UPLOADING,
        ANALYZING,
        PARSED,
        FAILED
    }

    private static final SkipAnalysisStatus NONE_INSTANCE =
            new SkipAnalysisStatus(State.NONE, null, false, 0L, -1, null);

    @NonNull
    private final State state;
    @Nullable
    private final String message;
    private final boolean timedOut;
    private final long updatedAtMs;
    private final int segmentCount;
    @Nullable
    private final UUID workerId;

    private SkipAnalysisStatus(@NonNull State state, @Nullable String message, boolean timedOut,
                               long updatedAtMs, int segmentCount, @Nullable UUID workerId) {
        this.state = state;
        this.message = message;
        this.timedOut = timedOut;
        this.updatedAtMs = updatedAtMs;
        this.segmentCount = segmentCount;
        this.workerId = workerId;
    }

    @NonNull
    public static SkipAnalysisStatus none() {
        return NONE_INSTANCE;
    }

    @NonNull
    public static SkipAnalysisStatus queued(@Nullable String message, @Nullable UUID workerId) {
        return new SkipAnalysisStatus(State.QUEUED, message, false, System.currentTimeMillis(), -1, workerId);
    }

    @NonNull
    public static SkipAnalysisStatus uploading(@Nullable UUID workerId) {
        return new SkipAnalysisStatus(State.UPLOADING, null, false, System.currentTimeMillis(), -1, workerId);
    }

    @NonNull
    public static SkipAnalysisStatus analyzing(@Nullable UUID workerId) {
        return new SkipAnalysisStatus(State.ANALYZING, null, false, System.currentTimeMillis(), -1, workerId);
    }

    @NonNull
    public static SkipAnalysisStatus parsed(int segmentCount, long updatedAtMs) {
        return new SkipAnalysisStatus(State.PARSED, null, false, updatedAtMs, segmentCount, null);
    }

    @NonNull
    public static SkipAnalysisStatus failed(@Nullable String message, boolean timedOut, long updatedAtMs) {
        return new SkipAnalysisStatus(State.FAILED, message, timedOut, updatedAtMs, -1, null);
    }

    @NonNull
    public State getState() {
        return state;
    }

    @Nullable
    public String getMessage() {
        return message;
    }

    public boolean isTimedOut() {
        return timedOut;
    }

    public long getUpdatedAtMs() {
        return updatedAtMs;
    }

    public int getSegmentCount() {
        return segmentCount;
    }

    @Nullable
    public UUID getWorkerId() {
        return workerId;
    }

    public boolean isInProgress() {
        return state == State.QUEUED || state == State.UPLOADING || state == State.ANALYZING;
    }

    public boolean isFailed() {
        return state == State.FAILED;
    }

    public boolean isParsed() {
        return state == State.PARSED;
    }

    public boolean isSameVisualState(@Nullable SkipAnalysisStatus other) {
        if (other == null) {
            return false;
        }
        return state == other.state
                && timedOut == other.timedOut
                && segmentCount == other.segmentCount
                && Objects.equals(message, other.message);
    }
}
