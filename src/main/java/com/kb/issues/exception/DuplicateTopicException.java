package com.kb.issues.exception;

/**
 * Thrown when a record with an identical (normalized) topic already exists.
 */
public class DuplicateTopicException extends RuntimeException {

    public DuplicateTopicException(String topic) {
        super("An issue with the topic \"" + topic + "\" already exists");
    }
}
