package com.aether.gui.reactive;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/** Immutable search/sort/category/pagination state reusable across Shop, Auction, and BuyOrder GUIs. */
public record QueryFilterState(
        @Nullable String searchQuery,
        @Nullable String category,
        @Nullable String currencyKey,
        String sortMode,
        int page
) {
    public static final QueryFilterState DEFAULT = new QueryFilterState(null, null, null, "PRICE_ASC", 0);

    public QueryFilterState {
        searchQuery = (searchQuery == null || searchQuery.isBlank()) ? null : searchQuery.trim();
        category = (category == null || category.isBlank()) ? null : category.trim();
        currencyKey = (currencyKey == null || currencyKey.isBlank()) ? null : currencyKey.trim();
        sortMode = (sortMode == null || sortMode.isBlank()) ? "PRICE_ASC" : sortMode.trim();
        page = Math.max(0, page);
    }

    public QueryFilterState withSearch(@Nullable String query) {
        return new QueryFilterState(query, category, currencyKey, sortMode, 0);
    }

    public QueryFilterState withCategory(@Nullable String cat) {
        return new QueryFilterState(searchQuery, cat, currencyKey, sortMode, 0);
    }

    public QueryFilterState withCurrency(@Nullable String curr) {
        return new QueryFilterState(searchQuery, category, curr, sortMode, 0);
    }

    public QueryFilterState withSort(String nextSort) {
        return new QueryFilterState(searchQuery, category, currencyKey, Objects.requireNonNull(nextSort), 0);
    }

    public QueryFilterState withPage(int nextPage) {
        return new QueryFilterState(searchQuery, category, currencyKey, sortMode, Math.max(0, nextPage));
    }
}
