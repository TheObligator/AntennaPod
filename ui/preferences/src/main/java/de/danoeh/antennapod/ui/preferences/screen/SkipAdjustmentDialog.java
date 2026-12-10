package de.danoeh.antennapod.ui.preferences.screen;

import android.app.Dialog;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.preferences.R;
import de.danoeh.antennapod.ui.preferences.databinding.SkipAdjustmentSettingsBinding;

public class SkipAdjustmentDialog {
    private static final int MAX_ADJUSTMENT_MS = 300000;

    private final Context context;
    @Nullable
    private final Runnable onSaved;
    private SkipAdjustmentSettingsBinding viewBinding;

    public SkipAdjustmentDialog(@NonNull Context context, @Nullable Runnable onSaved) {
        this.context = context;
        this.onSaved = onSaved;
    }

    public Dialog show() {
        viewBinding = SkipAdjustmentSettingsBinding.bind(
                View.inflate(context, R.layout.skip_adjustment_settings, null));
        viewBinding.startAdjustmentText.setText(String.valueOf(UserPreferences.getAiSkipStartAdjustmentMs()));
        viewBinding.endAdjustmentText.setText(String.valueOf(UserPreferences.getAiSkipEndAdjustmentMs()));
        viewBinding.chainGapText.setText(String.valueOf(UserPreferences.getAiSkipChainGapMs()));
        viewBinding.chainGapLayout.setHelperText(context.getString(R.string.ai_skip_adjustment_chain_gap_helper));

        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateHelperLabels();
            }
        };
        viewBinding.startAdjustmentText.addTextChangedListener(watcher);
        viewBinding.endAdjustmentText.addTextChangedListener(watcher);
        updateHelperLabels();

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.pref_ai_skip_adjustment_title)
                .setView(viewBinding.getRoot())
                .setNegativeButton(R.string.cancel_label, null)
                .setNeutralButton(R.string.ai_skip_adjustment_reset, null)
                .setPositiveButton(R.string.confirm_label, (d, which) -> saveConfig())
                .show();

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            viewBinding.startAdjustmentText.setText("0");
            viewBinding.endAdjustmentText.setText("0");
            viewBinding.chainGapText.setText(String.valueOf(UserPreferences.DEFAULT_AI_SKIP_CHAIN_GAP_MS));
        });
        return dialog;
    }

    private void updateHelperLabels() {
        int startMs = parseSignedMs(viewBinding.startAdjustmentText.getText().toString());
        int endMs = parseSignedMs(viewBinding.endAdjustmentText.getText().toString());

        if (startMs > 0) {
            viewBinding.startAdjustmentLayout.setHelperText(
                    context.getString(R.string.ai_skip_adjustment_start_earlier, startMs));
        } else if (startMs < 0) {
            viewBinding.startAdjustmentLayout.setHelperText(
                    context.getString(R.string.ai_skip_adjustment_start_later, -startMs));
        } else {
            viewBinding.startAdjustmentLayout.setHelperText(
                    context.getString(R.string.ai_skip_adjustment_start_none));
        }

        if (endMs > 0) {
            viewBinding.endAdjustmentLayout.setHelperText(
                    context.getString(R.string.ai_skip_adjustment_end_later, endMs));
        } else if (endMs < 0) {
            viewBinding.endAdjustmentLayout.setHelperText(
                    context.getString(R.string.ai_skip_adjustment_end_earlier, -endMs));
        } else {
            viewBinding.endAdjustmentLayout.setHelperText(
                    context.getString(R.string.ai_skip_adjustment_end_none));
        }

        int netMs = startMs + endMs;
        if (netMs > 0) {
            viewBinding.netAdjustmentLabel.setText(
                    context.getString(R.string.ai_skip_adjustment_net_longer, netMs));
        } else if (netMs < 0) {
            viewBinding.netAdjustmentLabel.setText(
                    context.getString(R.string.ai_skip_adjustment_net_shorter, netMs));
        } else {
            viewBinding.netAdjustmentLabel.setText(
                    context.getString(R.string.ai_skip_adjustment_net_none));
        }
    }

    private void saveConfig() {
        int startMs = parseSignedMs(viewBinding.startAdjustmentText.getText().toString());
        int endMs = parseSignedMs(viewBinding.endAdjustmentText.getText().toString());
        int chainGapMs = parseNonNegativeMs(
                viewBinding.chainGapText.getText().toString(), UserPreferences.DEFAULT_AI_SKIP_CHAIN_GAP_MS);
        UserPreferences.setAiSkipStartAdjustmentMs(startMs);
        UserPreferences.setAiSkipEndAdjustmentMs(endMs);
        UserPreferences.setAiSkipChainGapMs(chainGapMs);
        if (onSaved != null) {
            onSaved.run();
        }
    }

    private static int parseSignedMs(String raw) {
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(-MAX_ADJUSTMENT_MS, Math.min(MAX_ADJUSTMENT_MS, value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int parseNonNegativeMs(String raw, int fallback) {
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(0, Math.min(MAX_ADJUSTMENT_MS, value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
