package com.kb.issues.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

import com.kb.issues.model.Issue;
import com.kb.issues.model.SearchPage;
import com.kb.issues.model.SearchResult;
import com.kb.issues.service.TextNormalizer.ParsedQuery;

/**
 * Generic, AI-like search over Topic and Description (Product is not searched), built to stay fast for 100k+ records.
 * <p>
 * An in-memory <b>inverted index</b> (word -> records containing it, per field) is maintained incrementally.
 * A query only touches the posting lists of the words that match its terms (exact, same stem, partial,
 * typo-tolerant), so cost depends on the number of matching records, not on the size of the repository.
 * Expensive refinements (phrase, word proximity, identifier match, snippets) are applied only to the top
 * candidates and to the page being displayed.
 * <p>
 * Description is weighted highest because it holds most of the resolution details.
 */

class ProductSearchIndex {

    private static final int DESCRIPTION = 0;
    private static final int TOPIC = 1;
    /** Only Description and Topic are searched; Product is display/filter data and is not indexed. */
    private static final int FIELD_COUNT = 2;
    private static final double[] FIELD_WEIGHT = {4.0, 3.0};

    private static final double MATCHED = 0.5;
    private static final double STRONG = 0.7;
    /** Exact word or same stem. */
    private static final double EXACT = 0.9;
    /** How many top candidates get the expensive re-scoring (phrase, proximity, ...). */
    private static final int RESCORE_TOP = 300;
    /** From this many meaningful query terms on, records must cover a good share of what the best record covers. */
    private static final int MIN_TERMS_FOR_COVERAGE = 3;
    private static final double MIN_COVERAGE_RATIO = 0.6;
    /** Upper bound of records verified for the "spaced identifier" match (outofmemoryerror ~ Out of Memory Error). */
    private static final int MAX_SPACED_VERIFY = 20_000;
    private static final int[] NO_DOCS = new int[0];
    private static final double MILLIS_PER_DAY = 86_400_000.0;

    /** Splits rendered HTML into tags, entities and word tokens. */
    private static final Pattern HTML_PIECE = Pattern.compile("<[^>]*>|&[#A-Za-z0-9]+;|[\\p{L}\\p{N}]+");

    private final int snippetLength;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    // ---- index state, guarded by 'lock' --------------------------------------------------------------
    /** docId -> issue (null once removed; ids are never reused until the index is compacted). */
    private final List<Issue> docs = new ArrayList<>();
    private final Map<String, Integer> idToDoc = new HashMap<>();
    private final BitSet alive = new BitSet();
    private int dead;
    private final Map<String, Integer> tokenIds = new HashMap<>();
    private final List<String> tokens = new ArrayList<>();
    /** stem -> ids of vocabulary tokens with that stem. */
    private final Map<String, IntList> stemIndex = new HashMap<>();
    /** per field: tokenId -> postings (null when the token does not occur in that field). */
    private final List<List<Postings>> postings = newPostingLists();

    private static List<List<Postings>> newPostingLists() {
        List<List<Postings>> lists = new ArrayList<>();
        for (int i = 0; i < FIELD_COUNT; i++) {
            lists.add(new ArrayList<Postings>());
        }
        return lists;
    }

    ProductSearchIndex(int snippetLength) {
        this.snippetLength = Math.max(60, snippetLength);
    }

    // ---- small primitive collections ---------------------------------------------------------------
    private static final class IntList {
        int[] a = new int[4];
        int n;

        void add(int v) {
            if (n == a.length) {
                a = Arrays.copyOf(a, n * 2);
            }
            a[n++] = v;
        }

        void clear() {
            n = 0;
        }
    }

    /** Posting list: record ids (ascending) with the term frequency in the field. */
    private static final class Postings {
        int[] docs = new int[2];
        int[] tfs = new int[2];
        int n;

        void add(int doc, int tf) {
            if (n == docs.length) {
                docs = Arrays.copyOf(docs, n * 2);
                tfs = Arrays.copyOf(tfs, n * 2);
            }
            docs[n] = doc;
            tfs[n] = tf;
            n++;
        }
    }

    private record FieldText(List<String> tokens, String normalized, String compact) {
        static FieldText of(String text) {
            List<String> tokens = TextNormalizer.tokenize(text);
            return new FieldText(tokens, String.join(" ", tokens), TextNormalizer.compact(text));
        }
    }

    // ---- index maintenance -------------------------------------------------------------------------

    /** Replaces the whole index (used at startup). */
    void rebuild(Collection<Issue> issues) {
        lock.writeLock().lock();
        try {
            rebuildLocked(issues);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Adds a new record or replaces the existing one with the same id. */
    void upsert(Issue issue) {
        lock.writeLock().lock();
        try {
            Integer old = idToDoc.get(issue.getId());
            if (old != null) {
                killDoc(old);
            }
            addDoc(issue);
            if (dead > 2000 && dead > docs.size() / 3) {
                List<Issue> live = new ArrayList<>();
                for (Issue i : docs) {
                    if (i != null) {
                        live.add(i);
                    }
                }
                rebuildLocked(live);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    void remove(String id) {
        lock.writeLock().lock();
        try {
            Integer old = idToDoc.get(id);
            if (old != null) {
                killDoc(old);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void rebuildLocked(Collection<Issue> issues) {
        docs.clear();
        idToDoc.clear();
        alive.clear();
        dead = 0;
        tokenIds.clear();
        tokens.clear();
        stemIndex.clear();
        postings.forEach(List::clear);
        for (Issue issue : issues) {
            addDoc(issue);
        }
    }

    private void killDoc(int docId) {
        Issue issue = docs.get(docId);
        if (issue != null) {
            idToDoc.remove(issue.getId());
        }
        docs.set(docId, null);
        alive.clear(docId);
        dead++;
    }

    private void addDoc(Issue issue) {
        int docId = docs.size();
        docs.add(issue);
        idToDoc.put(issue.getId(), docId);
        alive.set(docId);
        indexField(DESCRIPTION, docId, issue.getDescription());
        indexField(TOPIC, docId, issue.getTopic());
    }

    private void indexField(int field, int docId, String text) {
        Map<String, Integer> counts = new HashMap<>();
        for (String t : TextNormalizer.tokenize(text)) {
            counts.merge(t, 1, Integer::sum);
        }
        List<Postings> list = postings.get(field);
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            int tid = tokenId(e.getKey());
            while (list.size() <= tid) {
                list.add(null);
            }
            Postings p = list.get(tid);
            if (p == null) {
                p = new Postings();
                list.set(tid, p);
            }
            p.add(docId, e.getValue());
        }
    }

    private int tokenId(String token) {
        Integer id = tokenIds.get(token);
        if (id != null) {
            return id;
        }
        int newId = tokens.size();
        tokens.add(token);
        tokenIds.put(token, newId);
        String stem = TextNormalizer.stem(token);
        if (stem.length() >= 3) {
            stemIndex.computeIfAbsent(stem, k -> new IntList()).add(newId);
        }
        return newId;
    }

    // ---- search ------------------------------------------------------------------------------------

    /**
     * Searches and returns one page. A blank query lists everything, most recently updated first.
     *
     * @param page 1-based; clamped to the last page
     * @param size page size, 1..200
     */
    SearchPage search(String query, int page, int size) {
        int s = Math.min(Math.max(size, 1), 200);
        int p = Math.max(page, 1);
        ParsedQuery q = TextNormalizer.parse(query);
        lock.readLock().lock();
        try {
            return q.terms().isEmpty() ? listAll(p, s) : ranked(q, p, s);
        } finally {
            lock.readLock().unlock();
        }
    }

    private SearchPage listAll(int page, int size) {
        Integer[] ids = new Integer[alive.cardinality()];
        int k = 0;
        for (int d = alive.nextSetBit(0); d >= 0; d = alive.nextSetBit(d + 1)) {
            ids[k++] = d;
        }
        Arrays.sort(ids, Comparator.comparingLong((Integer d) -> updatedMillis(docs.get(d))).reversed());
        int total = ids.length;
        int totalPages = Math.max(1, (total + size - 1) / size);
        int p = Math.min(page, totalPages);
        int from = (p - 1) * size;
        int to = Math.min(total, from + size);
        List<SearchResult> items = new ArrayList<>();
        for (int i = from; i < to; i++) {
            items.add(toResult(docs.get(ids[i]), 0, List.of()));
        }
        return new SearchPage(items, p, size, total, totalPages);
    }

    private SearchPage ranked(ParsedQuery q, int page, int size) {
        List<String> terms = q.terms();
        int termCount = terms.size();
        int n = docs.size();
        double[] score = new double[n];
        int[] mask = new int[n];
        double[] best = new double[n];
        int[] hits = new int[n];
        int[] strongMask = new int[n]; // terms matched exactly / by stem
        IntList touched = new IntList();

        for (int ti = 0; ti < termCount; ti++) {
            String term = terms.get(ti);
            Map<Integer, Double> weights = vocabularyMatches(term);
            for (int f = 0; f < FIELD_COUNT; f++) {
                touched.clear();
                List<Postings> list = postings.get(f);
                for (Map.Entry<Integer, Double> e : weights.entrySet()) {
                    int tid = e.getKey();
                    if (tid >= list.size()) {
                        continue;
                    }
                    Postings pl = list.get(tid);
                    if (pl == null) {
                        continue;
                    }
                    double w = e.getValue();
                    boolean strong = w >= STRONG;
                    for (int k = 0; k < pl.n; k++) {
                        int d = pl.docs[k];
                        if (!alive.get(d)) {
                            continue;
                        }
                        if (best[d] == 0) {
                            touched.add(d);
                        }
                        if (w > best[d]) {
                            best[d] = w;
                        }
                        if (strong) {
                            hits[d] += pl.tfs[k];
                        }
                    }
                }
                if (term.length() >= 8) {
                    for (int d : spacedDocs(term, f)) {
                        if (best[d] < 0.9) {
                            if (best[d] == 0) {
                                touched.add(d);
                            }
                            best[d] = 0.9;
                            hits[d] = Math.max(hits[d], 1);
                        }
                    }
                }
                double fieldWeight = FIELD_WEIGHT[f];
                for (int k = 0; k < touched.n; k++) {
                    int d = touched.a[k];
                    double b = best[d];
                    int h = hits[d];
                    // log-scaled term frequency: repeated mentions help, with diminishing returns
                    double tf = h > 1 ? 1 + 0.3 * Math.log(h) : 1;
                    score[d] += fieldWeight * b * tf;
                    if (b >= MATCHED) {
                        mask[d] |= 1 << ti;
                    }
                    if (b >= EXACT) {
                        strongMask[d] |= 1 << ti;
                    }
                    best[d] = 0;
                    hits[d] = 0;
                }
            }
        }

        // candidates = records where at least one term really matched; rank by base score
        long nowMs = System.currentTimeMillis();
        long[] keys = new long[n];
        int c = 0;
        int anyStrong = 0;
        for (int d = 0; d < n; d++) {
            anyStrong |= strongMask[d];
        }
        int[] effectiveMask = new int[n];
        int bestCoverage = 0;
        for (int d = 0; d < n; d++) {
            // for a term that some record contains exactly (or by stem), looser partial/typo matches are noise
            int effective = (mask[d] & ~anyStrong) | strongMask[d];
            if (effective == 0 || !alive.get(d)) {
                continue;
            }
            effectiveMask[d] = effective;
            bestCoverage = Math.max(bestCoverage, Integer.bitCount(effective));
        }
        // Long queries (a pasted sentence/description) must match most of their terms like the best record does;
        // otherwise every record sharing one common word ("build", "testing") would be listed.
        int minCoverage = termCount >= MIN_TERMS_FOR_COVERAGE
                ? Math.max(1, (int) Math.ceil(bestCoverage * MIN_COVERAGE_RATIO))
                : 1;
        for (int d = 0; d < n; d++) {
            int effective = effectiveMask[d];
            if (effective == 0 || Integer.bitCount(effective) < minCoverage) {
                continue;
            }
            double base = baseScore(d, score[d], effective, termCount, nowMs);
            score[d] = base;
            keys[c++] = ((long) Float.floatToIntBits((float) base) << 32) | (d & 0xFFFFFFFFL);
        }
        Arrays.sort(keys, 0, c); // ascending; best candidates are at the end

        int totalPages = Math.max(1, (c + size - 1) / size);
        int p = Math.min(page, totalPages);
        int from = (p - 1) * size;
        int to = Math.min(c, from + size);

        // refine the leading candidates with the expensive signals (phrase, proximity, identifier match)
        int rescore = Math.min(c, Math.max(RESCORE_TOP, to));
        int[] topDocs = new int[rescore];
        double[] topScore = new double[rescore];
        for (int i = 0; i < rescore; i++) {
            int d = (int) (keys[c - 1 - i] & 0xFFFFFFFFL);
            topDocs[i] = d;
            topScore[i] = score[d] + extras(docs.get(d), q);
        }
        Integer[] order = new Integer[rescore];
        for (int i = 0; i < rescore; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(topScore[b], topScore[a]));

        List<SearchResult> items = new ArrayList<>();
        for (int i = from; i < to; i++) {
            int d;
            double sc;
            if (i < rescore) {
                int o = order[i];
                d = topDocs[o];
                sc = topScore[o];
            } else {
                d = (int) (keys[c - 1 - i] & 0xFFFFFFFFL);
                sc = score[d];
            }
            items.add(toResult(docs.get(d), Math.round(sc * 100.0) / 100.0, terms));
        }
        return new SearchPage(items, p, size, c, totalPages);
    }

    private double baseScore(int d, double raw, int mask, int termCount, long nowMs) {
        int matched = Integer.bitCount(mask);
        double total = raw * (0.5 + 0.5 * matched / termCount);
        if (termCount > 1 && matched == termCount) {
            total *= 1.2;
        }
        Instant updated = docs.get(d).getUpdatedDate();
        if (updated != null) {
            double ageDays = Math.max(0, (nowMs - updated.toEpochMilli()) / MILLIS_PER_DAY);
            total += 0.5 / (1 + ageDays / 30.0);
        }
        return total;
    }

    /** Vocabulary tokens a query term matches, with their match weight (see TextNormalizer.matchWeight). */
    private Map<Integer, Double> vocabularyMatches(String term) {
        Map<Integer, Double> m = new HashMap<>();
        Integer exact = tokenIds.get(term);
        if (exact != null) {
            m.put(exact, 1.0);
        }
        String stem = TextNormalizer.stem(term);
        if (stem.length() >= 3) {
            IntList group = stemIndex.get(stem);
            if (group != null) {
                for (int i = 0; i < group.n; i++) {
                    m.merge(group.a[i], 0.9, Math::max);
                }
            }
        }
        int termLen = term.length();
        for (int tid = 0, size = tokens.size(); tid < size; tid++) {
            String tok = tokens.get(tid);
            int len = tok.length();
            if (len > termLen) {
                if (termLen >= 3 && tok.startsWith(term)) {
                    m.merge(tid, 0.7, Math::max);
                } else if (termLen >= 6 && tok.contains(term)) {
                    m.merge(tid, 0.55, Math::max);
                }
            } else if (len < termLen && len >= 5 && term.contains(tok)) {
                m.merge(tid, 0.4, Math::max); // weak supporting evidence
            }
        }
        boolean strong = false;
        for (double w : m.values()) {
            if (w >= STRONG) {
                strong = true;
                break;
            }
        }
        if (!strong && termLen >= 5) { // typo tolerance only when nothing matched properly
            int maxDist = termLen >= 8 ? 2 : 1;
            for (int tid = 0, size = tokens.size(); tid < size; tid++) {
                String tok = tokens.get(tid);
                int len = tok.length();
                if (len >= 5 && Math.abs(len - termLen) <= maxDist && !tok.equals(term)
                        && TextNormalizer.withinDistance(term, tok, maxDist)) {
                    m.merge(tid, 0.5, Math::max);
                }
            }
        }
        return m;
    }

    /**
     * Records whose field text contains {@code term} once spaces/punctuation are ignored although the term is not
     * a single word there ("outofmemoryerror" ~ "Out of Memory Error"). Candidates must contain a word that is a
     * prefix of the term and a word that is a suffix of it; they are then verified.
     */
    private int[] spacedDocs(String term, int field) {
        List<Postings> list = postings.get(field);
        BitSet prefixDocs = new BitSet();
        BitSet suffixDocs = new BitSet();
        for (int k = 3; k <= term.length() - 3; k++) {
            markDocs(tokenIds.get(term.substring(0, k)), list, prefixDocs);
            markDocs(tokenIds.get(term.substring(k)), list, suffixDocs);
        }
        prefixDocs.and(suffixDocs);
        if (prefixDocs.isEmpty()) {
            return NO_DOCS;
        }
        IntList verified = new IntList();
        int checked = 0;
        for (int d = prefixDocs.previousSetBit(prefixDocs.length() - 1); d >= 0 && checked < MAX_SPACED_VERIFY;
             d = prefixDocs.previousSetBit(d - 1)) {
            checked++;
            Issue issue = docs.get(d);
            if (issue != null && TextNormalizer.compact(fieldText(issue, field)).contains(term)) {
                verified.add(d);
            }
        }
        return Arrays.copyOf(verified.a, verified.n);
    }

    private void markDocs(Integer tokenId, List<Postings> list, BitSet target) {
        if (tokenId == null || tokenId >= list.size()) {
            return;
        }
        Postings p = list.get(tokenId);
        if (p == null) {
            return;
        }
        for (int k = 0; k < p.n; k++) {
            if (alive.get(p.docs[k])) {
                target.set(p.docs[k]);
            }
        }
    }

    private static String fieldText(Issue issue, int field) {
        return switch (field) {
            case DESCRIPTION -> issue.getDescription();
            default -> issue.getTopic();
        };
    }

    /** Signals that need the actual text: exact phrase, identifier match and word proximity. */
    private double extras(Issue issue, ParsedQuery q) {
        FieldText description = FieldText.of(issue.getDescription());
        FieldText topic = FieldText.of(issue.getTopic());
        double total = 0;
        if (q.allTokens().size() > 1) {
            String phrase = String.join(" ", q.allTokens());
            if (description.normalized().contains(phrase)) {
                total += 4;
            }
            if (topic.normalized().contains(phrase)) {
                total += 5;
            }
        }
        String qc = TextNormalizer.compact(String.join("", q.allTokens()));
        if (qc.length() >= 6) {
            if (description.compact().contains(qc)) {
                total += 3;
            }
            if (topic.compact().contains(qc)) {
                total += 4;
            }
        }
        return total + proximity(description.tokens(), q.terms());
    }

    /** Bonus when several different query terms occur close together in the description. */
    private double proximity(List<String> tokens, List<String> terms) {
        if (terms.size() < 2) {
            return 0;
        }
        Map<String, Integer> memo = new HashMap<>();
        List<int[]> hits = new ArrayList<>();
        for (int pos = 0; pos < tokens.size(); pos++) {
            String tok = tokens.get(pos);
            Integer idx = memo.get(tok);
            if (idx == null) {
                idx = bestTerm(terms, tok);
                memo.put(tok, idx);
            }
            if (idx >= 0) {
                hits.add(new int[]{pos, idx});
            }
        }
        Set<Integer> distinct = new HashSet<>();
        for (int[] h : hits) {
            distinct.add(h[1]);
        }
        int need = distinct.size();
        if (need < 2) {
            return 0;
        }
        int[] count = new int[terms.size()];
        int have = 0;
        int left = 0;
        int minSpan = Integer.MAX_VALUE;
        for (int right = 0; right < hits.size(); right++) {
            if (count[hits.get(right)[1]]++ == 0) {
                have++;
            }
            while (have == need) {
                minSpan = Math.min(minSpan, hits.get(right)[0] - hits.get(left)[0] + 1);
                if (--count[hits.get(left)[1]] == 0) {
                    have--;
                }
                left++;
            }
        }
        double ratio = (double) need / terms.size();
        if (minSpan <= 10) {
            return 3.0 * ratio;
        }
        if (minSpan <= 30) {
            return 1.5 * ratio;
        }
        return 0;
    }

    private static int bestTerm(List<String> terms, String token) {
        int best = -1;
        double bestW = STRONG - 0.0001;
        for (int i = 0; i < terms.size(); i++) {
            double w = TextNormalizer.matchWeight(terms.get(i), token);
            if (w > bestW) {
                bestW = w;
                best = i;
            }
        }
        return best;
    }

    private static long updatedMillis(Issue issue) {
        return issue == null || issue.getUpdatedDate() == null ? 0 : issue.getUpdatedDate().toEpochMilli();
    }

    // ---- snippets & highlighting -------------------------------------------------------------------

    /**
     * Wraps query matches in {@code <mark>} inside already rendered (safe) HTML, leaving tags and entities
     * untouched. Used on the detail page.
     */
    String highlightHtml(String html, String query) {
        if (html == null) {
            return "";
        }
        List<String> terms = TextNormalizer.parse(query).terms();
        if (terms.isEmpty()) {
            return html;
        }
        Map<String, Boolean> memo = new HashMap<>();
        StringBuilder sb = new StringBuilder(html.length() + 64);
        Matcher m = HTML_PIECE.matcher(html);
        int last = 0;
        while (m.find()) {
            String piece = m.group();
            char c = piece.charAt(0);
            if (c == '<' || c == '&') {
                continue;
            }
            if (matchesAnyTerm(piece.toLowerCase(Locale.ROOT), terms, memo)) {
                sb.append(html, last, m.start()).append("<mark>").append(piece).append("</mark>");
                last = m.end();
            }
        }
        sb.append(html, last, html.length());
        return sb.toString();
    }

    private static boolean matchesAnyTerm(String token, List<String> terms, Map<String, Boolean> memo) {
        Boolean hit = memo.get(token);
        if (hit == null) {
            hit = Boolean.FALSE;
            for (String term : terms) {
                if (TextNormalizer.matchWeight(term, token) >= MATCHED) {
                    hit = Boolean.TRUE;
                    break;
                }
            }
            memo.put(token, hit);
        }
        return hit;
    }

    private SearchResult toResult(Issue issue, double score, List<String> terms) {
        return new SearchResult(issue.getId(),
                issue.getProduct(), markText(issue.getProduct(), List.of()), // product is shown, never highlighted
                issue.getTopic(), markText(issue.getTopic(), terms),
                snippet(issue.getDescription(), terms), issue.getCreatedDate(), score);
    }

    /** Plain text (Topic, Product) HTML-escaped with query matches wrapped in {@code <mark>}. */
    String highlightText(String text, String query) {
        return markText(text, TextNormalizer.parse(query).terms());
    }

    private String markText(String text, List<String> terms) {
        if (text == null) {
            return "";
        }
        return renderHtml(text, 0, text.length(), terms.isEmpty() ? List.of() : matchRanges(text, terms));
    }

    /** ~snippetLength characters centred on the densest cluster of matches in the description. */
    String snippet(String description, List<String> terms) {
        if (description == null || description.isBlank()) {
            return "";
        }
        String text = TextNormalizer.WHITESPACE.matcher(MarkdownRenderer.toPlainText(description))
                .replaceAll(" ").strip();
        List<int[]> ranges = terms.isEmpty() ? List.of() : matchRanges(text, terms);
        int len = text.length();
        if (len <= snippetLength) {
            return renderHtml(text, 0, len, ranges);
        }

        int winStart = 0;
        if (!ranges.isEmpty()) {
            int bestCount = 0;
            int anchor = ranges.get(0)[0];
            for (int i = 0; i < ranges.size(); i++) {
                int count = 0;
                for (int j = i; j < ranges.size() && ranges.get(j)[1] <= ranges.get(i)[0] + snippetLength; j++) {
                    count++;
                }
                if (count > bestCount) {
                    bestCount = count;
                    anchor = ranges.get(i)[0];
                }
            }
            winStart = Math.max(0, anchor - 40);
            if (winStart > 0) {
                int sp = text.indexOf(' ', winStart);
                if (sp >= 0 && sp - winStart < 20 && sp < anchor) {
                    winStart = sp + 1;
                }
            }
        }
        int winEnd = Math.min(len, winStart + snippetLength);
        if (winEnd < len) {
            int sp = text.lastIndexOf(' ', winEnd);
            if (sp > winStart + snippetLength / 2) {
                winEnd = sp;
            }
        }
        StringBuilder sb = new StringBuilder();
        if (winStart > 0) {
            sb.append("&hellip; ");
        }
        sb.append(renderHtml(text, winStart, winEnd, ranges));
        if (winEnd < len) {
            sb.append(" &hellip;");
        }
        return sb.toString();
    }

    /** Character ranges [start,end) of tokens in {@code text} that match any query term. */
    private List<int[]> matchRanges(String text, List<String> terms) {
        List<int[]> ranges = new ArrayList<>();
        if (terms.isEmpty()) {
            return ranges;
        }
        Map<String, Boolean> memo = new HashMap<>();
        Matcher m = TextNormalizer.TOKEN.matcher(text);
        while (m.find()) {
            String token = m.group().toLowerCase(Locale.ROOT);
            if (matchesAnyTerm(token, terms, memo)) {
                ranges.add(new int[]{m.start(), m.end()});
            }
        }
        return ranges;
    }

    private static String renderHtml(String text, int winStart, int winEnd, List<int[]> ranges) {
        StringBuilder sb = new StringBuilder();
        int cursor = winStart;
        for (int[] r : ranges) {
            if (r[0] < cursor || r[1] > winEnd) {
                continue;
            }
            sb.append(HtmlUtils.htmlEscape(text.substring(cursor, r[0])));
            sb.append("<mark>").append(HtmlUtils.htmlEscape(text.substring(r[0], r[1]))).append("</mark>");
            cursor = r[1];
        }
        sb.append(HtmlUtils.htmlEscape(text.substring(cursor, winEnd)));
        return sb.toString();
    }
}
