package de.danoeh.antennapod.playback.service.internal;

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
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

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
}
