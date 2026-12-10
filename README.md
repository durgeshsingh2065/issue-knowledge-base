# Issue Knowledge Base

Offline Spring Boot 3.2.5 / Java 21 application to store, search and manage previously resolved issues.
Records are plain JSON files (no database). The UI is server-rendered (Thymeleaf) and uses only local
CSS/JS, so it works with no network access.

## Record structure

| Field | Notes |
|-------|-------|
| `id` | UUID, generated |
| `product` | **required**, default `Other`; also decides the folder the file is saved in |
| `topic` | **required**, unique (case/whitespace-insensitive) |
| `description` | **required** - holds the resolution details |
| `createdDate` / `updatedDate` | ISO-8601 instants, set automatically |
| `attachments` | file metadata; bytes stored separately |

Validation: topic and description cannot be empty, all text is trimmed, a topic identical to an existing one is rejected.

## Product drop-down (configurable)

The Product field is a drop-down filled from `application.yml`:

```yaml
kb:
  products:
    - Web Portal
    - Mobile App
    - Database
```

Edit the list and restart. Product is mandatory and defaults to `Other` (which is always added to the list if missing). Matching is case-insensitive and stored with the configured spelling;
values outside the list are rejected (HTTP 400 on the API). Records whose product was later removed from the list keep it
and stay editable. Set `products: []` to turn Product into a free-text field (still required, default `Other`). The list is also available at
`GET /api/issues/products`. Override at runtime with e.g. `--kb.products=Web,Mobile,Database`.

## Description formatting

The Description editor has a toolbar (also Ctrl+B / Ctrl+I / Ctrl+U): **bold**, *italic*, underline, strikethrough,
two heading levels, code blocks (handy for stack traces), links, and a **Preview** toggle. Formatting is stored as
lightweight markup text in the JSON (`**bold**`, `*italic*`, `++underline++`, `~~strike~~`, `# heading`,
`[text](https://...)`, fenced code blocks), so the files stay readable and searchable. Lists, quotes and inline code are
intentionally not offered; such text is shown exactly as typed.
It is rendered server-side with all HTML escaped, so pasted markup or scripts are shown as text, never executed.
Search ignores the formatting markers, and snippets in the result list are shown as plain text.

## Build & run manually

Maven is not bundled. You need JDK 21 and Maven (or an IDE with Maven support such as IntelliJ IDEA / Eclipse / VS Code).

```
mvn clean package            # runs the tests and builds target/issue-knowledge-base.jar
java -jar target/issue-knowledge-base.jar
```

Open http://localhost:8080.

Options (all optional):

```
java -jar target/issue-knowledge-base.jar --server.port=9090 --kb.data-dir=D:/kb-data
```

For a fully offline machine, build once on a machine that has the dependencies in its local Maven repository
(`~/.m2`), then copy only `target/issue-knowledge-base.jar` - it is self-contained and needs just a JRE 21.
Use `mvn clean package -DskipTests` to skip the tests.

Dependencies (see `pom.xml`): spring-boot-starter-web, spring-boot-starter-thymeleaf, spring-boot-starter-validation,
spring-boot-starter-test (test scope).

## Data on disk

```
data/
  issues/<product>/<id>.json      one file per record, in the folder of its product (e.g. SSP, Other)
  attachments/<id>/<attachmentId>   attachment bytes (original name is kept in the JSON)
```

Back up or share the `data` folder to move the knowledge base. Files can be edited by hand; restart to reload.
Existing files in the older layouts (`issues/<product>/<xx>/`, `issues/<xx>/`, flat `issues/`) and records without a product are moved
automatically into their product folder (`Other` when empty) at the next startup; the index is partitioned the same way.

## Scale (50k - 100k+ records)

* **Search index:** an in-memory inverted index (word -> records, per field) is built at startup and updated on every
  create/edit/delete. A query only reads the entries of the words it matches, so it does not scan all records.
  Expensive refinements (phrase, word proximity, identifier match) run on the top ~300 candidates, and snippets are
  built only for the page shown.
* **Paging:** 20 results per page (`kb.page-size`, 1..200) with Previous / Next.
* **Startup:** record files are read in parallel. Expect roughly several seconds per 100k records (disk dependent);
  the index is built right after.
* **Description size:** no limit (large form posts are allowed up to 200 MB, see `server.tomcat.max-http-form-post-size`).
* **Memory:** all records and the index live in memory. Give the JVM enough heap for your data, e.g. 100k records with
  ~2 KB descriptions: `java -Xmx2g -jar target/issue-knowledge-base.jar`. Very long descriptions need proportionally more.
* The "spaced identifier" match (`outofmemoryerror` finds "Out of Memory Error") verifies at most 20,000 candidate
  records per query term, newest first.

## Search

Pick the product in the drop-down next to the search box (default `Other`) and type anything. Only that product's
records are searched (each product has its own index), so searches stay fast as data grows. Examples: `how to resolved outofmemoryError`,
`kafka consumer lag`, `login timeout`.

* Looks in Topic and Description only (Product is shown on each result but is not searched); Description weighs most
  because it holds the resolution details.
* Multi-word, case-insensitive, partial words (`rebalanc`), light stemming (`resolved`/`resolving`), typo tolerant
  (`outofmemmoryerror`), identifier-aware (`OutOfMemoryError` also finds "Out of Memory Error").
* Filler words ("how to resolve ...") are ignored.
* Precision: partial matching works on word beginnings (`rebalanc` -> `rebalancing`) and, for words of 6+ letters, inside
  words. When some records contain a search word itself (or its stem), records that only match it loosely or through a
  typo are left out; the looser matches are used only when nothing matches exactly.
* Matches are highlighted in Topic and Description, in the result list and on the detail page.
* Ranking: term frequency, terms close together in the description, exact phrase, all-terms-matched, then recency.
* Results show Product, Topic, a highlighted description snippet and created date. Click a result to see the complete record.

## REST API

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/api/issues?q=...&product=Other&page=1&size=20` | paged search in one product (default `Other`) -> `{items, page, size, total, totalPages}` (blank `q` lists all) |
| GET | `/api/issues/products` | configured Product drop-down values |
| GET | `/api/issues/{id}` | full record |
| POST | `/api/issues` | create (JSON `{product, topic, description}`) -> 201 / 400 / 409 |
| PUT | `/api/issues/{id}` | update |
| DELETE | `/api/issues/{id}` | delete |
| POST | `/api/issues/{id}/attachments` | multipart `files` |
| GET | `/api/issues/{id}/attachments/{attachmentId}` | download |
