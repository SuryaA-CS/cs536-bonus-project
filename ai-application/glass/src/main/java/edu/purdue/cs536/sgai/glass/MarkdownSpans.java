package edu.purdue.cs536.sgai.glass;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

import edu.purdue.cs536.sgai.common.MarkdownLite;

/** Appends Markdown notes (rendered by {@link MarkdownLite}) as styled text. */
final class MarkdownSpans {
    private static final int CODE_BACKGROUND = Color.rgb(236, 236, 236);

    private MarkdownSpans() {}

    /**
     * Appends {@code markdown} to {@code out}. {@code paint} is the target TextView's paint (used to
     * measure list markers so wrapped lines of a list item hang under its text).
     */
    static void append(SpannableStringBuilder out, String markdown, TextPaint paint, float density) {
        MarkdownLite.Rendered r = MarkdownLite.render(markdown);
        int base = out.length();
        out.append(r.text);
        int indent = (int) (14 * density);
        for (MarkdownLite.Span s : r.spans) {
            int start = base + s.start;
            int end = base + s.end;
            switch (s.style) {
                case BOLD:
                    set(out, new StyleSpan(Typeface.BOLD), start, end);
                    break;
                case ITALIC:
                    set(out, new StyleSpan(Typeface.ITALIC), start, end);
                    break;
                case CODE:
                    set(out, new TypefaceSpan("monospace"), start, end);
                    set(out, new BackgroundColorSpan(CODE_BACKGROUND), start, end);
                    break;
                case HEADING:
                    set(out, new StyleSpan(Typeface.BOLD), start, end);
                    set(out, new RelativeSizeSpan(s.level <= 1 ? 1.2f : s.level == 2 ? 1.12f : 1.05f), start, end);
                    break;
                case LIST_ITEM:
                    int first = s.level * indent;
                    int marker = (int) paint.measureText(r.text, s.start, s.start + s.markerLength);
                    set(out, new LeadingMarginSpan.Standard(first, first + marker), start, end);
                    break;
            }
        }
    }

    static SpannableStringBuilder render(String markdown, TextPaint paint, float density) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        append(out, markdown, paint, density);
        return out;
    }

    private static void set(SpannableStringBuilder out, Object span, int start, int end) {
        out.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
