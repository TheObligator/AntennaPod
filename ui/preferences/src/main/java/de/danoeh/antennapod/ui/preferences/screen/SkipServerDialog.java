package de.danoeh.antennapod.ui.preferences.screen;

import android.app.Dialog;
import android.content.Context;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.event.SkipSegmentsUpdatedEvent;
import de.danoeh.antennapod.net.common.AntennapodHttpClient;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.preferences.R;
import de.danoeh.antennapod.ui.preferences.databinding.SkipServerSettingsBinding;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

public class SkipServerDialog {
    private final Context context;
    @Nullable
    private final Runnable onSaved;
    private SkipServerSettingsBinding viewBinding;
    private Disposable testDisposable;

    public SkipServerDialog(@NonNull Context context, @Nullable Runnable onSaved) {
        this.context = context;
        this.onSaved = onSaved;
    }

    public Dialog show() {
        viewBinding = SkipServerSettingsBinding.bind(View.inflate(context, R.layout.skip_server_settings, null));
        viewBinding.urlText.setText(UserPreferences.getAiSkipServerUrl());
        viewBinding.tokenText.setText(UserPreferences.getAiSkipServerToken());

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.pref_ai_skip_server_title)
                .setView(viewBinding.getRoot())
                .setNegativeButton(R.string.cancel_label, null)
                .setNeutralButton(R.string.ai_skip_server_test_label, null)
                .setPositiveButton(R.string.confirm_label, (d, which) -> saveConfig())
                .show();

        dialog.setOnDismissListener(d -> {
            if (testDisposable != null) {
                testDisposable.dispose();
                testDisposable = null;
            }
        });

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> runConnectionTest(dialog));
        return dialog;
    }

    private void saveConfig() {
        String url = normalizeUrl(viewBinding.urlText.getText().toString());
        String token = viewBinding.tokenText.getText().toString().trim();
        UserPreferences.setAiSkipServerUrl(url);
        UserPreferences.setAiSkipServerToken(token);
        if (onSaved != null) {
            onSaved.run();
        }
    }

    private void runConnectionTest(AlertDialog dialog) {
        final String url = normalizeUrl(viewBinding.urlText.getText().toString());
        final String token = viewBinding.tokenText.getText().toString().trim();
        if (url.isEmpty()) {
            viewBinding.statusLabel.setVisibility(View.VISIBLE);
            viewBinding.statusLabel.setText(R.string.ai_skip_server_url_empty);
            return;
        }
        if (testDisposable != null) {
            testDisposable.dispose();
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
        viewBinding.statusLabel.setVisibility(View.VISIBLE);
        viewBinding.statusLabel.setText(R.string.ai_skip_server_testing);

        testDisposable = Single.fromCallable(() -> {
            OkHttpClient client = AntennapodHttpClient.getHttpClient().newBuilder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build();
            Request.Builder builder = new Request.Builder().url(url + "/health").get();
            if (!token.isEmpty()) {
                builder.header("Authorization", "Bearer " + token);
            }
            try (Response response = client.newCall(builder.build()).execute()) {
                if (!response.isSuccessful()) {
                    throw new IOException("HTTP " + response.code());
                }
                String body = response.body() != null ? response.body().string() : "{}";
                JSONObject json = new JSONObject(body);
                String provider = json.optString("provider", "ok");
                String model = json.optString("model", "");
                int parserVersion = json.optInt("parserVersion", 0);
                if (parserVersion > 0) {
                    UserPreferences.setAiSkipLatestParserVersion(parserVersion);
                    EventBus.getDefault().post(new SkipSegmentsUpdatedEvent(SkipSegmentsUpdatedEvent.ALL_MEDIA));
                    return context.getString(R.string.ai_skip_server_test_ok_version, provider, model, parserVersion);
                }
                return context.getString(R.string.ai_skip_server_test_ok, provider, model);
            }
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        message -> {
                            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                            viewBinding.statusLabel.setText(message);
                        },
                        error -> {
                            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                            String reason = error.getMessage() != null
                                    ? error.getMessage()
                                    : error.getClass().getSimpleName();
                            viewBinding.statusLabel.setText(
                                    context.getString(R.string.ai_skip_server_test_failed, reason));
                        });
    }

    private static String normalizeUrl(String rawUrl) {
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
