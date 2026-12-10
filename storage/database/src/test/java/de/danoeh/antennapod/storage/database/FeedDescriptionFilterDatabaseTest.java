package de.danoeh.antennapod.storage.database;

import android.content.Context;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedCounter;
import de.danoeh.antennapod.model.feed.FeedDescriptionFilter;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.net.sync.serviceinterface.SynchronizationQueue;
import de.danoeh.antennapod.net.sync.serviceinterface.SynchronizationQueueStub;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class FeedDescriptionFilterDatabaseTest {
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        UserPreferences.init(context);
        PodDBAdapter.init(context);
        PodDBAdapter.deleteDatabase();
        PodDBAdapter adapter = PodDBAdapter.getInstance();
        adapter.open();
        adapter.close();
        SynchronizationQueue.setInstance(new SynchronizationQueueStub());
    }

    @After
    public void tearDown() {
        PodDBAdapter.tearDownTests();
    }

    @Test
    public void testPerSubscriptionExcludeAndIncludeDescriptionFiltering() throws Exception {
        Feed feedA = createFeed("https://example.com/desc-a.xml", "Feed A");
        feedA.getItems().add(createItem("a1", "Video 1", "Watch the full episode today.", feedA, 1000L));
        feedA.getItems().add(createItem("a2", "Video 2", "Full episode preview #Shorts clip.", feedA, 2000L));
        feedA.getItems().add(createItem("a3", "Video 3", "Behind the scenes update.", feedA, 3000L));
        feedA = FeedDatabaseWriter.updateFeed(context, feedA, false);

        Feed feedB = createFeed("https://example.com/desc-b.xml", "Feed B");
        feedB.getItems().add(createItem("b1", "Other Video", "Another #shorts upload.", feedB, 4000L));
        feedB = FeedDatabaseWriter.updateFeed(context, feedB, false);

        feedA.getPreferences().setDescriptionFilter(FeedDescriptionFilter.fromTerms(
                Collections.singletonList("full episode"),
                Collections.singletonList("#shorts")));
        DBWriter.setFeedPreferences(feedA.getPreferences()).get();

        Feed filteredFeedA = DBReader.getFeed(feedA.getId(), true, 0, 50);
        assertNotNull(filteredFeedA);
        assertEquals(1, filteredFeedA.getItems().size());
        assertEquals("Video 1", filteredFeedA.getItems().get(0).getTitle());

        Feed unfilteredFeedA = DBReader.getFeed(feedA.getId(), false, 0, 50);
        assertNotNull(unfilteredFeedA);
        assertEquals(3, unfilteredFeedA.getItems().size());

        assertEquals(1, DBReader.getFeedEpisodeCount(feedA.getId(), FeedItemFilter.unfiltered()));

        List<FeedItem> allEpisodes = DBReader.getEpisodes(0, 50, FeedItemFilter.unfiltered(), SortOrder.DATE_NEW_OLD);
        assertEquals(2, allEpisodes.size());
        assertEquals("Other Video", allEpisodes.get(0).getTitle());
        assertEquals("Video 1", allEpisodes.get(1).getTitle());
        assertEquals(2, DBReader.getTotalEpisodeCount(FeedItemFilter.unfiltered()));

        PodDBAdapter adapter = PodDBAdapter.getInstance();
        adapter.open();
        Map<Long, Integer> counters = adapter.getFeedCounters(FeedCounter.SHOW_UNPLAYED);
        adapter.close();
        assertEquals(Integer.valueOf(1), counters.get(feedA.getId()));
        assertEquals(Integer.valueOf(1), counters.get(feedB.getId()));

        List<FeedItem> searchResults = DBReader.searchFeedItems(0, "shorts", FeedItemFilter.unfiltered());
        assertEquals(1, searchResults.size());
        assertEquals("Other Video", searchResults.get(0).getTitle());
    }

    @Test
    public void testNewDescriptionFilteredEpisodeSkipsInboxAction() throws Exception {
        Feed feed = createFeed("https://example.com/desc-c.xml", "Feed C");
        feed.getItems().add(createItem("c1", "Video 1", "Regular episode", feed, 1000L));
        feed = FeedDatabaseWriter.updateFeed(context, feed, false);

        feed.getPreferences().setDescriptionFilter(FeedDescriptionFilter.fromTerms(
                Collections.emptyList(),
                Collections.singletonList("livestream replay")));
        DBWriter.setFeedPreferences(feed.getPreferences()).get();

        Feed refreshFeed = createFeed("https://example.com/desc-c.xml", "Feed C");
        refreshFeed.setId(feed.getId());
        refreshFeed.getItems().add(createItem("c1", "Video 1", "Regular episode", refreshFeed, 1000L));
        refreshFeed.getItems().add(createItem("c2", "Video 2", "This is a Livestream Replay.", refreshFeed, 2000L));
        refreshFeed.getItems().add(createItem("c3", "Video 3", "Brand new episode.", refreshFeed, 3000L));
        FeedDatabaseWriter.updateFeed(context, refreshFeed, false);

        Feed allItems = DBReader.getFeed(feed.getId(), false, 0, 50);
        assertNotNull(allItems);
        FeedItem hiddenReplay = null;
        FeedItem normalNew = null;
        for (FeedItem item : allItems.getItems()) {
            if ("c2".equals(item.getItemIdentifier())) {
                hiddenReplay = item;
            } else if ("c3".equals(item.getItemIdentifier())) {
                normalNew = item;
            }
        }
        assertNotNull(hiddenReplay);
        assertNotNull(normalNew);
        assertFalse(hiddenReplay.isNew());
        assertTrue(normalNew.isNew());
    }

    private static Feed createFeed(String url, String title) {
        Feed feed = new Feed(url, null, title);
        feed.setItems(new ArrayList<>());
        return feed;
    }

    private static FeedItem createItem(String id, String title, String description, Feed feed, long pubDateMs) {
        FeedItem item = new FeedItem(
                0, title, id, "https://example.com/" + id, new Date(pubDateMs), FeedItem.UNPLAYED, feed);
        item.setDescriptionIfLonger(description);
        return item;
    }
}
