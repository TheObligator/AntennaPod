package de.danoeh.antennapod.event.playback;

public class SkipSilenceChangedEvent {
    private final boolean skipSilence;

    public SkipSilenceChangedEvent(boolean skipSilence) {
        this.skipSilence = skipSilence;
    }

    public boolean isSkipSilence() {
        return skipSilence;
    }
}
