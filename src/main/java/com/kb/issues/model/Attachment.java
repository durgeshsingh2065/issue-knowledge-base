package com.kb.issues.model;

/**
 * Metadata of a file attached to an issue. The bytes live in {@code data/attachments/<issueId>/<id>}.
 */
public record Attachment(String id, String fileName, String contentType, long size) {
}
