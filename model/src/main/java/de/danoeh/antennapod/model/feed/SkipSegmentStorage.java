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
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class SkipSegmentStorage {
    private static final String TAG = "SkipSegmentStorage";
    public static final int UNVERSIONED_PARSER_VERSION = 0;
    public static final int DEFAULT_PARSER_VERSION = 2;
    private static volatile int latestParserVersion = DEFAULT_PARSER_VERSION;
    private static final ConcurrentHashMap<String, CachedSegments> CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CachedStatus> STATUS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, SkipAnalysisStatus> ACTIVE_STATUSES = new ConcurrentHashMap<>();
    private static final Set<Long> PENDING_REPARSE_IDS = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private SkipSegmentStorage() {
    }

    public static int getLatestParserVersion() {
        return latestParserVersion;
    }

    public static void setLatestParserVersion(int version) {
        if (version > 0) {
            latestParserVersion = version;
        }
    }

    public static void setPendingReparseMediaIds(@NonNull Collection<Long> mediaIds) {
        Set<Long> next = new HashSet<>(mediaIds);
        PENDING_REPARSE_IDS.retainAll(next);
        PENDING_REPARSE_IDS.addAll(next);
    }

    public static boolean isPendingReparse(long mediaId) {
        return mediaId > 0L && PENDING_REPARSE_IDS.contains(mediaId);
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

    @Nullable
    public static File getStatusFile(@Nullable FeedMedia media) {
        if (media == null) {
            return null;
        }
        String fileUrl = media.getSkipStatusFileUrl();
        if (fileUrl == null) {
            return null;
        }
        return new File(fileUrl);
    }

    @Nullable
    public static File getJobFile(@Nullable FeedMedia media) {
        if (media == null) {
            return null;
        }
        String fileUrl = media.getSkipJobFileUrl();
        if (fileUrl == null) {
            return null;
        }
        return new File(fileUrl);
    }

    public static void writePendingJob(@NonNull File jobFile, @NonNull String jobId,
                                       @NonNull String serverUrl, long audioSize) throws IOException {
        JSONObject obj = new JSONObject();
        try {
            obj.put("jobId", jobId);
            obj.put("serverUrl", serverUrl);
            obj.put("audioSize", audioSize);
        } catch (JSONException e) {
            throw new IOException("Failed to serialize pending skip job", e);
        }
        try (FileOutputStream outputStream = new FileOutputStream(jobFile, false)) {
            outputStream.write(obj.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    @Nullable
    public static PendingJob readPendingJob(@Nullable FeedMedia media) {
        File jobFile = getJobFile(media);
        if (jobFile == null || !jobFile.exists()) {
            return null;
        }
        StringBuilder content = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(jobFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                content.append(line).append('\n');
            }
            JSONObject obj = new JSONObject(content.toString());
            String jobId = obj.optString("jobId", "");
            String serverUrl = obj.optString("serverUrl", "");
            long audioSize = obj.optLong("audioSize", -1L);
            if (jobId.isEmpty() || serverUrl.isEmpty()) {
                return null;
            }
            return new PendingJob(jobId, serverUrl, audioSize);
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Failed to read pending skip job from " + jobFile.getAbsolutePath(), e);
            return null;
        }
    }

    public static void clearPendingJob(@Nullable FeedMedia media) {
        File jobFile = getJobFile(media);
        if (jobFile != null && jobFile.exists() && !jobFile.delete()) {
            Log.w(TAG, "Failed to delete pending skip job file " + jobFile.getAbsolutePath());
        }
    }

    public static void setActiveStatus(long mediaId, @NonNull SkipAnalysisStatus status) {
        if (mediaId <= 0L) {
            return;
        }
        ACTIVE_STATUSES.put(mediaId, status);
    }

    public static boolean setActiveStatusIfAbsent(long mediaId, @NonNull SkipAnalysisStatus status) {
        if (mediaId <= 0L) {
            return false;
        }
        return ACTIVE_STATUSES.putIfAbsent(mediaId, status) == null;
    }

    public static void clearActiveStatus(long mediaId, @Nullable UUID workerId) {
        if (mediaId <= 0L) {
            return;
        }
        if (workerId == null) {
            ACTIVE_STATUSES.remove(mediaId);
            return;
        }
        SkipAnalysisStatus existing = ACTIVE_STATUSES.get(mediaId);
        if (existing == null) {
            return;
        }
        UUID existingWorker = existing.getWorkerId();
        if (existingWorker == null || existingWorker.equals(workerId)) {
            ACTIVE_STATUSES.remove(mediaId, existing);
        }
    }

    @Nullable
    public static SkipAnalysisStatus getActiveStatus(long mediaId) {
        return ACTIVE_STATUSES.get(mediaId);
    }

    @NonNull
    public static Set<Long> syncActiveStatuses(@NonNull Map<Long, SkipAnalysisStatus> activeMap) {
        Set<Long> changed = new HashSet<>();
        for (Map.Entry<Long, SkipAnalysisStatus> entry : activeMap.entrySet()) {
            long mediaId = entry.getKey();
            SkipAnalysisStatus next = entry.getValue();
            SkipAnalysisStatus prev = ACTIVE_STATUSES.put(mediaId, next);
            if (!next.isSameVisualState(prev)) {
                changed.add(mediaId);
            }
        }
        for (Long mediaId : new ArrayList<>(ACTIVE_STATUSES.keySet())) {
            if (!activeMap.containsKey(mediaId)) {
                SkipAnalysisStatus removed = ACTIVE_STATUSES.remove(mediaId);
                if (removed != null) {
                    changed.add(mediaId);
                }
            }
        }
        return changed;
    }

    public static void writeFailure(@NonNull File statusFile, @Nullable String errorMessage, boolean timedOut)
            throws IOException {
        long now = System.currentTimeMillis();
        JSONObject obj = new JSONObject();
        try {
            obj.put("status", "failed");
            obj.put("error", errorMessage != null ? errorMessage : "");
            obj.put("timedOut", timedOut);
            obj.put("updatedAtMs", now);
        } catch (JSONException e) {
            throw new IOException("Failed to serialize skip status", e);
        }
        try (FileOutputStream outputStream = new FileOutputStream(statusFile, false)) {
            outputStream.write(obj.toString().getBytes(StandardCharsets.UTF_8));
        }
        SkipAnalysisStatus status = SkipAnalysisStatus.failed(errorMessage, timedOut, now);
        STATUS_CACHE.put(statusFile.getAbsolutePath(),
                new CachedStatus(statusFile.lastModified(), statusFile.length(), status));
    }

    @Nullable
    public static SkipAnalysisStatus readFailure(@NonNull File statusFile) {
        String key = statusFile.getAbsolutePath();
        if (!statusFile.exists()) {
            STATUS_CACHE.remove(key);
            return null;
        }
        long lastModified = statusFile.lastModified();
        long length = statusFile.length();
        CachedStatus cached = STATUS_CACHE.get(key);
        if (cached != null && cached.lastModified == lastModified && cached.length == length) {
            return cached.status;
        }
        StringBuilder content = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(statusFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                content.append(line).append('\n');
            }
            JSONObject obj = new JSONObject(content.toString());
            if (!"failed".equals(obj.optString("status", ""))) {
                STATUS_CACHE.remove(key);
                return null;
            }
            String error = obj.optString("error", "");
            boolean timedOut = obj.optBoolean("timedOut", false);
            long updatedAtMs = obj.optLong("updatedAtMs", lastModified);
            SkipAnalysisStatus status = SkipAnalysisStatus.failed(
                    error.isEmpty() ? null : error, timedOut, updatedAtMs);
            STATUS_CACHE.put(key, new CachedStatus(lastModified, length, status));
            return status;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Failed to read skip status from " + key, e);
            return null;
        }
    }

    public static void clearFailure(@Nullable FeedMedia media) {
        File statusFile = getStatusFile(media);
        if (statusFile == null) {
            return;
        }
        STATUS_CACHE.remove(statusFile.getAbsolutePath());
        if (statusFile.exists() && !statusFile.delete()) {
            Log.w(TAG, "Failed to delete skip status file " + statusFile.getAbsolutePath());
        }
    }

    public static void clearAllForMedia(long mediaId, @Nullable FeedMedia media) {
        clearActiveStatus(mediaId, null);
        PENDING_REPARSE_IDS.remove(mediaId);
        clearFailure(media);
        clearPendingJob(media);
        File skipFile = getSkipFile(media);
        if (skipFile != null) {
            CACHE.remove(skipFile.getAbsolutePath());
        }
    }

    @NonNull
    public static SkipAnalysisStatus getStatus(@Nullable FeedMedia media) {
        if (media == null) {
            return SkipAnalysisStatus.none();
        }
        SkipAnalysisStatus active = ACTIVE_STATUSES.get(media.getId());
        if (active != null) {
            return active;
        }
        if (media.getId() > 0L && PENDING_REPARSE_IDS.contains(media.getId())) {
            return SkipAnalysisStatus.queued(null, null);
        }
        File statusFile = getStatusFile(media);
        File skipFile = getSkipFile(media);
        boolean hasSkipFile = skipFile != null && skipFile.exists();
        if (statusFile != null && statusFile.exists()) {
            SkipAnalysisStatus failure = readFailure(statusFile);
            if (failure != null && (!hasSkipFile || failure.getUpdatedAtMs() >= skipFile.lastModified())) {
                return failure;
            }
        } else if (statusFile != null) {
            STATUS_CACHE.remove(statusFile.getAbsolutePath());
        }
        if (hasSkipFile) {
            CachedSegments entry = readEntry(skipFile);
            return SkipAnalysisStatus.parsed(entry.segments.size(), skipFile.lastModified(),
                    entry.parserVersion, entry.parserVersion < latestParserVersion);
        } else if (skipFile != null) {
            CACHE.remove(skipFile.getAbsolutePath());
        }
        return SkipAnalysisStatus.none();
    }

    public static boolean isAnalyzed(@Nullable FeedMedia media) {
        File file = getSkipFile(media);
        return file != null && file.exists();
    }

    public static int getParserVersion(@Nullable FeedMedia media) {
        File file = getSkipFile(media);
        if (file == null || !file.exists()) {
            if (file != null) {
                CACHE.remove(file.getAbsolutePath());
            }
            return -1;
        }
        return readEntry(file).parserVersion;
    }

    public static boolean isOutdated(@Nullable FeedMedia media) {
        int version = getParserVersion(media);
        return version >= 0 && version < latestParserVersion;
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
        return readEntry(file).segments;
    }

    @NonNull
    private static CachedSegments readEntry(@NonNull File file) {
        String key = file.getAbsolutePath();
        if (!file.exists()) {
            CACHE.remove(key);
            return new CachedSegments(0L, 0L, Collections.emptyList(), UNVERSIONED_PARSER_VERSION);
        }
        long lastModified = file.lastModified();
        long length = file.length();
        CachedSegments cached = CACHE.get(key);
        if (cached != null && cached.lastModified == lastModified && cached.length == length) {
            return cached;
        }
        StringBuilder content = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                content.append(line).append('\n');
            }
            ParsedFile parsed = parseFileJson(content.toString());
            CachedSegments entry = new CachedSegments(lastModified, length,
                    Collections.unmodifiableList(parsed.segments), parsed.parserVersion);
            CACHE.put(key, entry);
            return entry;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Failed to read skip segments from " + key, e);
            return new CachedSegments(lastModified, length, Collections.emptyList(), UNVERSIONED_PARSER_VERSION);
        }
    }

    public static void writeFile(@NonNull File file, @NonNull List<SkipSegment> segments) throws IOException {
        writeFile(file, segments, latestParserVersion);
    }

    public static void writeFile(@NonNull File file, @NonNull List<SkipSegment> segments, int parserVersion)
            throws IOException {
        int normalizedVersion = Math.max(UNVERSIONED_PARSER_VERSION, parserVersion);
        String json = toJson(segments, normalizedVersion);
        try (FileOutputStream outputStream = new FileOutputStream(file, false)) {
            outputStream.write(json.getBytes(StandardCharsets.UTF_8));
        }
        List<SkipSegment> sorted = new ArrayList<>(segments);
        Collections.sort(sorted, (a, b) -> Long.compare(a.getStartMs(), b.getStartMs()));
        CACHE.put(file.getAbsolutePath(), new CachedSegments(
                file.lastModified(), file.length(), Collections.unmodifiableList(sorted), normalizedVersion));
    }

    @NonNull
    public static List<SkipSegment> parseJson(@Nullable String json) throws JSONException {
        return parseFileJson(json).segments;
    }

    @NonNull
    private static ParsedFile parseFileJson(@Nullable String json) throws JSONException {
        if (json == null || json.trim().isEmpty()) {
            return new ParsedFile(Collections.emptyList(), UNVERSIONED_PARSER_VERSION);
        }
        String trimmed = json.trim();
        JSONArray array;
        int parserVersion = UNVERSIONED_PARSER_VERSION;
        if (trimmed.startsWith("{")) {
            JSONObject root = new JSONObject(trimmed);
            parserVersion = Math.max(UNVERSIONED_PARSER_VERSION,
                    root.optInt("version", UNVERSIONED_PARSER_VERSION));
            array = root.optJSONArray("skips");
            if (array == null) {
                return new ParsedFile(Collections.emptyList(), parserVersion);
            }
        } else {
            array = new JSONArray(trimmed);
        }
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
        return new ParsedFile(segments, parserVersion);
    }

    @NonNull
    public static String toJson(@NonNull List<SkipSegment> segments) {
        return toJson(segments, latestParserVersion);
    }

    @NonNull
    public static String toJson(@NonNull List<SkipSegment> segments, int parserVersion) {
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
        if (parserVersion <= UNVERSIONED_PARSER_VERSION) {
            return array.toString();
        }
        JSONObject root = new JSONObject();
        try {
            root.put("version", parserVersion);
            root.put("skips", array);
        } catch (JSONException e) {
            Log.w(TAG, "Failed to serialize skip segments wrapper", e);
            return array.toString();
        }
        return root.toString();
    }

    private static final class ParsedFile {
        final List<SkipSegment> segments;
        final int parserVersion;

        ParsedFile(List<SkipSegment> segments, int parserVersion) {
            this.segments = segments;
            this.parserVersion = parserVersion;
        }
    }

    private static final class CachedSegments {
        final long lastModified;
        final long length;
        final List<SkipSegment> segments;
        final int parserVersion;

        CachedSegments(long lastModified, long length, List<SkipSegment> segments, int parserVersion) {
            this.lastModified = lastModified;
            this.length = length;
            this.segments = segments;
            this.parserVersion = parserVersion;
        }
    }

    public static final class PendingJob {
        @NonNull
        public final String jobId;
        @NonNull
        public final String serverUrl;
        public final long audioSize;

        public PendingJob(@NonNull String jobId, @NonNull String serverUrl, long audioSize) {
            this.jobId = jobId;
            this.serverUrl = serverUrl;
            this.audioSize = audioSize;
        }
    }

    private static final class CachedStatus {
        final long lastModified;
        final long length;
        final SkipAnalysisStatus status;

        CachedStatus(long lastModified, long length, SkipAnalysisStatus status) {
            this.lastModified = lastModified;
            this.length = length;
            this.status = status;
        }
    }
}
