package de.danoeh.antennapod.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class FeedDescriptionFilter implements Serializable {
    public static final String TERM_SEPARATOR = "\u001e";

    @NonNull
    private final String includeFilter;
    @NonNull
    private final String excludeFilter;

    public FeedDescriptionFilter() {
        this("", "");
    }

    public FeedDescriptionFilter(@Nullable String includeFilter, @Nullable String excludeFilter) {
        this.includeFilter = includeFilter == null ? "" : includeFilter;
        this.excludeFilter = excludeFilter == null ? "" : excludeFilter;
    }

    @NonNull
    public static FeedDescriptionFilter fromTerms(@Nullable List<String> includeTerms,
                                                  @Nullable List<String> excludeTerms) {
        return new FeedDescriptionFilter(serializeTerms(includeTerms), serializeTerms(excludeTerms));
    }

    @NonNull
    private static String serializeTerms(@Nullable List<String> terms) {
        if (terms == null || terms.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (String term : terms) {
            if (term == null) {
                continue;
            }
            String cleaned = term.replace(TERM_SEPARATOR, "").trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(TERM_SEPARATOR);
            }
            builder.append(cleaned);
        }
        return builder.toString();
    }

    @NonNull
    private static List<String> parseTerms(@NonNull String raw) {
        List<String> terms = new ArrayList<>();
        if (raw.isEmpty()) {
            return terms;
        }
        String[] parts = raw.split(TERM_SEPARATOR, -1);
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                terms.add(trimmed);
            }
        }
        return terms;
    }

    @NonNull
    public String getIncludeFilterRaw() {
        return includeFilter;
    }

    @NonNull
    public String getExcludeFilterRaw() {
        return excludeFilter;
    }

    @NonNull
    public List<String> getIncludeTerms() {
        return parseTerms(includeFilter);
    }

    @NonNull
    public List<String> getExcludeTerms() {
        return parseTerms(excludeFilter);
    }

    public boolean hasIncludeFilter() {
        return !getIncludeTerms().isEmpty();
    }

    public boolean hasExcludeFilter() {
        return !getExcludeTerms().isEmpty();
    }

    public boolean isEmpty() {
        return !hasIncludeFilter() && !hasExcludeFilter();
    }

    public boolean matches(@Nullable FeedItem item) {
        return item != null && matchesDescription(item.getDescription());
    }

    public boolean matchesDescription(@Nullable String description) {
        List<String> includeTerms = getIncludeTerms();
        List<String> excludeTerms = getExcludeTerms();
        if (includeTerms.isEmpty() && excludeTerms.isEmpty()) {
            return true;
        }
        String normalizedDescription = description == null ? "" : description.toLowerCase(Locale.getDefault());
        for (String term : excludeTerms) {
            if (normalizedDescription.contains(term.toLowerCase(Locale.getDefault()))) {
                return false;
            }
        }
        if (!includeTerms.isEmpty()) {
            for (String term : includeTerms) {
                if (normalizedDescription.contains(term.toLowerCase(Locale.getDefault()))) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }
}
