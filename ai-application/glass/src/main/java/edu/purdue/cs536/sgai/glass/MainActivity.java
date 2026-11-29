package edu.purdue.cs536.sgai.glass;

import android.Manifest;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaActionSound;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.purdue.cs536.sgai.common.Link;
import edu.purdue.cs536.sgai.common.ViewChangeDetector;

/**
 * Glasses UI. Connects to the phone app as soon as it is opened. Without a session it shows
 * the connection status; during a session (started on the phone) it shows the AI notes as they
 * stream in and a "Snap" button: tapping the side of the glasses takes a photo and sends it to
 * the phone, which asks Claude for notes. A long-press on the right temple asks Claude by voice:
 * it takes a photo and records the user's question (red dot and timer at the top right) until a
 * second long-press, 10 s of silence, or 30 s; the phone transcribes it as it streams in.
 *
 * <p>Optional extra: {@code --es host <phone-ip>} skips discovery.
 */
public class MainActivity extends Activity {
    private static final String TAG = "SGAI.GlassActivity";
    private static final int GREEN = Color.rgb(120, 255, 160);
    /** Secondary text in the white notes panel (headings, status). */
    private static final int PANEL_GREY = Color.rgb(110, 110, 110);
    private static final int ERROR_RED = Color.rgb(190, 30, 30);
    /**
     * Notes text size in the panel. Small enough that one slide's notes (~10 lines) fit in the
     * bottom half without scrolling; raise it if it's hard to read on the lenses.
     */
    private static final int NOTES_TEXT_SP = 11;
    private static final int REQUEST_PERMISSIONS = 1;
    /** A long-press on the right temple touchpad (INMO key code, delivered when the press registers). */
    private static final int KEYCODE_TEMPLE_LONG_PRESS = 289;
    private static final int RECORDING_RED = Color.rgb(255, 45, 45);
    private static final long SNAP_DEBOUNCE_MS = 700;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    /** Voice request messages and audio, in order. */
    private final ExecutorService audioSender = Executors.newSingleThreadExecutor();
    private final MediaActionSound cue = new MediaActionSound();
    /** The voice request being recorded, or null. UI thread. */
    private VoiceRecorder recorder;
    private int voiceId;
    private long voiceStartedAt;
    private PhoneLink link;
    private SnapCamera camera;
    private GestureDetector taps;
    private int snapCounter;
    private long lastSnapAt;
    private String snapStatus = "";
    /** Auto-snap: watches the camera preview for a steady view of something new. */
    private final ViewChangeDetector detector = new ViewChangeDetector();
    private long lastDetectorLog;
    private boolean wasInSession;
    private String shownResult = "";
    /** Newest snap on the notes page. */
    private int shownSnap;
    /** Keep the newest (bottom) notes in view; off while the user has scrolled back to read. */
    private boolean followNotes = true;

    private LinearLayout idleView;
    private TextView status;
    private TextView hint;
    private LinearLayout sessionView;
    private TextView header;
    private ScrollView notesScroll;
    private TextView notesText;
    /** The note being written (revealed smoothly); notesText holds the finished notes. */
    private TextView notesLive;
    private LinearLayout notesContent;
    private NotesPage notesPage;
    /** The smooth page is what's drawn (so switching back to the default can reset it). */
    private boolean smoothShown;
    /** A redraw is already scheduled: phone messages arriving meanwhile share it. */
    private final java.util.concurrent.atomic.AtomicBoolean renderPending = new java.util.concurrent.atomic.AtomicBoolean();
    private TextView footer;
    private Button snapButton;
    private LinearLayout recIndicator;
    private TextView recTimer;
    private TextView recTranscript;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // INMO's power manager force-stops apps while the display sleeps; stay awake while open.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        camera = new SnapCamera(this);
        camera.setFrameListener(this::onPreviewFrame);
        cue.load(MediaActionSound.START_VIDEO_RECORDING);
        cue.load(MediaActionSound.STOP_VIDEO_RECORDING);
        taps = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (recorder != null) return true; // taps don't end a recording; a long-press does
                return trySnap("tap");
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                // The temple touchpad is a strip: a swipe along it moves mostly in x.
                float delta = Math.abs(dx) > Math.abs(dy) ? dx : dy;
                scrollNotesBy((int) (delta * 2));
                return true;
            }
        });
        buildViews();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!camera.hasPermission() || !hasMicPermission()) {
            requestPermissions(new String[] {Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO},
                    REQUEST_PERMISSIONS);
        }
        RememberedPhone.applyIntent(this, getIntent()); // --es host / --ez forget_host
        link = new PhoneLink(this, getIntent().getStringExtra("host"), this::scheduleRender);
        link.start();
        render();
    }

    @Override
    protected void onStop() {
        if (recorder != null) recorder.stop("closed");
        link.stop();
        link = null;
        camera.close();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        sender.shutdownNow();
        audioSender.shutdownNow();
        cue.release();
        super.onDestroy();
    }

    // ---- input: a tap on the glasses' temple touchpad ----

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getRepeatCount() == 0) {
            // Logged so the touchpad's key mapping can be checked: adb logcat -s SGAI.GlassActivity
            Log.i(TAG, "key " + KeyEvent.keyCodeToString(code) + " (" + code + ") "
                    + (event.getAction() == KeyEvent.ACTION_DOWN ? "down" : "up")
                    + " from " + (event.getDevice() != null ? event.getDevice().getName() : "?")
                    + " held " + (event.getEventTime() - event.getDownTime()) + " ms");
        }
        if (code == KEYCODE_TEMPLE_LONG_PRESS && sessionActive() && !fromLeftTemple(event)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (recorder != null) recorder.stop("press"); else startVoice();
            }
            return true;
        }
        if (isSnapKey(code) && sessionActive()) {
            // Ignored while recording: only a second long-press ends it (a stray tap shouldn't).
            if (event.getAction() == KeyEvent.ACTION_UP && recorder == null) trySnap(KeyEvent.keyCodeToString(code));
            return true;
        }
        int scroll = scrollDirection(code);
        if (scroll != 0 && sessionActive()) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                scrollNotesBy(scroll * (int) (notesScroll.getHeight() * 0.6f));
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * Temple swipes: +1 scrolls towards newer notes (down), -1 back up, 0 = not a scroll key.
     * On the INMO Air2, temple swipes arrive as D-pad keys (both up/down and left/right occur
     * depending on the gesture); flip the signs here if the direction feels reversed.
     */
    private static int scrollDirection(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return 1;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_PAGE_UP:
                return -1;
            default:
                return 0;
        }
    }

    private void scrollNotesBy(int dy) {
        if (dy < 0) followNotes = false; // reading back: don't jump to new text
        notesScroll.smoothScrollBy(0, dy);
        notesScroll.postDelayed(() -> { // after the smooth scroll settles
            if (!notesScroll.canScrollVertically(1)) followNotes = true; // back at the newest notes
            updateScrollHint();
        }, 350);
    }

    /** Footer: snap status, or which way there is more to read. */
    private void updateScrollHint() {
        if (!snapStatus.isEmpty()) {
            footer.setText(snapStatus);
        } else if (notesScroll.canScrollVertically(1)) {
            footer.setText("\u25bc swipe down for newest");
        } else if (notesScroll.canScrollVertically(-1)) {
            footer.setText("\u25b2 swipe up for earlier notes");
        } else {
            footer.setText("");
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (sessionActive()) {
            taps.onTouchEvent(ev);
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    /** A single tap on either temple touchpad of the INMO Air2 arrives as KEYCODE_ENTER. */
    private static boolean isSnapKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_CAMERA:
            case KeyEvent.KEYCODE_SPACE:
                return true;
            default:
                return false;
        }
    }

    /** The Air2 has a touchpad on each temple ("goodix_ts_left" / "goodix_ts_right"). */
    private static boolean fromLeftTemple(KeyEvent event) {
        return event.getDevice() != null && event.getDevice().getName().contains("left");
    }

    private boolean hasMicPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean sessionActive() {
        PhoneLink l = link;
        return l != null && l.status() == PhoneLink.Status.CONNECTED && l.sessionActive();
    }

    // ---- snapping ----

    /** Camera thread, every preview frame during a session. */
    private void onPreviewFrame(int[] thumb, long timeMs) {
        PhoneLink l = link;
        if (l == null || !sessionActive() || !l.sessionAuto() || recorder != null) return; // paused while asking
        boolean snapNow = detector.onFrame(thumb, timeMs);
        if (timeMs - lastDetectorLog > 3000) { // for tuning ViewChangeDetector's thresholds
            lastDetectorLog = timeMs;
            Log.d(TAG, "auto-snap detector: " + detector.debugState());
        }
        if (snapNow) ui.post(() -> trySnap("auto"));
    }

    private boolean trySnap(String trigger) {
        long now = System.currentTimeMillis();
        if (now - lastSnapAt < SNAP_DEBOUNCE_MS) return true;
        lastSnapAt = now;
        if (!camera.hasPermission()) {
            snapStatus = "No camera permission";
        } else if (!camera.isReady()) {
            snapStatus = "Camera starting... try again";
        } else {
            int id = ++snapCounter;
            boolean auto = "auto".equals(trigger);
            Log.i(TAG, "snap " + id + " (" + trigger + ")");
            flashButton();
            detector.snapped(android.os.SystemClock.elapsedRealtime()); // manual snaps count too
            PhoneLink tl = link;
            if (tl != null) tl.trace("snap_taken", id, 0, auto ? "auto" : "manual");
            boolean started = camera.snap((jpeg, w, h) -> {
                PhoneLink l = link;
                if (jpeg == null) {
                    if (l != null) l.trace("photo_failed", id, 0, "");
                    setSnapStatus("Photo failed. Tap to retry.");
                    return;
                }
                if (l != null) l.trace("photo_ready", id, 0, String.valueOf(jpeg.length));
                setSnapStatus(auto ? "Auto-snap: checking..." : "Sending photo...");
                sender.execute(() -> {
                    PhotoCompressor.Result photo = maybeCompress(l, id, jpeg, w, h);
                    boolean sent = l != null && l.sendSnap(id, photo.jpeg, photo.width, photo.height, auto);
                    if (l != null) l.trace("snap_sent", id, 0, sent ? "ok" : "failed");
                    Log.i(TAG, "snap " + id + ": " + photo.jpeg.length + " bytes " + (sent ? "sent" : "NOT sent"));
                    setSnapStatus(sent ? "Photo sent"
                            : l != null && !l.sessionActive() ? "Not sent: the session ended" : "Not sent: phone disconnected");
                });
            }, !auto); // automatic snaps are silent
            snapStatus = started ? (auto ? "Auto-snap" : "Snap!") : "Camera not ready";
        }
        render();
        return true;
    }

    /**
     * BONUS-PartD "Compress": with the phone's switch on, shrinks the photo before upload and
     * traces "photo_compressed" (bytes before, bytes after, ms spent). Runs on the sender thread.
     */
    private static PhotoCompressor.Result maybeCompress(PhoneLink l, int id, byte[] jpeg, int w, int h) {
        if (l == null || !l.sessionCompress()) return new PhotoCompressor.Result(jpeg, w, h, 0);
        PhotoCompressor.Result r = PhotoCompressor.compress(jpeg, w, h);
        l.trace("photo_compressed", id, 0, jpeg.length + "," + r.jpeg.length + "," + r.ms);
        Log.i(TAG, "snap " + id + ": compressed " + jpeg.length / 1024 + " -> " + r.jpeg.length / 1024
                + " KB (" + r.width + "x" + r.height + ") in " + r.ms + " ms");
        return r;
    }

    // ---- voice requests ----

    /** Right-temple long-press: photo now, then record the question until the user stops talking. */
    private void startVoice() {
        if (!hasMicPermission()) {
            snapStatus = "No microphone permission";
        } else if (!camera.isReady()) {
            snapStatus = "Camera starting... try again";
        } else {
            int id = ++snapCounter;
            voiceId = id;
            voiceStartedAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "voice " + id + ": recording");
            cue.play(MediaActionSound.START_VIDEO_RECORDING);
            detector.snapped(voiceStartedAt); // this photo counts as a snap of the view
            PhoneLink tl = link;
            if (tl != null) {
                tl.trace("snap_taken", id, 0, "voice");
                tl.trace("voice_start", id, 0, "");
            }
            audioSender.execute(() -> {
                PhoneLink l = link;
                if (l != null) l.sendVoice(Link.VOICE_START, id, null);
            });
            boolean started = camera.snap((jpeg, w, h) -> {
                PhoneLink l = link;
                if (jpeg == null) { // no photo, no request
                    ui.post(() -> {
                        if (recorder != null && voiceId == id) recorder.stop("cancel");
                    });
                    return;
                }
                if (l != null) l.trace("photo_ready", id, 0, String.valueOf(jpeg.length));
                sender.execute(() -> {
                    PhotoCompressor.Result photo = maybeCompress(l, id, jpeg, w, h);
                    boolean sent = l != null && l.sendSnap(id, photo.jpeg, photo.width, photo.height, false, id);
                    if (l != null) l.trace("snap_sent", id, 0, sent ? "ok" : "failed");
                });
            }, false);
            if (!started) {
                snapStatus = "Camera not ready";
                render();
                return;
            }
            recorder = new VoiceRecorder(new VoiceRecorder.Listener() {
                @Override
                public void onAudio(byte[] pcm) {
                    audioSender.execute(() -> {
                        PhoneLink l = link;
                        if (l != null) l.sendVoiceAudio(id, pcm);
                    });
                }

                @Override
                public void onStopped(String reason, long endedAtMs) {
                    PhoneLink tl = link;
                    if (tl != null) tl.trace(endedAtMs, "voice_end", id, 0, reason);
                    boolean cancel = "cancel".equals(reason) || "error".equals(reason) || "closed".equals(reason);
                    audioSender.execute(() -> {
                        PhoneLink l = link;
                        if (l != null) l.sendVoice(cancel ? Link.VOICE_CANCEL : Link.VOICE_STOP, id, reason);
                    });
                    ui.post(() -> onVoiceStopped(id, reason));
                }
            });
            recorder.start();
            snapStatus = "";
            tickVoice();
        }
        render();
    }

    private void onVoiceStopped(int id, String reason) {
        if (voiceId != id) return;
        recorder = null;
        cue.play(MediaActionSound.STOP_VIDEO_RECORDING);
        Log.i(TAG, "voice " + id + ": stopped (" + reason + ")");
        switch (reason) {
            case "no_speech":
                snapStatus = "Didn't hear anything. Long-press to try again.";
                break;
            case "error":
                snapStatus = "Microphone failed";
                break;
            case "cancel":
                snapStatus = "Photo failed. Long-press to try again.";
                break;
            default:
                snapStatus = "Asking Claude...";
        }
        render();
    }

    /** Updates the recording timer while recording. */
    private void tickVoice() {
        if (recorder == null) return;
        long s = (SystemClock.elapsedRealtime() - voiceStartedAt) / 1000;
        recTimer.setText(String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60));
        ui.postDelayed(this::tickVoice, 250);
    }

    private void setSnapStatus(String s) {
        ui.post(() -> {
            snapStatus = s;
            render();
        });
    }

    private void flashButton() {
        snapButton.setAlpha(0.4f);
        ui.postDelayed(() -> snapButton.setAlpha(1f), 150);
    }

    // ---- UI ----

    /**
     * With Smooth text (BONUS-PartD) on, redraws on the next screen frame: phone messages (each
     * streamed piece of notes is one) can arrive many times a frame and share one redraw instead
     * of queuing one each. Off (the default), every message redraws, as in Part B.
     */
    private void scheduleRender() {
        PhoneLink l = link;
        if (l == null || !l.sessionSmooth()) { // default (Part B): one redraw per phone message
            ui.post(this::render);
            return;
        }
        if (renderPending.compareAndSet(false, true)) {
            ui.post(() -> android.view.Choreographer.getInstance().postFrameCallback(t -> {
                renderPending.set(false);
                render();
            }));
        }
    }

    private void render() {
        PhoneLink l = link;
        if (l == null) return;
        boolean inSession = sessionActive();

        // The camera runs only during a session (instant snaps, but battery-hungry).
        if (inSession && camera.hasPermission()) {
            camera.setZoom(l.sessionZoom());
            camera.open();
        } else {
            camera.close();
        }

        if (inSession && !wasInSession) detector.reset(); // new session: nothing snapped yet
        if (recorder != null && (!inSession || l.voiceEnded(voiceId))) {
            recorder.stop("cancel"); // the session ended, or the phone gave up on the request
        }
        recIndicator.setVisibility(inSession && recorder != null ? View.VISIBLE : View.GONE);
        if (recorder != null) {
            String words = l.voiceText(voiceId);
            recTranscript.setText(words.isEmpty() ? "long-press again to finish" : words);
            recTranscript.setAlpha(words.isEmpty() ? 0.6f : 1f);
            recTranscript.setVisibility(View.VISIBLE);
        }
        wasInSession = inSession;
        idleView.setVisibility(inSession ? View.GONE : View.VISIBLE);
        sessionView.setVisibility(inSession ? View.VISIBLE : View.GONE);
        if (inSession) {
            renderSession(l);
            snapButton.requestFocus();
        } else {
            snapStatus = "";
            renderIdle(l);
        }
    }

    private void renderIdle(PhoneLink l) {
        switch (l.status()) {
            case SEARCHING:
                status.setText("Looking for your phone...");
                hint.setText("Open SA-ZL AI Notes on your phone.\nBoth devices must be on the same Wi-Fi or the phone's hotspot.");
                break;
            case CONNECTING:
                status.setText("Connecting to " + l.phoneAddress() + "...");
                hint.setText("");
                break;
            case CONNECTED:
                if (Link.AUTH_SIGNED_IN.equals(l.auth())) {
                    status.setText("Ready");
                    hint.setText("Start or continue a session on your phone.");
                } else {
                    status.setText("Connected to your phone");
                    hint.setText(l.message().isEmpty() ? "Connecting to Claude..." : l.message());
                }
                break;
        }
    }

    /** "2x", "1.5x". */
    private static String zoomLabel(float z) {
        return (z == Math.round(z) ? String.valueOf(Math.round(z)) : String.valueOf(z)) + "\u00d7";
    }

    private void renderSession(PhoneLink l) {
        List<PhoneLink.NotesEntry> page = l.notes();
        PhoneLink.NotesEntry latest = page.isEmpty() ? null : page.get(page.size() - 1);

        StringBuilder h = new StringBuilder(l.sessionTitle());
        if (latest != null) {
            h.append("  \u00b7  snap ").append(latest.snap);
            if ("streaming".equals(latest.status)) h.append(" (writing...)");
        }
        if (l.queued() > 0) h.append("  \u00b7  +").append(l.queued()).append(" queued");
        if (l.sessionAuto()) h.append("  \u00b7  auto");
        if (l.sessionZoom() > 1f) h.append("  \u00b7  ").append(zoomLabel(l.sessionZoom()));
        header.setText(h);

        // The phone's verdict on the latest snap ("New slide", "Same slide, skipped"...).
        String result = l.lastResult();
        if (!result.equals(shownResult)) {
            shownResult = result;
            if (!result.isEmpty()) snapStatus = result;
        }

        if (l.sessionSmooth()) {
            // BONUS-PartD Smooth text: finished notes drawn once, the note being written revealed
            // word by word on screen frames (NotesPage).
            smoothShown = true;
            notesPage.update(page);
        } else {
            if (smoothShown) { // switched back: forget the smooth page's state
                smoothShown = false;
                notesPage.reset();
            }
            renderNotesPage(page, l);
        }

        // New snap: follow the newest notes again, even if the user had scrolled back.
        int latestSnap = latest == null ? 0 : latest.snap;
        if (latestSnap != shownSnap) {
            shownSnap = latestSnap;
            followNotes = true;
        }
        if (followNotes) notesScroll.post(() -> notesScroll.scrollTo(0, notesContent.getHeight()));
        notesScroll.post(this::updateScrollHint);
    }

    /**
     * The default (Part B) notes page: the whole session rebuilt as one text, oldest snap first,
     * newest at the bottom, on every message from the phone.
     */
    private void renderNotesPage(List<PhoneLink.NotesEntry> page, PhoneLink l) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        if (page.isEmpty()) {
            text.append("Tap the side of your glasses to snap a slide, or long-press the right side to ask by voice.\nNotes will appear here.");
        }
        for (PhoneLink.NotesEntry e : page) {
            if (text.length() > 0) text.append("\n\n");
            int start = text.length();
            text.append("Snap ").append(String.valueOf(e.snap));
            if (e.prompt != null) {
                String asked = e.prompt.length() > 80 ? e.prompt.substring(0, 79) + "\u2026" : e.prompt;
                text.append("  \u00b7  asked: \u201c").append(asked).append("\u201d");
            }
            text.setSpan(new RelativeSizeSpan(0.75f), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new ForegroundColorSpan(PANEL_GREY), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.append("\n");
            String body = e.text.trim();
            if (body.isEmpty() && "streaming".equals(e.status)) body = "*Claude is reading the photo...*";
            // Claude writes the notes in Markdown (bold, italics, lists...); show it styled.
            MarkdownSpans.append(text, body, notesText.getPaint(), getResources().getDisplayMetrics().density);
            if (!"streaming".equals(e.status) && !"done".equals(e.status)) { // an error
                text.append(body.isEmpty() ? "" : "\n");
                int errStart = text.length();
                text.append("\u26a0 ").append(e.status);
                text.setSpan(new ForegroundColorSpan(ERROR_RED), errStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        notesText.setText(text);
        // Part C: the moment each snap's first words of notes appear (after this layout pass).
        for (PhoneLink.NotesEntry e : page) {
            if (!e.text.trim().isEmpty() && l.firstWordShown(e.snap)) {
                int seq = e.snap;
                notesText.post(() -> l.trace("first_word", 0, seq, ""));
            }
        }
    }

    private void buildViews() {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK); // black is transparent on the glasses

        // Idle: connection status
        idleView = new LinearLayout(this);
        idleView.setOrientation(LinearLayout.VERTICAL);
        idleView.setGravity(Gravity.CENTER);
        int pad = (int) (24 * dp);
        idleView.setPadding(pad, pad, pad, pad);
        TextView title = text(22, Typeface.BOLD);
        title.setText("SA-ZL AI Notes");
        status = text(18, Typeface.NORMAL);
        hint = text(14, Typeface.NORMAL);
        hint.setAlpha(0.75f);
        idleView.addView(title);
        idleView.addView(status);
        idleView.addView(hint);
        root.addView(idleView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        // Session: the top half stays black (transparent on the lenses) so the lecture is visible;
        // the notes live in a white panel covering the bottom half.
        sessionView = new LinearLayout(this);
        sessionView.setOrientation(LinearLayout.VERTICAL);
        // Top half: black, except the recording indicator at the top right while asking by voice.
        FrameLayout topHalf = new FrameLayout(this);
        recIndicator = new LinearLayout(this);
        recIndicator.setOrientation(LinearLayout.VERTICAL);
        recIndicator.setGravity(Gravity.END);
        int recPad = (int) (8 * dp);
        recIndicator.setPadding(recPad, recPad, recPad, recPad);
        LinearLayout recRow = new LinearLayout(this);
        recRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(RECORDING_RED);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams((int) (10 * dp), (int) (10 * dp));
        dotLp.rightMargin = (int) (5 * dp);
        recRow.addView(dot, dotLp);
        recTimer = new TextView(this);
        recTimer.setTextColor(RECORDING_RED);
        recTimer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        recTimer.setTypeface(Typeface.DEFAULT_BOLD);
        recRow.addView(recTimer);
        recIndicator.addView(recRow);
        recTranscript = new TextView(this);
        recTranscript.setTextColor(Color.WHITE);
        recTranscript.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        recTranscript.setGravity(Gravity.END);
        recTranscript.setMaxLines(3);
        recTranscript.setEllipsize(android.text.TextUtils.TruncateAt.START); // keep the newest words
        recIndicator.addView(recTranscript);
        recIndicator.setVisibility(View.GONE);
        FrameLayout.LayoutParams recLp = new FrameLayout.LayoutParams(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.6f), FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        topHalf.addView(recIndicator, recLp);
        sessionView.addView(topHalf, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(Color.WHITE);
        float r = 12 * dp;
        panelBg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0}); // rounded top corners
        panel.setBackground(panelBg);
        int panelPad = (int) (10 * dp);
        panel.setPadding(panelPad, (int) (3 * dp), panelPad, (int) (2 * dp));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        header = panelText(10, Typeface.BOLD, PANEL_GREY);
        header.setSingleLine(true);
        header.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(header, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        snapButton = new Button(this);
        snapButton.setText("Snap");
        snapButton.setAllCaps(false);
        snapButton.setTextColor(Color.WHITE);
        snapButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        snapButton.setPadding(0, 0, 0, 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.BLACK);
        bg.setCornerRadius(11 * dp);
        snapButton.setBackground(bg);
        snapButton.setFocusable(true);
        snapButton.setClickable(false); // taps/keys are handled by the activity (avoids double snaps)
        top.addView(snapButton, new LinearLayout.LayoutParams((int) (64 * dp), (int) (22 * dp)));
        panel.addView(top);

        notesScroll = new ScrollView(this);
        notesScroll.setVerticalScrollBarEnabled(true);
        notesScroll.setScrollbarFadingEnabled(false); // shows where you are in long notes
        // The Snap button keeps focus; a focused ScrollView would get a grey focus highlight.
        notesScroll.setFocusable(false);
        notesScroll.setDefaultFocusHighlightEnabled(false);
        notesText = panelText(NOTES_TEXT_SP, Typeface.NORMAL, Color.BLACK);
        notesLive = panelText(NOTES_TEXT_SP, Typeface.NORMAL, Color.BLACK);
        notesLive.setPadding(0, 0, 0, 0); // continues notesText's last line
        notesContent = new LinearLayout(this);
        notesContent.setOrientation(LinearLayout.VERTICAL);
        notesContent.addView(notesText);
        notesContent.addView(notesLive);
        notesScroll.addView(notesContent);
        notesPage = new NotesPage(notesText, notesLive, new NotesPage.Host() {
            @Override
            public PhoneLink link() {
                return link;
            }

            @Override
            public float density() {
                return getResources().getDisplayMetrics().density;
            }

            @Override
            public void onPageChanged() {
                // Following happens in the layout listener below, once the new height is known.
            }
        }, PANEL_GREY, ERROR_RED);
        // Follow the newest notes once the new text has been laid out (its height is final then).
        notesContent.addOnLayoutChangeListener((v, left, top2, right, bottom, ol, ot, or2, ob) -> {
            if (followNotes) notesScroll.scrollTo(0, notesContent.getHeight());
            updateScrollHint();
        });
        panel.addView(notesScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        footer = panelText(9, Typeface.NORMAL, PANEL_GREY);
        panel.addView(footer);

        // Full display width, bottom half.
        sessionView.addView(panel, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(sessionView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    /** Text inside the white notes panel. */
    private TextView panelText(int sp, int style, int color) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.DEFAULT, style);
        t.setGravity(Gravity.START);
        t.setPadding(0, (int) (2 * getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }

    private TextView text(int sp, int style) {
        TextView t = new TextView(this);
        t.setTextColor(GREEN);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.DEFAULT, style);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 6, 0, 6);
        return t;
    }
}
