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
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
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
        UserPreferences.setAiSkipStartAdjustmentMs(0);
        UserPreferences.setAiSkipEndAdjustmentMs(0);
        UserPreferences.setAiSkipChainGapMs(UserPreferences.DEFAULT_AI_SKIP_CHAIN_GAP_MS);
        UserPreferences.setAiSkipLatestParserVersion(SkipSegmentStorage.DEFAULT_PARSER_VERSION);
        UserPreferences.clearAiSkipPendingReparseMediaIds();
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

    @Test
    public void testExtendSkipSegmentStartAndEndInMs() {
        UserPreferences.setAiSkipStartAdjustmentMs(1500);
        UserPreferences.setAiSkipEndAdjustmentMs(2500);
        AiSkipController controller = new AiSkipController();
        controller.setSegments(61L, Collections.singletonList(
                new SkipSegment(10000L, 40000L, "sponsor", "Acme")
        ));

        assertNull(controller.findSegmentToSkip(8000L, 300000L));

        SkipSegment skipped = controller.findSegmentToSkip(8500L, 300000L);
        assertNotNull(skipped);
        assertEquals(8500L, skipped.getStartMs());
        assertEquals(42500L, skipped.getEndMs());
    }

    @Test
    public void testReduceSkipSegmentStartAndEndInMs() {
        UserPreferences.setAiSkipStartAdjustmentMs(-2000);
        UserPreferences.setAiSkipEndAdjustmentMs(-3000);
        AiSkipController controller = new AiSkipController();
        controller.setSegments(62L, Collections.singletonList(
                new SkipSegment(10000L, 40000L, "sponsor", "Acme")
        ));

        assertNull(controller.findSegmentToSkip(11500L, 300000L));

        SkipSegment skipped = controller.findSegmentToSkip(12000L, 300000L);
        assertNotNull(skipped);
        assertEquals(12000L, skipped.getStartMs());
        assertEquals(37000L, skipped.getEndMs());
    }

    @Test
    public void testOverReducedSkipSegmentIsNotSkipped() {
        UserPreferences.setAiSkipStartAdjustmentMs(-5000);
        UserPreferences.setAiSkipEndAdjustmentMs(-5000);
        AiSkipController controller = new AiSkipController();
        controller.setSegments(63L, Collections.singletonList(
                new SkipSegment(10000L, 18000L, "ad", "Short")
        ));

        assertNull(controller.findSegmentToSkip(12000L, 300000L));
        assertNull(controller.findSegmentToSkip(15000L, 300000L));
    }

    @Test
    public void testCustomChainGapBetweenMultipleAds() {
        AiSkipController smallerGapController = new AiSkipController();
        smallerGapController.setSegments(64L, Arrays.asList(
                new SkipSegment(10000L, 30000L, "sponsor", "Ad 1"),
                new SkipSegment(34000L, 60000L, "ad", "Ad 2")
        ));
        UserPreferences.setAiSkipChainGapMs(2000);
        SkipSegment first = smallerGapController.findSegmentToSkip(11000L, 300000L);
        assertNotNull(first);
        assertEquals(30000L, first.getEndMs());

        SkipSegment second = smallerGapController.findSegmentToSkip(35000L, 300000L);
        assertNotNull(second);
        assertEquals(60000L, second.getEndMs());

        AiSkipController largerGapController = new AiSkipController();
        largerGapController.setSegments(65L, Arrays.asList(
                new SkipSegment(10000L, 30000L, "sponsor", "Ad 1"),
                new SkipSegment(42000L, 60000L, "ad", "Ad 2")
        ));
        UserPreferences.setAiSkipChainGapMs(15000);
        SkipSegment chained = largerGapController.findSegmentToSkip(11000L, 300000L);
        assertNotNull(chained);
        assertEquals(60000L, chained.getEndMs());
        assertTrue(chained.getSummary().contains("Ad 1"));
        assertTrue(chained.getSummary().contains("Ad 2"));
    }

    @Test
    public void testSkipSegmentAdjustList() {
        List<SkipSegment> raw = Arrays.asList(
                new SkipSegment(10000L, 20000L, "ad", "One"),
                new SkipSegment(50000L, 54000L, "ad", "Two")
        );
        List<SkipSegment> extended = SkipSegment.adjustList(raw, 1000L, 2000L, 100000L);
        assertEquals(2, extended.size());
        assertEquals(9000L, extended.get(0).getStartMs());
        assertEquals(22000L, extended.get(0).getEndMs());

        List<SkipSegment> reduced = SkipSegment.adjustList(raw, -2500L, -2500L, 100000L);
        assertEquals(1, reduced.size());
        assertEquals(12500L, reduced.get(0).getStartMs());
        assertEquals(17500L, reduced.get(0).getEndMs());
    }

    @Test
    public void testLegacyAndVersionedSkipFilesOutdatedDetection() throws Exception {
        File audioFile = tempFolder.newFile("episode_ver.mp3");
        FeedMedia media = new FeedMedia(null, "https://example.com/episode_ver.mp3", 1000L, "audio/mpeg");
        media.setId(901L);
        media.setLocalFileUrl(audioFile.getAbsolutePath());
        File skipFile = SkipSegmentStorage.getSkipFile(media);
        assertNotNull(skipFile);

        String legacyJson = "[{\"startMs\":10000,\"endMs\":25000,\"label\":\"ad\",\"summary\":\"Legacy\"}]";
        try (FileOutputStream out = new FileOutputStream(skipFile, false)) {
            out.write(legacyJson.getBytes(StandardCharsets.UTF_8));
        }

        assertEquals(SkipSegmentStorage.UNVERSIONED_PARSER_VERSION, SkipSegmentStorage.getParserVersion(media));
        assertTrue(SkipSegmentStorage.isOutdated(media));
        SkipAnalysisStatus legacyStatus = SkipSegmentStorage.getStatus(media);
        assertTrue(legacyStatus.isParsed());
        assertTrue(legacyStatus.isOutdated());
        assertEquals(1, legacyStatus.getSegmentCount());

        SkipSegmentStorage.writeFile(skipFile, Collections.singletonList(
                new SkipSegment(10000L, 25000L, "ad", "Current")),
                SkipSegmentStorage.DEFAULT_PARSER_VERSION);
        assertEquals(SkipSegmentStorage.DEFAULT_PARSER_VERSION, SkipSegmentStorage.getParserVersion(media));
        assertFalse(SkipSegmentStorage.isOutdated(media));
        SkipAnalysisStatus currentStatus = SkipSegmentStorage.getStatus(media);
        assertTrue(currentStatus.isParsed());
        assertFalse(currentStatus.isOutdated());

        UserPreferences.setAiSkipLatestParserVersion(SkipSegmentStorage.DEFAULT_PARSER_VERSION + 1);
        assertTrue(SkipSegmentStorage.isOutdated(media));
        assertTrue(SkipSegmentStorage.getStatus(media).isOutdated());

        SkipSegmentStorage.clearAllForMedia(media.getId(), media);
    }

    @Test
    public void testPendingReparseQueuePersistenceAndStatusPrecedence() throws Exception {
        File audioFile = tempFolder.newFile("episode_reparse.mp3");
        FeedMedia media = new FeedMedia(null, "https://example.com/episode_reparse.mp3", 1000L, "audio/mpeg");
        media.setId(902L);
        media.setLocalFileUrl(audioFile.getAbsolutePath());
        File skipFile = SkipSegmentStorage.getSkipFile(media);
        assertNotNull(skipFile);

        SkipSegmentStorage.writeFile(skipFile, Collections.singletonList(
                new SkipSegment(1000L, 15000L, "ad", "Old")), 1);
        assertTrue(SkipSegmentStorage.getStatus(media).isOutdated());

        UserPreferences.addAiSkipPendingReparseMediaIds(Arrays.asList(902L, 903L, 902L));
        assertEquals(Arrays.asList(902L, 903L), UserPreferences.getAiSkipPendingReparseMediaIds());
        assertEquals(SkipAnalysisStatus.State.QUEUED, SkipSegmentStorage.getStatus(media).getState());

        UUID workerId = UUID.randomUUID();
        SkipSegmentStorage.setActiveStatus(media.getId(), SkipAnalysisStatus.analyzing(workerId));
        assertEquals(SkipAnalysisStatus.State.ANALYZING, SkipSegmentStorage.getStatus(media).getState());
        SkipSegmentStorage.clearActiveStatus(media.getId(), workerId);
        assertEquals(SkipAnalysisStatus.State.QUEUED, SkipSegmentStorage.getStatus(media).getState());

        UserPreferences.removeAiSkipPendingReparseMediaId(902L);
        assertEquals(Collections.singletonList(903L), UserPreferences.getAiSkipPendingReparseMediaIds());
        assertTrue(SkipSegmentStorage.getStatus(media).isOutdated());

        UserPreferences.clearAiSkipPendingReparseMediaIds();
        assertTrue(UserPreferences.getAiSkipPendingReparseMediaIds().isEmpty());
        SkipSegmentStorage.clearAllForMedia(media.getId(), media);
    }

    @Test
    public void testSeekForwardSkipsOverAds() {
        AiSkipController controller = new AiSkipController();
        controller.setSegments(71L, Arrays.asList(
                new SkipSegment(100000L, 160000L, "sponsor", "Ad 1"),
                new SkipSegment(170000L, 200000L, "ad", "Ad 2"),
                new SkipSegment(280000L, 300000L, "ad", "Outro")
        ));

        assertEquals(80000L, controller.seekForwardPosition(50000L, 30000L, 300000L));
        assertEquals(160000L, controller.seekForwardPosition(70000L, 30000L, 300000L));
        assertEquals(165000L, controller.seekForwardPosition(85000L, 20000L, 300000L));
        assertEquals(205000L, controller.seekForwardPosition(85000L, 30000L, 300000L));
        assertEquals(220000L, controller.seekForwardPosition(120000L, 30000L, 300000L));
        assertTrue(controller.seekForwardPosition(275000L, 10000L, 300000L) >= 300000L);
        assertEquals(300000L, controller.seekForwardPosition(270000L, 10000L, 300000L));

        UserPreferences.setAiSkipEnabled(false);
        assertEquals(115000L, controller.seekForwardPosition(85000L, 30000L, 300000L));
    }

    @Test
    public void testSeekBackSkipsOverAdsAndRearmsSkippedSegments() {
        AiSkipController controller = new AiSkipController();
        controller.setSegments(72L, Arrays.asList(
                new SkipSegment(100000L, 160000L, "sponsor", "Ad 1"),
                new SkipSegment(163000L, 190000L, "ad", "Ad 2")
        ));

        SkipSegment skipped = controller.findSegmentToSkip(101000L, 300000L);
        assertNotNull(skipped);
        assertEquals(190000L, skipped.getEndMs());
        assertNull(controller.findSegmentToSkip(105000L, 300000L));

        assertEquals(200000L, controller.seekBackPosition(210000L, 10000L, 300000L));
        assertEquals(190000L, controller.seekBackPosition(200000L, 10000L, 300000L));
        assertEquals(95000L, controller.seekBackPosition(195000L, 10000L, 300000L));

        SkipSegment rearmed = controller.findSegmentToSkip(101000L, 300000L);
        assertNotNull(rearmed);
        assertEquals(190000L, rearmed.getEndMs());

        assertEquals(90000L, controller.seekBackPosition(190000L, 10000L, 300000L));
        assertEquals(90000L, controller.seekBackPosition(130000L, 10000L, 300000L));

        UserPreferences.setAiSkipEnabled(false);
        assertEquals(185000L, controller.seekBackPosition(195000L, 10000L, 300000L));
    }

    @Test
    public void testSeekBackClampsToEndOfIntroAd() {
        AiSkipController controller = new AiSkipController();
        controller.setSegments(73L, Collections.singletonList(
                new SkipSegment(0L, 60000L, "sponsor", "Intro")
        ));

        assertEquals(65000L, controller.seekBackPosition(75000L, 10000L, 300000L));
        assertEquals(60000L, controller.seekBackPosition(65000L, 10000L, 300000L));
        assertEquals(60000L, controller.seekBackPosition(60000L, 10000L, 300000L));
    }

    @Test
    public void testSeekForwardAndBackRespectAdjustmentsAndOverReducedSegments() {
        UserPreferences.setAiSkipStartAdjustmentMs(2000);
        UserPreferences.setAiSkipEndAdjustmentMs(3000);
        AiSkipController controller = new AiSkipController();
        controller.setSegments(74L, Collections.singletonList(
                new SkipSegment(100000L, 160000L, "sponsor", "Adjusted")
        ));

        assertEquals(168000L, controller.seekForwardPosition(93000L, 10000L, 300000L));
        assertEquals(93000L, controller.seekBackPosition(168000L, 10000L, 300000L));

        UserPreferences.setAiSkipStartAdjustmentMs(-5000);
        UserPreferences.setAiSkipEndAdjustmentMs(-5000);
        AiSkipController overReduced = new AiSkipController();
        overReduced.setSegments(75L, Collections.singletonList(
                new SkipSegment(10000L, 18000L, "ad", "Short")
        ));
        assertEquals(15000L, overReduced.seekForwardPosition(5000L, 10000L, 300000L));
        assertEquals(15000L, overReduced.seekBackPosition(25000L, 10000L, 300000L));
    }
}
