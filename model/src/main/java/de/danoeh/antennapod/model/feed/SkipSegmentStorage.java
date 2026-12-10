package de.danoeh.antennapod.model.feed;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

public final class SkipSegmentStorage {
    private static final String TAG = "SkipSegmentStorage";
    private static final ConcurrentHashMap<String, CachedSegments> CACHE = new ConcurrentHashMap<>();

    private SkipSegmentStorage() {
    }

    @Nullable
    public static File getSkipFile(@Nullable FeedMedia media) {
        if (media == null) {
            return null;
        }
        String fileUrl = media.getSkipSegmentsFileUrl();
        if (fileUrl == null) {
            return null;
        }
        return new File(fileUrl);
    }

    public static boolean isAnalyzed(@Nullable FeedMedia media) {
        File file = getSkipFile(media);
        return file != null && file.exists();
    }

    public static int getSkipSegmentCount(@Nullable FeedMedia media) {
        File file = getSkipFile(media);
        if (file == null || !file.exists()) {
            if (file != null) {
                CACHE.remove(file.getAbsolutePath());
            }
            return -1;
        }
        return readFile(file).size();
    }

    @NonNull
    public static List<SkipSegment> load(@Nullable FeedMedia media) {
        File file = getSkipFile(media);
        if (file == null || !file.exists()) {
            if (file != null) {
                CACHE.remove(file.getAbsolutePath());
            }
            return Collections.emptyList();
        }
        return readFile(file);
    }

    @NonNull
    public static List<SkipSegment> readFile(@NonNull File file) {
        String key = file.getAbsolutePath();
        if (!file.exists()) {
            CACHE.remove(key);
            return Collections.emptyList();
        }
        long lastModified = file.lastModified();
        long length = file.length();
        CachedSegments cached = CACHE.get(key);
        if (cached != null && cached.lastModified == lastModified && cached.length == length) {
            return cached.segments;
        }
        StringBuilder content = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                content.append(line).append('\n');
            }
            List<SkipSegment> parsed = Collections.unmodifiableList(parseJson(content.toString()));
            CACHE.put(key, new CachedSegments(lastModified, length, parsed));
            return parsed;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Failed to read skip segments from " + key, e);
            return Collections.emptyList();
        }
    }

    public static void writeFile(@NonNull File file, @NonNull List<SkipSegment> segments) throws IOException {
        String json = toJson(segments);
        try (FileOutputStream outputStream = new FileOutputStream(file, false)) {
            outputStream.write(json.getBytes(StandardCharsets.UTF_8));
        }
        List<SkipSegment> sorted = new ArrayList<>(segments);
        Collections.sort(sorted, (a, b) -> Long.compare(a.getStartMs(), b.getStartMs()));
        CACHE.put(file.getAbsolutePath(),
                new CachedSegments(file.lastModified(), file.length(), Collections.unmodifiableList(sorted)));
    }

    @NonNull
    public static List<SkipSegment> parseJson(@Nullable String json) throws JSONException {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        JSONArray array = new JSONArray(json);
        List<SkipSegment> segments = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) {
                continue;
            }
            long startMs = obj.optLong("startMs", -1L);
            long endMs = obj.optLong("endMs", -1L);
            if (startMs < 0L || endMs <= startMs) {
                continue;
            }
            String label = obj.optString("label", "ad");
            String summary = obj.optString("summary", "");
            segments.add(new SkipSegment(startMs, endMs, label, summary));
        }
        Collections.sort(segments, (a, b) -> Long.compare(a.getStartMs(), b.getStartMs()));
        return segments;
    }

    @NonNull
    public static String toJson(@NonNull List<SkipSegment> segments) {
        JSONArray array = new JSONArray();
        for (SkipSegment segment : segments) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("startMs", segment.getStartMs());
                obj.put("endMs", segment.getEndMs());
                obj.put("label", segment.getLabel());
                obj.put("summary", segment.getSummary());
                array.put(obj);
            } catch (JSONException e) {
                Log.w(TAG, "Failed to serialize skip segment", e);
            }
        }
        return array.toString();
    }

    private static final class CachedSegments {
        final long lastModified;
        final long length;
        final List<SkipSegment> segments;

        CachedSegments(long lastModified, long length, List<SkipSegment> segments) {
            this.lastModified = lastModified;
            this.length = length;
            this.segments = segments;
        }
    }
}
