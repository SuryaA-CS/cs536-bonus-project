package edu.purdue.cs536.sgai.glass;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

import edu.purdue.cs536.sgai.common.Link;

/**
 * The glasses' side of a Part C evaluation run: timestamped events (glasses clock, ms) for each
 * snap and voice request, from capture to the first word of the notes on screen, plus
 * clock-sync samples against the phone. Kept in memory and sent to the phone when the run's
 * session ends. Thread-safe.
 *
 * <p>Events ({@code id} = the glasses' snap number, {@code seq} = the phone's):
 * snap_taken, photo_ready, snap_sent, snap_received (id to seq), snap_result, voice_start,
 * voice_end, voice_final (id to seq), voice_failed, notes_start, first_word, notes_done,
 * notes_error.
 */
final class EvalTrace {
    final String run;
    final long startedMs = System.currentTimeMillis();
    /** The glasses app's own log goes with the trace, capped (it travels as one JSON line). */
    private static final int MAX_LOG_CHARS = 400_000;
    private final StringBuilder events = new StringBuilder("t_ms,event,id,seq,detail\n");
    private final StringBuilder clock = new StringBuilder("send_ms,phone_ms,recv_ms\n");
    /** Snaps whose notes started streaming and whose first word hasn't been shown yet. */
    private final Set<Integer> awaitingFirstWord = new HashSet<>();

    EvalTrace(String run) {
        this.run = run;
    }

    synchronized void event(String name, int id, int seq, String detail) {
        event(System.currentTimeMillis(), name, id, seq, detail);
    }

    synchronized void event(long tMs, String name, int id, int seq, String detail) {
        events.append(tMs).append(',').append(name).append(',').append(id).append(',').append(seq)
                .append(',').append(csv(detail)).append('\n');
    }

    /** A ping/pong exchange: sent and received on the glasses' clock, answered at phoneMs. */
    synchronized void clock(long sendMs, long phoneMs, long recvMs) {
        clock.append(sendMs).append(',').append(phoneMs).append(',').append(recvMs).append('\n');
    }

    synchronized void notesStarted(int seq) {
        awaitingFirstWord.add(seq);
        event("notes_start", 0, seq, "");
    }

    /** True once per snap: the first time its notes have text on screen. */
    synchronized boolean firstWordShown(int seq) {
        return awaitingFirstWord.remove(seq);
    }

    synchronized JSONObject toMessage() throws JSONException {
        return new JSONObject().put("type", Link.TYPE_EVAL_TRACE).put("run", run)
                .put("events", events.toString()).put("clock", clock.toString())
                .put("logcat", OwnLog.read(startedMs, MAX_LOG_CHARS));
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"").replace('\n', ' ') + '"';
    }
}
