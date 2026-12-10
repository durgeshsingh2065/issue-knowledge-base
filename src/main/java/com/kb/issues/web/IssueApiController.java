package com.kb.issues.web;

import java.net.URI;
import java.util.List;

import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.kb.issues.model.Issue;
import com.kb.issues.model.IssueForm;
import com.kb.issues.model.SearchPage;
import com.kb.issues.service.IssueService;

import jakarta.validation.Valid;

/** REST API mirroring the UI features. */
@RestController
@RequestMapping("/api/issues")
public class IssueApiController {

    private final IssueService service;

    public IssueApiController(IssueService service) {
        this.service = service;
    }

    /** Ranked search inside one product (default Other), paged: {@code ?q=...&product=SSP&page=1&size=20} (page is 1-based, size 1..200). */
    @GetMapping
    public SearchPage search(@RequestParam(name = "q", required = false, defaultValue = "") String q,
                             @RequestParam(name = "product", required = false, defaultValue = "Other") String product,
                             @RequestParam(name = "page", required = false, defaultValue = "1") int page,
                             @RequestParam(name = "size", required = false, defaultValue = "20") int size) {
        return service.search(q, product, page, size);
    }

    /** Configured Product drop-down values (empty list = free-text product). */
    @GetMapping("/products")
    public List<String> products() {
        return service.products();
    }

    @GetMapping("/{id}")
    public Issue get(@PathVariable String id) {
        return service.get(id);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Issue> create(@Valid @RequestBody IssueForm form) {
        Issue created = service.create(form, List.of());
        return ResponseEntity.created(URI.create("/api/issues/" + created.getId())).body(created);
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Issue update(@PathVariable String id, @Valid @RequestBody IssueForm form) {
        return service.update(id, form, List.of(), List.of());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path = "/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Issue addAttachments(@PathVariable String id, @RequestParam("files") List<MultipartFile> files) {
        return service.addAttachments(id, files);
    }

    @GetMapping("/{id}/attachments/{attachmentId}")
    public ResponseEntity<Resource> download(@PathVariable String id, @PathVariable String attachmentId) {
        return AttachmentDownloads.toResponse(service.openAttachment(id, attachmentId));
    }
}
