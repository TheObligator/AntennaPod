package de.danoeh.antennapod.ui.screen.feed.preferences;

import android.content.Context;
import android.content.DialogInterface;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.FeedTitleFilterDialogBinding;
import de.danoeh.antennapod.model.feed.FeedTitleFilter;
import de.danoeh.antennapod.ui.SimpleChipAdapter;
import de.danoeh.antennapod.ui.common.ItemOffsetDecoration;

import java.util.List;

public abstract class FeedTitleFilterDialog extends MaterialAlertDialogBuilder {
    private final FeedTitleFilterDialogBinding viewBinding;
    private final List<String> excludeTerms;
    private final List<String> includeTerms;

    public FeedTitleFilterDialog(Context context, FeedTitleFilter filter) {
        super(context);
        viewBinding = FeedTitleFilterDialogBinding.inflate(LayoutInflater.from(context));

        setTitle(R.string.feed_title_filter_label);
        setView(viewBinding.getRoot());

        excludeTerms = filter.getExcludeTerms();
        includeTerms = filter.getIncludeTerms();

        setupTermsSection(viewBinding.excludeTermsRecycler, viewBinding.excludeTermsTextInput, excludeTerms);
        setupTermsSection(viewBinding.includeTermsRecycler, viewBinding.includeTermsTextInput, includeTerms);

        setNegativeButton(R.string.cancel_label, null);
        setPositiveButton(R.string.confirm_label, this::onConfirmClick);
    }

    private void setupTermsSection(RecyclerView recyclerView, TextInputLayout textInputLayout, List<String> terms) {
        recyclerView.setLayoutManager(new GridLayoutManager(getContext(), 2));
        recyclerView.addItemDecoration(new ItemOffsetDecoration(getContext(), 4));
        SimpleChipAdapter adapter = new SimpleChipAdapter(getContext()) {
            @Override
            protected List<String> getChips() {
                return terms;
            }

            @Override
            protected void onRemoveClicked(int position) {
                terms.remove(position);
                notifyDataSetChanged();
            }
        };
        recyclerView.setAdapter(adapter);
        Runnable addCurrentTerm = () -> {
            if (addPendingTerm(textInputLayout, terms)) {
                adapter.notifyDataSetChanged();
            }
        };
        textInputLayout.setEndIconOnClickListener(v -> addCurrentTerm.run());
        EditText editText = textInputLayout.getEditText();
        if (editText != null) {
            editText.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    addCurrentTerm.run();
                    return true;
                }
                return false;
            });
        }
    }

    private boolean addPendingTerm(TextInputLayout textInputLayout, List<String> terms) {
        EditText editText = textInputLayout.getEditText();
        if (editText == null || editText.getText() == null) {
            return false;
        }
        String newTerm = editText.getText().toString().replace(FeedTitleFilter.TERM_SEPARATOR, "").trim();
        if (TextUtils.isEmpty(newTerm) || terms.contains(newTerm)) {
            return false;
        }
        terms.add(newTerm);
        editText.setText("");
        return true;
    }

    protected abstract void onConfirmed(FeedTitleFilter filter);

    private void onConfirmClick(DialogInterface dialog, int which) {
        addPendingTerm(viewBinding.excludeTermsTextInput, excludeTerms);
        addPendingTerm(viewBinding.includeTermsTextInput, includeTerms);
        onConfirmed(FeedTitleFilter.fromTerms(includeTerms, excludeTerms));
    }
}
