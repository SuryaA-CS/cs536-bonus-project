package edu.purdue.cs536.sgai.phone;

import android.util.Base64;
import android.util.Log;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.Usage;

import edu.purdue.cs536.sgai.common.SlideClassifier;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Turns snapped photos into notes. Snaps are saved and queued immediately; one background
 * thread sends them to Claude in order, each as the next turn of the session's conversation
 * (so Claude sees earlier slides), and streams the reply through the {@link Listener}.
 *
 * <p>Voice requests (a photo plus the user's spoken words) skip the slide check and go to the
 * front of the queue. While the user is speaking the queue is {@link #hold held}, so the reply
 * to the voice request is the next note.
 *
 * <p>Each session runs on the model it was started with (Opus 5.5 or Sonnet 5.5), and with
 * message threads on, a request after the first sends only the new photo (BONUS-PartD; see
 * "message threads" below).
 *
 * <p>The conversation is rebuilt from the database for every request, byte-for-byte identical
 * to what was sent before (earlier photos, then each stored assistant message exactly as
 * Claude returned it). That keeps prompt caching effective and is required to continue a
 * session later: Claude's earlier turns carry thinking blocks that are only valid if the
 * history is replayed unchanged.
 */
final class NoteTaker {
    private static final String TAG = "SGAI.NoteTaker";

    /** Lower effort = notes start sooner. MEDIUM (the model default) or HIGH = deeper notes. */
    private static final OutputConfig.Effort EFFORT = OutputConfig.Effort.LOW;

    /** Notes in Markdown, shown in a panel across the bottom half of the glasses' display. */
    /** Claude's whole reply when a photo adds nothing; the phone then skips the snap. */
    private static final String NOTHING_NEW = "NOTHING NEW";
    private static final String NOTHING_NEW_LETTERS = "NOTHINGNEW";

    private static final String SYSTEM_PROMPT =
            "You are a lecture note-taker running on smart glasses. During a lecture the user "
            + "photographs what is in front of them (a slide, whiteboard, handout or screen) and "
            + "sends you the photo. For each photo, write concise study notes about its content: "
            + "the key points, definitions, formulas and conclusions, in your own clear words.\n\n"
            + "The notes appear in a panel across the bottom half of a small transparent display, "
            + "about 75 characters wide with about 10 lines visible at a time, and they stream in "
            + "as you write. The user should be able to read all the notes for one photo without "
            + "scrolling, so keep them to about 10 lines in total: be selective and terse. "
            + "Format them in Markdown:\n"
            + "- Start with the topic as one short bold line, e.g. **TCP congestion control**.\n"
            + "- Then bullet points starting with \"- \", sub-points indented by two spaces. "
            + "Usually 4-7 bullets of one line each; never more than about 9 lines after the topic.\n"
            + "- Use **bold** for key terms and *italics* for definitions or emphasis, sparingly. "
            + "Use `code` for code, commands or identifiers.\n"
            + "- Write formulas in plain text, e.g. throughput = window / RTT.\n"
            + "- Never break a line inside a sentence or bullet; the display wraps text itself.\n"
            + "- No tables, links, images or # headings.\n"
            + "- Earlier photos in this conversation are earlier slides of the same lecture: don't "
            + "repeat points you already covered; add what is new and connect it to earlier slides "
            + "when that helps.\n"
            + "- If the photo shows a slide you already took notes on and nothing substantive is new "
            + "(the same slide again, perhaps from another angle or partly cut off, or an earlier "
            + "slide the lecturer went back to), reply with "
            + "exactly " + NOTHING_NEW + " and nothing else.\n"
            + "- Some photos come with a spoken request from the user (it says so, with their words "
            + "transcribed by speech recognition, which may contain errors). Then do what they ask "
            + "about what the photo shows (explain, summarize, give an example, quiz them...) "
            + "instead of the usual notes, in the same format and length unless they ask for more.\n"
            + "- If the photo shows nothing readable or lecture-related (blurry, dark, a person, "
            + "a wall), reply with one short line saying so and suggest retaking it.";


    interface Listener {
        /**
         * The slide check decided about a snap (slide-check thread). {@code sentToClaude} false =
         * skipped; {@code message} is a short summary for the glasses ("Same slide, skipped").
         */
        void onSlideChecked(SessionStore.Snap snap, boolean sentToClaude, String message);

        /** The remaining callbacks run on the note-taker thread. */
        void onNotesStart(SessionStore.Snap snap, int queued);

        void onNotesDelta(SessionStore.Snap snap, String text);

        void onNotesDone(SessionStore.Snap snap);

        void onNotesError(SessionStore.Snap snap, String message);
    }

    private final SessionStore store;
    private final ClaudeAccount account;
    private final Listener listener;
    /** Snaps waiting for Claude, next first. Guarded by itself. */
    private final ArrayDeque<SessionStore.Snap> queue = new ArrayDeque<>();
    private boolean held; // guarded by queue
    private final Thread worker = new Thread(this::work, "note-taker");
    /** Reads each photo's text and decides whether it is new material, before anything goes to Claude. */
    private final ExecutorService checker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "slide-check");
        t.setDaemon(true);
        return t;
    });
    private final TextReader textReader = new TextReader();

    NoteTaker(SessionStore store, ClaudeAccount account, Listener listener) {
        this.store = store;
        this.account = account;
        this.listener = listener;
        worker.setDaemon(true);
        worker.start();
    }

    /** Snaps received but not yet being answered. */
    int queued() {
        synchronized (queue) {
            return queue.size();
        }
    }

    /**
     * Holds the queue (true) while the user is recording a voice request, so no other snap's
     * notes start before its reply; a snap already being answered finishes.
     */
    void hold(boolean hold) {
        synchronized (queue) {
            held = hold;
            queue.notifyAll();
        }
    }

    private void enqueue(SessionStore.Snap snap, boolean first) {
        synchronized (queue) {
            if (first) queue.addFirst(snap); else queue.addLast(snap);
            queue.notifyAll();
        }
    }

    private void work() {
        while (true) {
            SessionStore.Snap next;
            int behind;
            synchronized (queue) {
                try {
                    while (held || queue.isEmpty()) queue.wait();
                } catch (InterruptedException e) {
                    return; // shutdown
                }
                next = queue.pollFirst();
                behind = queue.size();
            }
            process(next, behind);
        }
    }

    /**
     * Saves the photo and records the snap, then checks its text: new material goes to Claude,
     * an auto-snap of something already noted (or of no slide at all) is skipped.
     */
    SessionStore.Snap submit(long sessionId, byte[] jpeg, boolean auto) throws IOException {
        SessionStore.Snap snap = store.addSnap(sessionId, saveJpeg(sessionId, jpeg), auto ? "auto" : "manual");
        checker.execute(() -> check(snap));
        return snap;
    }

    /** Saves the photo of a voice request; it waits for {@link #submitVoice} with the words. */
    SessionStore.Snap addVoiceSnap(long sessionId, byte[] jpeg) throws IOException {
        return store.addSnap(sessionId, saveJpeg(sessionId, jpeg), "voice");
    }

    /** Sends a voice request (its photo plus the transcribed words) to Claude next. */
    void submitVoice(SessionStore.Snap snap, String prompt) {
        store.setPrompt(snap, prompt);
        Log.i(TAG, "snap " + snap.seq + " (voice): \"" + prompt + "\"");
        enqueue(snap, true);
    }

    private String saveJpeg(long sessionId, byte[] jpeg) throws IOException {
        File file = new File(store.imageDir(sessionId), "snap-" + System.currentTimeMillis() + ".jpg");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(jpeg);
        }
        return file.getPath();
    }

    void shutdown() {
        checker.shutdownNow();
        worker.interrupt();
        textReader.close();
    }

    private void check(SessionStore.Snap snap) {
        long started = System.currentTimeMillis();
        String text;
        try {
            text = textReader.read(new File(snap.imagePath));
        } catch (IOException e) {
            Log.w(TAG, "text recognition failed for snap " + snap.seq, e);
            text = "";
        }
        snap.ocrMs = System.currentTimeMillis() - started;
        snap.ocrText = text;

        List<SlideClassifier.Slide> slides = store.slides(snap.sessionId);
        SlideClassifier.Result r = SlideClassifier.classify(text, slides);
        snap.kind = r.kind.name();
        snap.refSeq = r.matchIndex >= 0 ? slides.get(r.matchIndex).ref : 0;

        boolean manual = !"auto".equals(snap.trigger);
        // Manual snaps always get notes (the user asked); auto-snaps only for new material.
        boolean send = manual || r.kind == SlideClassifier.Kind.NEW || r.kind == SlideClassifier.Kind.UPDATED;
        store.setSlideCheck(snap, !send);
        String message = describe(r.kind, snap.refSeq, send, manual);
        Log.i(TAG, "snap " + snap.seq + " (" + snap.trigger + "): " + r + ", ocr " + snap.ocrMs + " ms -> " + message);
        listener.onSlideChecked(snap, send, message);
        if (send) enqueue(snap, false);
    }

    private static String describe(SlideClassifier.Kind kind, int ref, boolean send, boolean manual) {
        switch (kind) {
            case NEW:
                return "New slide: writing notes";
            case UPDATED:
                return "Slide " + ref + " updated: noting what's new";
            case SAME:
                return send ? "Same as snap " + ref + ", noting anyway" : "Same slide, skipped";
            case BACK:
                return send ? "Back to snap " + ref + ", noting anyway" : "Back to snap " + ref + ", skipped";
            default:
                return send ? "No slide text found, noting anyway" : "No slide in view, skipped";
        }
    }

    /**
     * Streams one snap's notes. For an auto-snap the first words are held back until they can't
     * be {@link #NOTHING_NEW} (a word or two), so a "nothing new" reply never shows up as notes.
     * Manual snaps always get notes.
     */
    private void process(SessionStore.Snap snap, int queuedBehind) {
        boolean[] shown = {false};
        Runnable show = () -> {
            if (shown[0]) return;
            shown[0] = true;
            listener.onNotesStart(snap, queuedBehind);
            if (snap.notes != null && !snap.notes.isEmpty()) listener.onNotesDelta(snap, snap.notes);
        };
        if (!"auto".equals(snap.trigger)) show.run();
        AnthropicClient client = account.client();
        if (client == null) {
            show.run();
            fail(snap, "Not connected to Claude.");
            return;
        }
        long started = System.currentTimeMillis(); // includes a thread continue that had to be replayed
        String model = store.sessionModel(snap.sessionId);
        StringBuilder notes = new StringBuilder();
        long[] firstTokenAt = {0};
        MessageAccumulator accumulator = null;
        Request request = null;
        try {
            for (int attempt = 0; ; attempt++) {
                // Plan this attempt: continue the thread, (re)create it, or send without one.
                ThreadPlan plan = planThread(snap, attempt > 0 && request != null && "continue".equals(request.mode));
                request = buildRequest(snap, model, plan);
                snap.model = model;
                snap.threadMode = request.mode;
                snap.requestImages = request.images;
                snap.requestKb = (request.base64Bytes + 1023) / 1024;
                MessageAccumulator acc = MessageAccumulator.create();
                try (StreamResponse<RawMessageStreamEvent> stream = client.messages().createStreaming(request.params)) {
                    stream.stream().forEach(event -> {
                        acc.accumulate(event);
                        event.contentBlockDelta()
                                .flatMap(d -> d.delta().text())
                                .ifPresent(delta -> {
                                    if (firstTokenAt[0] == 0) firstTokenAt[0] = System.currentTimeMillis();
                                    notes.append(delta.text());
                                    snap.notes = notes.toString();
                                    if (shown[0]) {
                                        listener.onNotesDelta(snap, delta.text());
                                    } else if (!couldBeNothingNew(notes)) {
                                        show.run();
                                    }
                                });
                    });
                    accumulator = acc;
                    break;
                } catch (AnthropicServiceException e) {
                    // Thread errors come before the model runs: nothing was shown or billed.
                    String code = threadErrorCode(e);
                    if (code == null || attempt > 0 || notes.length() > 0) throw e;
                    Log.i(TAG, "snap " + snap.seq + ": thread " + request.mode + " refused (" + code + "), resending");
                    if ("thread_unsupported_request".equals(code)) threadsUnsupported = true;
                    resetThread();
                }
            }
        } catch (RateLimitException e) {
            resetThread();
            show.run();
            fail(snap, "Claude is rate-limiting this key. Snap again in a minute.");
            return;
        } catch (AnthropicServiceException e) {
            Log.e(TAG, "API error", e);
            resetThread();
            show.run();
            fail(snap, "Claude API error (HTTP " + e.statusCode() + ").");
            return;
        } catch (AnthropicIoException e) {
            resetThread();
            show.run();
            fail(snap, "Lost the connection to Claude. Check the phone's internet.");
            return;
        } catch (RuntimeException e) {
            Log.e(TAG, "request failed", e);
            resetThread();
            show.run();
            fail(snap, "Couldn't get notes: " + e.getMessage());
            return;
        }

        Message message = accumulator.message();
        if (message.stopReason().map(StopReason.REFUSAL::equals).orElse(false)) {
            resetThread(); // a refused turn must not be continued
            show.run();
            fail(snap, "Claude declined to take notes on this photo.");
            return;
        }
        snap.notes = notes.toString().trim();
        snap.assistantJson = assistantJson(message);
        Usage usage = message.usage();
        snap.inputTokens = usage.inputTokens();
        snap.outputTokens = usage.outputTokens();
        snap.cacheReadTokens = usage.cacheReadInputTokens().orElse(0L);
        snap.cacheWriteTokens = usage.cacheCreationInputTokens().orElse(0L);
        snap.firstTokenMs = firstTokenAt[0] == 0 ? 0 : firstTokenAt[0] - started;
        snap.totalMs = System.currentTimeMillis() - started;
        if (!shown[0] && isNothingNew(snap.notes)) {
            // The thread now holds a turn the stored conversation leaves out: start a new one next time.
            resetThread();
            store.completeAsNothingNew(snap);
            Log.i(TAG, "snap " + snap.seq + ": Claude found nothing new, skipped (" + snap.totalMs + " ms)");
            listener.onSlideChecked(snap, false, "Nothing new on this slide, skipped");
            return;
        }
        show.run();
        store.completeSnap(snap);
        rememberThread(snap, request, message);
        Log.i(TAG, "snap " + snap.seq + ": first text " + snap.firstTokenMs + " ms, total " + snap.totalMs
                + " ms, tokens in " + snap.inputTokens + " (+" + snap.cacheReadTokens + " cached) out "
                + snap.outputTokens + ", " + ClaudeAccount.shortName(model) + ", thread " + request.mode
                + ", " + request.images + " photo(s) " + snap.requestKb + " KB");
        listener.onNotesDone(snap);
    }

    private static String letters(CharSequence text) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetter(c)) b.append(Character.toUpperCase(c));
        }
        return b.toString();
    }

    /** The reply so far may still turn out to be the NOTHING NEW marker. */
    private static boolean couldBeNothingNew(CharSequence reply) {
        String l = letters(reply);
        return l.length() <= NOTHING_NEW_LETTERS.length() ? NOTHING_NEW_LETTERS.startsWith(l) : isNothingNew(l);
    }

    /** The whole reply is the marker (allowing punctuation, Markdown or a stray word around it). */
    private static boolean isNothingNew(String reply) {
        String l = letters(reply);
        return l.startsWith(NOTHING_NEW_LETTERS) && l.length() <= NOTHING_NEW_LETTERS.length() + 4;
    }

    private void fail(SessionStore.Snap snap, String message) {
        store.failSnap(snap, message);
        listener.onNotesError(snap, message);
    }

    // ---- message threads (BONUS-PartD) ----
    //
    // With threads on, the API keeps the conversation for a few minutes, so a request after the
    // first sends only the new photo instead of every earlier one. The database stays the source
    // of truth: a thread is continued only when its last turn is exactly the last completed snap
    // of the conversation we would send; otherwise (another session, a skipped or failed turn, a
    // fallback-model reply, the API lost the thread) the whole conversation goes in a new thread.
    // All fields the API holds fixed in a thread (model, effort, cache_control, betas, fallbacks)
    // are the same on every request of a session.

    private static final String BETA_FALLBACK = "server-side-fallback-2026-07-01";
    private static final String BETA_THREADS = "message-threads-2026-08-12";

    /** Threads on/off (switch on the phone); read for each request. */
    private volatile boolean threadsEnabled;
    // Thread state: touched only on the note-taker thread.
    private long threadSession; // 0 = no thread
    private String threadLastId; // response id to continue from
    private int threadLastSeq; // the snap whose reply that is
    private long threadLastAt; // when that reply finished
    /**
     * The API drops a thread 5 minutes after its last request; past this, start a new one rather
     * than spend a round trip on a continue it will refuse.
     */
    private static final long THREAD_IDLE_MS = 4 * 60_000 + 30_000;
    /** The API refused threads (e.g. an organization setting): send without them from now on. */
    private boolean threadsUnsupported;

    void setThreadsEnabled(boolean on) {
        threadsEnabled = on;
    }

    private static final class ThreadPlan {
        final String mode; // off / create / continue / replay / unthreaded
        final String previousId; // continue only

        ThreadPlan(String mode, String previousId) {
            this.mode = mode;
            this.previousId = previousId;
        }
    }

    private static final class Request {
        final MessageCreateParams params;
        final String mode;
        final int images;
        final long base64Bytes;

        Request(MessageCreateParams params, String mode, int images, long base64Bytes) {
            this.params = params;
            this.mode = mode;
            this.images = images;
            this.base64Bytes = base64Bytes;
        }
    }

    /** {@code afterFailedContinue}: the API couldn't continue the thread, so send everything again. */
    private ThreadPlan planThread(SessionStore.Snap current, boolean afterFailedContinue) {
        if (!threadsEnabled) return new ThreadPlan("off", null);
        if (threadsUnsupported) return new ThreadPlan("unthreaded", null);
        if (afterFailedContinue) return new ThreadPlan("replay", null);
        SessionStore.Snap last = lastCompletedBefore(current);
        if (threadLastId != null && threadSession == current.sessionId && last != null && last.seq == threadLastSeq
                && System.currentTimeMillis() - threadLastAt < THREAD_IDLE_MS) {
            return new ThreadPlan("continue", threadLastId);
        }
        return new ThreadPlan("create", null);
    }

    private SessionStore.Snap lastCompletedBefore(SessionStore.Snap current) {
        SessionStore.Snap last = null;
        for (SessionStore.Snap s : store.listSnaps(current.sessionId)) {
            if (s.seq >= current.seq) break;
            if (SessionStore.DONE.equals(s.status)) last = s;
        }
        return last;
    }

    /** After a completed snap: its reply is the thread's latest turn, if the API stored it. */
    private void rememberThread(SessionStore.Snap snap, Request request, Message message) {
        boolean threaded = "create".equals(request.mode) || "continue".equals(request.mode) || "replay".equals(request.mode);
        if (!threaded || answeredByFallback(message)) {
            resetThread(); // a fallback model's reply isn't stored in the thread
            return;
        }
        threadSession = snap.sessionId;
        threadLastId = message.id();
        threadLastSeq = snap.seq;
        threadLastAt = System.currentTimeMillis();
    }

    private void resetThread() {
        threadSession = 0;
        threadLastId = null;
        threadLastSeq = 0;
    }

    /** usage.iterations has a fallback_message entry when a server-side fallback model wrote the reply. */
    private static boolean answeredByFallback(Message message) {
        JsonValue iterations = message.usage()._additionalProperties().get("iterations");
        if (iterations == null) return false;
        try {
            return ObjectMappers.jsonMapper().writeValueAsString(iterations).contains("fallback_message");
        } catch (IOException e) {
            return true; // unknown: don't risk continuing a thread the API didn't store
        }
    }

    /** error.details.error_code of a thread error (thread_not_found, ...), else null. */
    private static String threadErrorCode(AnthropicServiceException e) {
        if (e.statusCode() != 400 && e.statusCode() != 404) return null;
        try {
            JSONObject body = new JSONObject(ObjectMappers.jsonMapper().writeValueAsString(e.body()));
            JSONObject details = body.optJSONObject("error") == null ? null
                    : body.optJSONObject("error").optJSONObject("details");
            String code = details == null ? "" : details.optString("error_code", "");
            switch (code) {
                case "thread_not_found":
                case "thread_already_continued":
                case "thread_continue_in_flight":
                case "thread_fingerprint_mismatch":
                case "thread_unsupported_request":
                    return code;
                default:
                    return null;
            }
        } catch (IOException | JSONException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * The request for a snap: the session so far (completed snaps only) plus the new photo, or,
     * continuing a thread, only the new photo.
     */
    private Request buildRequest(SessionStore.Snap current, String model, ThreadPlan plan) throws RuntimeException {
        boolean threaded = !"off".equals(plan.mode) && !"unthreaded".equals(plan.mode);
        boolean continuing = "continue".equals(plan.mode);
        MessageCreateParams.Builder b = MessageCreateParams.builder()
                .model(model)
                .maxTokens(64000L)
                .outputConfig(OutputConfig.builder().effort(EFFORT).build())
                // Cache the growing history; each snap re-sends all earlier photos (unless continuing a thread).
                .cacheControl(CacheControlEphemeral.builder().build())
                // If a safety classifier declines, retry server-side on Anthropic's recommended model.
                .putAdditionalHeader("anthropic-beta", threaded ? BETA_FALLBACK + "," + BETA_THREADS : BETA_FALLBACK)
                .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
        if (!continuing) b.system(SYSTEM_PROMPT); // a thread keeps the system prompt it was created with
        if (threaded) {
            Map<String, Object> thread = new LinkedHashMap<>();
            thread.put("type", continuing ? "continue" : "create");
            if (continuing) thread.put("previous_message_id", plan.previousId);
            b.putAdditionalBodyProperty("thread", JsonValue.from(thread));
        }
        int images = 0;
        long bytes = 0;
        if (!continuing) {
            for (SessionStore.Snap s : store.listSnaps(current.sessionId)) {
                if (s.seq >= current.seq) break;
                if (!SessionStore.DONE.equals(s.status)) continue; // keep user/assistant turns paired
                b.addUserMessageOfContentBlockParams(userTurn(s));
                b.addMessage(assistantTurn(s));
                images++;
                bytes += base64Size(s);
            }
        }
        b.addUserMessageOfContentBlockParams(userTurn(current));
        images++;
        bytes += base64Size(current);
        return new Request(b.build(), plan.mode, images, bytes);
    }

    private static long base64Size(SessionStore.Snap s) {
        return (new File(s.imagePath).length() + 2) / 3 * 4;
    }

    private static List<ContentBlockParam> userTurn(SessionStore.Snap s) {
        byte[] jpeg;
        try {
            jpeg = Files.readAllBytes(new File(s.imagePath).toPath());
        } catch (IOException e) {
            throw new IllegalStateException("photo for snap " + s.seq + " is missing", e);
        }
        List<ContentBlockParam> blocks = new ArrayList<>();
        blocks.add(ContentBlockParam.ofImage(Base64ImageSource.builder()
                .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG)
                .data(Base64.encodeToString(jpeg, Base64.NO_WRAP))
                .build()));
        // Derived from stored values only, so the text is identical every time it is re-sent.
        String time = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(s.createdAt));
        String text = "Snap " + s.seq + ", taken at " + time + ".";
        boolean manual = "manual".equals(s.trigger);
        if ("UPDATED".equals(s.kind) && s.refSeq > 0) {
            text += " This photo shows the slide from snap " + s.refSeq + " with new content added."
                    + " Write notes only for what is new (no repeated topic line or earlier points).";
            if (!manual) text += " If nothing substantive is new, reply with exactly " + NOTHING_NEW + ".";
        }
        if ("voice".equals(s.trigger) && s.prompt != null) {
            text += " The user took this photo and asked, by voice: \"" + s.prompt + "\"";
        }
        if (manual) {
            text += " The user took this photo by hand to get notes on it: always write notes, even if"
                    + " it repeats an earlier slide (a brief recap is fine then); never reply " + NOTHING_NEW + ".";
        }
        blocks.add(ContentBlockParam.ofText(text));
        return blocks;
    }

    private static MessageParam assistantTurn(SessionStore.Snap s) {
        if (s.assistantJson != null) {
            try {
                return ObjectMappers.jsonMapper().readValue(s.assistantJson, MessageParam.class);
            } catch (IOException e) {
                Log.w(TAG, "stored assistant message unreadable; using its text", e);
            }
        }
        return MessageParam.ofAssistant(s.notes);
    }

    /** The assistant message exactly as returned (including thinking blocks), as JSON. */
    private static String assistantJson(Message message) {
        try {
            return ObjectMappers.jsonMapper().writeValueAsString(message.toParam());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "could not serialize assistant message; only its text will be replayed", e);
            return null;
        }
    }
}
