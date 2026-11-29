package edu.purdue.cs536.sgstream.phone;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * This app's own log lines (logcat filtered to its process), for a Part C evaluation run. An app
 * may always read its own log, so this needs no permission and shows no prompt. The logcat
 * buffer holds the device's last few MB, so the start of a very long run may be missing.
 */
final class OwnLog {
    private static final String TAG = "Eval.OwnLog";

    private OwnLog() {}

    /** Writes the log since {@code sinceMs} (wall clock) to {@code out}. */
    static void dump(File out, long sinceMs) {
        try {
            Process p = new ProcessBuilder(command(sinceMs)).redirectErrorStream(true).redirectOutput(out).start();
            if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroy();
        } catch (IOException | InterruptedException e) {
            Log.w(TAG, "could not save the log", e);
        }
    }

    /** The log since {@code sinceMs}, at most its last {@code maxChars} characters. */
    static String read(long sinceMs, int maxChars) {
        try {
            Process p = new ProcessBuilder(command(sinceMs)).redirectErrorStream(true).start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] chunk = new byte[16 * 1024];
                int n;
                while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            }
            p.waitFor(20, TimeUnit.SECONDS);
            String s = buf.toString("UTF-8");
            return s.length() <= maxChars ? s : s.substring(s.length() - maxChars);
        } catch (IOException | InterruptedException e) {
            Log.w(TAG, "could not read the log", e);
            return "";
        }
    }

    private static List<String> command(long sinceMs) {
        String since = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(sinceMs - 2000));
        return Arrays.asList("logcat", "-d", "-v", "threadtime", "--pid=" + android.os.Process.myPid(), "-T", since);
    }
}
