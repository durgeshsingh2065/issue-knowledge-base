package com.kb.issues.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import com.kb.issues.config.KbProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Input for creating/updating an issue (HTML form and REST body).
 * Product (default "Other"), Topic and Description are mandatory.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class IssueForm {

    public static final int MAX_TOPIC = 300;
    public static final int MAX_PRODUCT = 150;

    @NotBlank(message = "Product is required")
    @Size(max = MAX_PRODUCT, message = "Product must be at most 150 characters")
    private String product = KbProperties.DEFAULT_PRODUCT;

    @NotBlank(message = "Topic cannot be empty")
    @Size(max = MAX_TOPIC, message = "Topic must be at most 300 characters")
    private String topic;

    /** Description has no length limit. */
    @NotBlank(message = "Description cannot be empty")
    private String description;

    public IssueForm() {
    }

    public static IssueForm from(Issue issue) {
        IssueForm f = new IssueForm();
        f.product = issue.getProduct();
        f.topic = issue.getTopic();
        f.description = issue.getDescription();
        return f;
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
}
