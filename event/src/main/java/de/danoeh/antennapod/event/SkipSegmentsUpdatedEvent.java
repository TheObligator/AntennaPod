package de.danoeh.antennapod.event;

public class SkipSegmentsUpdatedEvent {
    public static final long ALL_MEDIA = -1L;
    public final long mediaId;

    public SkipSegmentsUpdatedEvent(long mediaId) {
        this.mediaId = mediaId;
    }

    public boolean isAllMedia() {
        return mediaId == ALL_MEDIA;
    }

    public boolean affectsMedia(long targetMediaId) {
        return mediaId == ALL_MEDIA || mediaId == targetMediaId;
    }
}
