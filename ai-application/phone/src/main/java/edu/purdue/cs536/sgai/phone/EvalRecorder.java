package edu.purdue.cs536.sgai.phone;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.Set;

/**
 * The phone's side of a Part C evaluation run, written to {@code files/eval/<run>/} (the laptop
 * collector pulls it with "adb shell run-as"):
 * <ul>
 *   <li>{@code phone_events.csv}: timestamped events (phone clock, ms) per snap: received,
 *       slide check, notes start, first text sent to the glasses, done; and per voice request.</li>
 *   <li>{@code glasses_events.csv}, {@code glasses_clock.csv}: the glasses' trace, which they
 *       send when the run's session ends.</li>
 *   <li>{@code snaps.csv}: the run's snaps from the database (status, kind, tokens, latencies,
 *       and the request: model, thread mode, photos sent and their size).</li>
 * </ul>
 * Thread-safe.
 */
final class EvalRecorder {
    private static final String TAG = "SGAI.EvalRecorder";

    final String run;
    final File dir;
    final long startedMs = System.currentTimeMillis();
    private Writer events;
    private volatile boolean glassesTraceReceived;

    EvalRecorder(Context context, String run) throws IOException {
        this.run = run;
        dir = new File(context.getFilesDir(), "eval/" + run);
        deleteTree(dir); // a leftover from an earlier run with the same name
        if (!dir.mkdirs()) throw new IOException("could not create " + dir);
        events = new FileWriter(new File(dir, "phone_events.csv"));
        events.write("t_ms,event,seq,detail\n");
        events.flush();
    }

    synchronized void event(String name, int seq, String detail) {
        if (events == null) return;
        try {
            events.write(System.currentTimeMillis() + "," + name + "," + seq + "," + csv(detail) + "\n");
            events.flush();
        } catch (IOException e) {
            Log.w(TAG, "could not write event", e);
        }
    }

    /** The glasses' trace (an eval_trace message); appended if the run had several sessions. */
    synchronized void glassesTrace(JSONObject msg) {
        append(new File(dir, "glasses_events.csv"), msg.optString("events", ""));
        append(new File(dir, "glasses_clock.csv"), msg.optString("clock", ""));
        String log = msg.optString("logcat", "");
        if (!log.isEmpty()) appendRaw(new File(dir, "glasses_logcat.txt"), log);
        glassesTraceReceived = true;
    }

    boolean glassesTraceReceived() {
        return glassesTraceReceived;
    }

    /** Writes the snaps of the run's sessions, then closes the event log. */
    synchronized void finish(SessionStore store, Set<Long> sessionIds) {
        try (Writer w = new FileWriter(new File(dir, "snaps.csv"))) {
            w.write("session_id,seq,created_ms,trigger,status,kind,ref_seq,prompt,ocr_ms,first_token_ms,total_ms,"
                    + "input_tokens,output_tokens,cache_read_tokens,cache_write_tokens,notes_chars,error,"
                    + "model,thread_mode,request_images,request_kb\n");
            for (long id : sessionIds) {
                List<SessionStore.Snap> snaps = store.listSnaps(id);
                for (SessionStore.Snap s : snaps) {
                    w.write(id + "," + s.seq + "," + s.createdAt + "," + csv(s.trigger) + "," + csv(s.status) + ","
                            + csv(s.kind) + "," + s.refSeq + "," + csv(s.prompt) + "," + s.ocrMs + ","
                            + s.firstTokenMs + "," + s.totalMs + "," + s.inputTokens + "," + s.outputTokens + ","
                            + s.cacheReadTokens + "," + s.cacheWriteTokens + ","
                            + (s.notes == null ? 0 : s.notes.length()) + "," + csv(s.error) + ","
                            + csv(s.model) + "," + csv(s.threadMode) + "," + s.requestImages + "," + s.requestKb + "\n");
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "could not write snaps.csv", e);
        }
        event("trace_stop", 0, "");
        try {
            if (events != null) events.close();
        } catch (IOException ignored) {
        }
        events = null;
    }

    private static void appendRaw(File f, String text) {
        try (Writer w = new FileWriter(f, true)) {
            w.write(text);
        } catch (IOException e) {
            Log.w(TAG, "could not write " + f, e);
        }
    }

    /** Appends CSV text, keeping only one header line. */
    private static void append(File f, String csvText) {
        if (csvText.isEmpty()) return;
        boolean exists = f.exists() && f.length() > 0;
        String body = csvText;
        if (exists) {
            int nl = csvText.indexOf('\n');
            body = nl < 0 ? "" : csvText.substring(nl + 1);
        }
        try (Writer w = new FileWriter(f, true)) {
            w.write(body);
        } catch (IOException e) {
            Log.w(TAG, "could not write " + f, e);
        }
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"").replace('\n', ' ') + '"';
    }

    private static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
