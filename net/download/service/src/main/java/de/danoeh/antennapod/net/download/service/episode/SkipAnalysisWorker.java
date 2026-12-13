package de.danoeh.antennapod.net.download.service.episode;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.ListenableWorker;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.WorkerParameters;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.event.SkipSegmentsUpdatedEvent;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SkipAnalysisStatus;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.net.common.AntennapodHttpClient;
import de.danoeh.antennapod.net.download.service.R;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.notifications.NotificationUtils;
import de.danoeh.antennapod.ui.transcript.TranscriptUtils;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class SkipAnalysisWorker extends ListenableWorker {
    private static final String TAG = "SkipAnalysisWorker";
    public static final String WORK_TAG = "SkipAnalysis";
    public static final String WORK_TAG_MEDIA_ID_PREFIX = "SkipAnalysisMediaId:";
    public static final String WORK_DATA_STAGE = "stage";
    public static final String WORK_DATA_ERROR = "error";
    public static final String STAGE_QUEUED = "queued";
    public static final String STAGE_UPLOADING = "uploading";
    public static final String STAGE_ANALYZING = "analyzing";
    private static final String WORK_DATA_MEDIA_ID = "media_id";
    private static final String WORK_DATA_PRIORITY = "priority";
    private static final String WORK_DATA_FORCE = "force";
    private static final String WORK_NAME_PREFIX = "SkipAnalysis-";
    private static final int CHUNK_SIZE_BYTES = 8 * 1024 * 1024;
    private static final long POLL_INTERVAL_MS = 5000L;
    private static final int MAX_POLL_ATTEMPTS = 180;
    private static final int MAX_RETRY_ATTEMPTS = 5;
    private static final MediaType MEDIA_TYPE_JSON = MediaType.get("application/json; charset=utf-8");
    private static final MediaType MEDIA_TYPE_OCTET_STREAM = MediaType.get("application/octet-stream");
    private static final ExecutorService BACKLOG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ListeningExecutorService WORKER_EXECUTOR =
            MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2));
    private static final AtomicInteger ACTIVE_WORKERS = new AtomicInteger(0);

    @Nullable
    private volatile String currentEpisodeTitle;
    @Nullable
    private volatile ListenableFuture<Result> activeWorkFuture;

    public SkipAnalysisWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static void enqueueIfEnabled(@NonNull Context context, long mediaId) {
        if (!UserPreferences.isAiSkipEnabled()) {
            return;
        }
        String serverUrl = UserPreferences.getAiSkipServerUrl();
        if (StringUtils.isBlank(serverUrl)) {
            return;
        }
        NetworkType networkType = UserPreferences.isAiSkipWifiOnly()
                ? NetworkType.UNMETERED
                : NetworkType.CONNECTED;
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SkipAnalysisWorker.class)
                .setInputData(new Data.Builder().putLong(WORK_DATA_MEDIA_ID, mediaId).build())
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(WORK_TAG)
                .addTag(WORK_TAG_MEDIA_ID_PREFIX + mediaId)
                .build();
        if (SkipSegmentStorage.setActiveStatusIfAbsent(mediaId, SkipAnalysisStatus.queued(null, request.getId()))) {
            EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
        }
        WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_PREFIX + mediaId, ExistingWorkPolicy.KEEP, request);
    }

    public static boolean enqueuePriority(@NonNull Context context, long mediaId) {
        String serverUrl = UserPreferences.getAiSkipServerUrl();
        if (StringUtils.isBlank(serverUrl)) {
            return false;
        }
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SkipAnalysisWorker.class)
                .setInputData(new Data.Builder()
                        .putLong(WORK_DATA_MEDIA_ID, mediaId)
                        .putBoolean(WORK_DATA_PRIORITY, true)
                        .build())
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(WORK_TAG)
                .addTag(WORK_TAG_MEDIA_ID_PREFIX + mediaId)
                .build();
        SkipSegmentStorage.setActiveStatus(mediaId, SkipAnalysisStatus.queued(null, request.getId()));
        EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
        WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_PREFIX + mediaId, ExistingWorkPolicy.REPLACE, request);
        return true;
    }

    public static void refreshServerParserVersion(@NonNull Context context) {
        String baseUrl = normalizeBaseUrl(UserPreferences.getAiSkipServerUrl());
        if (baseUrl.isEmpty()) {
            return;
        }
        String token = UserPreferences.getAiSkipServerToken();
        BACKLOG_EXECUTOR.execute(() -> {
            try {
                OkHttpClient client = AntennapodHttpClient.getHttpClient().newBuilder()
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(15, TimeUnit.SECONDS)
                        .build();
                Request.Builder builder = new Request.Builder().url(baseUrl + "/health").get();
                if (StringUtils.isNotBlank(token)) {
                    builder.header("Authorization", "Bearer " + token);
                }
                try (Response response = client.newCall(builder.build()).execute()) {
                    if (!response.isSuccessful() || response.body() == null) {
                        return;
                    }
                    JSONObject json = new JSONObject(response.body().string());
                    int parserVersion = json.optInt("parserVersion", 0);
                    if (parserVersion > 0 && parserVersion != UserPreferences.getAiSkipLatestParserVersion()) {
                        UserPreferences.setAiSkipLatestParserVersion(parserVersion);
                        EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(SkipSegmentsUpdatedEvent.ALL_MEDIA));
                    }
                }
            } catch (Exception e) {
                Log.d(TAG, "Failed to refresh skip server parser version: " + e.getMessage());
            }
        });
    }

    @NonNull
    public static List<FeedMedia> findOutdatedDownloadedMedia() {
        List<FeedMedia> outdated = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        collectOutdatedCandidates(DBReader.getQueue(), seenIds, outdated);
        List<FeedItem> downloaded = DBReader.getEpisodes(
                0, Integer.MAX_VALUE,
                new FeedItemFilter(FeedItemFilter.DOWNLOADED, FeedItemFilter.INCLUDE_ALL_FEED_STATES),
                SortOrder.DATE_NEW_OLD);
        collectOutdatedCandidates(downloaded, seenIds, outdated);
        return outdated;
    }

    public static int countOutdatedDownloadedMedia() {
        return findOutdatedDownloadedMedia().size();
    }

    @NonNull
    public static List<FeedItem> findAdParsingQueueItems() {
        List<FeedItem> downloaded = DBReader.getEpisodes(
                0, Integer.MAX_VALUE,
                new FeedItemFilter(FeedItemFilter.DOWNLOADED, FeedItemFilter.INCLUDE_ALL_FEED_STATES),
                SortOrder.DATE_NEW_OLD);
        boolean autoParseEnabled = UserPreferences.isAiSkipEnabled()
                && StringUtils.isNotBlank(UserPreferences.getAiSkipServerUrl());
        List<FeedItem> queueItems = autoParseEnabled ? DBReader.getQueue() : null;
        return findAdParsingQueueItems(downloaded, queueItems,
                UserPreferences.getAiSkipPendingReparseMediaIds(), autoParseEnabled);
    }

    @NonNull
    public static List<FeedItem> findAdParsingQueueItems(@NonNull List<FeedItem> downloadedItems,
                                                         @Nullable List<FeedItem> queueItems,
                                                         @NonNull List<Long> pendingReparseIds,
                                                         boolean autoParseEnabled) {
        Map<Long, FeedItem> downloadedByMediaId = new HashMap<>();
        List<FeedItem> validDownloaded = new ArrayList<>();
        for (FeedItem item : downloadedItems) {
            if (item == null) {
                continue;
            }
            FeedMedia media = item.getMedia();
            if (media == null || !media.isDownloaded() || media.getSkipSegmentsFileUrl() == null
                    || !media.fileExists()) {
                continue;
            }
            if (!downloadedByMediaId.containsKey(media.getId())) {
                downloadedByMediaId.put(media.getId(), item);
                validDownloaded.add(item);
            }
        }

        List<FeedItem> result = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();

        for (FeedItem item : validDownloaded) {
            FeedMedia media = item.getMedia();
            SkipAnalysisStatus active = SkipSegmentStorage.getActiveStatus(media.getId());
            if (active != null && (active.getState() == SkipAnalysisStatus.State.UPLOADING
                    || active.getState() == SkipAnalysisStatus.State.ANALYZING)
                    && seenIds.add(media.getId())) {
                result.add(item);
            }
        }

        for (FeedItem item : validDownloaded) {
            FeedMedia media = item.getMedia();
            SkipAnalysisStatus active = SkipSegmentStorage.getActiveStatus(media.getId());
            if (active != null && active.getState() == SkipAnalysisStatus.State.QUEUED
                    && seenIds.add(media.getId())) {
                result.add(item);
            }
        }

        for (Long mediaId : pendingReparseIds) {
            if (mediaId == null || mediaId <= 0L) {
                continue;
            }
            FeedItem item = downloadedByMediaId.get(mediaId);
            if (item == null) {
                continue;
            }
            FeedMedia media = item.getMedia();
            if (SkipSegmentStorage.isOutdated(media) && seenIds.add(mediaId)) {
                result.add(item);
            }
        }

        if (autoParseEnabled) {
            collectUnparsedBacklogItems(queueItems, downloadedByMediaId, seenIds, result);
            collectUnparsedBacklogItems(validDownloaded, downloadedByMediaId, seenIds, result);
        }

        return result;
    }

    private static void collectUnparsedBacklogItems(@Nullable List<FeedItem> candidates,
                                                    @NonNull Map<Long, FeedItem> downloadedByMediaId,
                                                    @NonNull Set<Long> seenIds,
                                                    @NonNull List<FeedItem> result) {
        if (candidates == null) {
            return;
        }
        for (FeedItem item : candidates) {
            if (item == null || item.isPlayed()) {
                continue;
            }
            FeedMedia media = item.getMedia();
            if (media == null || !downloadedByMediaId.containsKey(media.getId())) {
                continue;
            }
            if (SkipSegmentStorage.isAnalyzed(media)) {
                continue;
            }
            SkipAnalysisStatus status = SkipSegmentStorage.getStatus(media);
            if (status.isFailed()) {
                continue;
            }
            if (seenIds.add(media.getId())) {
                result.add(downloadedByMediaId.get(media.getId()));
            }
        }
    }

    public static int enqueueReparseAllOutdated(@NonNull Context context) {
        String serverUrl = UserPreferences.getAiSkipServerUrl();
        if (StringUtils.isBlank(serverUrl)) {
            return 0;
        }
        List<FeedMedia> outdated = findOutdatedDownloadedMedia();
        if (outdated.isEmpty()) {
            return 0;
        }
        List<Long> mediaIds = new ArrayList<>(outdated.size());
        for (FeedMedia media : outdated) {
            mediaIds.add(media.getId());
        }
        UserPreferences.addAiSkipPendingReparseMediaIds(mediaIds);
        EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(SkipSegmentsUpdatedEvent.ALL_MEDIA));
        enqueueNextUnparsedIfEnabled(context);
        return mediaIds.size();
    }

    private static void collectOutdatedCandidates(@Nullable List<FeedItem> items,
                                                  @NonNull Set<Long> seenIds,
                                                  @NonNull List<FeedMedia> result) {
        if (items == null) {
            return;
        }
        for (FeedItem item : items) {
            if (item == null) {
                continue;
            }
            FeedMedia media = item.getMedia();
            if (media == null || !seenIds.add(media.getId())) {
                continue;
            }
            if (!media.isDownloaded() || media.getSkipSegmentsFileUrl() == null || !media.fileExists()) {
                continue;
            }
            if (!SkipSegmentStorage.isOutdated(media)) {
                continue;
            }
            if (SkipSegmentStorage.getStatus(media).isInProgress()) {
                continue;
            }
            result.add(media);
        }
    }

    private static void enqueueForcedReparse(@NonNull Context context, long mediaId) {
        String serverUrl = UserPreferences.getAiSkipServerUrl();
        if (StringUtils.isBlank(serverUrl)) {
            return;
        }
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SkipAnalysisWorker.class)
                .setInputData(new Data.Builder()
                        .putLong(WORK_DATA_MEDIA_ID, mediaId)
                        .putBoolean(WORK_DATA_FORCE, true)
                        .build())
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(WORK_TAG)
                .addTag(WORK_TAG_MEDIA_ID_PREFIX + mediaId)
                .build();
        if (SkipSegmentStorage.setActiveStatusIfAbsent(mediaId, SkipAnalysisStatus.queued(null, request.getId()))) {
            EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
        }
        WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_PREFIX + mediaId, ExistingWorkPolicy.KEEP, request);
    }

    public static void enqueueNextUnparsedIfEnabled(@NonNull Context context) {
        enqueueNextUnparsedIfEnabled(context, null);
    }

    public static void enqueueNextUnparsedIfEnabled(@NonNull Context context, @Nullable UUID ignoreWorkerId) {
        if (!UserPreferences.isAiSkipEnabled() && UserPreferences.getAiSkipPendingReparseMediaIds().isEmpty()) {
            return;
        }
        String serverUrl = UserPreferences.getAiSkipServerUrl();
        if (StringUtils.isBlank(serverUrl)) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        BACKLOG_EXECUTOR.execute(() -> {
            try {
                List<WorkInfo> workInfos = WorkManager.getInstance(appContext)
                        .getWorkInfosByTag(WORK_TAG).get();
                for (WorkInfo info : workInfos) {
                    if (ignoreWorkerId != null && ignoreWorkerId.equals(info.getId())) {
                        continue;
                    }
                    WorkInfo.State state = info.getState();
                    if (state == WorkInfo.State.ENQUEUED
                            || state == WorkInfo.State.RUNNING
                            || state == WorkInfo.State.BLOCKED) {
                        return;
                    }
                }
                FeedMedia nextReparse = findNextPendingReparseMedia();
                if (nextReparse != null) {
                    enqueueForcedReparse(appContext, nextReparse.getId());
                    return;
                }
                if (!UserPreferences.isAiSkipEnabled()) {
                    return;
                }
                FeedMedia next = findNextUnparsedDownloadedMedia();
                if (next != null) {
                    enqueueIfEnabled(appContext, next.getId());
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to schedule next unparsed episode for AI skip", e);
            }
        });
    }

    @Nullable
    private static FeedMedia findNextPendingReparseMedia() {
        List<Long> pendingIds = UserPreferences.getAiSkipPendingReparseMediaIds();
        for (Long mediaId : pendingIds) {
            if (mediaId == null || mediaId <= 0L) {
                continue;
            }
            FeedMedia media = DBReader.getFeedMedia(mediaId);
            if (media == null || !media.isDownloaded() || media.getSkipSegmentsFileUrl() == null
                    || !media.fileExists() || !SkipSegmentStorage.isOutdated(media)) {
                UserPreferences.removeAiSkipPendingReparseMediaId(mediaId);
                EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
                continue;
            }
            return media;
        }
        return null;
    }

    @Nullable
    private static FeedMedia findNextUnparsedDownloadedMedia() {
        FeedMedia candidate = firstUnparsedCandidate(DBReader.getQueue());
        if (candidate != null) {
            return candidate;
        }
        List<FeedItem> downloaded = DBReader.getEpisodes(
                0, 100, new FeedItemFilter(FeedItemFilter.DOWNLOADED, FeedItemFilter.UNPLAYED),
                SortOrder.DATE_NEW_OLD);
        return firstUnparsedCandidate(downloaded);
    }

    @Nullable
    private static FeedMedia firstUnparsedCandidate(@Nullable List<FeedItem> items) {
        if (items == null) {
            return null;
        }
        for (FeedItem item : items) {
            if (item == null || item.isPlayed()) {
                continue;
            }
            FeedMedia media = item.getMedia();
            if (media == null || !media.isDownloaded() || media.getSkipSegmentsFileUrl() == null
                    || !media.fileExists()) {
                continue;
            }
            if (SkipSegmentStorage.isAnalyzed(media)) {
                continue;
            }
            SkipAnalysisStatus status = SkipSegmentStorage.getStatus(media);
            if (status.isInProgress() || status.isFailed()) {
                continue;
            }
            return media;
        }
        return null;
    }

    public static long extractMediaId(@NonNull Set<String> tags) {
        for (String tag : tags) {
            if (tag.startsWith(WORK_TAG_MEDIA_ID_PREFIX)) {
                try {
                    return Long.parseLong(tag.substring(WORK_TAG_MEDIA_ID_PREFIX.length()));
                } catch (NumberFormatException ignored) {
                    return -1L;
                }
            }
        }
        return -1L;
    }

    @NonNull
    public static SkipAnalysisStatus statusFromWorkInfo(@NonNull WorkInfo workInfo) {
        String stage = workInfo.getProgress().getString(WORK_DATA_STAGE);
        String error = workInfo.getProgress().getString(WORK_DATA_ERROR);
        if (workInfo.getState() == WorkInfo.State.RUNNING) {
            if (STAGE_ANALYZING.equals(stage)) {
                return SkipAnalysisStatus.analyzing(workInfo.getId());
            } else if (STAGE_QUEUED.equals(stage)) {
                return SkipAnalysisStatus.queued(error, workInfo.getId());
            }
            return SkipAnalysisStatus.uploading(workInfo.getId());
        }
        return SkipAnalysisStatus.queued(error, workInfo.getId());
    }

    @NonNull
    @Override
    public ListenableFuture<ForegroundInfo> getForegroundInfoAsync() {
        return Futures.immediateFuture(new ForegroundInfo(
                R.id.notification_skip_analysis,
                buildNotification(getApplicationContext().getString(R.string.ai_skip_analyzing_notification),
                        currentEpisodeTitle)));
    }

    @NonNull
    private Notification buildNotification(@NonNull String title, @Nullable String episodeTitle) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(
                getApplicationContext(), NotificationUtils.CHANNEL_ID_DOWNLOADING)
                .setContentTitle(title)
                .setSmallIcon(R.drawable.ic_notification_sync)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(0, 0, true);
        if (StringUtils.isNotBlank(episodeTitle)) {
            builder.setContentText(episodeTitle)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(episodeTitle));
        }
        return builder.build();
    }

    private void showProgressNotification(@NonNull SkipAnalysisStatus.State state) {
        Context context = getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        int titleRes;
        if (state == SkipAnalysisStatus.State.UPLOADING) {
            titleRes = R.string.ai_skip_status_uploading_detail;
        } else if (state == SkipAnalysisStatus.State.QUEUED) {
            titleRes = R.string.ai_skip_status_queued_detail;
        } else {
            titleRes = R.string.ai_skip_analyzing_notification;
        }
        nm.notify(R.id.notification_skip_analysis,
                buildNotification(context.getString(titleRes), currentEpisodeTitle));
    }

    private void cancelNotification() {
        NotificationManager nm = (NotificationManager) getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(R.id.notification_skip_analysis);
        }
    }

    @NonNull
    @Override
    public ListenableFuture<Result> startWork() {
        ListenableFuture<Result> future = WORKER_EXECUTOR.submit(this::doWork);
        activeWorkFuture = future;
        return future;
    }

    @Override
    public void onStopped() {
        super.onStopped();
        ListenableFuture<Result> future = activeWorkFuture;
        if (future != null) {
            future.cancel(true);
        }
    }

    @NonNull
    private Result doWork() {
        long mediaId = getInputData().getLong(WORK_DATA_MEDIA_ID, 0L);
        boolean priority = getInputData().getBoolean(WORK_DATA_PRIORITY, false);
        boolean force = getInputData().getBoolean(WORK_DATA_FORCE, false);
        if (!priority && !force && !UserPreferences.isAiSkipEnabled()) {
            clearActiveAndNotify(mediaId);
            return Result.success();
        }
        String baseUrl = normalizeBaseUrl(UserPreferences.getAiSkipServerUrl());
        if (baseUrl.isEmpty()) {
            UserPreferences.clearAiSkipPendingReparseMediaIds();
            clearActiveAndNotify(mediaId);
            return Result.success();
        }
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        if (media == null || !media.isDownloaded() || media.getLocalFileUrl() == null) {
            finishSkippedWork(mediaId, force);
            return Result.success();
        }
        File audioFile = new File(media.getLocalFileUrl());
        if (!audioFile.exists()) {
            finishSkippedWork(mediaId, force);
            return Result.success();
        }
        File skipFile = SkipSegmentStorage.getSkipFile(media);
        if (skipFile == null || (!priority && !force && skipFile.exists())) {
            finishSkippedWork(mediaId, force);
            return Result.success();
        }
        if (!priority && force && skipFile.exists() && !SkipSegmentStorage.isOutdated(media)) {
            finishSkippedWork(mediaId, true);
            return Result.success();
        }

        SkipSegmentStorage.clearFailure(media);
        currentEpisodeTitle = media.getEpisodeTitle();

        String token = UserPreferences.getAiSkipServerToken();
        OkHttpClient client = AntennapodHttpClient.getHttpClient().newBuilder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();

        ACTIVE_WORKERS.incrementAndGet();
        try {
            boolean forceReparse = (priority || force) && skipFile.exists();
            String jobId = null;
            SkipSegmentStorage.PendingJob pending = forceReparse ? null : SkipSegmentStorage.readPendingJob(media);
            if (pending != null
                    && baseUrl.equals(pending.serverUrl)
                    && pending.audioSize == audioFile.length()) {
                jobId = pending.jobId;
                updateActiveStage(mediaId, SkipAnalysisStatus.analyzing(getId()), STAGE_ANALYZING, null);
                try {
                    JSONObject resumedResult = pollUntilComplete(client, baseUrl, token, jobId, mediaId);
                    completeSuccess(media, skipFile, resumedResult);
                    return Result.success();
                } catch (JobNotFoundException e) {
                    SkipSegmentStorage.clearPendingJob(media);
                    jobId = null;
                }
            }

            updateActiveStage(mediaId, SkipAnalysisStatus.uploading(getId()), STAGE_UPLOADING, null);
            CreatedJob created = createJob(client, baseUrl, token, media, audioFile, priority, forceReparse);
            jobId = created.jobId;
            if (!created.alreadyUploaded) {
                uploadAudioChunks(client, baseUrl, token, jobId, audioFile);
                finalizeJob(client, baseUrl, token, jobId);
            }
            savePendingJob(media, jobId, baseUrl, audioFile.length());
            updateActiveStage(mediaId, SkipAnalysisStatus.analyzing(getId()), STAGE_ANALYZING, null);
            JSONObject jobResult = pollUntilComplete(client, baseUrl, token, jobId, mediaId);
            completeSuccess(media, skipFile, jobResult);
            return Result.success();
        } catch (WorkerStoppedException e) {
            updateActiveStage(mediaId, SkipAnalysisStatus.queued(null, getId()), STAGE_QUEUED, null);
            return Result.retry();
        } catch (AuthException e) {
            Log.e(TAG, "Authentication failed for skip server: " + e.getMessage());
            SkipSegmentStorage.clearPendingJob(media);
            UserPreferences.clearAiSkipPendingReparseMediaIds();
            recordFailure(media, "Authentication failed (" + e.getMessage() + ")", false);
            EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(SkipSegmentsUpdatedEvent.ALL_MEDIA));
            return Result.failure();
        } catch (FatalServerException | JobNotFoundException e) {
            Log.e(TAG, "Skip server job failed: " + e.getMessage());
            SkipSegmentStorage.clearPendingJob(media);
            UserPreferences.removeAiSkipPendingReparseMediaId(media.getId());
            recordFailure(media, e.getMessage(), false);
            enqueueNextUnparsedIfEnabled(getApplicationContext(), getId());
            return Result.failure();
        } catch (PollTimeoutException e) {
            Log.w(TAG, "Timed out waiting for skip server on episode " + mediaId);
            SkipSegmentStorage.clearPendingJob(media);
            UserPreferences.removeAiSkipPendingReparseMediaId(media.getId());
            recordFailure(media, e.getMessage(), true);
            enqueueNextUnparsedIfEnabled(getApplicationContext(), getId());
            return Result.failure();
        } catch (IOException | JSONException e) {
            if (isStopped()) {
                updateActiveStage(mediaId, SkipAnalysisStatus.queued(null, getId()), STAGE_QUEUED, null);
                return Result.retry();
            }
            Log.w(TAG, "Transient error analyzing episode " + mediaId, e);
            String reason = formatErrorReason(e);
            if (getRunAttemptCount() < MAX_RETRY_ATTEMPTS) {
                updateActiveStage(mediaId, SkipAnalysisStatus.queued(reason, getId()), STAGE_QUEUED, reason);
                return Result.retry();
            }
            SkipSegmentStorage.clearPendingJob(media);
            UserPreferences.removeAiSkipPendingReparseMediaId(media.getId());
            boolean isTimeout = e instanceof SocketTimeoutException;
            recordFailure(media, reason, isTimeout);
            enqueueNextUnparsedIfEnabled(getApplicationContext(), getId());
            return Result.failure();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            updateActiveStage(mediaId, SkipAnalysisStatus.queued(null, getId()), STAGE_QUEUED, null);
            return Result.retry();
        } finally {
            if (ACTIVE_WORKERS.decrementAndGet() <= 0) {
                ACTIVE_WORKERS.set(0);
                cancelNotification();
            }
        }
    }

    private void finishSkippedWork(long mediaId, boolean continueQueue) {
        UserPreferences.removeAiSkipPendingReparseMediaId(mediaId);
        clearActiveAndNotify(mediaId);
        if (continueQueue) {
            enqueueNextUnparsedIfEnabled(getApplicationContext(), getId());
        }
    }

    private void completeSuccess(@NonNull FeedMedia media, @NonNull File skipFile, @NonNull JSONObject jobResult)
            throws IOException, JSONException {
        persistResult(media, skipFile, jobResult);
        SkipSegmentStorage.clearPendingJob(media);
        SkipSegmentStorage.clearFailure(media);
        UserPreferences.removeAiSkipPendingReparseMediaId(media.getId());
        SkipSegmentStorage.clearActiveStatus(media.getId(), getId());
        EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(media.getId()));
        if (media.getItem() != null) {
            EventBus.getDefault().post(new FeedItemEvent(Collections.singletonList(media.getItem()), false));
        }
        enqueueNextUnparsedIfEnabled(getApplicationContext(), getId());
    }

    private void savePendingJob(@NonNull FeedMedia media, @NonNull String jobId,
                                @NonNull String baseUrl, long audioSize) {
        File jobFile = SkipSegmentStorage.getJobFile(media);
        if (jobFile != null) {
            try {
                SkipSegmentStorage.writePendingJob(jobFile, jobId, baseUrl, audioSize);
            } catch (IOException e) {
                Log.w(TAG, "Failed to persist pending skip job", e);
            }
        }
    }

    private void updateActiveStage(long mediaId, @NonNull SkipAnalysisStatus status,
                                   @NonNull String stage, @Nullable String error) {
        final SkipAnalysisStatus prev = SkipSegmentStorage.getActiveStatus(mediaId);
        SkipSegmentStorage.setActiveStatus(mediaId, status);
        Data.Builder data = new Data.Builder().putString(WORK_DATA_STAGE, stage);
        if (StringUtils.isNotBlank(error)) {
            data.putString(WORK_DATA_ERROR, error);
        }
        setProgressAsync(data.build());
        if (!status.isSameVisualState(prev)) {
            EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
            if (StringUtils.isBlank(error)) {
                showProgressNotification(status.getState());
            }
        }
    }

    private void clearActiveAndNotify(long mediaId) {
        if (mediaId <= 0L) {
            return;
        }
        SkipSegmentStorage.clearActiveStatus(mediaId, getId());
        EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
    }

    private void recordFailure(@NonNull FeedMedia media, @Nullable String reason, boolean timedOut) {
        File statusFile = SkipSegmentStorage.getStatusFile(media);
        if (statusFile != null) {
            try {
                SkipSegmentStorage.writeFailure(statusFile, reason, timedOut);
            } catch (IOException e) {
                Log.w(TAG, "Failed to persist skip failure status", e);
            }
        }
        SkipSegmentStorage.clearActiveStatus(media.getId(), getId());
        EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(media.getId()));
    }

    @NonNull
    private static String formatErrorReason(@NonNull Exception e) {
        String message = e.getMessage();
        if (StringUtils.isNotBlank(message)) {
            return message;
        }
        return e.getClass().getSimpleName();
    }

    private CreatedJob createJob(OkHttpClient client, String baseUrl, String token,
                                 FeedMedia media, File audioFile, boolean priority,
                                 boolean force) throws IOException, JSONException,
            AuthException, FatalServerException {
        FeedItem item = media.getItem();
        String feedTitle = media.getFeedTitle() != null ? media.getFeedTitle() : "";
        String episodeTitle = media.getEpisodeTitle() != null ? media.getEpisodeTitle() : "";
        JSONObject payload = new JSONObject();
        payload.put("feedTitle", feedTitle);
        payload.put("episodeTitle", episodeTitle);
        payload.put("description", item != null && item.getDescription() != null ? item.getDescription() : "");
        payload.put("durationMs", media.getDuration());
        payload.put("filename", audioFile.getName());
        payload.put("priority", priority);
        payload.put("force", force);
        payload.put("episodeKey",
                feedTitle + "|" + episodeTitle + "|" + media.getDuration() + "|" + audioFile.length());
        String rssTranscript = readExistingTranscript(media);
        if (rssTranscript != null) {
            payload.put("rssTranscript", rssTranscript);
        }

        Request request = authorizedRequestBuilder(baseUrl + "/jobs", token)
                .post(RequestBody.create(payload.toString(), MEDIA_TYPE_JSON))
                .build();
        try (Response response = client.newCall(request).execute()) {
            checkHttpStatus(response);
            String body = response.body() != null ? response.body().string() : "";
            JSONObject json = new JSONObject(body);
            String jobId = json.optString("jobId", "");
            if (jobId.isEmpty()) {
                throw new IOException("Server did not return a jobId");
            }
            boolean alreadyUploaded = json.optBoolean("alreadyUploaded", false);
            return new CreatedJob(jobId, alreadyUploaded);
        }
    }

    private void uploadAudioChunks(OkHttpClient client, String baseUrl, String token,
                                   String jobId, File audioFile) throws IOException,
            AuthException, FatalServerException, WorkerStoppedException {
        byte[] buffer = new byte[CHUNK_SIZE_BYTES];
        try (FileInputStream inputStream = new FileInputStream(audioFile)) {
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                if (isStopped()) {
                    throw new WorkerStoppedException();
                }
                RequestBody body = RequestBody.create(buffer, MEDIA_TYPE_OCTET_STREAM, 0, bytesRead);
                Request request = authorizedRequestBuilder(baseUrl + "/jobs/" + jobId + "/chunk", token)
                        .put(body)
                        .build();
                try (Response response = client.newCall(request).execute()) {
                    checkHttpStatus(response);
                }
            }
        }
    }

    private void finalizeJob(OkHttpClient client, String baseUrl, String token, String jobId)
            throws IOException, AuthException, FatalServerException {
        Request request = authorizedRequestBuilder(baseUrl + "/jobs/" + jobId + "/finalize", token)
                .post(RequestBody.create(new byte[0], MEDIA_TYPE_JSON))
                .build();
        try (Response response = client.newCall(request).execute()) {
            checkHttpStatus(response);
        }
    }

    @NonNull
    private JSONObject pollUntilComplete(OkHttpClient client, String baseUrl, String token,
                                         String jobId, long mediaId)
            throws IOException, JSONException, InterruptedException, AuthException,
            FatalServerException, JobNotFoundException, PollTimeoutException, WorkerStoppedException {
        for (int attempt = 0; attempt < MAX_POLL_ATTEMPTS; attempt++) {
            if (isStopped()) {
                throw new WorkerStoppedException();
            }
            Request request = authorizedRequestBuilder(baseUrl + "/jobs/" + jobId, token)
                    .get()
                    .build();
            try (Response response = client.newCall(request).execute()) {
                if (response.code() == 404) {
                    throw new JobNotFoundException("HTTP 404: Job not found");
                }
                checkHttpStatus(response);
                String body = response.body() != null ? response.body().string() : "";
                JSONObject json = new JSONObject(body);
                String status = json.optString("status", "");
                if ("done".equals(status)) {
                    return json;
                }
                if ("error".equals(status)) {
                    throw new FatalServerException(json.optString("error", "Unknown analysis error"));
                }
                if ("queued".equals(status)) {
                    updateActiveStage(mediaId, SkipAnalysisStatus.queued(null, getId()), STAGE_QUEUED, null);
                } else if ("processing".equals(status)) {
                    updateActiveStage(mediaId, SkipAnalysisStatus.analyzing(getId()), STAGE_ANALYZING, null);
                }
            }
            Thread.sleep(POLL_INTERVAL_MS);
        }
        throw new PollTimeoutException("Timed out waiting for skip server");
    }

    private void persistResult(FeedMedia media, File skipFile, JSONObject jobResult)
            throws IOException, JSONException {
        JSONArray skipsArray = jobResult.optJSONArray("skips");
        List<SkipSegment> segments = SkipSegmentStorage.parseJson(
                skipsArray != null ? skipsArray.toString() : "[]");
        int parserVersion = jobResult.optInt("parserVersion", SkipSegmentStorage.UNVERSIONED_PARSER_VERSION);
        if (parserVersion > UserPreferences.getAiSkipLatestParserVersion()) {
            UserPreferences.setAiSkipLatestParserVersion(parserVersion);
            EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(SkipSegmentsUpdatedEvent.ALL_MEDIA));
        }
        SkipSegmentStorage.writeFile(skipFile, segments, parserVersion);

        if (UserPreferences.isAiSkipSaveTranscript() && media.getTranscriptFileUrl() != null) {
            File transcriptFile = new File(media.getTranscriptFileUrl());
            String transcriptVtt = jobResult.optString("transcriptVtt", "");
            if (!transcriptFile.exists() && StringUtils.isNotBlank(transcriptVtt)) {
                TranscriptUtils.storeTranscript(media, transcriptVtt);
            }
        }
    }

    @Nullable
    static String readExistingTranscript(FeedMedia media) {
        FeedItem item = media.getItem();
        if (item == null || StringUtils.isBlank(item.getTranscriptUrl())
                || media.getTranscriptFileUrl() == null) {
            return null;
        }
        File transcriptFile = new File(media.getTranscriptFileUrl());
        if (!transcriptFile.exists()) {
            return null;
        }
        try {
            String content = FileUtils.readFileToString(transcriptFile, StandardCharsets.UTF_8);
            return StringUtils.isNotBlank(content) ? content : null;
        } catch (IOException e) {
            Log.w(TAG, "Failed to read existing transcript file", e);
            return null;
        }
    }

    private Request.Builder authorizedRequestBuilder(String url, String token) {
        Request.Builder builder = new Request.Builder().url(url);
        if (StringUtils.isNotBlank(token)) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    private void checkHttpStatus(Response response) throws IOException, AuthException, FatalServerException {
        int code = response.code();
        if (code >= 200 && code < 300) {
            return;
        }
        String detail = extractErrorDetail(response);
        String message = StringUtils.isNotBlank(detail) ? "HTTP " + code + ": " + detail : "HTTP " + code;
        if (code == 401 || code == 403) {
            throw new AuthException(message);
        }
        if (code >= 400 && code < 500 && code != 408 && code != 429) {
            throw new FatalServerException(message);
        }
        throw new IOException(message);
    }

    @Nullable
    private String extractErrorDetail(Response response) {
        try {
            String body = response.body() != null ? response.body().string() : "";
            if (StringUtils.isBlank(body)) {
                return null;
            }
            JSONObject json = new JSONObject(body);
            String detail = json.optString("detail", "");
            if (StringUtils.isNotBlank(detail)) {
                return detail;
            }
            String error = json.optString("error", "");
            return StringUtils.isNotBlank(error) ? error : null;
        } catch (IOException | JSONException ignored) {
            return null;
        }
    }

    @NonNull
    public static String normalizeBaseUrl(@Nullable String rawUrl) {
        if (rawUrl == null) {
            return "";
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static class AuthException extends Exception {
        AuthException(String message) {
            super(message);
        }
    }

    private static class FatalServerException extends Exception {
        FatalServerException(String message) {
            super(message);
        }
    }

    private static class JobNotFoundException extends Exception {
        JobNotFoundException(String message) {
            super(message);
        }
    }

    private static class PollTimeoutException extends Exception {
        PollTimeoutException(String message) {
            super(message);
        }
    }

    private static class WorkerStoppedException extends Exception {
    }

    private static class CreatedJob {
        final String jobId;
        final boolean alreadyUploaded;

        CreatedJob(String jobId, boolean alreadyUploaded) {
            this.jobId = jobId;
            this.alreadyUploaded = alreadyUploaded;
        }
    }
}
