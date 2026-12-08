package com.aether.dialog;

import java.util.List;

public record DialogPagination<T>(int page, int total, List<T> rows) {
    public static <T> DialogPagination<T> project(List<T> rows, int perPage, int requestedPage) {
        if (perPage < 1) throw new IllegalArgumentException("Page size must be positive");
        int total = rows.isEmpty() ? 1 : 1 + (rows.size() - 1) / perPage;
        int page = Math.clamp(requestedPage, 0, total - 1);
        int start = page * perPage;
        return new DialogPagination<>(page, total, rows.subList(start, start + Math.min(perPage, rows.size() - start)));
    }
}
