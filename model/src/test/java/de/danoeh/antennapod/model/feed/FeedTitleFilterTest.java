package de.danoeh.antennapod.model.feed;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FeedTitleFilterTest {

    @Test
    public void testEmptyFilterMatchesEverything() {
        FeedTitleFilter filter = new FeedTitleFilter();
        assertTrue(filter.isEmpty());
        assertTrue(filter.matchesTitle("Episode 1"));
        assertTrue(filter.matchesTitle("Episode 2 (update)"));
        assertTrue(filter.matchesTitle(null));
    }

    @Test
    public void testExcludeFilterHidesMatchingCharactersAndCaseInsensitive() {
        FeedTitleFilter filter = FeedTitleFilter.fromTerms(
                Collections.emptyList(),
                Arrays.asList("(update)", "[bonus]"));
        assertFalse(filter.isEmpty());
        assertTrue(filter.hasExcludeFilter());
        assertFalse(filter.hasIncludeFilter());

        assertFalse(filter.matchesTitle("Episode 42 (update)"));
        assertFalse(filter.matchesTitle("Episode 42 (UPDATE)"));
        assertFalse(filter.matchesTitle("[Bonus] Behind the scenes"));
        assertTrue(filter.matchesTitle("Episode 42: Regular Show"));
    }

    @Test
    public void testIncludeFilterRequiresTermInTitle() {
        FeedTitleFilter filter = FeedTitleFilter.fromTerms(
                Arrays.asList("Main Show", "Interview"),
                Collections.emptyList());
        assertTrue(filter.hasIncludeFilter());
        assertFalse(filter.hasExcludeFilter());

        assertTrue(filter.matchesTitle("Main Show #10"));
        assertTrue(filter.matchesTitle("Special interview with guest"));
        assertFalse(filter.matchesTitle("Trailer: Coming Soon"));
        assertFalse(filter.matchesTitle(""));
    }

    @Test
    public void testCombinedIncludeAndExcludeFilter() {
        FeedTitleFilter filter = FeedTitleFilter.fromTerms(
                Collections.singletonList("Daily"),
                Collections.singletonList("(update)"));

        assertTrue(filter.matchesTitle("Daily Briefing #5"));
        assertFalse(filter.matchesTitle("Daily Briefing #5 (Update)"));
        assertFalse(filter.matchesTitle("Weekly Wrap-up"));
    }

    @Test
    public void testSerializationRoundTrip() {
        FeedTitleFilter original = FeedTitleFilter.fromTerms(
                Arrays.asList("Part 1", "\"Quoted\""),
                Arrays.asList("(update)", "50% off"));
        FeedTitleFilter restored = new FeedTitleFilter(
                original.getIncludeFilterRaw(),
                original.getExcludeFilterRaw());

        assertEquals(original.getIncludeTerms(), restored.getIncludeTerms());
        assertEquals(original.getExcludeTerms(), restored.getExcludeTerms());
    }
}
