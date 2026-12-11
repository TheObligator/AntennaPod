package de.danoeh.antennapod.ui.screen.preferences;

import android.app.Activity;
import android.content.res.Resources;
import android.os.Build;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.collection.ArrayMap;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.event.MessageEvent;
import de.danoeh.antennapod.event.SkipSegmentsUpdatedEvent;
import de.danoeh.antennapod.event.settings.SkipSilencePresetChangedEvent;
import de.danoeh.antennapod.model.feed.SkipSegmentStorage;
import de.danoeh.antennapod.net.download.service.episode.SkipAnalysisWorker;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.preferences.screen.AnimatedPreferenceFragment;
import de.danoeh.antennapod.ui.preferences.screen.SkipAdjustmentDialog;
import de.danoeh.antennapod.ui.preferences.screen.SkipServerDialog;
import de.danoeh.antennapod.ui.screen.feed.preferences.SkipPreferenceDialog;
import de.danoeh.antennapod.ui.screen.playback.VariableSpeedDialog;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.apache.commons.lang3.StringUtils;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.Map;

public class PlaybackPreferencesFragment extends AnimatedPreferenceFragment {
    private static final String PREF_PLAYBACK_SPEED_LAUNCHER = "prefPlaybackSpeedLauncher";
    private static final String PREF_PLAYBACK_REWIND_DELTA_LAUNCHER = "prefPlaybackRewindDeltaLauncher";
    private static final String PREF_PLAYBACK_FAST_FORWARD_DELTA_LAUNCHER = "prefPlaybackFastForwardDeltaLauncher";
    private static final String PREF_AI_SKIP_SERVER_LAUNCHER = "prefAiSkipServerLauncher";
    private static final String PREF_AI_SKIP_ADJUSTMENT_LAUNCHER = "prefAiSkipAdjustmentLauncher";
    private static final String PREF_AI_SKIP_REPARSE_OLD = "prefAiSkipReparseOld";
    private Disposable outdatedCountDisposable;
    private Disposable reparseOldDisposable;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.preferences_playback);

        setupPlaybackScreen();
        buildSmartMarkAsPlayedPreference();
    }

    @Override
    public void onStart() {
        super.onStart();
        ((PreferenceActivity) getActivity()).getSupportActionBar().setTitle(R.string.playback_pref);
        EventBus.getDefault().register(this);
        SkipAnalysisWorker.refreshServerParserVersion(requireContext());
        updateAiSkipReparseOldSummary();
    }

    @Override
    public void onStop() {
        super.onStop();
        EventBus.getDefault().unregister(this);
        if (outdatedCountDisposable != null) {
            outdatedCountDisposable.dispose();
            outdatedCountDisposable = null;
        }
        if (reparseOldDisposable != null) {
            reparseOldDisposable.dispose();
            reparseOldDisposable = null;
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onSkipSegmentsUpdated(SkipSegmentsUpdatedEvent event) {
        updateAiSkipReparseOldSummary();
    }

    private void setupPlaybackScreen() {
        final Activity activity = getActivity();

        findPreference(PREF_PLAYBACK_SPEED_LAUNCHER).setOnPreferenceClickListener(preference -> {
            VariableSpeedDialog.newInstance(false).show(getChildFragmentManager(), null);
            return true;
        });
        Preference skipSilencePref = findPreference(UserPreferences.PREF_PLAYBACK_SKIP_SILENCE);
        if (skipSilencePref != null) {
            skipSilencePref.setOnPreferenceChangeListener((preference, newValue) -> {
                UserPreferences.setSkipSilence(Boolean.TRUE.equals(newValue));
                EventBus.getDefault().post(SkipSilencePresetChangedEvent.forGlobal());
                return true;
            });
        }
        findPreference(PREF_PLAYBACK_REWIND_DELTA_LAUNCHER).setOnPreferenceClickListener(preference -> {
            SkipPreferenceDialog.showSkipPreference(activity, SkipPreferenceDialog.SkipDirection.SKIP_REWIND, null);
            return true;
        });
        findPreference(PREF_PLAYBACK_FAST_FORWARD_DELTA_LAUNCHER).setOnPreferenceClickListener(preference -> {
            SkipPreferenceDialog.showSkipPreference(activity, SkipPreferenceDialog.SkipDirection.SKIP_FORWARD, null);
            return true;
        });
        if (Build.VERSION.SDK_INT >= 31) {
            findPreference(UserPreferences.PREF_UNPAUSE_ON_HEADSET_RECONNECT).setVisible(false);
            findPreference(UserPreferences.PREF_UNPAUSE_ON_BLUETOOTH_RECONNECT).setVisible(false);
        }

        buildEnqueueLocationPreference();
        setupAiSkipPreferences();
    }

    private void setupAiSkipPreferences() {
        Preference enabledPref = findPreference(UserPreferences.PREF_AI_SKIP_ENABLED);
        if (enabledPref != null) {
            enabledPref.setOnPreferenceChangeListener((preference, newValue) -> {
                if (Boolean.TRUE.equals(newValue)) {
                    UserPreferences.setAiSkipEnabled(true);
                    SkipAnalysisWorker.enqueueNextUnparsedIfEnabled(requireContext());
                }
                return true;
            });
        }
        Preference serverPref = findPreference(PREF_AI_SKIP_SERVER_LAUNCHER);
        if (serverPref != null) {
            updateAiSkipServerSummary(serverPref);
            serverPref.setOnPreferenceClickListener(preference -> {
                new SkipServerDialog(requireContext(), () -> {
                    updateAiSkipServerSummary(serverPref);
                    SkipAnalysisWorker.refreshServerParserVersion(requireContext());
                    SkipAnalysisWorker.enqueueNextUnparsedIfEnabled(requireContext());
                    updateAiSkipReparseOldSummary();
                }).show();
                return true;
            });
        }
        Preference adjustmentPref = findPreference(PREF_AI_SKIP_ADJUSTMENT_LAUNCHER);
        if (adjustmentPref != null) {
            updateAiSkipAdjustmentSummary(adjustmentPref);
            adjustmentPref.setOnPreferenceClickListener(preference -> {
                new SkipAdjustmentDialog(requireContext(),
                        () -> updateAiSkipAdjustmentSummary(adjustmentPref)).show();
                return true;
            });
        }
        Preference reparseOldPref = findPreference(PREF_AI_SKIP_REPARSE_OLD);
        if (reparseOldPref != null) {
            reparseOldPref.setOnPreferenceClickListener(preference -> {
                confirmAndReparseOldEpisodes();
                return true;
            });
        }
    }

    private void updateAiSkipReparseOldSummary() {
        Preference reparseOldPref = findPreference(PREF_AI_SKIP_REPARSE_OLD);
        if (reparseOldPref == null || !isAdded()) {
            return;
        }
        if (StringUtils.isBlank(UserPreferences.getAiSkipServerUrl())) {
            reparseOldPref.setEnabled(false);
            reparseOldPref.setSummary(R.string.pref_ai_skip_server_sum_not_configured);
            return;
        }
        reparseOldPref.setEnabled(true);
        if (outdatedCountDisposable != null) {
            outdatedCountDisposable.dispose();
        }
        outdatedCountDisposable = Single.fromCallable(SkipAnalysisWorker::countOutdatedDownloadedMedia)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(count -> {
                    if (!isAdded()) {
                        return;
                    }
                    int latestVersion = SkipSegmentStorage.getLatestParserVersion();
                    if (count > 0) {
                        reparseOldPref.setSummary(getResources().getQuantityString(
                                R.plurals.ai_skip_reparse_old_summary, count, count, latestVersion));
                    } else {
                        reparseOldPref.setSummary(
                                getString(R.string.ai_skip_reparse_old_up_to_date, latestVersion));
                    }
                }, error -> { });
    }

    private void confirmAndReparseOldEpisodes() {
        if (StringUtils.isBlank(UserPreferences.getAiSkipServerUrl())) {
            return;
        }
        if (reparseOldDisposable != null) {
            reparseOldDisposable.dispose();
        }
        reparseOldDisposable = Single.fromCallable(SkipAnalysisWorker::countOutdatedDownloadedMedia)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(count -> {
                    if (!isAdded()) {
                        return;
                    }
                    if (count <= 0) {
                        EventBus.getDefault().post(
                                new MessageEvent(getString(R.string.ai_skip_reparse_old_none)));
                        updateAiSkipReparseOldSummary();
                        return;
                    }
                    new MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.pref_ai_skip_reparse_old_title)
                            .setMessage(getResources().getQuantityString(
                                    R.plurals.ai_skip_reparse_old_confirm, count, count))
                            .setNegativeButton(R.string.cancel_label, null)
                            .setPositiveButton(R.string.ai_skip_reparse_old_action, (d, which) -> enqueueOldReparse())
                            .show();
                }, error -> { });
    }

    private void enqueueOldReparse() {
        if (reparseOldDisposable != null) {
            reparseOldDisposable.dispose();
        }
        reparseOldDisposable = Single.fromCallable(
                () -> SkipAnalysisWorker.enqueueReparseAllOutdated(requireContext().getApplicationContext()))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(queued -> {
                    if (!isAdded()) {
                        return;
                    }
                    if (queued > 0) {
                        EventBus.getDefault().post(new MessageEvent(getResources().getQuantityString(
                                R.plurals.ai_skip_reparse_old_queued, queued, queued)));
                    } else {
                        EventBus.getDefault().post(
                                new MessageEvent(getString(R.string.ai_skip_reparse_old_none)));
                    }
                    updateAiSkipReparseOldSummary();
                }, error -> { });
    }

    private void updateAiSkipServerSummary(Preference serverPref) {
        String url = UserPreferences.getAiSkipServerUrl();
        serverPref.setSummary(url.isEmpty() ? getString(R.string.pref_ai_skip_server_sum_not_configured) : url);
    }

    private void updateAiSkipAdjustmentSummary(Preference adjustmentPref) {
        int startMs = UserPreferences.getAiSkipStartAdjustmentMs();
        int endMs = UserPreferences.getAiSkipEndAdjustmentMs();
        int chainGapMs = UserPreferences.getAiSkipChainGapMs();
        adjustmentPref.setSummary(getString(R.string.pref_ai_skip_adjustment_summary,
                formatSignedMs(startMs), formatSignedMs(endMs), chainGapMs));
    }

    private static String formatSignedMs(int value) {
        return value > 0 ? "+" + value : String.valueOf(value);
    }

    private void buildEnqueueLocationPreference() {
        final Resources res = requireActivity().getResources();
        final Map<String, String> options = new ArrayMap<>();
        {
            String[] keys = res.getStringArray(R.array.enqueue_location_values);
            String[] values = res.getStringArray(R.array.enqueue_location_options);
            for (int i = 0; i < keys.length; i++) {
                options.put(keys[i], values[i]);
            }
        }

        ListPreference pref = requirePreference(UserPreferences.PREF_ENQUEUE_LOCATION);
        pref.setSummary(res.getString(R.string.pref_enqueue_location_sum, options.get(pref.getValue())));

        pref.setOnPreferenceChangeListener((preference, newValue) -> {
            if (!(newValue instanceof String)) {
                return false;
            }
            String newValStr = (String) newValue;
            pref.setSummary(res.getString(R.string.pref_enqueue_location_sum, options.get(newValStr)));
            return true;
        });
    }

    @NonNull
    private <T extends Preference> T requirePreference(@NonNull CharSequence key) {
        // Possibly put it to a common method in abstract base class
        T result = findPreference(key);
        if (result == null) {
            throw new IllegalArgumentException("Preference with key '" + key + "' is not found");

        }
        return result;
    }

    private void buildSmartMarkAsPlayedPreference() {
        final Resources res = getActivity().getResources();

        ListPreference pref = findPreference(UserPreferences.PREF_SMART_MARK_AS_PLAYED_SECS);
        String[] values = res.getStringArray(R.array.smart_mark_as_played_values);
        String[] entries = new String[values.length];
        for (int x = 0; x < values.length; x++) {
            if (x == 0) {
                entries[x] = res.getString(R.string.pref_smart_mark_as_played_disabled);
            } else {
                int v = Integer.parseInt(values[x]);
                if (v < 60) {
                    entries[x] = res.getQuantityString(R.plurals.time_seconds_quantified, v, v);
                } else {
                    v /= 60;
                    entries[x] = res.getQuantityString(R.plurals.time_minutes_quantified, v, v);
                }
            }
        }
        pref.setEntries(entries);
    }
}
