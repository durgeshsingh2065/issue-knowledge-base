package com.kb.issues.service;

import com.kb.issues.config.KbProperties;
import com.kb.issues.exception.DuplicateTopicException;
import com.kb.issues.exception.NotFoundException;
import com.kb.issues.exception.ValidationException;
import com.kb.issues.model.Attachment;
import com.kb.issues.model.Issue;
import com.kb.issues.model.IssueForm;
import com.kb.issues.model.SearchPage;
import com.kb.issues.repository.FileIssueRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Business rules: validation (required fields, trimming, duplicate topics), attachments and search.
 * Write operations are serialized so the duplicate-topic check is race free.
 */
@Service
public class IssueService {

    /** Resolved attachment: metadata plus the file on disk. */
    public record AttachmentContent(Attachment attachment, Path path) {
    }

    private final FileIssueRepository repository;
    private final SearchService searchService;
    private final List<String> products;

    public IssueService(FileIssueRepository repository, SearchService searchService, KbProperties properties) {
        this.repository = repository;
        this.searchService = searchService;
        this.products = properties.products();
        this.searchService.rebuild(repository.findAll()); // build the search index from the loaded records
    }

    /** Values of the Product drop-down (from {@code kb.products}); empty means free-text product. */
    public List<String> products() {
        return products;
    }

    // ------------------------------------------------------------------ queries

    public Issue get(String id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Issue not found: " + id));
    }

    /**
     * Products offered in the search drop-down: the configured ones plus any product found in the records
     * (e.g. one removed from the configuration later). Never empty; always contains "Other".
     */
    public List<String> searchProducts() {
        Set<String> result = new LinkedHashSet<>(products);
        repository.findAll().stream().map(Issue::getProduct).filter(p -> p != null && !p.isBlank())
                .sorted(String.CASE_INSENSITIVE_ORDER).forEach(p -> {
                    if (result.stream().noneMatch(p::equalsIgnoreCase)) {
                        result.add(p);
                    }
                });
        if (result.stream().noneMatch(KbProperties.DEFAULT_PRODUCT::equalsIgnoreCase)) {
            result.add(KbProperties.DEFAULT_PRODUCT);
        }
        return new ArrayList<>(result);
    }

    /**
     * One page of ranked results (page is 1-based) from the given product only (blank = "Other").
     * A blank query lists the product's records, newest first.
     */
    public SearchPage search(String query, String product, int page, int size) {
        return searchService.search(query == null ? "" : query, product, page, size);
    }

    /** Search in the default product ("Other"). */
    public SearchPage search(String query, int page, int size) {
        return search(query, KbProperties.DEFAULT_PRODUCT, page, size);
    }

    /** Topic / Product text, escaped, with search matches highlighted. */
    public String highlightText(String text, String query) {
        return searchService.highlightText(text, query);
    }

    /** Description rendered with its formatting (bold, lists, ...) and search matches highlighted. */
    public String highlight(String description, String query) {
        return searchService.highlightHtml(MarkdownRenderer.render(description), query);
    }

    public AttachmentContent openAttachment(String issueId, String attachmentId) {
        Issue issue = get(issueId);
        Attachment att = issue.getAttachments().stream()
                .filter(a -> a.id().equals(attachmentId))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Attachment not found: " + attachmentId));
        Path path = repository.attachmentPath(issueId, attachmentId);
        if (!Files.isRegularFile(path)) {
            throw new NotFoundException("Attachment file missing: " + att.fileName());
        }
        return new AttachmentContent(att, path);
    }

    // ------------------------------------------------------------------ commands

    public synchronized Issue create(IssueForm form, List<MultipartFile> files) {
        String topic = clean(form.getTopic());
        String description = clean(form.getDescription());
        String product = clean(form.getProduct());
        product = validate(topic, description, product, null, null);

        Instant now = Instant.now();
        Issue issue = new Issue();
        issue.setId(UUID.randomUUID().toString());
        issue.setTopic(topic);
        issue.setDescription(description);
        issue.setProduct(product);
        issue.setCreatedDate(now);
        issue.setUpdatedDate(now);
        try {
            issue.setAttachments(storeFiles(issue.getId(), files));
            Issue saved = repository.save(issue);
            searchService.upsert(saved);
            return saved;
        } catch (RuntimeException e) {
            repository.deleteAttachmentDir(issue.getId());
            throw e;
        }
    }

    public synchronized Issue update(String id, IssueForm form, List<MultipartFile> newFiles,
                                     Collection<String> removeAttachmentIds) {
        Issue existing = get(id);
        String topic = clean(form.getTopic());
        String description = clean(form.getDescription());
        String product = clean(form.getProduct());
        product = validate(topic, description, product, id, existing.getProduct());

        Collection<String> remove = removeAttachmentIds == null ? List.of() : removeAttachmentIds;
        Issue updated = existing.copy();
        updated.setTopic(topic);
        updated.setDescription(description);
        updated.setProduct(product);
        updated.setUpdatedDate(Instant.now());

        List<Attachment> kept = new ArrayList<>();
        List<Attachment> removed = new ArrayList<>();
        for (Attachment a : existing.getAttachments()) {
            (remove.contains(a.id()) ? removed : kept).add(a);
        }
        List<Attachment> added = storeFiles(id, newFiles);
        kept.addAll(added);
        updated.setAttachments(kept);
        try {
            repository.save(updated);
            searchService.upsert(updated);
        } catch (RuntimeException e) {
            added.forEach(a -> repository.deleteAttachment(id, a.id()));
            throw e;
        }
        removed.forEach(a -> repository.deleteAttachment(id, a.id()));
        return updated;
    }

    public synchronized Issue addAttachments(String id, List<MultipartFile> files) {
        Issue existing = get(id);
        List<Attachment> added = storeFiles(id, files);
        if (added.isEmpty()) {
            return existing;
        }
        Issue updated = existing.copy();
        List<Attachment> all = new ArrayList<>(existing.getAttachments());
        all.addAll(added);
        updated.setAttachments(all);
        updated.setUpdatedDate(Instant.now());
        try {
            Issue saved = repository.save(updated);
            searchService.upsert(saved);
            return saved;
        } catch (RuntimeException e) {
            added.forEach(a -> repository.deleteAttachment(id, a.id()));
            throw e;
        }
    }

    public synchronized void delete(String id) {
        get(id);
        repository.delete(id);
        searchService.remove(id);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Validates the input and returns the canonical product (configured spelling). A record may keep a legacy
     * product that is no longer configured as long as it is unchanged.
     */
    private String validate(String topic, String description, String product, String excludeId,
                            String existingProduct) {
        Map<String, String> errors = new LinkedHashMap<>();
        String canonicalProduct = product;
        if (product.isEmpty()) {
            errors.put("product", "Product is required");
        } else if (!products.isEmpty()) {
            canonicalProduct = products.stream().filter(p -> p.equalsIgnoreCase(product)).findFirst().orElse(null);
            if (canonicalProduct == null && product.equals(existingProduct)) {
                canonicalProduct = product;
            }
            if (canonicalProduct == null) {
                errors.put("product", "Product must be one of: " + String.join(", ", products));
                canonicalProduct = product;
            }
        }
        if (topic.isEmpty()) {
            errors.put("topic", "Topic cannot be empty");
        } else if (topic.length() > IssueForm.MAX_TOPIC) {
            errors.put("topic", "Topic must be at most " + IssueForm.MAX_TOPIC + " characters");
        }
        if (description.isEmpty()) {
            errors.put("description", "Description cannot be empty");
        }
        if (product.length() > IssueForm.MAX_PRODUCT && !errors.containsKey("product")) {
            errors.put("product", "Product must be at most " + IssueForm.MAX_PRODUCT + " characters");
        }
        if (!errors.isEmpty()) {
            throw new ValidationException(errors);
        }
        String key = TextNormalizer.topicKey(topic);
        for (Issue other : repository.findAll()) {
            if (!other.getId().equals(excludeId) && TextNormalizer.topicKey(other.getTopic()).equals(key)) {
                throw new DuplicateTopicException(topic);
            }
        }
        return canonicalProduct;
    }

    private List<Attachment> storeFiles(String issueId, List<MultipartFile> files) {
        List<Attachment> stored = new ArrayList<>();
        if (files == null) {
            return stored;
        }
        try {
            for (MultipartFile file : files) {
                if (file == null || file.isEmpty()) {
                    continue;
                }
                String attachmentId = UUID.randomUUID().toString();
                try (InputStream in = file.getInputStream()) {
                    repository.storeAttachment(issueId, attachmentId, in);
                } catch (IOException e) {
                    throw new UncheckedIOException("Cannot read upload " + file.getOriginalFilename(), e);
                }
                String type = file.getContentType() == null || file.getContentType().isBlank()
                        ? "application/octet-stream" : file.getContentType();
                stored.add(new Attachment(attachmentId, sanitizeFileName(file.getOriginalFilename()), type,
                        file.getSize()));
            }
        } catch (RuntimeException e) {
            stored.forEach(a -> repository.deleteAttachment(issueId, a.id()));
            throw e;
        }
        return stored;
    }

    /** Keeps only the base name and removes control characters, so uploads cannot carry paths. */
    static String sanitizeFileName(String original) {
        String name = original == null ? "" : original;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}\"<>|:*?]", "_").strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = "attachment";
        }
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    private static String clean(String s) {
        return s == null ? "" : s.strip();
    }
}
