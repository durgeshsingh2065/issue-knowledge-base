package com.kb.issues.service;

import com.kb.issues.config.KbProperties;
import com.kb.issues.model.Issue;
import com.kb.issues.model.SearchPage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Search entry point. Records are partitioned by product: every product has its own {@link ProductSearchIndex}
 * (mirroring the {@code issues/<product>/} folders), so a search only looks at the records of the selected
 * product instead of all records. See {@link ProductSearchIndex} for the ranking details.
 */
@Service
public class SearchService {

    private final int snippetLength;
    /** normalized product -> index. */
    private final Map<String, ProductSearchIndex> indexes = new ConcurrentHashMap<>();
    /** record id -> normalized product it is currently indexed under (so a product change moves the record). */
    private final Map<String, String> idToProduct = new ConcurrentHashMap<>();
    /** Holds no records; only used for highlighting, which does not depend on index contents. */
    private final ProductSearchIndex highlighter;

    public SearchService(KbProperties properties) {
        this.snippetLength = properties.snippetLength();
        this.highlighter = new ProductSearchIndex(snippetLength);
    }

    static String key(String product) {
        return product == null || product.isBlank()
                ? KbProperties.DEFAULT_PRODUCT.toLowerCase(Locale.ROOT)
                : product.strip().toLowerCase(Locale.ROOT);
    }

    // ---- index maintenance -------------------------------------------------------------------------

    /** Replaces all indexes (used at startup). */
    public synchronized void rebuild(Collection<Issue> issues) {
        Map<String, List<Issue>> byProduct = new HashMap<>();
        for (Issue issue : issues) {
            byProduct.computeIfAbsent(key(issue.getProduct()), k -> new ArrayList<>()).add(issue);
        }
        indexes.clear();
        idToProduct.clear();
        byProduct.forEach((product, list) -> {
            ProductSearchIndex index = new ProductSearchIndex(snippetLength);
            index.rebuild(list);
            indexes.put(product, index);
            list.forEach(i -> idToProduct.put(i.getId(), product));
        });
    }

    /** Adds a new record or replaces the existing one (moving it when its product changed). */
    public synchronized void upsert(Issue issue) {
        String product = key(issue.getProduct());
        String previous = idToProduct.put(issue.getId(), product);
        if (previous != null && !previous.equals(product)) {
            ProductSearchIndex old = indexes.get(previous);
            if (old != null) {
                old.remove(issue.getId());
            }
        }
        indexes.computeIfAbsent(product, k -> new ProductSearchIndex(snippetLength)).upsert(issue);
    }

    public synchronized void remove(String id) {
        String product = idToProduct.remove(id);
        if (product != null) {
            ProductSearchIndex index = indexes.get(product);
            if (index != null) {
                index.remove(id);
            }
        }
    }

    // ---- search ------------------------------------------------------------------------------------

    /**
     * Searches one product and returns one page. A blank query lists the product's records, most recently
     * updated first. A blank product means the default product ("Other").
     *
     * @param page 1-based; clamped to the last page
     * @param size page size, 1..200
     */
    public SearchPage search(String query, String product, int page, int size) {
        ProductSearchIndex index = indexes.get(key(product));
        if (index == null) {
            int s = Math.min(Math.max(size, 1), 200);
            return new SearchPage(List.of(), 1, s, 0, 1);
        }
        return index.search(query, page, size);
    }

    /** Searches the default product ("Other"). */
    public SearchPage search(String query, int page, int size) {
        return search(query, KbProperties.DEFAULT_PRODUCT, page, size);
    }

    // ---- highlighting ------------------------------------------------------------------------------

    public String highlightHtml(String html, String query) {
        return highlighter.highlightHtml(html, query);
    }

    public String highlightText(String text, String query) {
        return highlighter.highlightText(text, query);
    }

    String snippet(String description, List<String> terms) {
        return highlighter.snippet(description, terms);
    }
}
