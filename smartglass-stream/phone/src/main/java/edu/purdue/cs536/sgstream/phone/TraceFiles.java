package edu.purdue.cs536.sgstream.phone;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Read-only access to this app's Part C traces (files/traces/), for handing a finished run to
 * the SA-ZL Evaluation app: {@code content://<package>.traces/traces/<run>/<file>}. Not exported; the
 * SA-ZL Evaluation app gets a one-time read grant on the files of each run it receives.
 */
public final class TraceFiles extends ContentProvider {
    static final String ROOT = "traces";

    static Uri uri(Context context, File file) {
        String rel = file.getAbsolutePath().substring(context.getFilesDir().getAbsolutePath().length() + 1);
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".traces")
                .path(rel).build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read-only");
        try {
            File base = new File(getContext().getFilesDir(), ROOT).getCanonicalFile();
            File f = new File(getContext().getFilesDir(), uri.getPath()).getCanonicalFile();
            if (!f.getPath().startsWith(base.getPath() + File.separator) || !f.isFile()) {
                throw new FileNotFoundException(uri.toString());
            }
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    @Override
    public String getType(Uri uri) {
        return "text/csv";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
