package de.danoeh.antennapod.net.download.service.episode;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SkipAnalysisStatus;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
public class SkipAnalysisWorkerTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private long[] allocatedMediaIds;

    @Before
    public void setUp() {
        allocatedMediaIds = new long[]{101L, 102L, 103L, 104L, 105L, 106L, 107L, 108L};
        SkipSegmentStorage.setLatestParserVersion(2);
    }

    @After
    public void tearDown() {
        for (long id : allocatedMediaIds) {
            SkipSegmentStorage.clearActiveStatus(id, null);
        }
        SkipSegmentStorage.setPendingReparseMediaIds(Collections.emptyList());
    }

    private FeedItem createDownloadedItem(long mediaId, String title, boolean played) throws IOException {
        File audioFile = tempFolder.newFile("ep-" + mediaId + ".mp3");
        FeedItem item = new FeedItem(mediaId, title, "id-" + mediaId, "https://example.com/" + mediaId,
                new Date(), played ? FeedItem.PLAYED : FeedItem.UNPLAYED, null);
        FeedMedia media = new FeedMedia(mediaId, item, 60000, 0, 1024, "audio/mpeg",
                audioFile.getAbsolutePath(), "https://example.com/" + mediaId + ".mp3",
                System.currentTimeMillis(), null, 0, 0);
        item.setMedia(media);
        return item;
    }

    @Test
    public void testFindAdParsingQueueItemsOrdersByPriorityAndFiltersCorrectly() throws IOException {
        FeedItem parsedUpToDate = createDownloadedItem(101L, "Up to date", false);
        SkipSegmentStorage.writeFile(SkipSegmentStorage.getSkipFile(parsedUpToDate.getMedia()),
                Collections.singletonList(new SkipSegment(0L, 10000L, "ad", "Ad")), 2);

        FeedItem backlogDownloaded = createDownloadedItem(102L, "Backlog downloaded", false);
        FeedItem backlogQueue = createDownloadedItem(103L, "Backlog queue", false);

        FeedItem pendingReparse = createDownloadedItem(104L, "Pending reparse", false);
        SkipSegmentStorage.writeFile(SkipSegmentStorage.getSkipFile(pendingReparse.getMedia()),
                Collections.singletonList(new SkipSegment(0L, 10000L, "ad", "Old")), 1);

        FeedItem activeQueued = createDownloadedItem(105L, "Active queued", false);
        SkipSegmentStorage.setActiveStatus(105L, SkipAnalysisStatus.queued(null, null));

        FeedItem activeAnalyzing = createDownloadedItem(106L, "Active analyzing", false);
        SkipSegmentStorage.setActiveStatus(106L, SkipAnalysisStatus.analyzing(null));

        FeedItem failedItem = createDownloadedItem(107L, "Failed", false);
        SkipSegmentStorage.writeFailure(SkipSegmentStorage.getStatusFile(failedItem.getMedia()), "Error", false);

        FeedItem playedUnparsed = createDownloadedItem(108L, "Played", true);

        List<FeedItem> downloaded = Arrays.asList(
                parsedUpToDate, backlogDownloaded, backlogQueue, pendingReparse,
                activeQueued, activeAnalyzing, failedItem, playedUnparsed);
        List<FeedItem> playbackQueue = Collections.singletonList(backlogQueue);
        List<Long> pendingReparseIds = Collections.singletonList(104L);

        List<FeedItem> withAutoParse = SkipAnalysisWorker.findAdParsingQueueItems(
                downloaded, playbackQueue, pendingReparseIds, true);
        assertEquals(5, withAutoParse.size());
        assertEquals(106L, withAutoParse.get(0).getMedia().getId());
        assertEquals(105L, withAutoParse.get(1).getMedia().getId());
        assertEquals(104L, withAutoParse.get(2).getMedia().getId());
        assertEquals(103L, withAutoParse.get(3).getMedia().getId());
        assertEquals(102L, withAutoParse.get(4).getMedia().getId());

        List<FeedItem> withoutAutoParse = SkipAnalysisWorker.findAdParsingQueueItems(
                downloaded, playbackQueue, pendingReparseIds, false);
        assertEquals(3, withoutAutoParse.size());
        assertEquals(106L, withoutAutoParse.get(0).getMedia().getId());
        assertEquals(105L, withoutAutoParse.get(1).getMedia().getId());
        assertEquals(104L, withoutAutoParse.get(2).getMedia().getId());
    }

    @Test
    public void testReadExistingTranscriptSkipsWhisperGeneratedFileWithoutRssUrl() throws IOException {
        FeedItem whisperOnly = createDownloadedItem(101L, "Whisper only", false);
        File whisperFile = new File(whisperOnly.getMedia().getTranscriptFileUrl());
        try (FileOutputStream out = new FileOutputStream(whisperFile)) {
            out.write("WEBVTT\n\n00:00:00.000 --> 00:00:05.000\nGenerated".getBytes(StandardCharsets.UTF_8));
        }
        assertNull(SkipAnalysisWorker.readExistingTranscript(whisperOnly.getMedia()));

        FeedItem withRssTranscript = createDownloadedItem(102L, "With RSS transcript", false);
        withRssTranscript.setTranscriptUrl("text/vtt", "https://example.com/transcript.vtt");
        File rssFile = new File(withRssTranscript.getMedia().getTranscriptFileUrl());
        String rssText = "WEBVTT\n\n00:00:00.000 --> 00:00:05.000\nPublisher text";
        try (FileOutputStream out = new FileOutputStream(rssFile)) {
            out.write(rssText.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(rssText, SkipAnalysisWorker.readExistingTranscript(withRssTranscript.getMedia()));
    }
}
