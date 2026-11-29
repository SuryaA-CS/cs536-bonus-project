package edu.purdue.cs536.eval;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Runs stored on the phone: {@code files/runs/<kind>/<name>/} with the same layout as on the
 * laptop (partC/scripts/pull_runs.sh copies them there and computes the metrics):
 * <pre>
 *   meta.json            name, kind, app, start/stop time, phone, network, Part D options, files, warnings
 *   notes.txt            (AI runs) the notes typed after the run
 *   phone/*.csv          the phone's trace files
 *   glasses/*.csv        the glasses' trace files (sent to the phone over the app's link)
 *   logs/*_logcat.txt    each app's own log during the run, from the phone and the glasses
 * </pre>
 * The active run is remembered in preferences, so it survives this app being closed.
 */
final class RunStore {
    private static final String TAG = "Eval.RunStore";
    static final String[] KINDS = {"video", "ai"};

    private final Context context;
    private final SharedPreferences prefs;

    RunStore(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("runs", Context.MODE_PRIVATE);
    }

    File dir(String kind, String name) {
        return new File(context.getFilesDir(), "runs/" + kind + "/" + name);
    }

    boolean exists(String kind, String name) {
        return dir(kind, name).exists();
    }

    // ---- the active run ----

    static final class Active {
        final String kind;
        final String name;
        final long startedMs;

        Active(String kind, String name, long startedMs) {
            this.kind = kind;
            this.name = name;
            this.startedMs = startedMs;
        }
    }

    Active active() {
        String name = prefs.getString("active_name", null);
        if (name == null) return null;
        return new Active(prefs.getString("active_kind", "video"), name, prefs.getLong("active_started", 0));
    }

    /** Creates the run's folder and meta.json, and makes it the active run. */
    Active start(String kind, String name, JSONObject partD) throws IOException, JSONException {
        File d = dir(kind, name);
        if (!d.mkdirs()) throw new IOException("could not create " + d);
        long now = System.currentTimeMillis();
        JSONObject meta = new JSONObject()
                .put("name", name).put("kind", kind).put("app", "video".equals(kind) ? "SA-ZL Video Stream" : "SA-ZL AI Notes")
                .put("started_local", local(now)).put("started_utc", utc(now)).put("started_ms", now)
                .put("phone", Build.MANUFACTURER + " " + Build.MODEL + " (Android " + Build.VERSION.RELEASE + ")")
                .put("network_at_start", Network.describe(context))
                .put("recorded_by", "SA-ZL Evaluation app (on the phone)");
        if (partD != null) meta.put("part_d_options", partD); // BONUS-PartD: as chosen when starting
        write(new File(d, "meta.json"), meta.toString(2));
        prefs.edit().putString("active_kind", kind).putString("active_name", name).putLong("active_started", now).apply();
        return new Active(kind, name, now);
    }

    void clearActive() {
        prefs.edit().remove("active_kind").remove("active_name").remove("active_started").apply();
    }

    // ---- finishing a run ----

    /**
     * Copies the files the app under test handed over (content URIs, read grant) into the run:
     * logs (*_logcat.txt) to logs/, glasses' files (glass_* / glasses_*) to glasses/, the rest to
     * phone/. Returns the names copied.
     */
    List<String> copyHandedOver(String kind, String name, List<Uri> uris, List<String> names, List<String> warnings) {
        List<String> copied = new ArrayList<>();
        File d = dir(kind, name);
        ContentResolver resolver = context.getContentResolver();
        for (int i = 0; i < uris.size(); i++) {
            String n = i < names.size() ? names.get(i) : uris.get(i).getLastPathSegment();
            if (n == null || !n.matches("[A-Za-z0-9._-]+")) continue;
            File sub = new File(d, n.endsWith("_logcat.txt") ? "logs" : n.startsWith("glass") ? "glasses" : "phone");
            //noinspection ResultOfMethodCallIgnored
            sub.mkdirs();
            try (InputStream in = resolver.openInputStream(uris.get(i));
                 OutputStream out = new FileOutputStream(new File(sub, n))) {
                if (in == null) throw new IOException("no data");
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                copied.add(sub.getName() + "/" + n);
            } catch (IOException | SecurityException e) {
                Log.w(TAG, "could not copy " + n, e);
                warnings.add("could not copy " + n + ": " + e.getMessage());
            }
        }
        return copied;
    }

    /** Completes meta.json (stop time, files, warnings, a headline) and clears the active run. */
    JSONObject finish(Active run, List<String> copied, List<String> warnings) {
        File d = dir(run.kind, run.name);
        JSONObject meta = readMeta(d);
        long now = System.currentTimeMillis();
        String headline = "video".equals(run.kind) ? videoHeadline(d) : aiHeadline(d);
        try {
            meta.put("stopped_local", local(now)).put("stopped_utc", utc(now))
                    .put("duration_s", Math.round((now - run.startedMs) / 100.0) / 10.0)
                    .put("network_at_stop", Network.describe(context))
                    .put("files", new JSONArray(copied)).put("warnings", new JSONArray(warnings))
                    .put("headline", headline);
            write(new File(d, "meta.json"), meta.toString(2));
        } catch (JSONException | IOException e) {
            Log.e(TAG, "could not finish meta.json", e);
        }
        clearActive();
        return meta;
    }

    void saveNotes(String kind, String name, String text) throws IOException {
        write(new File(dir(kind, name), "notes.txt"), (text == null ? "" : text.trim()) + "\n");
    }

    /** Saved runs of one kind, newest first: name, started, headline. */
    List<JSONObject> list(String kind) {
        File[] dirs = new File(context.getFilesDir(), "runs/" + kind).listFiles(File::isDirectory);
        List<JSONObject> out = new ArrayList<>();
        if (dirs == null) return out;
        Arrays.sort(dirs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        Active act = active();
        for (File d : dirs) {
            if (act != null && act.kind.equals(kind) && act.name.equals(d.getName())) continue;
            out.add(readMeta(d));
        }
        return out;
    }

    // ---- headlines (the full metrics are computed on the laptop) ----

    private static String videoHeadline(File d) {
        List<String[]> rows = csv(new File(d, "phone/phone_frames.csv"));
        if (rows.size() < 2) return "FAILED: no video reached the phone";
        long first = Long.parseLong(rows.get(0)[0]), last = Long.parseLong(rows.get(rows.size() - 1)[0]);
        long bytes = 0;
        for (String[] r : rows) bytes += Long.parseLong(r[3]);
        double s = (last - first) / 1e6;
        boolean glasses = new File(d, "glasses/glass_downlink.csv").exists();
        return String.format(Locale.US, "%d frames over %.0f s, %.0f kbps%s", rows.size(), s,
                s > 0 ? bytes * 8 / s / 1000 : 0, glasses ? "" : " (no glasses trace)");
    }

    private static String aiHeadline(File d) {
        List<String[]> rows = csv(new File(d, "phone/snaps.csv"));
        int voice = 0, skipped = 0, errors = 0;
        for (String[] r : rows) {
            if (r.length > 4) {
                if ("voice".equals(r[3])) voice++;
                if ("skipped".equals(r[4])) skipped++;
                if ("error".equals(r[4])) errors++;
            }
        }
        boolean glasses = new File(d, "glasses/glasses_events.csv").exists();
        return String.format(Locale.US, "%d snaps (%d voice), %d skipped, %d errors%s", rows.size(), voice,
                skipped, errors, glasses ? "" : " (no glasses trace)");
    }

    /** Data rows of a CSV file (header skipped); plain splitting is enough for the numeric columns used. */
    private static List<String[]> csv(File f) {
        List<String[]> rows = new ArrayList<>();
        if (!f.exists()) return rows;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line = r.readLine(); // header
            while ((line = r.readLine()) != null) {
                if (!line.isEmpty()) rows.add(line.split(",", -1));
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "could not read " + f, e);
        }
        return rows;
    }

    static JSONObject readMeta(File d) {
        try {
            return new JSONObject(new String(Files.readAllBytes(new File(d, "meta.json").toPath()), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", d.getName());
            } catch (JSONException ignored) {
            }
            return o;
        }
    }

    private static void write(File f, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String local(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }

    private static String utc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

}
