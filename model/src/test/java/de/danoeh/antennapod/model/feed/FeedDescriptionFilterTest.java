package de.danoeh.antennapod.model.feed;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FeedDescriptionFilterTest {

    @Test
    public void testEmptyFilterMatchesEverything() {
        FeedDescriptionFilter filter = new FeedDescriptionFilter();
        assertTrue(filter.isEmpty());
        assertTrue(filter.matchesDescription("Regular episode description"));
        assertTrue(filter.matchesDescription("Contains #shorts"));
        assertTrue(filter.matchesDescription(null));
    }

    @Test
    public void testExcludeFilterHidesMatchingWordsAndPhrasesCaseInsensitive() {
        FeedDescriptionFilter filter = FeedDescriptionFilter.fromTerms(
                Collections.emptyList(),
                Arrays.asList("watch the full video", "#shorts"));
        assertFalse(filter.isEmpty());
        assertTrue(filter.hasExcludeFilter());
        assertFalse(filter.hasIncludeFilter());

        assertFalse(filter.matchesDescription("Click below to Watch The Full Video on our main channel."));
        assertFalse(filter.matchesDescription("Quick clip #SHORTS"));
        assertTrue(filter.matchesDescription("Full length interview with guest."));
    }

    @Test
    public void testIncludeFilterRequiresWordOrPhraseInDescription() {
        FeedDescriptionFilter filter = FeedDescriptionFilter.fromTerms(
                Arrays.asList("full episode", "deep dive"),
                Collections.emptyList());
        assertTrue(filter.hasIncludeFilter());
        assertFalse(filter.hasExcludeFilter());

        assertTrue(filter.matchesDescription("Enjoy the FULL EPISODE from today."));
        assertTrue(filter.matchesDescription("A technical Deep Dive into kernels."));
        assertFalse(filter.matchesDescription("Short highlight clip."));
        assertFalse(filter.matchesDescription(""));
        assertFalse(filter.matchesDescription(null));
    }

    @Test
    public void testCombinedIncludeAndExcludeFilter() {
        FeedDescriptionFilter filter = FeedDescriptionFilter.fromTerms(
                Collections.singletonList("podcast"),
                Collections.singletonList("bonus clip"));

        assertTrue(filter.matchesDescription("Weekly podcast episode with Q&A."));
        assertFalse(filter.matchesDescription("Weekly podcast Bonus Clip preview."));
        assertFalse(filter.matchesDescription("Channel trailer."));
    }

    @Test
    public void testMatchesFeedItemUsesDescription() {
        Feed feed = new Feed("https://example.com/feed.xml", null, "Test Feed");
        FeedItem item = new FeedItem(0, "Episode 1", "id1", "https://example.com/1",
                new Date(1000L), FeedItem.UNPLAYED, feed);
        item.setDescriptionIfLonger("This video is a livestream replay.");

        FeedDescriptionFilter excludeFilter = FeedDescriptionFilter.fromTerms(
                Collections.emptyList(),
                Collections.singletonList("livestream replay"));
        assertFalse(excludeFilter.matches(item));

        FeedDescriptionFilter includeFilter = FeedDescriptionFilter.fromTerms(
                Collections.singletonList("livestream replay"),
                Collections.emptyList());
        assertTrue(includeFilter.matches(item));
    }

    @Test
    public void testSerializationRoundTrip() {
        FeedDescriptionFilter original = FeedDescriptionFilter.fromTerms(
                Arrays.asList("full episode", "\"quoted phrase\""),
                Arrays.asList("#shorts", "sponsored by"));
        FeedDescriptionFilter restored = new FeedDescriptionFilter(
                original.getIncludeFilterRaw(),
                original.getExcludeFilterRaw());

        assertEquals(original.getIncludeTerms(), restored.getIncludeTerms());
        assertEquals(original.getExcludeTerms(), restored.getExcludeTerms());
    }
}
