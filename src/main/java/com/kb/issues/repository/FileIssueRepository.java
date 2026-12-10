package com.kb.issues.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.issues.config.KbProperties;
import com.kb.issues.model.Issue;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * File based persistence: one JSON file per issue and attachment bytes under
 * {@code attachments/<issueId>/<attachmentId>}. Issue files live in a flat folder per product
 * ({@code issues/SSP/ab12....json}). Files found in an
 * older layout, or without a product, are moved into their product folder at startup.
 * All records are cached in memory; writes are atomic (temp file + move) and guarded by a read/write lock.
 * Startup loads files in parallel.
 */
@Repository
public class FileIssueRepository {

    private static final Logger log = LoggerFactory.getLogger(FileIssueRepository.class);
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");

    private final Path issuesDir;
    private final Path attachmentsDir;
    private final ObjectMapper mapper;
    private final Map<String, Issue> cache = new LinkedHashMap<>();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public FileIssueRepository(KbProperties properties, ObjectMapper mapper) {
        Path root = Path.of(properties.dataDir()).toAbsolutePath().normalize();
        this.issuesDir = root.resolve("issues");
        this.attachmentsDir = root.resolve("attachments");
        this.mapper = mapper;
    }

    /** Creates the folders and loads every existing record into the cache (in parallel). */
    @PostConstruct
    public void init() {
        lock.writeLock().lock();
        try {
            Files.createDirectories(issuesDir);
            Files.createDirectories(attachmentsDir);
            List<Path> files;
            // issues/<product>/<id>.json; older layouts (issues/<product>/<shard>/, issues/<shard>/, flat) also load
            try (Stream<Path> walk = Files.walk(issuesDir)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".json"))
                        .sorted()
                        .toList();
            }
            List<Loaded> loaded = files.parallelStream().map(this::readLoaded).filter(Objects::nonNull).toList();
            cache.clear();
            int migrated = 0;
            for (Loaded l : loaded) {
                Issue issue = l.issue();
                boolean missingProduct = issue.getProduct() == null || issue.getProduct().isBlank();
                if (missingProduct) {
                    issue.setProduct(KbProperties.DEFAULT_PRODUCT);
                }
                Path expected = issueFile(issue);
                if (missingProduct || !expected.equals(l.file().toAbsolutePath().normalize())) {
                    migrate(issue, l.file(), expected);
                    migrated++;
                }
                cache.put(issue.getId(), issue);
            }
            pruneEmptyDirs();
            if (migrated > 0) {
                log.info("Moved {} record file(s) into their product folder", migrated);
            }
            log.info("Loaded {} issue(s) from {}", cache.size(), issuesDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot initialise data directory " + issuesDir, e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private record Loaded(Path file, Issue issue) {
    }

    private Loaded readLoaded(Path file) {
        Issue issue = read(file);
        return issue == null ? null : new Loaded(file, issue);
    }

    /** Writes the record to its product folder and removes the old file. */
    private void migrate(Issue issue, Path from, Path to) {
        try {
            writeAtomically(issue, to);
            if (!from.toAbsolutePath().normalize().equals(to)) {
                Files.deleteIfExists(from);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot move " + from + " to " + to, e);
        }
    }

    /** Removes folders left empty after records moved (old shard / legacy folders). */
    private void pruneEmptyDirs() throws IOException {
        List<Path> dirs;
        try (Stream<Path> walk = Files.walk(issuesDir)) {
            dirs = walk.filter(Files::isDirectory).filter(d -> !d.equals(issuesDir))
                    .sorted(Comparator.reverseOrder()).toList();
        }
        for (Path d : dirs) {
            try (Stream<Path> children = Files.list(d)) {
                if (children.findAny().isEmpty()) {
                    Files.delete(d);
                }
            }
        }
    }

    /** Reads one record file; returns null (and logs) when it is unreadable. Thread safe. */
    private Issue read(Path file) {
        try {
            Issue issue = mapper.readValue(file.toFile(), Issue.class);
            if (issue.getId() == null || issue.getId().isBlank()) {
                String name = file.getFileName().toString();
                issue.setId(name.substring(0, name.length() - ".json".length()));
            }
            if (!SAFE_ID.matcher(issue.getId()).matches()) {
                log.warn("Skipping {}: unsafe id", file);
                return null;
            }
            return issue;
        } catch (IOException | RuntimeException e) {
            log.warn("Skipping unreadable record {}: {}", file, e.getMessage());
            return null;
        }
    }

    /** Folder name for a product: letters, digits, space, dot, dash and underscore are kept, the rest becomes "_". */
    static String productFolder(String product) {
        String name = product == null ? "" : product.strip().replaceAll("[^\\p{L}\\p{N} ._-]", "_");
        name = name.replaceAll("^\\.+", "_").strip();
        if (name.isEmpty()) {
            name = KbProperties.DEFAULT_PRODUCT;
        }
        return name.length() > 100 ? name.substring(0, 100).strip() : name;
    }

    /** Location of the JSON file of an issue: {@code issues/<product>/<id>.json}. */
    public Path issueFile(Issue issue) {
        return issueFile(issue.getProduct(), issue.getId());
    }

    public Path issueFile(String product, String id) {
        requireSafeId(id);
        return issuesDir.resolve(productFolder(product)).resolve(id + ".json");
    }

    public List<Issue> findAll() {
        lock.readLock().lock();
        try {
            return new ArrayList<>(cache.values());
        } finally {
            lock.readLock().unlock();
        }
    }

    public Optional<Issue> findById(String id) {
        lock.readLock().lock();
        try {
            return Optional.ofNullable(cache.get(id));
        } finally {
            lock.readLock().unlock();
        }
    }

    public Issue save(Issue issue) {
        if (issue.getProduct() == null || issue.getProduct().isBlank()) {
            issue.setProduct(KbProperties.DEFAULT_PRODUCT);
        }
        Path target = issueFile(issue);
        lock.writeLock().lock();
        try {
            writeAtomically(issue, target);
            // the product changed: the file must not stay behind in the old product folder
            Issue previous = cache.get(issue.getId());
            if (previous != null) {
                Path old = issueFile(previous);
                if (!old.equals(target)) {
                    Files.deleteIfExists(old);
                }
            }
            cache.put(issue.getId(), issue);
            return issue;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot save issue " + issue.getId(), e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void writeAtomically(Issue issue, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(issue.getId() + ".json.tmp");
        mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), issue);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public boolean delete(String id) {
        requireSafeId(id);
        lock.writeLock().lock();
        try {
            Issue removed = cache.remove(id);
            if (removed != null) {
                Files.deleteIfExists(issueFile(removed));
            }
            deleteAttachmentDir(id);
            return removed != null;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot delete issue " + id, e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ---------------------------------------------------------------- attachments

    public void storeAttachment(String issueId, String attachmentId, InputStream in) {
        requireSafeId(issueId);
        requireSafeId(attachmentId);
        try {
            Path dir = attachmentsDir.resolve(issueId);
            Files.createDirectories(dir);
            Files.copy(in, dir.resolve(attachmentId), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot store attachment " + attachmentId, e);
        }
    }

    public Path attachmentPath(String issueId, String attachmentId) {
        requireSafeId(issueId);
        requireSafeId(attachmentId);
        return attachmentsDir.resolve(issueId).resolve(attachmentId);
    }

    public void deleteAttachment(String issueId, String attachmentId) {
        try {
            Files.deleteIfExists(attachmentPath(issueId, attachmentId));
        } catch (IOException e) {
            log.warn("Could not delete attachment {}/{}: {}", issueId, attachmentId, e.getMessage());
        }
    }

    public void deleteAttachmentDir(String issueId) {
        requireSafeId(issueId);
        Path dir = attachmentsDir.resolve(issueId);
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("Could not delete {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("Could not clean attachments of {}: {}", issueId, e.getMessage());
        }
    }

    private static void requireSafeId(String id) {
        if (id == null || !SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Illegal identifier: " + id);
        }
    }
}
