package edu.purdue.cs536.sgai.glass;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Choreographer;
import android.widget.TextView;

import java.util.List;

/**
 * The session's notes page on the glasses, drawn smoothly while Claude's notes stream in.
 *
 * <p>Notes arrive from the phone in small, bursty pieces (a word or two each, several at once or
 * none for a while). Drawing every piece by rebuilding the whole page made the display choppy on
 * the glasses' slow CPU, and more so the longer the session. So:
 * <ul>
 *   <li>Finished notes are drawn once into {@code history}, and redrawn only when the set of
 *       finished notes changes (a note finishes, an error, a reconnect).</li>
 *   <li>The note being written is drawn alone into {@code live}, revealed word by word on screen
 *       frames ({@link Choreographer}) at a steady pace: at least {@link #MIN_CHARS_PER_S}
 *       characters a second, faster when text is waiting, so the reveal never trails the
 *       received text by much more than {@link #CATCH_UP_S} s. The first piece appears at once,
 *       as received, so the time to the first words on screen is unchanged.</li>
 *   <li>Only whole words are revealed, so Markdown markers ({@code **}, {@code *}) don't flash
 *       on screen half-typed.</li>
 * </ul>
 * Part C: a snap's "first word" is traced when its first revealed words are drawn.
 */
final class NotesPage {
    /** Slowest reveal, characters per second (about 10 words). */
    static final float MIN_CHARS_PER_S = 60f;
    /** Waiting text is revealed within about this many seconds. */
    static final float CATCH_UP_S = 0.35f;
    /** Once the note is complete, what's left is revealed within about this many seconds. */
    static final float FINISH_S = 0.12f;
    /** A word longer than this is revealed without waiting for its end. */
    private static final int MAX_WORD = 24;

    interface Host {
        PhoneLink link();

        float density();

        /** The page grew: follow the newest line if the user is following. */
        void onPageChanged();
    }

    private final TextView history;
    private final TextView live;
    private final Host host;
    private final int greyColor;
    private final int errorColor;

    private String historyKey = "";
    // The note being revealed.
    private int liveSnap;
    private String livePrompt;
    private String liveFull = "";
    private boolean liveStreaming;
    private int liveShown;
    private boolean liveDrawnOnce;
    /** Characters the reveal may still show (accrues at the reveal rate). */
    private float budget;
    private boolean ticking;
    private long lastFrameNanos;
    /** Last snap fully revealed (it may now be drawn as history). */
    private int revealedSnap;

    NotesPage(TextView history, TextView live, Host host, int greyColor, int errorColor) {
        this.history = history;
        this.live = live;
        this.host = host;
        this.greyColor = greyColor;
        this.errorColor = errorColor;
    }

    /** Forgets what is drawn (smooth text was off): the next update redraws everything. */
    void reset() {
        historyKey = "";
        liveSnap = 0;
        liveShown = 0;
        revealedSnap = 0;
        live.setText("");
    }

    /** New state from the phone (UI thread; at most once per frame). */
    void update(List<PhoneLink.NotesEntry> page) {
        PhoneLink.NotesEntry latest = page.isEmpty() ? null : page.get(page.size() - 1);
        PhoneLink.NotesEntry revealing = null;
        if (latest != null && !latest.text.trim().isEmpty() && latest.snap != revealedSnap
                && ("streaming".equals(latest.status) || ("done".equals(latest.status) && latest.snap == liveSnap))) {
            revealing = latest; // still streaming, or finished but not fully revealed yet
        }

        // History: every note except the one being revealed. Redrawn only when it changes.
        int n = revealing == null ? page.size() : page.size() - 1;
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < n; i++) {
            PhoneLink.NotesEntry e = page.get(i);
            key.append(e.snap).append(':').append(e.status).append(':').append(e.text.length()).append(';');
        }
        if (page.isEmpty()) key.append("empty");
        if (!key.toString().equals(historyKey)) {
            historyKey = key.toString();
            SpannableStringBuilder text = new SpannableStringBuilder();
            if (page.isEmpty()) {
                text.append("Tap the side of your glasses to snap a slide, or long-press the right side to ask by voice.\nNotes will appear here.");
            }
            for (int i = 0; i < n; i++) appendEntry(text, page.get(i), page.get(i).text, true);
            history.setText(text);
            traceFirstWords(page, n);
            host.onPageChanged();
        }

        if (revealing == null) {
            if (live.length() > 0) {
                live.setText("");
                host.onPageChanged();
            }
            liveSnap = 0;
            return;
        }
        if (revealing.snap != liveSnap) { // a new note starts
            liveSnap = revealing.snap;
            liveShown = 0;
            liveDrawnOnce = false;
            budget = 0;
        }
        livePrompt = revealing.prompt;
        liveFull = revealing.text;
        liveStreaming = "streaming".equals(revealing.status);
        if (!ticking) {
            ticking = true;
            lastFrameNanos = 0;
            Choreographer.getInstance().postFrameCallback(this::tick);
        }
    }

    /** One screen frame: reveal a few more words of the live note. */
    private void tick(long frameNanos) {
        if (liveSnap == 0) {
            ticking = false;
            return;
        }
        float dt = lastFrameNanos == 0 ? 1 / 60f : Math.min(0.1f, (frameNanos - lastFrameNanos) / 1e9f);
        lastFrameNanos = frameNanos;
        int backlog = liveFull.length() - liveShown;
        if (backlog > 0) {
            // A budget of characters accrues at the reveal rate; whole words are shown as it allows.
            float rate = Math.max(MIN_CHARS_PER_S, backlog / (liveStreaming ? CATCH_UP_S : FINISH_S));
            budget = Math.min(budget + rate * dt, rate * 0.1f + MAX_WORD); // no burst after a pause
            boolean first = liveShown == 0;
            boolean advanced = false;
            // The first piece shows at once, as received (partial word included): the time to the
            // first words on screen stays what it was. Whole words from then on.
            int next = first ? liveFull.length() : wordEnd(liveFull, liveShown + 1, liveStreaming);
            while (next > liveShown && (first || next - liveShown <= budget)) {
                if (!first) budget -= next - liveShown;
                liveShown = next;
                advanced = true;
                first = false;
                next = wordEnd(liveFull, liveShown + 1, liveStreaming);
            }
            if (advanced) {
                boolean firstDraw = !liveDrawnOnce;
                liveDrawnOnce = true;
                drawLive();
                if (firstDraw) traceFirstWord(liveSnap);
            }
        }
        if (liveShown < liveFull.length() || liveStreaming) {
            Choreographer.getInstance().postFrameCallback(this::tick);
        } else {
            // Fully revealed and finished: it becomes part of the history on the next update.
            ticking = false;
            revealedSnap = liveSnap;
            liveSnap = 0;
            PhoneLink l = host.link();
            if (l != null) update(l.notes());
        }
    }

    /**
     * Moves {@code i} to the end of the word it falls in, so only whole words show. While
     * streaming, the last word may still be growing: stop at its start instead.
     */
    static int wordEnd(String s, int i, boolean streaming) {
        int n = s.length();
        i = Math.min(Math.max(i, 0), n);
        int j = i;
        while (j < n && !Character.isWhitespace(s.charAt(j)) && j - i < MAX_WORD) j++;
        if (j == n && streaming) {
            int back = n;
            while (back > 0 && !Character.isWhitespace(s.charAt(back - 1))) back--;
            if (n - back < MAX_WORD) return back;
        }
        return j;
    }

    /**
     * While a note streams, a bold or code span may be open: close it for display, so the words
     * show styled at once instead of a literal "**" until the closing marker arrives.
     */
    static String closeOpenMarkers(String shown) {
        String out = shown;
        if (count(out, "**") % 2 == 1) out += "**";
        if (count(out.replace("```", ""), "`") % 2 == 1) out += "`";
        return out;
    }

    private static int count(String s, String marker) {
        int c = 0;
        for (int i = s.indexOf(marker); i >= 0; i = s.indexOf(marker, i + marker.length())) c++;
        return c;
    }

    private void drawLive() {
        SpannableStringBuilder text = new SpannableStringBuilder();
        if (history.length() > 0) text.append("\n"); // with history's last line: one blank line between notes
        PhoneLink.NotesEntry e = new PhoneLink.NotesEntry(liveSnap, liveFull, "streaming", livePrompt);
        String shown = liveFull.substring(0, liveShown);
        appendEntry(text, e, liveStreaming || liveShown < liveFull.length() ? closeOpenMarkers(shown) : shown, false);
        live.setText(text);
        host.onPageChanged();
    }

    /** "Snap 3 · asked: ..." in small grey, then the notes in Markdown (and an error, if any). */
    private void appendEntry(SpannableStringBuilder text, PhoneLink.NotesEntry e, String shown, boolean separate) {
        if (separate && text.length() > 0) text.append("\n\n");
        int start = text.length();
        text.append("Snap ").append(String.valueOf(e.snap));
        if (e.prompt != null) {
            String asked = e.prompt.length() > 80 ? e.prompt.substring(0, 79) + "…" : e.prompt;
            text.append("  ·  asked: “").append(asked).append("”");
        }
        text.setSpan(new RelativeSizeSpan(0.75f), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(greyColor), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append("\n");
        String body = shown.trim();
        if (body.isEmpty() && "streaming".equals(e.status)) body = "*Claude is reading the photo...*";
        // Claude writes the notes in Markdown (bold, italics, lists...); show it styled.
        MarkdownSpans.append(text, body, history.getPaint(), host.density());
        if (!"streaming".equals(e.status) && !"done".equals(e.status)) { // an error
            text.append(body.isEmpty() ? "" : "\n");
            int errStart = text.length();
            text.append("⚠ ").append(e.status);
            text.setSpan(new ForegroundColorSpan(errorColor), errStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    /** Part C: notes drawn complete in the history (e.g. after a reconnect) count as shown too. */
    private void traceFirstWords(List<PhoneLink.NotesEntry> page, int n) {
        for (int i = 0; i < n; i++) {
            PhoneLink.NotesEntry e = page.get(i);
            if (!e.text.trim().isEmpty()) traceFirstWord(e.snap);
        }
    }

    private void traceFirstWord(int snap) {
        PhoneLink l = host.link();
        if (l != null && l.firstWordShown(snap)) {
            // After this layout pass, when the words are actually on screen.
            live.post(() -> l.trace("first_word", 0, snap, ""));
        }
    }
}
