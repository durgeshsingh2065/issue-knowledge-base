package com.kb.issues.model;

import java.util.List;

/**
 * One page of search results.
 *
 * @param page       1-based page number (clamped to the last page)
 * @param size       page size
 * @param total      total number of matching records
 * @param totalPages number of pages (at least 1)
 */
public record SearchPage(List<SearchResult> items, int page, int size, long total, int totalPages) {

    /** 1-based index of the first item on this page (0 when there are no results). */
    public long from() {
        return total == 0 ? 0 : (long) (page - 1) * size + 1;
    }

    /** 1-based index of the last item on this page. */
    public long to() {
        return Math.min(total, (long) page * size);
    }
}
