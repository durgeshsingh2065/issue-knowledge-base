package com.kb.issues.web;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.kb.issues.exception.DuplicateTopicException;
import com.kb.issues.exception.ValidationException;
import com.kb.issues.model.Issue;
import com.kb.issues.model.IssueForm;
import com.kb.issues.model.SearchPage;
import com.kb.issues.service.IssueService;
import com.kb.issues.service.MarkdownRenderer;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/** Server-rendered UI: search, details, create/edit/delete, attachment download. */
@Controller
public class IssueWebController {

    private final IssueService service;
    private final int pageSize;

    public IssueWebController(IssueService service, @Value("${kb.page-size:20}") int pageSize) {
        this.service = service;
        this.pageSize = Math.min(Math.max(pageSize, 1), 200);
    }

    @GetMapping("/")
    public String home(@RequestParam(name = "q", required = false, defaultValue = "") String q,
                       @RequestParam(name = "product", required = false) String product,
                       @RequestParam(name = "page", required = false, defaultValue = "1") int page,
                       @CookieValue(name = PRODUCT_COOKIE, required = false) String savedProduct,
                       Model model, HttpServletResponse response) {
        String query = q.strip();
        List<String> options = service.searchProducts();
        // explicit choice > product remembered in this browser > Other; unknown values fall back to Other
        String selected = pick(options, product);
        if (selected == null) {
            selected = pick(options, decode(savedProduct));
        }
        if (selected == null) {
            selected = "Other";
        }
        rememberProduct(response, selected);
        SearchPage result = service.search(query, selected, page, pageSize);
        model.addAttribute("q", query);
        model.addAttribute("product", selected);
        model.addAttribute("searchProducts", options);
        model.addAttribute("pageInfo", result);
        model.addAttribute("results", result.items());
        model.addAttribute("searched", !query.isEmpty());
        return "search";
    }

    @GetMapping("/issues/{id}")
    public String detail(@PathVariable String id,
                         @RequestParam(name = "q", required = false, defaultValue = "") String q,
                         Model model) {
        Issue issue = service.get(id);
        model.addAttribute("issue", issue);
        model.addAttribute("q", q.strip());
        model.addAttribute("descriptionHtml", service.highlight(issue.getDescription(), q));
        model.addAttribute("topicHtml", service.highlightText(issue.getTopic(), q));
        model.addAttribute("productHtml", service.highlightText(issue.getProduct(), "")); // escaped, not highlighted
        return "detail";
    }

    // ------------------------------------------------------------------ create

    @GetMapping("/issues/new")
    public String newForm(Model model) {
        model.addAttribute("form", new IssueForm());
        prepareForm(model, null, "/issues", "New issue");
        return "form";
    }

    @PostMapping("/issues")
    public String create(@Valid @ModelAttribute("form") IssueForm form, BindingResult errors,
                         @RequestParam(name = "files", required = false) List<MultipartFile> files,
                         Model model, RedirectAttributes redirect, HttpServletResponse response) {
        if (!errors.hasErrors()) {
            try {
                Issue created = service.create(form, files);
                redirect.addFlashAttribute("message", "Issue saved.");
                rememberProduct(response, created.getProduct());
                return "redirect:/issues/" + created.getId();
            } catch (ValidationException e) {
                e.getErrors().forEach((field, msg) -> errors.rejectValue(field, "invalid", msg));
            } catch (DuplicateTopicException e) {
                errors.rejectValue("topic", "duplicate", e.getMessage());
            }
        }
        prepareForm(model, null, "/issues", "New issue");
        return "form";
    }

    // ------------------------------------------------------------------ edit

    @GetMapping("/issues/{id}/edit")
    public String editForm(@PathVariable String id, Model model) {
        Issue issue = service.get(id);
        model.addAttribute("form", IssueForm.from(issue));
        prepareForm(model, issue, "/issues/" + issue.getId() + "/edit", "Edit issue");
        return "form";
    }

    @PostMapping("/issues/{id}/edit")
    public String update(@PathVariable String id, @Valid @ModelAttribute("form") IssueForm form,
                         BindingResult errors,
                         @RequestParam(name = "files", required = false) List<MultipartFile> files,
                         @RequestParam(name = "removeAttachmentIds", required = false) List<String> remove,
                         Model model, RedirectAttributes redirect, HttpServletResponse response) {
        Issue issue = service.get(id);
        if (!errors.hasErrors()) {
            try {
                Issue saved = service.update(id, form, files, remove);
                rememberProduct(response, saved.getProduct());
                redirect.addFlashAttribute("message", "Issue updated.");
                return "redirect:/issues/" + issue.getId();
            } catch (ValidationException e) {
                e.getErrors().forEach((field, msg) -> errors.rejectValue(field, "invalid", msg));
            } catch (DuplicateTopicException e) {
                errors.rejectValue("topic", "duplicate", e.getMessage());
            }
        }
        prepareForm(model, issue, "/issues/" + issue.getId() + "/edit", "Edit issue");
        return "form";
    }

    // ------------------------------------------------------------------ delete / download

    @PostMapping("/issues/{id}/delete")
    public String delete(@PathVariable String id, RedirectAttributes redirect) {
        service.delete(id);
        redirect.addFlashAttribute("message", "Issue deleted.");
        return "redirect:/";
    }

    @GetMapping("/issues/{id}/attachments/{attachmentId}")
    public ResponseEntity<Resource> download(@PathVariable String id, @PathVariable String attachmentId) {
        return AttachmentDownloads.toResponse(service.openAttachment(id, attachmentId));
    }

    /** Renders the description editor's markup for the "Preview" tab. */
    @PostMapping(value = "/issues/preview", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    public String preview(@RequestParam(name = "text", required = false, defaultValue = "") String text) {
        return MarkdownRenderer.render(text);
    }

    private static final String PRODUCT_COOKIE = "kbProduct";

    /** Returns the option equal (ignoring case) to value, or null. */
    private static String pick(List<String> options, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return options.stream().filter(o -> o.equalsIgnoreCase(value.strip())).findFirst().orElse(null);
    }

    private static String decode(String v) {
        return v == null ? null : URLDecoder.decode(v, StandardCharsets.UTF_8);
    }

    /** Remembers the product in this browser only (no server-side state), so the search page opens on it next time. */
    private static void rememberProduct(HttpServletResponse response, String product) {
        Cookie c = new Cookie(PRODUCT_COOKIE, URLEncoder.encode(product, StandardCharsets.UTF_8));
        c.setPath("/");
        c.setMaxAge(60 * 60 * 24 * 365);
        c.setHttpOnly(true);
        response.addCookie(c);
    }

    private void prepareForm(Model model, Issue issue, String action, String title) {
        List<String> products = new ArrayList<>(service.products());
        // keep a legacy product (no longer configured) selectable so editing the record does not drop it
        if (issue != null && issue.getProduct() != null && !products.isEmpty()
                && !products.contains(issue.getProduct())) {
            products.add(issue.getProduct());
        }
        model.addAttribute("products", products);
        if (issue != null) {
            model.addAttribute("issue", issue);
        }
        model.addAttribute("action", action);
        model.addAttribute("title", title);
    }
}
