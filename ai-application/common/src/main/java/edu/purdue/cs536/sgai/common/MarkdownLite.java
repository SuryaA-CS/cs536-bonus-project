package edu.purdue.cs536.sgai.common;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders the small Markdown subset Claude uses for notes into plain text plus style ranges,
 * which each app maps onto Android text spans.
 *
 * <p>Supported: {@code **bold**} / {@code __bold__}, {@code *italic*} / {@code _italic_},
 * {@code ***bold italic***}, {@code `code`}, {@code # headings}, {@code - / * / +} bullets and
 * {@code 1.} numbered lists (nested by indentation), fenced code blocks, horizontal rules, and
 * backslash escapes. Unclosed markers are shown literally, so partially streamed text renders
 * sensibly and fixes itself when the closing marker arrives. Lines hard-wrapped with an indented
 * continuation (as older notes were) are joined back into one line.
 */
public final class MarkdownLite {
    public enum Style { BOLD, ITALIC, CODE, HEADING, LIST_ITEM }

    /** A style applied to {@code text[start, end)}. */
    public static final class Span {
        public final Style style;
        public final int start;
        public final int end;
        /** HEADING: 1-6. LIST_ITEM: nesting depth, 0 = top level. */
        public final int level;
        /** LIST_ITEM: length of the marker at {@code start} ("• " or "12. "). */
        public final int markerLength;

        Span(Style style, int start, int end, int level, int markerLength) {
            this.style = style;
            this.start = start;
            this.end = end;
            this.level = level;
            this.markerLength = markerLength;
        }

        @Override
        public String toString() {
            return style + "[" + start + "," + end + ")" + (level > 0 ? " level " + level : "");
        }
    }

    public static final class Rendered {
        public final String text;
        public final List<Span> spans;

        Rendered(String text, List<Span> spans) {
            this.text = text;
            this.spans = spans;
        }
    }

    public static final String BULLET = "• ";

    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern BULLET_ITEM = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern NUMBERED_ITEM = Pattern.compile("^(\\s*)(\\d{1,3})[.)]\\s+(.*)$");
    private static final Pattern RULE = Pattern.compile("^\\s*([-*_])(\\s*\\1){2,}\\s*$");
    private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~).*$");
    private static final int MAX_LIST_DEPTH = 4;

    private final StringBuilder out = new StringBuilder();
    private final List<Span> spans = new ArrayList<>();

    private MarkdownLite() {}

    public static Rendered render(String markdown) {
        MarkdownLite r = new MarkdownLite();
        r.renderBlocks(markdown == null ? "" : markdown);
        return new Rendered(r.out.toString(), r.spans);
    }

    private void renderBlocks(String markdown) {
        List<String> lines = unwrap(markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1));
        boolean pendingBlank = false;
        boolean inFence = false;
        for (String line : lines) {
            if (FENCE.matcher(line).matches()) {
                inFence = !inFence;
                continue;
            }
            if (!inFence && (line.trim().isEmpty() || RULE.matcher(line).matches())) {
                if (out.length() > 0) pendingBlank = true;
                continue;
            }
            if (out.length() > 0) out.append(pendingBlank ? "\n\n" : "\n");
            pendingBlank = false;
            int lineStart = out.length();

            if (inFence) {
                out.append(stripTrailing(line));
                spans.add(new Span(Style.CODE, lineStart, out.length(), 0, 0));
                continue;
            }
            Matcher m;
            if ((m = HEADING.matcher(line)).matches()) {
                inline(m.group(2));
                spans.add(new Span(Style.HEADING, lineStart, out.length(), m.group(1).length(), 0));
            } else if ((m = BULLET_ITEM.matcher(line)).matches()) {
                out.append(BULLET);
                inline(m.group(2).trim());
                spans.add(new Span(Style.LIST_ITEM, lineStart, out.length(), depth(m.group(1)), BULLET.length()));
            } else if ((m = NUMBERED_ITEM.matcher(line)).matches()) {
                String marker = m.group(2) + ". ";
                out.append(marker);
                inline(m.group(3).trim());
                spans.add(new Span(Style.LIST_ITEM, lineStart, out.length(), depth(m.group(1)), marker.length()));
            } else {
                inline(line.trim());
            }
        }
    }

    /** Inline markup: escapes, code, bold, italics. Unclosed markers stay literal. */
    private void inline(String s) {
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n && isPunctuation(s.charAt(i + 1))) {
                out.append(s.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '`') {
                int j = s.indexOf('`', i + 1);
                if (j > i + 1) {
                    int start = out.length();
                    out.append(s, i + 1, j);
                    spans.add(new Span(Style.CODE, start, out.length(), 0, 0));
                    i = j + 1;
                    continue;
                }
            }
            if (c == '*' || c == '_') {
                int run = runLength(s, i, c);
                if (run >= 3 && emphasis(s, i, c, 3, Style.BOLD, Style.ITALIC)) {
                    i = lastEnd;
                    continue;
                }
                if (run >= 2 && emphasis(s, i, c, 2, Style.BOLD, null)) {
                    i = lastEnd;
                    continue;
                }
                if (emphasis(s, i, c, 1, Style.ITALIC, null)) {
                    i = lastEnd;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
    }

    private int lastEnd;

    /**
     * Tries {@code width} copies of {@code c} at {@code i} as an emphasis opener; on success
     * renders the inner text with the given style(s), sets {@link #lastEnd}, and returns true.
     */
    private boolean emphasis(String s, int i, char c, int width, Style style, Style extra) {
        int contentStart = i + width;
        if (contentStart >= s.length() || Character.isWhitespace(s.charAt(contentStart))) return false;
        if (c == '_' && i > 0 && Character.isLetterOrDigit(s.charAt(i - 1))) return false; // snake_case
        int close = findCloser(s, contentStart, c, width);
        if (close < 0) return false;
        int start = out.length();
        inline(s.substring(contentStart, close));
        spans.add(new Span(style, start, out.length(), 0, 0));
        if (extra != null) spans.add(new Span(extra, start, out.length(), 0, 0));
        lastEnd = close + width;
        return true;
    }

    /** Index of a closing run of exactly {@code width} {@code c}s that can end emphasis, or -1. */
    private static int findCloser(String s, int from, char c, int width) {
        for (int j = from; j <= s.length() - width; j++) {
            if (s.charAt(j) == '`') { // don't look inside code spans
                int k = s.indexOf('`', j + 1);
                if (k > 0) {
                    j = k;
                    continue;
                }
            }
            if (s.charAt(j) != c) continue;
            int run = runLength(s, j, c);
            if (run == width || (width == 1 && run == 3) || (width == 2 && run == 3)) {
                boolean afterSpace = Character.isWhitespace(s.charAt(j - 1));
                boolean wordAfter = c == '_' && j + width < s.length()
                        && Character.isLetterOrDigit(s.charAt(j + width));
                if (j > from && !afterSpace && !wordAfter) return j;
            }
            j += run - 1;
        }
        return -1;
    }

    private static int runLength(String s, int i, char c) {
        int j = i;
        while (j < s.length() && s.charAt(j) == c) j++;
        return j - i;
    }

    private static boolean isPunctuation(char c) {
        return "\\`*_{}[]()#+-.!|~>".indexOf(c) >= 0;
    }

    private static int depth(String indent) {
        int width = 0;
        for (char ch : indent.toCharArray()) width += ch == '\t' ? 4 : 1;
        return Math.min(MAX_LIST_DEPTH, width / 2);
    }

    /**
     * Joins hard-wrapped continuation lines (indented, not a list item, heading or fence) onto
     * the previous line, e.g. "- Shared links end\n  system to router" -> one bullet.
     */
    static List<String> unwrap(String[] lines) {
        List<String> result = new ArrayList<>();
        boolean inFence = false;
        for (String line : lines) {
            if (FENCE.matcher(line).matches()) inFence = !inFence;
            boolean continuation = !inFence && !result.isEmpty()
                    && !line.isEmpty() && Character.isWhitespace(line.charAt(0))
                    && !line.trim().isEmpty()
                    && !BULLET_ITEM.matcher(line).matches()
                    && !NUMBERED_ITEM.matcher(line).matches()
                    && !HEADING.matcher(line).matches()
                    && !FENCE.matcher(line).matches()
                    && !result.get(result.size() - 1).trim().isEmpty();
            if (continuation) {
                int last = result.size() - 1;
                result.set(last, stripTrailing(result.get(last)) + " " + line.trim());
            } else {
                result.add(line);
            }
        }
        return result;
    }

    private static String stripTrailing(String s) {
        int end = s.length();
        while (end > 0 && Character.isWhitespace(s.charAt(end - 1))) end--;
        return s.substring(0, end);
    }
}
