package de.danoeh.antennapod.net.download.service.episode;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.event.SkipSegmentsUpdatedEvent;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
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
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class SkipAnalysisWorker extends Worker {
    private static final String TAG = "SkipAnalysisWorker";
    private static final String WORK_DATA_MEDIA_ID = "media_id";
    private static final String WORK_DATA_PRIORITY = "priority";
    private static final String WORK_NAME_PREFIX = "SkipAnalysis-";
    private static final int CHUNK_SIZE_BYTES = 8 * 1024 * 1024;
    private static final long POLL_INTERVAL_MS = 5000L;
    private static final int MAX_POLL_ATTEMPTS = 180;
    private static final int MAX_RETRY_ATTEMPTS = 5;
    private static final MediaType MEDIA_TYPE_JSON = MediaType.get("application/json; charset=utf-8");
    private static final MediaType MEDIA_TYPE_OCTET_STREAM = MediaType.get("application/octet-stream");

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
                .build();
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
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_PREFIX + mediaId, ExistingWorkPolicy.REPLACE, request);
        return true;
    }

    @NonNull
    @Override
    public ForegroundInfo getForegroundInfo() {
        return new ForegroundInfo(
                R.id.notification_skip_analysis,
                new NotificationCompat.Builder(getApplicationContext(), NotificationUtils.CHANNEL_ID_DOWNLOADING)
                        .setContentTitle(getApplicationContext().getString(R.string.ai_skip_analyzing_notification))
                        .setSmallIcon(R.drawable.ic_notification_sync)
                        .setOngoing(true)
                        .build());
    }

    @NonNull
    @Override
    public Result doWork() {
        boolean priority = getInputData().getBoolean(WORK_DATA_PRIORITY, false);
        if (!priority && !UserPreferences.isAiSkipEnabled()) {
            return Result.success();
        }
        String baseUrl = normalizeBaseUrl(UserPreferences.getAiSkipServerUrl());
        if (baseUrl.isEmpty()) {
            return Result.success();
        }
        long mediaId = getInputData().getLong(WORK_DATA_MEDIA_ID, 0L);
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        if (media == null || !media.isDownloaded() || media.getLocalFileUrl() == null) {
            return Result.success();
        }
        File audioFile = new File(media.getLocalFileUrl());
        if (!audioFile.exists()) {
            return Result.success();
        }
        File skipFile = SkipSegmentStorage.getSkipFile(media);
        if (skipFile == null || (!priority && skipFile.exists())) {
            return Result.success();
        }

        String token = UserPreferences.getAiSkipServerToken();
        OkHttpClient client = AntennapodHttpClient.getHttpClient().newBuilder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();

        try {
            String jobId = createJob(client, baseUrl, token, media, audioFile, priority);
            uploadAudioChunks(client, baseUrl, token, jobId, audioFile);
            finalizeJob(client, baseUrl, token, jobId);
            JSONObject jobResult = pollUntilComplete(client, baseUrl, token, jobId);
            if (jobResult == null) {
                return retryOrFail();
            }
            persistResult(media, skipFile, jobResult);
            EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(mediaId));
            if (media.getItem() != null) {
                EventBus.getDefault().post(new FeedItemEvent(Collections.singletonList(media.getItem()), false));
            }
            return Result.success();
        } catch (AuthException e) {
            Log.e(TAG, "Authentication failed for skip server: " + e.getMessage());
            return Result.failure();
        } catch (FatalServerException e) {
            Log.e(TAG, "Skip server job failed: " + e.getMessage());
            return Result.failure();
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Transient error analyzing episode " + mediaId, e);
            return retryOrFail();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.retry();
        }
    }

    private Result retryOrFail() {
        return getRunAttemptCount() < MAX_RETRY_ATTEMPTS ? Result.retry() : Result.failure();
    }

    private String createJob(OkHttpClient client, String baseUrl, String token,
                             FeedMedia media, File audioFile, boolean priority) throws IOException, JSONException,
            AuthException, FatalServerException {
        FeedItem item = media.getItem();
        JSONObject payload = new JSONObject();
        payload.put("feedTitle", media.getFeedTitle() != null ? media.getFeedTitle() : "");
        payload.put("episodeTitle", media.getEpisodeTitle() != null ? media.getEpisodeTitle() : "");
        payload.put("description", item != null && item.getDescription() != null ? item.getDescription() : "");
        payload.put("durationMs", media.getDuration());
        payload.put("filename", audioFile.getName());
        payload.put("priority", priority);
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
            return jobId;
        }
    }

    private void uploadAudioChunks(OkHttpClient client, String baseUrl, String token,
                                   String jobId, File audioFile) throws IOException,
            AuthException, FatalServerException {
        byte[] buffer = new byte[CHUNK_SIZE_BYTES];
        try (FileInputStream inputStream = new FileInputStream(audioFile)) {
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                if (isStopped()) {
                    throw new IOException("Worker stopped during upload");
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

    @Nullable
    private JSONObject pollUntilComplete(OkHttpClient client, String baseUrl, String token, String jobId)
            throws IOException, JSONException, InterruptedException, AuthException, FatalServerException {
        for (int attempt = 0; attempt < MAX_POLL_ATTEMPTS; attempt++) {
            if (isStopped()) {
                return null;
            }
            Request request = authorizedRequestBuilder(baseUrl + "/jobs/" + jobId, token)
                    .get()
                    .build();
            try (Response response = client.newCall(request).execute()) {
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
            }
            Thread.sleep(POLL_INTERVAL_MS);
        }
        return null;
    }

    private void persistResult(FeedMedia media, File skipFile, JSONObject jobResult)
            throws IOException, JSONException {
        JSONArray skipsArray = jobResult.optJSONArray("skips");
        List<SkipSegment> segments = SkipSegmentStorage.parseJson(
                skipsArray != null ? skipsArray.toString() : "[]");
        SkipSegmentStorage.writeFile(skipFile, segments);

        if (UserPreferences.isAiSkipSaveTranscript() && media.getTranscriptFileUrl() != null) {
            File transcriptFile = new File(media.getTranscriptFileUrl());
            String transcriptVtt = jobResult.optString("transcriptVtt", "");
            if (!transcriptFile.exists() && StringUtils.isNotBlank(transcriptVtt)) {
                TranscriptUtils.storeTranscript(media, transcriptVtt);
            }
        }
    }

    @Nullable
    private String readExistingTranscript(FeedMedia media) {
        if (media.getTranscriptFileUrl() == null) {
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
        if (code == 401 || code == 403) {
            throw new AuthException("HTTP " + code);
        }
        if (code >= 400 && code < 500 && code != 408 && code != 429) {
            throw new FatalServerException("HTTP " + code);
        }
        throw new IOException("HTTP " + code);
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
}
