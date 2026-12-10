package com.kb.issues.service;

import org.springframework.web.util.HtmlUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal, dependency-free renderer for the formatting offered by the description editor.
 * <p>
 * Supported: {@code **bold**}, {@code *italic*}, {@code ++underline++}, {@code ~~strike~~}, fenced code blocks,
 * {@code #}/{@code ##} headings and {@code [text](https://url)} links. Everything else is shown literally.
 * All input is HTML-escaped first, so the output is safe to embed (raw HTML typed by a user is shown as text,
 * never executed).
 */
public final class MarkdownRenderer {

    private static final Pattern FENCE = Pattern.compile("^\\s*```.*$");
    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}(#{1,2})\\s+(.*)$");

    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\((https?://[^\\s)]+)\\)");
    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*");
    private static final Pattern UNDERLINE = Pattern.compile("\\+\\+(.+?)\\+\\+");
    private static final Pattern STRIKE = Pattern.compile("~~(.+?)~~");
    private static final Pattern ITALIC = Pattern.compile("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?![*\\w])");

    private MarkdownRenderer() {
    }

    /** Renders the markup to safe HTML. */
    public static String render(String markup) {
        if (markup == null || markup.isBlank()) {
            return "";
        }
        String[] lines = markup.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            if (FENCE.matcher(line).matches()) {
                i++;
                StringBuilder code = new StringBuilder();
                while (i < lines.length && !FENCE.matcher(lines[i]).matches()) {
                    code.append(HtmlUtils.htmlEscape(lines[i])).append('\n');
                    i++;
                }
                i++; // closing fence (or end of text)
                out.append("<pre><code>").append(code).append("</code></pre>");
                continue;
            }
            if (line.isBlank()) {
                i++;
                continue;
            }
            Matcher h = HEADING.matcher(line);
            if (h.matches()) {
                int level = h.group(1).length() + 2; // # -> h3, ## -> h4
                out.append("<h").append(level).append('>').append(inline(h.group(2))).append("</h").append(level)
                        .append('>');
                i++;
                continue;
            }
            List<String> paragraph = new ArrayList<>();
            while (i < lines.length && !lines[i].isBlank() && !isBlockStart(lines[i])) {
                paragraph.add(inline(lines[i]));
                i++;
            }
            if (paragraph.isEmpty()) { // defensive: never loop forever
                paragraph.add(inline(lines[i]));
                i++;
            }
            out.append("<p>").append(String.join("<br>", paragraph)).append("</p>");
        }
        return out.toString();
    }

    /** Text without formatting markers (used for search snippets). */
    public static String toPlainText(String markup) {
        if (markup == null) {
            return "";
        }
        String s = markup.replace("\r\n", "\n").replace('\r', '\n');
        s = s.replaceAll("(?m)^\\s*```.*$", "");
        s = s.replaceAll("(?m)^\\s{0,3}#{1,2}\\s+", "");
        s = LINK.matcher(s).replaceAll("$1");
        s = BOLD.matcher(s).replaceAll("$1");
        s = UNDERLINE.matcher(s).replaceAll("$1");
        s = STRIKE.matcher(s).replaceAll("$1");
        s = ITALIC.matcher(s).replaceAll("$1");
        return s;
    }

    private static boolean isBlockStart(String line) {
        return FENCE.matcher(line).matches() || HEADING.matcher(line).matches();
    }

    private static String inline(String raw) {
        String s = LINK.matcher(HtmlUtils.htmlEscape(raw))
                .replaceAll("<a href=\"$2\" target=\"_blank\" rel=\"noopener noreferrer\">$1</a>");
        s = BOLD.matcher(s).replaceAll("<strong>$1</strong>");
        s = UNDERLINE.matcher(s).replaceAll("<u>$1</u>");
        s = STRIKE.matcher(s).replaceAll("<del>$1</del>");
        s = ITALIC.matcher(s).replaceAll("<em>$1</em>");
        return s;
    }
}
