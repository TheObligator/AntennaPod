package de.danoeh.antennapod.event.settings;

import androidx.annotation.Nullable;
import de.danoeh.antennapod.model.feed.FeedPreferences;

public class SkipSilencePresetChangedEvent {
    public static final long FEED_ID_GLOBAL = -1;

    private final long feedId;
    @Nullable
    private final FeedPreferences.SkipSilence skipSilence;

    private SkipSilencePresetChangedEvent(long feedId, @Nullable FeedPreferences.SkipSilence skipSilence) {
        this.feedId = feedId;
        this.skipSilence = skipSilence;
    }

    public static SkipSilencePresetChangedEvent forGlobal() {
        return new SkipSilencePresetChangedEvent(FEED_ID_GLOBAL, null);
    }

    public static SkipSilencePresetChangedEvent forFeed(long feedId, FeedPreferences.SkipSilence skipSilence) {
        return new SkipSilencePresetChangedEvent(feedId, skipSilence);
    }

    public boolean isGlobal() {
        return feedId == FEED_ID_GLOBAL;
    }

    public long getFeedId() {
        return feedId;
    }

    @Nullable
    public FeedPreferences.SkipSilence getSkipSilence() {
        return skipSilence;
    }
}
