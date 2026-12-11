package de.danoeh.antennapod.playback.service;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.FeedPreferences;
import de.danoeh.antennapod.model.feed.VolumeAdaptionSetting;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.episodes.PlaybackSpeedUtils;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class SkipSilencePreferenceTest {

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        UserPreferences.init(context);
        PlaybackPreferences.init(context);
        UserPreferences.setSkipSilence(false);
        PlaybackPreferences.writeNoMediaPlaying();
        PlaybackPreferences.clearCurrentlyPlayingTemporaryPlaybackSettings();
    }

    @Test
    public void usesGlobalDefaultWhenFeedIsGlobalAndNoEpisodeOverride() {
        FeedMedia media = createFeedMedia(1L, 100L, FeedPreferences.SkipSilence.GLOBAL);

        UserPreferences.setSkipSilence(false);
        assertEquals(FeedPreferences.SkipSilence.OFF, PlaybackSpeedUtils.getCurrentSkipSilencePreference(media));

        UserPreferences.setSkipSilence(true);
        assertEquals(FeedPreferences.SkipSilence.AGGRESSIVE, PlaybackSpeedUtils.getCurrentSkipSilencePreference(media));
    }

    @Test
    public void perFeedSettingOverridesGlobalDefault() {
        FeedMedia offFeedMedia = createFeedMedia(1L, 100L, FeedPreferences.SkipSilence.OFF);
        FeedMedia onFeedMedia = createFeedMedia(2L, 200L, FeedPreferences.SkipSilence.AGGRESSIVE);

        UserPreferences.setSkipSilence(true);
        assertEquals(FeedPreferences.SkipSilence.OFF, PlaybackSpeedUtils.getCurrentSkipSilencePreference(offFeedMedia));

        UserPreferences.setSkipSilence(false);
        assertEquals(FeedPreferences.SkipSilence.AGGRESSIVE,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(onFeedMedia));
    }

    @Test
    public void episodeOverrideAppliesOnlyToCurrentlyPlayingEpisode() {
        FeedMedia currentMedia = createFeedMedia(1L, 100L, FeedPreferences.SkipSilence.OFF);
        FeedMedia otherMedia = createFeedMedia(1L, 101L, FeedPreferences.SkipSilence.OFF);
        PlaybackPreferences.writeMediaPlaying(currentMedia);
        PlaybackPreferences.setCurrentlyPlayingTemporarySkipSilence(true);

        assertEquals(FeedPreferences.SkipSilence.AGGRESSIVE,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(currentMedia));
        assertEquals(FeedPreferences.SkipSilence.OFF,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(otherMedia));
    }

    @Test
    public void clearTemporarySkipSilenceForMatchingFeedRestoresFeedSetting() {
        FeedMedia currentMedia = createFeedMedia(10L, 100L, FeedPreferences.SkipSilence.OFF);
        PlaybackPreferences.writeMediaPlaying(currentMedia);
        PlaybackPreferences.setCurrentlyPlayingTemporarySkipSilence(true);

        PlaybackPreferences.clearCurrentlyPlayingTemporarySkipSilenceForFeed(99L);
        assertEquals(FeedPreferences.SkipSilence.AGGRESSIVE,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(currentMedia));

        PlaybackPreferences.clearCurrentlyPlayingTemporarySkipSilenceForFeed(10L);
        assertEquals(FeedPreferences.SkipSilence.OFF,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(currentMedia));
    }

    @Test
    public void clearTemporaryPlaybackSettingsRestoresGlobalDefault() {
        UserPreferences.setSkipSilence(false);
        FeedMedia currentMedia = createFeedMedia(10L, 100L, FeedPreferences.SkipSilence.GLOBAL);
        PlaybackPreferences.writeMediaPlaying(currentMedia);
        PlaybackPreferences.setCurrentlyPlayingTemporarySkipSilence(true);

        assertEquals(FeedPreferences.SkipSilence.AGGRESSIVE,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(currentMedia));

        PlaybackPreferences.clearCurrentlyPlayingTemporaryPlaybackSettings();
        assertEquals(FeedPreferences.SkipSilence.OFF,
                PlaybackSpeedUtils.getCurrentSkipSilencePreference(currentMedia));
    }

    private FeedMedia createFeedMedia(long feedId, long mediaId, FeedPreferences.SkipSilence feedSkipSilence) {
        Feed feed = new Feed("https://example.com/feed" + feedId, null, "Test Feed");
        feed.setId(feedId);
        FeedPreferences prefs = new FeedPreferences(feedId, FeedPreferences.AutoDownloadSetting.GLOBAL,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                FeedPreferences.NewEpisodesAction.GLOBAL, null, null);
        prefs.setFeedSkipSilence(feedSkipSilence);
        feed.setPreferences(prefs);

        FeedItem item = new FeedItem(mediaId, "Episode", "guid-" + mediaId, null, null, FeedItem.UNPLAYED, feed);
        FeedMedia media = new FeedMedia(mediaId, item, 60000, 0, 0, "audio/mp3", null, "https://example.com/a.mp3",
                0, null, 0, 0);
        item.setMedia(media);
        return media;
    }
}
