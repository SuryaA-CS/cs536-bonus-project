package edu.purdue.cs536.sgai.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import edu.purdue.cs536.sgai.common.SlideClassifier.Kind;
import edu.purdue.cs536.sgai.common.SlideClassifier.Slide;
import java.util.List;
import org.junit.Test;

public class SlideClassifierTest {
    private static final String TCP = "TCP congestion control: additive increase multiplicative decrease. "
            + "cwnd grows by one MSS per RTT until loss is detected";
    private static final String TCP_OCR_NOISE = "TCP congestion contro1: additive increase, multiplicative decrease "
            + "cwnd grows by one MSS per RTT until loss is detected 12";
    private static final String TCP_BUILD = TCP + ". On timeout cwnd resets to 1 MSS and slow start begins again "
            + "with ssthresh set to half";
    private static final String ROUTING = "Routing algorithms: link state (Dijkstra) versus distance vector "
            + "(Bellman-Ford), convergence and count to infinity";

    // Real OCR of photos taken through the glasses at 2x zoom (lines cut off at the crop's edge).
    private static final String SENDER = "Transport Layer Actions / Sender / ispassed an application / layer message / determines segment / header fields values / cIeates segment / passes segment to IP";
    private static final String RECEIVER_1 = "Transport Layer Actions / Receiver: / recelves segment from / checks header values / exiracts applicatien-lay / message / •demultipleses message / to applcation via socke";
    private static final String RECEIVER_2 = "Transport Layer Actions / Receiver / receves segment from / checks header values / etracts application lar / message / • dernultiplexes messag / to application via sock";
    private static final String RECEIVER_3 = "Transport Layer Actions / Recever: / receves segment fr / checks header value / *extracts application- / message / • demutiplexes messa / to application via so";
    private static final String RECEIVER_4 = "Transport Layer Actions / Receiver: / receives segme nt fro / •checks header values / extracts application- / message / demutiplexes messa";
    private static final String VS_1 = "Transport vs. network layer servi / *network layer logical / communication between / hosts / *transport layer: logical / comnunication between / procec / he / 12 ki / lett / hou / . hos / pro";
    private static final String VS_2 = "Transpot vs. network layer serv / *network layer: logical / communication between / hosts / *transport layer: logical / communication between / h / 12 k / lett / ho / hos / pra";
    private static final String VS_3 = "Transpot vs. network layer se / *network layer: logical / communication between / hosts / transport layer: logical / Communirati / 12 k / let / ho / ho:";

    private static Kind kind(String text, Slide... slides) {
        return SlideClassifier.classify(text, List.of(slides)).kind;
    }

    @Test
    public void littleTextIsNoSlide() {
        assertEquals(Kind.NO_SLIDE, kind("EXIT"));
        assertEquals(Kind.NO_SLIDE, kind("", Slide.of(1, TCP)));
    }

    @Test
    public void firstSlideIsNew() {
        assertEquals(Kind.NEW, kind(TCP));
    }

    @Test
    public void sameSlideWithOcrNoiseIsSame() {
        SlideClassifier.Result r = SlideClassifier.classify(TCP_OCR_NOISE, List.of(Slide.of(1, TCP)));
        assertEquals(Kind.SAME, r.kind);
        assertEquals(0, r.matchIndex);
    }

    @Test
    public void animationBuildIsUpdated() {
        assertEquals(Kind.UPDATED, kind(TCP_BUILD, Slide.of(1, ROUTING), Slide.of(2, TCP)));
    }

    @Test
    public void oneAddedBulletIsUpdatedNotSame() {
        // Still very similar overall, but the new bullet must not be skipped.
        assertEquals(Kind.UPDATED, kind(TCP + ". Fast retransmit after three duplicate ACKs", Slide.of(1, TCP)));
    }

    @Test
    public void differentSlideIsNew() {
        assertEquals(Kind.NEW, kind(ROUTING, Slide.of(1, TCP)));
    }

    @Test
    public void earlierSlideIsBack() {
        SlideClassifier.Result r = SlideClassifier.classify(TCP_OCR_NOISE, List.of(Slide.of(1, TCP), Slide.of(2, ROUTING)));
        assertEquals(Kind.BACK, r.kind);
        assertEquals(0, r.matchIndex);
    }

    @Test
    public void croppedAndMisreadWordsStillMatch() {
        assertTrue(SlideClassifier.like("fro", "from"));            // cut off at the crop's edge
        assertTrue(SlideClassifier.like("recelves", "receives"));   // one letter misread
        assertTrue(SlideClassifier.like("demutiplexes", "demultiplexes"));
        assertFalse(SlideClassifier.like("sender", "segment"));
        assertFalse(SlideClassifier.like("ho", "hosts"));            // too short to trust
    }

    @Test
    public void fieldPhotosOfOneSlideAreSame() {
        // Each of these was sent to Claude as NEW by the exact-word comparison.
        Slide receiver = Slide.of(19, RECEIVER_1);
        assertEquals(Kind.SAME, kind(RECEIVER_2, Slide.of(16, SENDER), receiver));
        receiver.texts.add(RECEIVER_2);
        assertEquals(Kind.SAME, kind(RECEIVER_3, Slide.of(16, SENDER), receiver));
        receiver.texts.add(RECEIVER_3);
        assertEquals(Kind.SAME, kind(RECEIVER_4, Slide.of(16, SENDER), receiver));

        Slide vs = Slide.of(25, VS_1);
        assertEquals(Kind.SAME, kind(VS_2, vs));
        vs.texts.add(VS_2);
        assertEquals(Kind.SAME, kind(VS_3, vs));
    }

    @Test
    public void fieldSlidesWithTheSameLayoutStayDifferent() {
        // "Transport Layer Actions: Sender" vs "...: Receiver" share the title and many words.
        assertEquals(Kind.NEW, kind(RECEIVER_1, Slide.of(16, SENDER)));
        assertEquals(Kind.NEW, kind(VS_1, Slide.of(16, SENDER), Slide.of(19, RECEIVER_1, RECEIVER_2)));
    }

    /** Runs photos through classify + History exactly like the phone does; returns each decision. */
    private static List<Kind> lecture(String... photos) {
        SlideClassifier.History history = new SlideClassifier.History();
        List<Kind> kinds = new java.util.ArrayList<>();
        for (int seq = 1; seq <= photos.length; seq++) {
            List<Slide> slides = history.slides();
            SlideClassifier.Result r = SlideClassifier.classify(photos[seq - 1], slides);
            int ref = r.matchIndex >= 0 ? slides.get(r.matchIndex).ref : 0;
            boolean noted = r.kind == Kind.NEW || r.kind == Kind.UPDATED; // auto-snaps
            history.add(seq, r.kind, ref, noted, photos[seq - 1]);
            kinds.add(r.kind);
        }
        return kinds;
    }

    @Test
    public void goingBackSeveralSlidesIsRecognised() {
        assertEquals(List.of(Kind.NEW, Kind.NEW, Kind.SAME, Kind.NEW, Kind.SAME,
                        Kind.BACK,   // back one slide to Receiver
                        Kind.SAME,   // and staying there
                        Kind.BACK,   // forward again to the vs. slide
                        Kind.BACK),  // back two slides to Sender
                lecture(SENDER, RECEIVER_1, RECEIVER_2, VS_1, VS_2,
                        RECEIVER_3, RECEIVER_4, VS_3, SENDER));
    }

    @Test
    public void slidesFromLongAgoAreStillRemembered() {
        List<Kind> kinds = lecture(TCP, SENDER, RECEIVER_1, VS_1, ROUTING, TCP_OCR_NOISE);
        assertEquals(Kind.BACK, kinds.get(5));
    }

    @Test
    public void anUpdateAfterGoingBackIsNotedOnce() {
        // Back to TCP, where the lecturer now reveals another bullet: only that is noted.
        List<Kind> kinds = lecture(TCP, ROUTING, TCP_OCR_NOISE, TCP_BUILD, TCP_BUILD, ROUTING);
        assertEquals(List.of(Kind.NEW, Kind.NEW, Kind.BACK, Kind.UPDATED, Kind.SAME, Kind.BACK), kinds);
    }
}
