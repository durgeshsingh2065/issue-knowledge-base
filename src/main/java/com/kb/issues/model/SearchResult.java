package com.kb.issues.model;

import java.time.Instant;

/**
 * One row of a search result list.
 *
 * @param productHtml product, HTML-escaped with query matches in {@code <mark>} (empty when no product)
 * @param topicHtml   topic, HTML-escaped with query matches in {@code <mark>}
 * @param snippetHtml short, HTML-escaped description excerpt with matches wrapped in {@code <mark>}
 * @param score       relevance score (0 for the "list all" view)
 */
public record SearchResult(
        String id,
        String product,
        String productHtml,
        String topic,
        String topicHtml,
        String snippetHtml,
        Instant createdDate,
        double score) {
}
