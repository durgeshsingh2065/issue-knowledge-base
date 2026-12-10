package com.kb.issues.web;

import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import com.kb.issues.exception.NotFoundException;

import java.io.UncheckedIOException;

/** Renders friendly error pages for the HTML UI. */
@ControllerAdvice(assignableTypes = IssueWebController.class)
public class WebExceptionHandler {

    @ExceptionHandler(NotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NotFoundException e, Model model) {
        model.addAttribute("status", 404);
        model.addAttribute("message", e.getMessage());
        return "error";
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    public String tooLarge(MaxUploadSizeExceededException e, Model model) {
        model.addAttribute("status", 413);
        model.addAttribute("message", "The uploaded file is too large.");
        return "error";
    }

    @ExceptionHandler(UncheckedIOException.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public String storage(UncheckedIOException e, Model model) {
        model.addAttribute("status", 500);
        model.addAttribute("message", "Storage error: " + e.getMessage());
        return "error";
    }
}
