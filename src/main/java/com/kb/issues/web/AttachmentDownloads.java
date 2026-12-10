package com.kb.issues.web;

import java.nio.charset.StandardCharsets;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import com.kb.issues.service.IssueService.AttachmentContent;

final class AttachmentDownloads {

    private AttachmentDownloads() {
    }

    static ResponseEntity<Resource> toResponse(AttachmentContent content) {
        MediaType type;
        try {
            type = MediaType.parseMediaType(content.attachment().contentType());
        } catch (RuntimeException e) {
            type = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .contentType(type)
                .contentLength(content.attachment().size())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(content.attachment().fileName(), StandardCharsets.UTF_8).build().toString())
                .body(new FileSystemResource(content.path()));
    }
}
