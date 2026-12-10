package com.kb.issues.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A resolved-issue record, persisted as one JSON file.
 * Instances stored in the repository are treated as immutable: updates create a copy via {@link #copy()}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class Issue {

    private String id;
    private String product;
    private String topic;
    private String description;
    private Instant createdDate;
    private Instant updatedDate;
    private List<Attachment> attachments = new ArrayList<>();

    public Issue() {
    }

    public Issue copy() {
        Issue c = new Issue();
        c.id = id;
        c.product = product;
        c.topic = topic;
        c.description = description;
        c.createdDate = createdDate;
        c.updatedDate = updatedDate;
        c.attachments = new ArrayList<>(attachments);
        return c;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getProduct() {
        return product;
    }

    public void setProduct(String product) {
        this.product = product;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Instant getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(Instant createdDate) {
        this.createdDate = createdDate;
    }

    public Instant getUpdatedDate() {
        return updatedDate;
    }

    public void setUpdatedDate(Instant updatedDate) {
        this.updatedDate = updatedDate;
    }

    public List<Attachment> getAttachments() {
        return attachments;
    }

    public void setAttachments(List<Attachment> attachments) {
        this.attachments = attachments == null ? new ArrayList<>() : new ArrayList<>(attachments);
    }
}
