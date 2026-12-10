package de.danoeh.antennapod.event;

public class SkipSegmentsUpdatedEvent {
    public final long mediaId;

    public SkipSegmentsUpdatedEvent(long mediaId) {
        this.mediaId = mediaId;
    }
}
