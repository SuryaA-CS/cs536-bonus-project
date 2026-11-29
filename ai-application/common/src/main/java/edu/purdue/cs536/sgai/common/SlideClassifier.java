package edu.purdue.cs536.sgai.common;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Decides from a photo's recognised text whether it shows new lecture material, so Claude is
 * only asked for notes when something new is being viewed.
 *
 * <ul>
 *   <li>{@link Kind#NO_SLIDE}: too little text (looking at a person, a laptop, a wall).</li>
 *   <li>{@link Kind#SAME}: the slide being viewed most recently.</li>
 *   <li>{@link Kind#UPDATED}: that slide plus new content (an animation build, more writing on
 *       a board). Claude writes notes only for what is new.</li>
 *   <li>{@link Kind#BACK}: an earlier slide (the lecturer went back).</li>
 *   <li>{@link Kind#NEW}: anything else.</li>
 * </ul>
 *
 * Photos of one slide differ a lot in their text: the glasses' crop cuts lines off at a
 * different point each time ("receives segment fr" / "fro" / "from"), and OCR misreads
 * letters differently ("recelves", "receves"). So words are compared fuzzily ({@link #like}),
 * and a photo is compared with <em>every</em> earlier photo of each slide (its
 * {@link Slide#texts}, including skipped ones) and matched by the best of them: a new photo
 * usually resembles the previous photo of the same slide closely even when it resembles the
 * first one only loosely.
 */
public final class SlideClassifier {
    public enum Kind { NEW, UPDATED, SAME, BACK, NO_SLIDE }

    /** Fewer distinct words than this: not a slide. */
    public static final int MIN_WORDS = 6;
    /**
     * Fuzzy Jaccard similarity to the best-matching earlier photo at or above which a photo
     * shows the same slide. In field data photos of one slide scored 0.45-0.9 against their
     * closest earlier photo, and different slides with a shared layout up to about 0.39.
     */
    public static final double SAME_SIMILARITY = 0.45;
    /** Share of the last noted version's words that must reappear for UPDATED. */
    public static final double UPDATED_CONTAINMENT = 0.75;
    /**
     * Words not seen in any earlier photo of the slide needed for UPDATED rather than SAME.
     * High enough that OCR misreads of an unchanged slide don't count as an update.
     */
    public static final int UPDATED_MIN_NEW_WORDS = 5;
    /** Earlier photos per slide to compare with (the most recent ones); bounds the work. */
    public static final int MAX_TEXTS_PER_SLIDE = 20;

    /** A slide already seen in this session: the photos that showed it. */
    public static final class Slide {
        /** Caller's reference (the snap number of the slide's latest notes). */
        public int ref;
        /** Text of the photo the latest notes were written from (UPDATED compares with it). */
        public String notedText;
        /** Text of every photo of this slide, oldest first (noted and skipped). */
        public final List<String> texts;

        public Slide(int ref, String notedText, List<String> texts) {
            this.ref = ref;
            this.notedText = notedText;
            this.texts = texts;
        }

        /** A slide noted from {@code texts[0]}, with any later photos of it. */
        public static Slide of(int ref, String... texts) {
            return new Slide(ref, texts[0], new ArrayList<>(Arrays.asList(texts)));
        }
    }

    /**
     * Rebuilds a session's slides from its classified snaps, fed in snap order: the input for
     * {@link #classify}. Every slide ever noted stays in the list, so going back to it (any
     * number of slides back) is recognised as {@link Kind#BACK}, and its later photos join it.
     */
    public static final class History {
        private final List<Slide> order = new ArrayList<>(); // most recently viewed last
        private final Map<Integer, Slide> bySeq = new HashMap<>();

        /**
         * @param seq    the snap's number
         * @param kind   what {@link #classify} decided for it
         * @param refSeq the snap number its result referred to ({@link Slide#ref}), for
         *               UPDATED / SAME / BACK
         * @param noted  it went to Claude and got (or is getting) notes
         * @param text   its recognised text
         */
        public void add(int seq, Kind kind, int refSeq, boolean noted, String text) {
            Slide slide;
            if (kind == Kind.NO_SLIDE || text == null) return;
            if (kind == Kind.NEW) {
                if (!noted) return; // failed, or Claude found nothing new: not a slide of its own
                slide = new Slide(seq, text, new ArrayList<>());
            } else {
                slide = bySeq.get(refSeq);
                if (slide == null) return;
                if (noted) { // notes written from this photo (an update, or a manual snap) are the latest
                    slide.ref = seq;
                    slide.notedText = text;
                }
                order.remove(slide);
            }
            slide.texts.add(text);
            bySeq.put(seq, slide);
            order.add(slide);
        }

        /** The slides, the most recently viewed last. */
        public List<Slide> slides() {
            return new ArrayList<>(order);
        }
    }

    public static final class Result {
        public final Kind kind;
        /** For SAME / UPDATED / BACK: index into the slides passed in; otherwise -1. */
        public final int matchIndex;
        /** Similarity to the matched (or best) earlier photo, 0..1. */
        public final double similarity;
        public final int words;

        Result(Kind kind, int matchIndex, double similarity, int words) {
            this.kind = kind;
            this.matchIndex = matchIndex;
            this.similarity = similarity;
            this.words = words;
        }

        @Override
        public String toString() {
            return kind + (matchIndex >= 0 ? " (match " + matchIndex + ")" : "")
                    + String.format(Locale.US, " sim=%.2f words=%d", similarity, words);
        }
    }

    private SlideClassifier() {}

    /**
     * @param text   recognised text of the new photo
     * @param slides slides seen so far in the session, the most recently viewed one last
     */
    public static Result classify(String text, List<Slide> slides) {
        Set<String> words = words(text);
        if (words.size() < MIN_WORDS) return new Result(Kind.NO_SLIDE, -1, 0, words.size());
        if (slides.isEmpty()) return new Result(Kind.NEW, -1, 0, words.size());

        double[] sims = new double[slides.size()];
        int best = 0;
        for (int i = 0; i < slides.size(); i++) {
            sims[i] = bestSimilarity(words, slides.get(i).texts);
            if (sims[i] >= sims[best]) best = i; // ties go to the more recent slide
        }

        // Checked before SAME: a build that adds one bullet keeps the slide very similar
        // overall, but the new bullet still needs notes.
        int last = slides.size() - 1;
        Slide current = slides.get(last);
        Set<String> noted = words(current.notedText);
        if (!noted.isEmpty() && matched(noted, words) >= UPDATED_CONTAINMENT * noted.size()
                && unmatched(words, allWords(current.texts)) >= UPDATED_MIN_NEW_WORDS) {
            return new Result(Kind.UPDATED, last, sims[last], words.size());
        }
        if (sims[best] >= SAME_SIMILARITY) {
            return new Result(best == last ? Kind.SAME : Kind.BACK, best, sims[best], words.size());
        }
        return new Result(Kind.NEW, -1, sims[best], words.size());
    }

    /** Lower-cased words of 2+ letters/digits, accents removed; numbers kept (slide numbers, formulas). */
    public static Set<String> words(String text) {
        Set<String> out = new HashSet<>();
        if (text == null) return out;
        String plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);
        for (String w : plain.split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 2) out.add(w);
        }
        return out;
    }

    /**
     * Whether two words are probably the same word in two photos: equal; one cut off at the
     * crop's edge (a prefix of 3+ letters); or one OCR misread (edit distance 1, or 2 for
     * words of 8+ letters).
     */
    static boolean like(String a, String b) {
        if (a.equals(b)) return true;
        String s = a.length() <= b.length() ? a : b;
        String l = s == a ? b : a;
        if (s.length() >= 3 && l.startsWith(s)) return true;
        if (s.length() < 4) return false;
        int cap = s.length() < 8 ? 1 : 2;
        return editDistance(a, b, cap) <= cap;
    }

    /** Fuzzy Jaccard similarity: words of each set with a like-word in the other. */
    static double similarity(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int m = Math.min(matched(a, b), matched(b, a));
        return m / (double) (a.size() + b.size() - m);
    }

    private static double bestSimilarity(Set<String> words, List<String> texts) {
        double best = 0;
        int from = Math.max(0, texts.size() - MAX_TEXTS_PER_SLIDE);
        for (int i = from; i < texts.size(); i++) best = Math.max(best, similarity(words, words(texts.get(i))));
        return best;
    }

    private static Set<String> allWords(List<String> texts) {
        Set<String> all = new HashSet<>();
        for (String t : texts) all.addAll(words(t));
        return all;
    }

    /** How many words of {@code a} have a like-word in {@code b}. */
    private static int matched(Set<String> a, Set<String> b) {
        int n = 0;
        for (String w : a) if (b.contains(w) || hasLike(w, b)) n++;
        return n;
    }

    private static int unmatched(Set<String> a, Set<String> b) {
        return a.size() - matched(a, b);
    }

    private static boolean hasLike(String w, Set<String> set) {
        for (String o : set) if (like(w, o)) return true;
        return false;
    }

    /** Levenshtein distance, or cap + 1 once it is known to exceed {@code cap}. */
    private static int editDistance(String a, String b, int cap) {
        if (Math.abs(a.length() - b.length()) > cap) return cap + 1;
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            int rowMin = i;
            for (int j = 1; j <= b.length(); j++) {
                int sub = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                cur[j] = Math.min(sub, Math.min(prev[j], cur[j - 1]) + 1);
                rowMin = Math.min(rowMin, cur[j]);
            }
            if (rowMin > cap) return cap + 1;
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
