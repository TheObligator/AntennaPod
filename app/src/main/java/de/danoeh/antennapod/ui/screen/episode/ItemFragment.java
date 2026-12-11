package de.danoeh.antennapod.ui.screen.episode;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.Layout;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.ImageViewCompat;
import androidx.fragment.app.Fragment;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.FitCenter;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.skydoves.balloon.ArrowOrientation;
import com.skydoves.balloon.ArrowOrientationRules;
import com.skydoves.balloon.Balloon;
import com.skydoves.balloon.BalloonAnimation;
import de.danoeh.antennapod.BuildConfig;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.actionbutton.CancelDownloadActionButton;
import de.danoeh.antennapod.actionbutton.DeleteActionButton;
import de.danoeh.antennapod.actionbutton.DownloadActionButton;
import de.danoeh.antennapod.actionbutton.ItemActionButton;
import de.danoeh.antennapod.actionbutton.MarkAsPlayedActionButton;
import de.danoeh.antennapod.actionbutton.PauseActionButton;
import de.danoeh.antennapod.actionbutton.PlayActionButton;
import de.danoeh.antennapod.actionbutton.PlayLocalActionButton;
import de.danoeh.antennapod.actionbutton.StreamActionButton;
import de.danoeh.antennapod.actionbutton.VisitWebsiteActionButton;
import de.danoeh.antennapod.activity.MainActivity;
import de.danoeh.antennapod.databinding.FeeditemFragmentBinding;
import de.danoeh.antennapod.ui.common.ClipboardUtils;
import de.danoeh.antennapod.event.EpisodeDownloadEvent;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.event.FeedListUpdateEvent;
import de.danoeh.antennapod.event.MessageEvent;
import de.danoeh.antennapod.event.PlayerStatusEvent;
import de.danoeh.antennapod.event.SkipSegmentsUpdatedEvent;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SkipAnalysisStatus;
import de.danoeh.antennapod.model.feed.SkipSegment;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
import de.danoeh.antennapod.net.download.service.episode.SkipAnalysisWorker;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.playback.service.PlaybackController;
import de.danoeh.antennapod.playback.service.PlaybackService;
import de.danoeh.antennapod.playback.service.PlaybackStatus;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.preferences.UsageStatistics;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.appstartintent.OnlineFeedviewActivityStarter;
import de.danoeh.antennapod.ui.cleaner.ShownotesCleaner;
import de.danoeh.antennapod.ui.common.Converter;
import de.danoeh.antennapod.ui.common.DateFormatter;
import de.danoeh.antennapod.ui.common.ImagePlaceholder;
import de.danoeh.antennapod.ui.common.ThemeUtils;
import de.danoeh.antennapod.ui.episodes.ImageResourceUtils;
import de.danoeh.antennapod.ui.screen.feed.FeedItemlistFragment;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.apache.commons.lang3.StringUtils;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Displays information about a FeedItem and actions.
 */
public class ItemFragment extends Fragment {

    private static final String TAG = "ItemFragment";
    private static final String ARG_FEEDITEM = "feeditem";

    /**
     * Creates a new instance of an ItemFragment
     *
     * @param feeditem The ID of the FeedItem to show
     * @return The ItemFragment instance
     */
    public static ItemFragment newInstance(long feeditem) {
        ItemFragment fragment = new ItemFragment();
        Bundle args = new Bundle();
        args.putLong(ARG_FEEDITEM, feeditem);
        fragment.setArguments(args);
        return fragment;
    }

    private boolean itemsLoaded = false;
    private long itemId;
    private FeedItem item;
    private String webviewData;
    private List<SkipSegment> skipSegments = Collections.emptyList();
    private SkipAnalysisStatus skipStatus = SkipAnalysisStatus.none();
    private ColorStateList defaultSkipStatusColor;

    private ItemActionButton actionButton1;
    private ItemActionButton actionButton2;
    private Disposable disposable;
    private FeeditemFragmentBinding viewBinding;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        itemId = getArguments().getLong(ARG_FEEDITEM);
    }

    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        super.onCreateView(inflater, container, savedInstanceState);
        viewBinding = FeeditemFragmentBinding.inflate(inflater, container, false);
        defaultSkipStatusColor = viewBinding.txtvSkipStatus.getTextColors();
        viewBinding.header.setVisibility(View.INVISIBLE);
        viewBinding.txtvPodcast.setOnClickListener(v -> openPodcast());
        viewBinding.txtvTitle.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_FULL);
        viewBinding.txtvTitle.setEllipsize(TextUtils.TruncateAt.END);
        viewBinding.webvDescription.setTimecodeSelectedListener(time -> {
            if (!PlaybackService.isRunning) {
                EventBus.getDefault().post(
                        new MessageEvent(getString(R.string.play_this_to_seek_position_message)));
                return;
            }
            if (BuildConfig.USE_MEDIA3_PLAYBACK_SERVICE) {
                PlaybackController.bindToMedia3Service(getActivity(), controller -> {
                    if (item.getMedia() != null && controller.getCurrentMediaItem() != null
                            && ("" + item.getMedia().getId()).equals(controller.getCurrentMediaItem().mediaId)) {
                        controller.seekTo(time);
                    } else {
                        EventBus.getDefault().post(
                                new MessageEvent(getString(R.string.play_this_to_seek_position_message)));
                    }
                });
                return;
            }
            PlaybackController.bindToService(getActivity(), playbackService -> {
                if (item.getMedia() != null && playbackService.getPlayable() != null
                        && Objects.equals(item.getMedia().getIdentifier(),
                        playbackService.getPlayable().getIdentifier())) {
                    playbackService.seekTo(time);
                } else {
                    EventBus.getDefault().post(
                            new MessageEvent(getString(R.string.play_this_to_seek_position_message)));
                }
            });
        });
        registerForContextMenu(viewBinding.webvDescription);
        viewBinding.imgvCover.setOnClickListener(v -> openPodcast());
        viewBinding.butAction1.setOnClickListener(v -> {
            if (actionButton1 instanceof StreamActionButton && !UserPreferences.isStreamOverDownload()
                    && UsageStatistics.hasSignificantBiasTo(UsageStatistics.ACTION_STREAM)) {
                showOnDemandConfigBalloon(true);
                return;
            } else if (actionButton1 == null) {
                return; // Not loaded yet
            }
            actionButton1.onClick(getContext());
        });
        viewBinding.butAction2.setOnClickListener(v -> {
            if (actionButton2 instanceof DownloadActionButton && UserPreferences.isStreamOverDownload()
                    && UsageStatistics.hasSignificantBiasTo(UsageStatistics.ACTION_DOWNLOAD)) {
                showOnDemandConfigBalloon(false);
                return;
            } else if (actionButton2 == null) {
                return; // Not loaded yet
            }
            actionButton2.onClick(getContext());
        });
        viewBinding.txtvPodcast.setOnLongClickListener(v -> {
            ClipboardUtils.copyText(viewBinding.txtvPodcast);
            return true;
        });
        viewBinding.txtvTitle.setOnLongClickListener(v -> {
            ClipboardUtils.copyText(viewBinding.txtvTitle);
            return true;
        });
        viewBinding.parseAdsNowLabel.setOnClickListener(v -> {
            if (item != null && item.getMedia() != null
                    && SkipAnalysisWorker.enqueuePriority(requireContext(), item.getMedia().getId())) {
                EventBus.getDefault().post(new MessageEvent(getString(R.string.ai_skip_parse_now_queued)));
            }
        });
        return viewBinding.getRoot();
    }

    private void showOnDemandConfigBalloon(boolean offerStreaming) {
        final boolean isLocaleRtl = TextUtils.getLayoutDirectionFromLocale(Locale.getDefault())
                == View.LAYOUT_DIRECTION_RTL;
        final Balloon balloon = new Balloon.Builder(getContext())
                .setArrowOrientation(ArrowOrientation.TOP)
                .setArrowOrientationRules(ArrowOrientationRules.ALIGN_FIXED)
                .setArrowPosition(0.25f + ((isLocaleRtl ^ offerStreaming) ? 0f : 0.5f))
                .setWidthRatio(1.0f)
                .setMarginLeft(8)
                .setMarginRight(8)
                .setBackgroundColor(ThemeUtils.getColorFromAttr(getContext(), R.attr.colorSecondary))
                .setBalloonAnimation(BalloonAnimation.OVERSHOOT)
                .setLayout(R.layout.popup_bubble_view)
                .setDismissWhenTouchOutside(true)
                .setLifecycleOwner(this)
                .build();
        final Button positiveButton = balloon.getContentView().findViewById(R.id.balloon_button_positive);
        final Button negativeButton = balloon.getContentView().findViewById(R.id.balloon_button_negative);
        final TextView message = balloon.getContentView().findViewById(R.id.balloon_message);
        message.setText(offerStreaming
                ? R.string.on_demand_config_stream_text : R.string.on_demand_config_download_text);
        positiveButton.setOnClickListener(v1 -> {
            UserPreferences.setStreamOverDownload(offerStreaming);
            // Update all visible lists to reflect new streaming action button
            EventBus.getDefault().post(new FeedItemEvent(Collections.emptyList(), true));
            EventBus.getDefault().post(new MessageEvent(getString(R.string.on_demand_config_setting_changed)));
            balloon.dismiss();
        });
        negativeButton.setOnClickListener(v1 -> {
            UsageStatistics.doNotAskAgain(UsageStatistics.ACTION_STREAM); // Type does not matter. Both are silenced.
            balloon.dismiss();
        });
        balloon.showAlignBottom(viewBinding.butAction1, 0, (int) (-12 * getResources().getDisplayMetrics().density));
    }

    @Override
    public void onStart() {
        super.onStart();
        EventBus.getDefault().register(this);
        load();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (itemsLoaded) {
            viewBinding.progbarLoading.setVisibility(View.GONE);
            updateAppearance();
        }
    }

    @Override
    public void onStop() {
        super.onStop();
        EventBus.getDefault().unregister(this);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (disposable != null) {
            disposable.dispose();
        }
        viewBinding.contentRoot.removeView(viewBinding.webvDescription);
        viewBinding.webvDescription.destroy();
        viewBinding = null;
    }

    private void onFragmentLoaded() {
        if (webviewData != null && !itemsLoaded) {
            viewBinding.webvDescription.loadDataWithBaseURL(
                    "https://127.0.0.1", webviewData, "text/html", "utf-8", "about:blank");
        }
        updateAppearance();
    }

    private void updateAppearance() {
        if (item == null) {
            Log.d(TAG, "updateAppearance item is null");
            return;
        }
        viewBinding.txtvPodcast.setText(item.getFeed().getTitle());
        viewBinding.txtvTitle.setText(item.getTitle());
        if (item.getPubDate() != null) {
            String pubDateStr = DateFormatter.formatAbbrev(getActivity(), item.getPubDate());
            viewBinding.txtvPublished.setText(pubDateStr);
            viewBinding.txtvPublished.setContentDescription(DateFormatter.formatForAccessibility(item.getPubDate()));
        }
        if (item.getFeed().getState() == Feed.STATE_NOT_SUBSCRIBED) {
            viewBinding.nonSubscribedWarningLabel.setVisibility(View.VISIBLE);
            viewBinding.nonSubscribedWarningLabel.setOnClickListener(v -> openPodcast());
        }
        float radius = 8 * getResources().getDisplayMetrics().density;
        RequestOptions options = new RequestOptions()
                .error(ImagePlaceholder.getDrawable(getContext(), radius))
                .transform(new FitCenter(),
                        new RoundedCorners((int) radius))
                .dontAnimate();
        Glide.with(this)
                .load(item.getImageLocation())
                .error(Glide.with(this)
                        .load(ImageResourceUtils.getFallbackImageLocation(item))
                        .apply(options))
                .apply(options)
                .into(viewBinding.imgvCover);
        updateButtons();
    }

    private void updateButtons() {
        viewBinding.circularProgressBar.setVisibility(View.GONE);
        if (item.hasMedia()) {
            if (DownloadServiceInterface.get().isDownloadingEpisode(item.getMedia().getDownloadUrl())) {
                viewBinding.circularProgressBar.setVisibility(View.VISIBLE);
                viewBinding.circularProgressBar.setPercentage(0.01f * Math.max(1,
                        DownloadServiceInterface.get().getProgress(item.getMedia().getDownloadUrl())), item);
                viewBinding.circularProgressBar.setIndeterminate(
                        DownloadServiceInterface.get().isEpisodeQueued(item.getMedia().getDownloadUrl()));
            }
        }
        FeedMedia media = item.getMedia();
        if (media == null) {
            actionButton1 = new MarkAsPlayedActionButton(item);
            actionButton2 = new VisitWebsiteActionButton(item);
            viewBinding.noMediaLabel.setVisibility(View.VISIBLE);
            viewBinding.txtvDuration.setVisibility(View.GONE);
            viewBinding.separatorIcons.setVisibility(View.GONE);
        } else {
            viewBinding.noMediaLabel.setVisibility(View.GONE);
            boolean hasDuration = media.getDuration() > 0;
            viewBinding.txtvDuration.setVisibility(hasDuration ? View.VISIBLE : View.GONE);
            viewBinding.separatorIcons.setVisibility(hasDuration ? View.VISIBLE : View.GONE);
            if (hasDuration) {
                viewBinding.txtvDuration.setText(Converter.getDurationStringLong(media.getDuration()));
                viewBinding.txtvDuration.setContentDescription(
                        Converter.getDurationStringLocalized(getContext(), media.getDuration()));
            }
            if (PlaybackStatus.isCurrentlyPlaying(media)) {
                actionButton1 = new PauseActionButton(item);
            } else if (item.getFeed().isLocalFeed()) {
                actionButton1 = new PlayLocalActionButton(item);
            } else if (media.isDownloaded()) {
                actionButton1 = new PlayActionButton(item);
            } else {
                actionButton1 = new StreamActionButton(item);
            }
            if (DownloadServiceInterface.get().isDownloadingEpisode(media.getDownloadUrl())) {
                actionButton2 = new CancelDownloadActionButton(item);
            } else if (item.getFeed().isLocalFeed() || media.isDownloaded()) {
                actionButton2 = new DeleteActionButton(item);
            } else {
                actionButton2 = new DownloadActionButton(item);
            }
        }

        viewBinding.butAction1Text.setText(actionButton1.getLabel());
        viewBinding.butAction1Text.setTransformationMethod(null);
        viewBinding.butAction1Icon.setImageResource(actionButton1.getDrawable());
        viewBinding.butAction1.setVisibility(actionButton1.getVisibility());

        viewBinding.butAction2Text.setText(actionButton2.getLabel());
        viewBinding.butAction2Text.setTransformationMethod(null);
        viewBinding.butAction2Icon.setImageResource(actionButton2.getDrawable());
        viewBinding.butAction2.setVisibility(actionButton2.getVisibility());

        updateSkipStatus(media);
    }

    private void updateSkipStatus(@Nullable FeedMedia media) {
        if (media == null) {
            viewBinding.skipTimelineContainer.setVisibility(View.GONE);
            viewBinding.parseAdsNowLabel.setVisibility(View.GONE);
            return;
        }
        boolean canParse = media.isDownloaded()
                && media.getSkipSegmentsFileUrl() != null
                && StringUtils.isNotBlank(UserPreferences.getAiSkipServerUrl());

        if (skipStatus.isInProgress()) {
            viewBinding.skipTimelineContainer.setVisibility(View.VISIBLE);
            viewBinding.parseAdsNowLabel.setVisibility(View.GONE);
            viewBinding.progressSkipStatus.setVisibility(View.VISIBLE);
            viewBinding.ivSkipStatus.setVisibility(View.GONE);
            viewBinding.txtvSkipStatus.setTextColor(defaultSkipStatusColor);
            if (skipStatus.getState() == SkipAnalysisStatus.State.UPLOADING) {
                viewBinding.txtvSkipStatus.setText(R.string.ai_skip_status_uploading_detail);
                viewBinding.txtvSkipErrorDetail.setVisibility(View.GONE);
            } else if (skipStatus.getState() == SkipAnalysisStatus.State.ANALYZING) {
                viewBinding.txtvSkipStatus.setText(R.string.ai_skip_status_analyzing_detail);
                viewBinding.txtvSkipErrorDetail.setVisibility(View.GONE);
            } else if (StringUtils.isNotBlank(skipStatus.getMessage())) {
                viewBinding.txtvSkipStatus.setText(
                        getString(R.string.ai_skip_status_retrying_detail, skipStatus.getMessage()));
                viewBinding.txtvSkipErrorDetail.setVisibility(View.GONE);
            } else {
                viewBinding.txtvSkipStatus.setText(R.string.ai_skip_status_queued_detail);
                viewBinding.txtvSkipErrorDetail.setVisibility(View.GONE);
            }
            if (!skipSegments.isEmpty() && media.getDuration() > 0) {
                viewBinding.skipTimeline.setVisibility(View.VISIBLE);
                viewBinding.skipTimeline.setTimeline(getAdjustedSkipSegments(media.getDuration()),
                        media.getPosition(), media.getDuration());
            } else {
                viewBinding.skipTimeline.setVisibility(View.GONE);
            }
        } else if (skipStatus.isFailed()) {
            viewBinding.skipTimelineContainer.setVisibility(View.VISIBLE);
            viewBinding.progressSkipStatus.setVisibility(View.GONE);
            viewBinding.ivSkipStatus.setVisibility(View.VISIBLE);
            viewBinding.ivSkipStatus.setImageResource(R.drawable.ic_error);
            int errorColor = ThemeUtils.getColorFromAttr(requireContext(), R.attr.icon_red);
            ImageViewCompat.setImageTintList(viewBinding.ivSkipStatus, ColorStateList.valueOf(errorColor));
            viewBinding.txtvSkipStatus.setTextColor(errorColor);
            viewBinding.txtvSkipStatus.setText(skipStatus.isTimedOut()
                    ? R.string.ai_skip_status_timed_out_title
                    : R.string.ai_skip_status_failed_title);
            if (StringUtils.isNotBlank(skipStatus.getMessage())) {
                viewBinding.txtvSkipErrorDetail.setVisibility(View.VISIBLE);
                viewBinding.txtvSkipErrorDetail.setText(skipStatus.getMessage());
            } else {
                viewBinding.txtvSkipErrorDetail.setVisibility(View.GONE);
            }
            if (!skipSegments.isEmpty() && media.getDuration() > 0) {
                viewBinding.skipTimeline.setVisibility(View.VISIBLE);
                viewBinding.skipTimeline.setTimeline(getAdjustedSkipSegments(media.getDuration()),
                        media.getPosition(), media.getDuration());
            } else {
                viewBinding.skipTimeline.setVisibility(View.GONE);
            }
            viewBinding.parseAdsNowLabel.setText(R.string.ai_skip_retry_parse_label);
            viewBinding.parseAdsNowLabel.setVisibility(canParse ? View.VISIBLE : View.GONE);
        } else if (skipStatus.isParsed()) {
            viewBinding.skipTimelineContainer.setVisibility(View.VISIBLE);
            viewBinding.progressSkipStatus.setVisibility(View.GONE);
            viewBinding.ivSkipStatus.setVisibility(View.VISIBLE);
            viewBinding.txtvSkipErrorDetail.setVisibility(View.GONE);
            int count = skipSegments.size();
            String countText = getResources().getQuantityString(
                    R.plurals.ai_skip_ads_skipped_count, count, count);
            if (skipStatus.isOutdated()) {
                viewBinding.ivSkipStatus.setImageResource(R.drawable.ic_refresh);
                int outdatedColor = ThemeUtils.getColorFromAttr(requireContext(), R.attr.icon_yellow);
                ImageViewCompat.setImageTintList(viewBinding.ivSkipStatus, ColorStateList.valueOf(outdatedColor));
                viewBinding.txtvSkipStatus.setTextColor(outdatedColor);
                viewBinding.txtvSkipStatus.setText(
                        getString(R.string.ai_skip_ads_skipped_count_outdated, countText));
                viewBinding.parseAdsNowLabel.setText(R.string.ai_skip_reparse_now_label);
                viewBinding.parseAdsNowLabel.setVisibility(canParse ? View.VISIBLE : View.GONE);
            } else {
                viewBinding.ivSkipStatus.setImageResource(R.drawable.ic_check);
                ImageViewCompat.setImageTintList(viewBinding.ivSkipStatus,
                        ColorStateList.valueOf(ThemeUtils.getColorFromAttr(requireContext(), R.attr.icon_green)));
                viewBinding.txtvSkipStatus.setTextColor(defaultSkipStatusColor);
                viewBinding.txtvSkipStatus.setText(countText);
                viewBinding.parseAdsNowLabel.setVisibility(View.GONE);
            }
            if (media.getDuration() > 0) {
                viewBinding.skipTimeline.setVisibility(View.VISIBLE);
                viewBinding.skipTimeline.setTimeline(getAdjustedSkipSegments(media.getDuration()),
                        media.getPosition(), media.getDuration());
            } else {
                viewBinding.skipTimeline.setVisibility(View.GONE);
            }
        } else if (canParse) {
            viewBinding.skipTimelineContainer.setVisibility(View.GONE);
            viewBinding.parseAdsNowLabel.setText(R.string.ai_skip_parse_now_label);
            viewBinding.parseAdsNowLabel.setVisibility(View.VISIBLE);
        } else {
            viewBinding.skipTimelineContainer.setVisibility(View.GONE);
            viewBinding.parseAdsNowLabel.setVisibility(View.GONE);
        }
    }

    @NonNull
    private List<SkipSegment> getAdjustedSkipSegments(long durationMs) {
        return SkipSegment.adjustList(skipSegments,
                UserPreferences.getAiSkipStartAdjustmentMs(),
                UserPreferences.getAiSkipEndAdjustmentMs(),
                durationMs);
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        return viewBinding.webvDescription.onContextItemSelected(item);
    }

    private void openPodcast() {
        if (item == null) {
            return;
        }
        if (item.getFeed().getState() == Feed.STATE_NOT_SUBSCRIBED) {
            startActivity(new OnlineFeedviewActivityStarter(getContext(), item.getFeed().getDownloadUrl())
                    .getIntent());
        } else {
            Fragment fragment = FeedItemlistFragment.newInstance(item.getFeedId());
            ((MainActivity) getActivity()).loadChildFragment(fragment);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onEventMainThread(FeedItemEvent event) {
        Log.d(TAG, "onEventMainThread() called with: " + "event = [" + event + "]");
        if (event.unreadStatusChanged && event.items.isEmpty()) {
            load();
            return;
        }
        for (FeedItem item : event.items) {
            if (this.item != null && this.item.getId() == item.getId()) {
                load();
                return;
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onEventMainThread(FeedListUpdateEvent event) {
        if (item != null && item.getFeed() != null && event.contains(item.getFeed())) {
            load();
        }
    }

    @Subscribe(sticky = true, threadMode = ThreadMode.MAIN)
    public void onEventMainThread(EpisodeDownloadEvent event) {
        if (item == null || item.getMedia() == null) {
            return;
        }
        if (!event.getUrls().contains(item.getMedia().getDownloadUrl())) {
            return;
        }
        if (itemsLoaded && getActivity() != null) {
            updateButtons();
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPlayerStatusChanged(PlayerStatusEvent event) {
        updateButtons();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onSkipSegmentsUpdated(SkipSegmentsUpdatedEvent event) {
        if (item != null && item.getMedia() != null && event.affectsMedia(item.getMedia().getId())) {
            load();
        }
    }

    private void load() {
        if (disposable != null) {
            disposable.dispose();
        }
        if (!itemsLoaded) {
            viewBinding.progbarLoading.setVisibility(View.VISIBLE);
        }
        disposable = Maybe.fromCallable(this::loadInBackground)
            .subscribeOn(Schedulers.computation())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(result -> {
                viewBinding.progbarLoading.setVisibility(View.GONE);
                viewBinding.header.setVisibility(View.VISIBLE);
                item = result;
                onFragmentLoaded();
                itemsLoaded = true;
            }, error -> Log.e(TAG, Log.getStackTraceString(error)),
                    () -> requireActivity().getSupportFragmentManager().popBackStack());
    }

    @Nullable
    private FeedItem loadInBackground() {
        FeedItem feedItem = DBReader.getFeedItem(itemId);
        Context context = getContext();
        if (feedItem != null && context != null) {
            FeedMedia media = feedItem.getMedia();
            skipStatus = SkipSegmentStorage.getStatus(media);
            skipSegments = SkipSegmentStorage.isAnalyzed(media)
                    ? SkipSegmentStorage.load(media)
                    : Collections.emptyList();
            DBReader.loadDescriptionOfFeedItem(feedItem);
            int duration = media != null ? media.getDuration() : Integer.MAX_VALUE;
            ShownotesCleaner t = new ShownotesCleaner(context, feedItem.getDescription(), duration);
            webviewData = t.processShownotes();
        }
        return feedItem;
    }

}
