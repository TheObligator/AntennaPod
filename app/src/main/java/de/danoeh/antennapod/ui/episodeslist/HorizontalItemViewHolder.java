package de.danoeh.antennapod.ui.episodeslist;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.cardview.widget.CardView;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.RecyclerView;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.ui.CoverLoader;
import de.danoeh.antennapod.actionbutton.ItemActionButton;
import de.danoeh.antennapod.ui.common.DateFormatter;
import de.danoeh.antennapod.playback.service.PlaybackStatus;
import de.danoeh.antennapod.event.playback.PlaybackPositionEvent;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SkipAnalysisStatus;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.ui.common.CircularProgressBar;
import de.danoeh.antennapod.ui.common.SquareImageView;
import de.danoeh.antennapod.ui.common.ThemeUtils;
import de.danoeh.antennapod.ui.episodes.ImageResourceUtils;

public class HorizontalItemViewHolder extends RecyclerView.ViewHolder {
    public final CardView card;
    public final ImageView secondaryActionIcon;
    private final SquareImageView cover;
    private final TextView title;
    private final TextView date;
    private final ProgressBar progressBar;
    private final CircularProgressBar circularProgressBar;
    private final View progressBarReplacementSpacer;
    private final View skipStatusBadge;
    private final ProgressBar progressSkipParsing;
    private final ImageView ivSkipParsed;
    private final TextView txtvSkipCount;
    private final ColorStateList defaultSkipTextColor;

    private final Activity activity;
    private FeedItem item;

    public HorizontalItemViewHolder(Activity activity, ViewGroup parent) {
        super(LayoutInflater.from(activity).inflate(R.layout.horizontal_itemlist_item, parent, false));
        this.activity = activity;

        card = itemView.findViewById(R.id.card);
        cover = itemView.findViewById(R.id.cover);
        title = itemView.findViewById(R.id.titleLabel);
        date = itemView.findViewById(R.id.dateLabel);
        secondaryActionIcon = itemView.findViewById(R.id.secondaryActionIcon);
        circularProgressBar = itemView.findViewById(R.id.circularProgressBar);
        progressBar = itemView.findViewById(R.id.progressBar);
        progressBarReplacementSpacer = itemView.findViewById(R.id.progressBarReplacementSpacer);
        skipStatusBadge = itemView.findViewById(R.id.skipStatusBadge);
        progressSkipParsing = itemView.findViewById(R.id.progressSkipParsing);
        ivSkipParsed = itemView.findViewById(R.id.ivSkipParsed);
        txtvSkipCount = itemView.findViewById(R.id.txtvSkipCount);
        defaultSkipTextColor = txtvSkipCount.getTextColors();
        itemView.setTag(this);
    }

    public void bind(FeedItem item) {
        this.item = item;

        card.setAlpha(1.0f);
        card.setCardBackgroundColor(ThemeUtils.getColorFromAttr(activity, R.attr.colorSurfaceContainer));
        new CoverLoader()
                .withUri(ImageResourceUtils.getEpisodeListImageLocation(item))
                .withFallbackUri(item.getFeed().getImageUrl())
                .withCoverView(cover)
                .load();
        title.setText(item.getTitle());
        date.setText(DateFormatter.formatAbbrev(activity, item.getPubDate()));
        date.setContentDescription(DateFormatter.formatForAccessibility(item.getPubDate()));
        ItemActionButton actionButton = ItemActionButton.forItem(item);
        actionButton.configure(secondaryActionIcon, secondaryActionIcon, activity);
        secondaryActionIcon.setFocusable(false);

        FeedMedia media = item.getMedia();
        if (media == null) {
            circularProgressBar.setPercentage(0, item);
            setProgressBar(false, 0);
            hideSkipBadge();
        } else {
            if (PlaybackStatus.isCurrentlyPlaying(media)) {
                card.setCardBackgroundColor(ThemeUtils.getColorFromAttr(activity, R.attr.colorSecondaryContainer));
            }

            if (item.getMedia().getDuration() > 0 && item.getMedia().getPosition() > 0) {
                setProgressBar(true, 100.0f * item.getMedia().getPosition() / item.getMedia().getDuration());
            } else {
                setProgressBar(false, 0);
            }

            if (DownloadServiceInterface.get().isDownloadingEpisode(media.getDownloadUrl())) {
                float percent = 0.01f * DownloadServiceInterface.get().getProgress(media.getDownloadUrl());
                circularProgressBar.setPercentage(Math.max(percent, 0.01f), item);
                circularProgressBar.setIndeterminate(
                        DownloadServiceInterface.get().isEpisodeQueued(media.getDownloadUrl()));
            } else if (media.isDownloaded()) {
                circularProgressBar.setPercentage(1, item); // Do not animate 100% -> 0%
                circularProgressBar.setIndeterminate(false);
            } else {
                circularProgressBar.setPercentage(0, item); // Animate X% -> 0%
                circularProgressBar.setIndeterminate(false);
            }
            bindSkipStatus(media);
        }
    }

    private void bindSkipStatus(FeedMedia media) {
        SkipAnalysisStatus skipStatus = SkipSegmentStorage.getStatus(media);
        if (skipStatus.isInProgress()) {
            skipStatusBadge.setVisibility(View.VISIBLE);
            progressSkipParsing.setVisibility(View.VISIBLE);
            ivSkipParsed.setVisibility(View.GONE);
            txtvSkipCount.setVisibility(View.VISIBLE);
            txtvSkipCount.setTextColor(defaultSkipTextColor);
            txtvSkipCount.setText(skipStatus.getState() == SkipAnalysisStatus.State.QUEUED
                    ? R.string.ai_skip_status_queued_short
                    : R.string.ai_skip_status_parsing_short);
        } else if (skipStatus.isFailed()) {
            skipStatusBadge.setVisibility(View.VISIBLE);
            progressSkipParsing.setVisibility(View.GONE);
            ivSkipParsed.setVisibility(View.VISIBLE);
            ivSkipParsed.setImageResource(R.drawable.ic_error);
            int errorColor = ThemeUtils.getColorFromAttr(activity, R.attr.icon_red);
            ImageViewCompat.setImageTintList(ivSkipParsed, ColorStateList.valueOf(errorColor));
            txtvSkipCount.setVisibility(View.VISIBLE);
            txtvSkipCount.setTextColor(errorColor);
            txtvSkipCount.setText(skipStatus.isTimedOut()
                    ? R.string.ai_skip_status_timed_out_short
                    : R.string.ai_skip_status_failed_short);
        } else if (skipStatus.isParsed()) {
            skipStatusBadge.setVisibility(View.VISIBLE);
            progressSkipParsing.setVisibility(View.GONE);
            ivSkipParsed.setVisibility(View.VISIBLE);
            txtvSkipCount.setVisibility(View.VISIBLE);
            int skipCount = skipStatus.getSegmentCount();
            String countText = activity.getResources().getQuantityString(
                    R.plurals.ai_skip_ads_count, skipCount, skipCount);
            if (skipStatus.isOutdated()) {
                ivSkipParsed.setImageResource(R.drawable.ic_refresh);
                int outdatedColor = ThemeUtils.getColorFromAttr(activity, R.attr.icon_yellow);
                ImageViewCompat.setImageTintList(ivSkipParsed, ColorStateList.valueOf(outdatedColor));
                txtvSkipCount.setTextColor(outdatedColor);
                txtvSkipCount.setText(activity.getString(R.string.ai_skip_ads_count_outdated, countText));
            } else {
                ivSkipParsed.setImageResource(R.drawable.ic_check);
                ImageViewCompat.setImageTintList(ivSkipParsed,
                        ColorStateList.valueOf(ThemeUtils.getColorFromAttr(activity, R.attr.icon_green)));
                txtvSkipCount.setTextColor(defaultSkipTextColor);
                txtvSkipCount.setText(countText);
            }
        } else {
            hideSkipBadge();
        }
    }

    private void hideSkipBadge() {
        skipStatusBadge.setVisibility(View.GONE);
        progressSkipParsing.setVisibility(View.GONE);
        ivSkipParsed.setVisibility(View.GONE);
        txtvSkipCount.setVisibility(View.GONE);
    }

    public void bindDummy() {
        card.setAlpha(0.1f);
        new CoverLoader()
                .withResource(android.R.color.transparent)
                .withCoverView(cover)
                .load();
        title.setText("████ █████");
        date.setText("███");
        secondaryActionIcon.setImageDrawable(null);
        circularProgressBar.setPercentage(0, null);
        circularProgressBar.setIndeterminate(false);
        setProgressBar(true, 50);
        hideSkipBadge();
    }

    public boolean isCurrentlyPlayingItem() {
        return item != null && item.getMedia() != null && PlaybackStatus.isCurrentlyPlaying(item.getMedia());
    }

    public void notifyPlaybackPositionUpdated(PlaybackPositionEvent event) {
        setProgressBar(true, 100.0f * event.getPosition() / event.getDuration());
    }

    private void setProgressBar(boolean visible, float progress) {
        progressBar.setVisibility(visible ? ViewGroup.VISIBLE : ViewGroup.GONE);
        progressBarReplacementSpacer.setVisibility(visible ? View.GONE : ViewGroup.VISIBLE);
        progressBar.setProgress(Math.max(5, (int) progress)); // otherwise invisible below the edge radius
    }
}
