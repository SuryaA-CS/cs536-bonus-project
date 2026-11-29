package edu.purdue.cs536.sgai.phone;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import edu.purdue.cs536.sgai.common.SlideClassifier;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Local database of note-taking sessions (SQLite, private to the app).
 *
 * <ul>
 *   <li>{@code sessions}: one row per session (title, start/end time).</li>
 *   <li>{@code snaps}: one row per photo: where the JPEG is stored, the notes Claude wrote, the
 *       exact assistant message (JSON) so the conversation can be continued later, plus token
 *       usage and latency for the KPIs.</li>
 * </ul>
 * Photos are files under {@code files/sessions/<session id>/}.
 */
final class SessionStore extends SQLiteOpenHelper {
    static final String PENDING = "pending";
    static final String DONE = "done";
    static final String ERROR = "error";
    /**
     * Not part of the notes: an auto-snap the slide check didn't send to Claude (same slide, no
     * slide...) or Claude found nothing new in, or a voice request that wasn't heard.
     */
    static final String SKIPPED = "skipped";

    static final class Session {
        long id;
        String title;
        long createdAt;
        long endedAt; // 0 while active
        int snaps;
        long inputTokens;
        long outputTokens;
        /** Claude model of the session (fixed when it starts); ClaudeAccount.MODEL for old sessions. */
        String model;
    }

    static final class Snap {
        long id;
        long sessionId;
        int seq;
        long createdAt;
        String imagePath;
        String status;
        String notes;
        String assistantJson;
        String error;
        long inputTokens;
        long outputTokens;
        long cacheReadTokens;
        long cacheWriteTokens;
        long firstTokenMs;
        long totalMs;
        /** "manual" (tap), "auto" (auto-snap) or "voice" (long-press: photo + spoken request). */
        String trigger;
        /** Voice snaps: the user's transcribed words (null until transcribed). */
        String prompt;
        /** Slide check: NEW / UPDATED / SAME / BACK / NO_SLIDE (null before the check). */
        String kind;
        String ocrText;
        /** SAME / UPDATED / BACK: the snap it matched. */
        int refSeq;
        long ocrMs;
        // The Claude request that answered this snap (BONUS-PartD: model and message threads).
        /** Model the request went to. */
        String model;
        /**
         * How the conversation was sent: "off" (threads off: the whole conversation), "create"
         * (whole conversation, starting a thread), "continue" (only the new photo), "replay"
         * (a continue the API couldn't take, then the whole conversation again), "unthreaded"
         * (the API refused threads for this request).
         */
        String threadMode;
        /** Photos in the request that answered (all earlier ones too, unless continuing a thread). */
        int requestImages;
        /** Size of those photos as sent (base64), in KB: the bulk of the request. */
        long requestKb;
    }

    private final Context context;

    SessionStore(Context context) {
        super(context, "sessions.db", null, 4);
        this.context = context.getApplicationContext();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL,"
                + " created_at INTEGER NOT NULL, ended_at INTEGER NOT NULL DEFAULT 0, model TEXT)");
        db.execSQL("CREATE TABLE snaps (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + " session_id INTEGER NOT NULL REFERENCES sessions(id), seq INTEGER NOT NULL,"
                + " created_at INTEGER NOT NULL, image_path TEXT NOT NULL, status TEXT NOT NULL,"
                + " notes TEXT NOT NULL DEFAULT '', assistant_json TEXT, error TEXT,"
                + " input_tokens INTEGER NOT NULL DEFAULT 0, output_tokens INTEGER NOT NULL DEFAULT 0,"
                + " cache_read_tokens INTEGER NOT NULL DEFAULT 0, cache_write_tokens INTEGER NOT NULL DEFAULT 0,"
                + " first_token_ms INTEGER NOT NULL DEFAULT 0, total_ms INTEGER NOT NULL DEFAULT 0,"
                + " UNIQUE (session_id, seq))");
        addSlideCheckColumns(db);
        addVoiceColumns(db);
        addRequestColumns(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) addSlideCheckColumns(db); // auto-snap + slide check
        if (oldVersion < 3) addVoiceColumns(db); // voice requests
        if (oldVersion < 4) addRequestColumns(db); // model choice + message threads
    }

    private static void addRequestColumns(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE snaps ADD COLUMN model TEXT");
        db.execSQL("ALTER TABLE snaps ADD COLUMN thread_mode TEXT");
        db.execSQL("ALTER TABLE snaps ADD COLUMN request_images INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE snaps ADD COLUMN request_kb INTEGER NOT NULL DEFAULT 0");
    }

    private static void addVoiceColumns(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE snaps ADD COLUMN prompt TEXT");
    }

    private static void addSlideCheckColumns(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE snaps ADD COLUMN trigger TEXT NOT NULL DEFAULT 'manual'");
        db.execSQL("ALTER TABLE snaps ADD COLUMN kind TEXT");
        db.execSQL("ALTER TABLE snaps ADD COLUMN ocr_text TEXT");
        db.execSQL("ALTER TABLE snaps ADD COLUMN ref_seq INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE snaps ADD COLUMN ocr_ms INTEGER NOT NULL DEFAULT 0");
    }

    /**
     * At startup: unfinished snaps (from a crash or force-stop) become errors, open sessions are
     * closed, and sessions without any snap are removed.
     */
    synchronized void recoverInterrupted() {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues snap = new ContentValues();
        snap.put("status", ERROR);
        snap.put("error", "Interrupted (the app was closed)");
        db.update("snaps", snap, "status = ?", new String[] {PENDING});
        db.execSQL("UPDATE sessions SET ended_at = COALESCE((SELECT MAX(created_at) FROM snaps"
                + " WHERE session_id = sessions.id), created_at) WHERE ended_at = 0");
        // Sessions without any noted snap (none at all, or only skipped auto-snaps) have nothing to continue.
        List<Long> empty = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT id FROM sessions WHERE NOT EXISTS (SELECT 1 FROM snaps"
                + " WHERE session_id = sessions.id AND status != ?)", new String[] {SKIPPED})) {
            while (c.moveToNext()) empty.add(c.getLong(0));
        }
        for (long id : empty) deleteSession(id);
    }

    // ---- sessions ----

    synchronized long createSession(String title, String model) {
        ContentValues v = new ContentValues();
        v.put("title", title);
        v.put("created_at", System.currentTimeMillis());
        v.put("model", model);
        return getWritableDatabase().insertOrThrow("sessions", null, v);
    }

    synchronized void setEnded(long sessionId, boolean ended) {
        ContentValues v = new ContentValues();
        v.put("ended_at", ended ? System.currentTimeMillis() : 0);
        getWritableDatabase().update("sessions", v, "id = ?", new String[] {Long.toString(sessionId)});
    }

    synchronized void rename(long sessionId, String title) {
        ContentValues v = new ContentValues();
        v.put("title", title);
        getWritableDatabase().update("sessions", v, "id = ?", new String[] {Long.toString(sessionId)});
    }

    /** Permanently deletes a session: its snaps, its notes, and its photos on disk. */
    synchronized void deleteSession(long sessionId) {
        SQLiteDatabase db = getWritableDatabase();
        String[] id = {Long.toString(sessionId)};
        db.beginTransaction();
        try {
            db.delete("snaps", "session_id = ?", id);
            db.delete("sessions", "id = ?", id);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        File dir = new File(context.getFilesDir(), "sessions/" + sessionId);
        File[] files = dir.listFiles();
        if (files != null) {
            //noinspection ResultOfMethodCallIgnored
            for (File f : files) f.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    /** Deletes a session if it has no snaps (e.g. ended without taking a photo). Returns true if deleted. */
    synchronized boolean deleteIfEmpty(long sessionId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM snaps WHERE session_id = ? AND status != ?",
                new String[] {Long.toString(sessionId), SKIPPED})) {
            c.moveToFirst();
            if (c.getInt(0) > 0) return false;
        }
        deleteSession(sessionId); // also removes skipped auto-snaps and their photos
        return true;
    }

    /** All sessions, newest first, with snap counts and token totals. */
    synchronized List<Session> listSessions() {
        return querySessions(null, null);
    }

    /** The session's model (ClaudeAccount.MODEL if none was stored). */
    synchronized String sessionModel(long sessionId) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT model FROM sessions WHERE id = ?",
                new String[] {Long.toString(sessionId)})) {
            return ClaudeAccount.normalize(c.moveToFirst() ? c.getString(0) : null);
        }
    }

    synchronized Session getSession(long sessionId) {
        List<Session> list = querySessions("s.id = ?", new String[] {Long.toString(sessionId)});
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Session> querySessions(String where, String[] args) {
        // "snaps" counts noted snaps only; skipped auto-snaps are kept for metrics but not shown as notes.
        String sql = "SELECT s.id, s.title, s.created_at, s.ended_at, s.model,"
                + " COUNT(CASE WHEN n.status != '" + SKIPPED + "' THEN 1 END),"
                + " COALESCE(SUM(n.input_tokens + n.cache_read_tokens + n.cache_write_tokens), 0),"
                + " COALESCE(SUM(n.output_tokens), 0)"
                + " FROM sessions s LEFT JOIN snaps n ON n.session_id = s.id"
                + (where == null ? "" : " WHERE " + where)
                + " GROUP BY s.id ORDER BY s.created_at DESC";
        List<Session> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                Session s = new Session();
                s.id = c.getLong(0);
                s.title = c.getString(1);
                s.createdAt = c.getLong(2);
                s.endedAt = c.getLong(3);
                s.model = ClaudeAccount.normalize(c.getString(4));
                s.snaps = c.getInt(5);
                s.inputTokens = c.getLong(6);
                s.outputTokens = c.getLong(7);
                out.add(s);
            }
        }
        return out;
    }

    // ---- snaps ----

    /**
     * Adds a snap (status pending) for an image already saved at {@code imagePath}.
     * {@code trigger}: "manual", "auto" or "voice".
     */
    synchronized Snap addSnap(long sessionId, String imagePath, String trigger) {
        SQLiteDatabase db = getWritableDatabase();
        int seq;
        try (Cursor c = db.rawQuery("SELECT COALESCE(MAX(seq), 0) + 1 FROM snaps WHERE session_id = ?",
                new String[] {Long.toString(sessionId)})) {
            c.moveToFirst();
            seq = c.getInt(0);
        }
        Snap s = new Snap();
        s.sessionId = sessionId;
        s.seq = seq;
        s.createdAt = System.currentTimeMillis();
        s.imagePath = imagePath;
        s.status = PENDING;
        s.notes = "";
        s.trigger = trigger;
        ContentValues v = new ContentValues();
        v.put("session_id", sessionId);
        v.put("seq", seq);
        v.put("created_at", s.createdAt);
        v.put("image_path", imagePath);
        v.put("status", PENDING);
        v.put("trigger", s.trigger);
        s.id = db.insertOrThrow("snaps", null, v);
        return s;
    }

    /** Stores the slide check's outcome; {@code skip} also marks the snap as skipped. */
    synchronized void setSlideCheck(Snap s, boolean skip) {
        ContentValues v = new ContentValues();
        v.put("kind", s.kind);
        v.put("ocr_text", s.ocrText);
        v.put("ref_seq", s.refSeq);
        v.put("ocr_ms", s.ocrMs);
        if (skip) {
            v.put("status", SKIPPED);
            s.status = SKIPPED;
        }
        getWritableDatabase().update("snaps", v, "id = ?", new String[] {Long.toString(s.id)});
    }

    /**
     * The slides seen so far in a session, for the slide check: each with the text of every
     * photo of it (noted or skipped), the most recently viewed slide last. A slide starts with
     * a NEW snap that went to Claude; later snaps join it through their {@code ref_seq}.
     */
    synchronized List<SlideClassifier.Slide> slides(long sessionId) {
        SlideClassifier.History history = new SlideClassifier.History();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT seq, status, kind, ref_seq, ocr_text FROM snaps"
                        + " WHERE session_id = ? AND kind IS NOT NULL ORDER BY seq",
                new String[] {Long.toString(sessionId)})) {
            while (c.moveToNext()) {
                boolean noted = PENDING.equals(c.getString(1)) || DONE.equals(c.getString(1));
                history.add(c.getInt(0), SlideClassifier.Kind.valueOf(c.getString(2)), c.getInt(3), noted,
                        c.getString(4));
            }
        }
        return history.slides();
    }

    /** Stores a voice snap's transcribed request. */
    synchronized void setPrompt(Snap s, String prompt) {
        ContentValues v = new ContentValues();
        v.put("prompt", prompt);
        getWritableDatabase().update("snaps", v, "id = ?", new String[] {Long.toString(s.id)});
        s.prompt = prompt;
    }

    /** A voice snap whose request couldn't be heard: kept for the metrics, out of the notes. */
    synchronized void skipSnap(Snap s, String reason) {
        ContentValues v = new ContentValues();
        v.put("status", SKIPPED);
        v.put("error", reason);
        getWritableDatabase().update("snaps", v, "id = ?", new String[] {Long.toString(s.id)});
        s.status = SKIPPED;
        s.error = reason;
    }

    synchronized void completeSnap(Snap s) {
        ContentValues v = new ContentValues();
        v.put("status", DONE);
        v.put("notes", s.notes);
        v.put("assistant_json", s.assistantJson);
        v.put("input_tokens", s.inputTokens);
        v.put("output_tokens", s.outputTokens);
        v.put("cache_read_tokens", s.cacheReadTokens);
        v.put("cache_write_tokens", s.cacheWriteTokens);
        v.put("first_token_ms", s.firstTokenMs);
        v.put("total_ms", s.totalMs);
        putRequest(v, s);
        getWritableDatabase().update("snaps", v, "id = ?", new String[] {Long.toString(s.id)});
        s.status = DONE;
    }

    /**
     * Claude answered that the photo shows nothing new: kept (with its token usage, for the
     * metrics) but marked skipped, so it's left out of the notes and the conversation.
     */
    synchronized void completeAsNothingNew(Snap s) {
        completeSnap(s);
        ContentValues v = new ContentValues();
        v.put("status", SKIPPED);
        getWritableDatabase().update("snaps", v, "id = ?", new String[] {Long.toString(s.id)});
        s.status = SKIPPED;
    }

    synchronized void failSnap(Snap s, String error) {
        ContentValues v = new ContentValues();
        v.put("status", ERROR);
        v.put("error", error);
        v.put("notes", s.notes == null ? "" : s.notes); // keep any partial notes
        putRequest(v, s);
        getWritableDatabase().update("snaps", v, "id = ?", new String[] {Long.toString(s.id)});
        s.status = ERROR;
        s.error = error;
    }

    private static void putRequest(ContentValues v, Snap s) {
        if (s.model == null) return; // never sent to Claude
        v.put("model", s.model);
        v.put("thread_mode", s.threadMode);
        v.put("request_images", s.requestImages);
        v.put("request_kb", s.requestKb);
    }

    /** Snaps of a session in order. */
    synchronized List<Snap> listSnaps(long sessionId) {
        List<Snap> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, seq, created_at, image_path, status,"
                        + " notes, assistant_json, error, input_tokens, output_tokens, cache_read_tokens,"
                        + " cache_write_tokens, first_token_ms, total_ms, trigger, kind, ocr_text, ref_seq, ocr_ms,"
                        + " prompt, model, thread_mode, request_images, request_kb"
                        + " FROM snaps WHERE session_id = ?"
                        + " ORDER BY seq",
                new String[] {Long.toString(sessionId)})) {
            while (c.moveToNext()) {
                Snap s = new Snap();
                s.id = c.getLong(0);
                s.sessionId = sessionId;
                s.seq = c.getInt(1);
                s.createdAt = c.getLong(2);
                s.imagePath = c.getString(3);
                s.status = c.getString(4);
                s.notes = c.getString(5);
                s.assistantJson = c.getString(6);
                s.error = c.getString(7);
                s.inputTokens = c.getLong(8);
                s.outputTokens = c.getLong(9);
                s.cacheReadTokens = c.getLong(10);
                s.cacheWriteTokens = c.getLong(11);
                s.firstTokenMs = c.getLong(12);
                s.totalMs = c.getLong(13);
                s.trigger = c.getString(14);
                s.kind = c.getString(15);
                s.ocrText = c.getString(16);
                s.refSeq = c.getInt(17);
                s.ocrMs = c.getLong(18);
                s.prompt = c.getString(19);
                s.model = c.getString(20);
                s.threadMode = c.getString(21);
                s.requestImages = c.getInt(22);
                s.requestKb = c.getLong(23);
                out.add(s);
            }
        }
        return out;
    }

    /** Folder for a session's photos. */
    File imageDir(long sessionId) {
        File dir = new File(context.getFilesDir(), "sessions/" + sessionId);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }
}
