package edu.purdue.cs536.sgstream.protocol;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/**
 * A CSV file for experiment traces (Part C). Rows are buffered and flushed at most once a
 * second, so logging every frame costs almost nothing; at most ~1 s of rows is lost if the app
 * is killed. Thread-safe. Write errors are swallowed: tracing must never break streaming.
 */
public final class TraceLog implements Closeable {
    private static final long FLUSH_INTERVAL_MS = 1000;

    private final Writer out;
    private long lastFlush = System.currentTimeMillis();
    private boolean closed;

    private TraceLog(Writer out) {
        this.out = out;
    }

    /** Creates {@code dir/name} (and {@code dir}) and writes the header line. */
    public static TraceLog create(File dir, String name, String header) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        Writer w = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(new File(dir, name)), StandardCharsets.UTF_8), 64 * 1024);
        TraceLog log = new TraceLog(w);
        log.line(header);
        return log;
    }

    /** Appends one CSV row; values are converted with {@code String.valueOf} and quoted if needed. */
    public synchronized void row(Object... values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(csv(values[i]));
        }
        line(sb.toString());
    }

    /** Event logs use the columns {@code wall_us,event,detail}. */
    public void event(String event, String detail) {
        row(System.currentTimeMillis() * 1000, event, detail == null ? "" : detail);
        flush(); // events are rare and matter most when something goes wrong
    }

    public synchronized void flush() {
        if (closed) return;
        try {
            out.flush();
        } catch (IOException ignored) {
        }
        lastFlush = System.currentTimeMillis();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            out.close();
        } catch (IOException ignored) {
        }
    }

    private synchronized void line(String s) {
        if (closed) return;
        try {
            out.write(s);
            out.write('\n');
            if (System.currentTimeMillis() - lastFlush >= FLUSH_INTERVAL_MS) flush();
        } catch (IOException ignored) {
        }
    }

    private static String csv(Object v) {
        String s = String.valueOf(v);
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"").replace('\n', ' ') + '"';
    }
}
