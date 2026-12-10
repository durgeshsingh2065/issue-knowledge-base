package com.kb.issues.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;
import java.util.Objects;

/**
 * Application settings ({@code kb.*}).
 *
 * @param dataDir       root folder for JSON records and attachments
 * @param snippetLength approximate length of description snippets in search results
 * @param products      selectable values of the Product drop-down; when empty the Product field is free text
 */
@ConfigurationProperties(prefix = "kb")
public record KbProperties(
        @DefaultValue("./data") String dataDir,
        @DefaultValue("170") int snippetLength,
        List<String> products) {

    /** Product used when none is chosen; always part of the product list. */
    public static final String DEFAULT_PRODUCT = "Other";

    public KbProperties {
        List<String> cleaned = products == null ? List.of() : products.stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
        // a configured list always offers the default product; an empty list stays free text
        if (!cleaned.isEmpty() && cleaned.stream().noneMatch(DEFAULT_PRODUCT::equalsIgnoreCase)) {
            List<String> withDefault = new java.util.ArrayList<>(cleaned);
            withDefault.add(DEFAULT_PRODUCT);
            cleaned = List.copyOf(withDefault);
        }
        products = cleaned;
    }
}
