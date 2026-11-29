package edu.purdue.cs536.sgai.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class MarkdownLiteTest {
    /** "STYLE:text" for each span, in order. */
    private static List<String> styled(MarkdownLite.Rendered r) {
        List<String> out = new ArrayList<>();
        for (MarkdownLite.Span s : r.spans) out.add(s.style + ":" + r.text.substring(s.start, s.end));
        return out;
    }

    @Test
    public void boldItalicCode() {
        MarkdownLite.Rendered r = MarkdownLite.render("A **key term**, an *aside* and `cwnd += 1`.");
        assertEquals("A key term, an aside and cwnd += 1.", r.text);
        assertEquals(List.of("BOLD:key term", "ITALIC:aside", "CODE:cwnd += 1"), styled(r));
    }

    @Test
    public void nestedAndTripleEmphasis() {
        MarkdownLite.Rendered r = MarkdownLite.render("**bold with *italic* inside** and ***both***");
        assertEquals("bold with italic inside and both", r.text);
        assertTrue(styled(r).contains("ITALIC:italic"));
        assertTrue(styled(r).contains("BOLD:bold with italic inside"));
        assertTrue(styled(r).contains("BOLD:both"));
        assertTrue(styled(r).contains("ITALIC:both"));
    }

    @Test
    public void unclosedMarkersStayLiteralWhileStreaming() {
        assertEquals("**TCP con", MarkdownLite.render("**TCP con").text);
        assertEquals("TCP congestion", MarkdownLite.render("**TCP congestion**").text);
        assertEquals("price * qty and 2 * 3", MarkdownLite.render("price * qty and 2 * 3").text);
    }

    @Test
    public void snakeCaseIsNotItalic() {
        MarkdownLite.Rendered r = MarkdownLite.render("use max_seg_size here, but _this_ is");
        assertEquals("use max_seg_size here, but this is", r.text);
        assertEquals(List.of("ITALIC:this"), styled(r));
    }

    @Test
    public void listsAndHeading() {
        MarkdownLite.Rendered r = MarkdownLite.render("## Topic\n- first\n  - nested\n1. one\n2) two");
        assertEquals("Topic\n• first\n• nested\n1. one\n2. two", r.text);
        MarkdownLite.Span heading = r.spans.get(0);
        assertEquals(MarkdownLite.Style.HEADING, heading.style);
        assertEquals(2, heading.level);
        List<Integer> levels = new ArrayList<>();
        for (MarkdownLite.Span s : r.spans) if (s.style == MarkdownLite.Style.LIST_ITEM) levels.add(s.level);
        assertEquals(List.of(0, 1, 0, 0), levels);
    }

    @Test
    public void joinsHardWrappedContinuationLines() {
        String old = "- Shared wireless access net links end\n  system to router via a base station\n- WLAN: within a building";
        MarkdownLite.Rendered r = MarkdownLite.render(old);
        assertEquals("• Shared wireless access net links end system to router via a base station\n"
                + "• WLAN: within a building", r.text);
    }

    @Test
    public void blankLinesAndRulesCollapse() {
        assertEquals("a\n\nb", MarkdownLite.render("\n\na\n\n\n---\n\nb\n\n").text);
    }

    @Test
    public void escapesAndFences() {
        assertEquals("2*3*4 = 24", MarkdownLite.render("2\\*3\\*4 = 24").text);
        MarkdownLite.Rendered r = MarkdownLite.render("```\nx = **y**\n```");
        assertEquals("x = **y**", r.text);
        assertEquals(List.of("CODE:x = **y**"), styled(r));
    }
}
