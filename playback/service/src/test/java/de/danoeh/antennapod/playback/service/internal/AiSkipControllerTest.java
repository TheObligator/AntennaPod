package de.danoeh.antennapod.playback.service.internal;

import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SkipAnalysisStatus;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class AiSkipControllerTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        UserPreferences.init(RuntimeEnvironment.getApplication());
        UserPreferences.setAiSkipEnabled(true);
    }

    @Test
    public void testSkipOnceAndAllowRewindIntoSegment() {
        AiSkipController controller = new AiSkipController();
        controller.setSegments(42L, Arrays.asList(
                new SkipSegment(10000L, 45000L, "sponsor", "Acme"),
                new SkipSegment(120000L, 150000L, "ad", "Beta")
        ));

        assertNull(controller.findSegmentToSkip(5000L, 300000L));

        SkipSegment first = controller.findSegmentToSkip(10500L, 300000L);
        assertNotNull(first);
        assertEquals(45000L, first.getEndMs());

        assertNull(controller.findSegmentToSkip(15000L, 300000L));

        SkipSegment second = controller.findSegmentToSkip(125000L, 300000L);
        assertNotNull(second);
        assertEquals(150000L, second.getEndMs());

        controller.setSegments(99L, Arrays.asList(
                new SkipSegment(10000L, 45000L, "sponsor", "New episode")
        ));
        assertNotNull(controller.findSegmentToSkip(12000L, 300000L));
    }

    @Test
    public void testRespectsDisabledPreference() {
        UserPreferences.setAiSkipEnabled(false);
        AiSkipController controller = new AiSkipController();
        controller.setSegments(42L, Arrays.asList(
                new SkipSegment(10000L, 45000L, "sponsor", "Acme")
        ));

        assertNull(controller.findSegmentToSkip(12000L, 300000L));
    }

    @Test
    public void testStorageRoundTripAndSorting() throws Exception {
        File file = tempFolder.newFile("episode.mp3.skips.json");
        List<SkipSegment> input = Arrays.asList(
                new SkipSegment(90000L, 120000L, "ad", "Second"),
                new SkipSegment(10000L, 30000L, "sponsor", "First")
        );
        SkipSegmentStorage.writeFile(file, input);

        List<SkipSegment> loaded = SkipSegmentStorage.readFile(file);
        assertEquals(2, loaded.size());
        assertEquals(10000L, loaded.get(0).getStartMs());
        assertEquals("sponsor", loaded.get(0).getLabel());
        assertEquals("First", loaded.get(0).getSummary());
        assertEquals(90000L, loaded.get(1).getStartMs());
    }

    @Test
    public void testAnalyzedStatusAndSkipCountCache() throws Exception {
        File audioFile = tempFolder.newFile("episode2.mp3");
        FeedMedia media = new FeedMedia(null, "https://example.com/episode2.mp3", 1000L, "audio/mpeg");
        media.setLocalFileUrl(audioFile.getAbsolutePath());

        assertFalse(SkipSegmentStorage.isAnalyzed(media));
        assertEquals(-1, SkipSegmentStorage.getSkipSegmentCount(media));

        File skipFile = SkipSegmentStorage.getSkipFile(media);
        assertNotNull(skipFile);
        SkipSegmentStorage.writeFile(skipFile, Collections.emptyList());
        assertTrue(SkipSegmentStorage.isAnalyzed(media));
        assertEquals(0, SkipSegmentStorage.getSkipSegmentCount(media));

        SkipSegmentStorage.writeFile(skipFile, Arrays.asList(
                new SkipSegment(5000L, 15000L, "ad", "Ad 1"),
                new SkipSegment(45000L, 60000L, "sponsor", "Ad 2")
        ));
        assertEquals(2, SkipSegmentStorage.getSkipSegmentCount(media));

        assertTrue(skipFile.delete());
        assertFalse(SkipSegmentStorage.isAnalyzed(media));
        assertEquals(-1, SkipSegmentStorage.getSkipSegmentCount(media));
    }

    @Test
    public void testAnalysisStatusLifecycleAndPrecedence() throws Exception {
        File audioFile = tempFolder.newFile("episode3.mp3");
        FeedMedia media = new FeedMedia(null, "https://example.com/episode3.mp3", 1000L, "audio/mpeg");
        media.setId(777L);
        media.setLocalFileUrl(audioFile.getAbsolutePath());

        SkipSegmentStorage.clearAllForMedia(media.getId(), media);
        assertEquals(SkipAnalysisStatus.State.NONE, SkipSegmentStorage.getStatus(media).getState());

        UUID worker1 = UUID.randomUUID();
        UUID worker2 = UUID.randomUUID();
        SkipSegmentStorage.setActiveStatus(media.getId(), SkipAnalysisStatus.queued(null, worker1));
        assertEquals(SkipAnalysisStatus.State.QUEUED, SkipSegmentStorage.getStatus(media).getState());
        assertTrue(SkipSegmentStorage.getStatus(media).isInProgress());

        SkipSegmentStorage.setActiveStatus(media.getId(), SkipAnalysisStatus.uploading(worker2));
        SkipSegmentStorage.clearActiveStatus(media.getId(), worker1);
        assertEquals(SkipAnalysisStatus.State.UPLOADING, SkipSegmentStorage.getStatus(media).getState());

        SkipSegmentStorage.clearActiveStatus(media.getId(), worker2);
        File statusFile = SkipSegmentStorage.getStatusFile(media);
        assertNotNull(statusFile);
        SkipSegmentStorage.writeFailure(statusFile, "OpenAI HTTP 429: No credits", false);
        SkipAnalysisStatus failed = SkipSegmentStorage.getStatus(media);
        assertTrue(failed.isFailed());
        assertFalse(failed.isTimedOut());
        assertEquals("OpenAI HTTP 429: No credits", failed.getMessage());

        SkipSegmentStorage.setActiveStatus(media.getId(), SkipAnalysisStatus.analyzing(worker2));
        assertEquals(SkipAnalysisStatus.State.ANALYZING, SkipSegmentStorage.getStatus(media).getState());

        Map<Long, SkipAnalysisStatus> emptySync = new HashMap<>();
        Set<Long> changed = SkipSegmentStorage.syncActiveStatuses(emptySync);
        assertTrue(changed.contains(media.getId()));
        assertTrue(SkipSegmentStorage.getStatus(media).isFailed());

        SkipSegmentStorage.writeFailure(statusFile, "Timed out waiting for skip server", true);
        SkipAnalysisStatus timedOut = SkipSegmentStorage.getStatus(media);
        assertTrue(timedOut.isFailed());
        assertTrue(timedOut.isTimedOut());

        SkipSegmentStorage.clearFailure(media);
        File skipFile = SkipSegmentStorage.getSkipFile(media);
        assertNotNull(skipFile);
        SkipSegmentStorage.writeFile(skipFile, Collections.singletonList(
                new SkipSegment(1000L, 15000L, "ad", "Test")));
        SkipAnalysisStatus parsed = SkipSegmentStorage.getStatus(media);
        assertTrue(parsed.isParsed());
        assertEquals(1, parsed.getSegmentCount());

        SkipSegmentStorage.clearAllForMedia(media.getId(), media);
    }

    @Test
    public void testPendingJobRoundTripAndCleanup() throws Exception {
        File audioFile = tempFolder.newFile("episode4.mp3");
        FeedMedia media = new FeedMedia(null, "https://example.com/episode4.mp3", 1000L, "audio/mpeg");
        media.setId(888L);
        media.setLocalFileUrl(audioFile.getAbsolutePath());

        assertNull(SkipSegmentStorage.readPendingJob(media));

        File jobFile = SkipSegmentStorage.getJobFile(media);
        assertNotNull(jobFile);
        SkipSegmentStorage.writePendingJob(jobFile, "job-abc-123", "https://skips.example.com", 42000L);

        SkipSegmentStorage.PendingJob pending = SkipSegmentStorage.readPendingJob(media);
        assertNotNull(pending);
        assertEquals("job-abc-123", pending.jobId);
        assertEquals("https://skips.example.com", pending.serverUrl);
        assertEquals(42000L, pending.audioSize);

        SkipSegmentStorage.clearAllForMedia(media.getId(), media);
        assertNull(SkipSegmentStorage.readPendingJob(media));
        assertFalse(jobFile.exists());
    }

    @Test
    public void testChainsBackToBackAdsInOneMove() {
        AiSkipController controller = new AiSkipController();
        controller.setSegments(55L, Arrays.asList(
                new SkipSegment(62000L, 90000L, "promo", "Show C"),
                new SkipSegment(10000L, 30000L, "sponsor", "Acme"),
                new SkipSegment(34000L, 60000L, "ad", "Beta"),
                new SkipSegment(200000L, 230000L, "ad", "Later")
        ));

        SkipSegment combined = controller.findSegmentToSkip(11000L, 300000L);
        assertNotNull(combined);
        assertEquals(10000L, combined.getStartMs());
        assertEquals(90000L, combined.getEndMs());
        assertTrue(combined.getSummary().contains("Acme"));
        assertTrue(combined.getSummary().contains("Beta"));
        assertTrue(combined.getSummary().contains("Show C"));

        assertNull(controller.findSegmentToSkip(35000L, 300000L));
        assertNull(controller.findSegmentToSkip(65000L, 300000L));

        SkipSegment later = controller.findSegmentToSkip(205000L, 300000L);
        assertNotNull(later);
        assertEquals(230000L, later.getEndMs());
    }

    @Test
    public void testSkipSoundChimeBufferIsGenerated() {
        short[] pcm = SkipSoundPlayer.getOrCreateChimePcm();
        assertTrue(pcm.length > 1000);
        boolean hasSignal = false;
        for (short sample : pcm) {
            if (sample != 0) {
                hasSignal = true;
                break;
            }
        }
        assertTrue(hasSignal);
    }
}
