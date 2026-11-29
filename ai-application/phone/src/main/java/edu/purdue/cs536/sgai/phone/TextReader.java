package edu.purdue.cs536.sgai.phone;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutionException;

/** Reads the text in a photo on the phone (ML Kit, bundled model: no network, no cost). */
final class TextReader implements AutoCloseable {
    private final TextRecognizer recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);

    /** Blocking; call off the UI thread. Returns "" if the photo has no readable text. */
    String read(File jpeg) throws IOException {
        Bitmap bitmap = BitmapFactory.decodeFile(jpeg.getPath());
        if (bitmap == null) throw new IOException("cannot decode " + jpeg);
        try {
            Text text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)));
            return text.getText();
        } catch (ExecutionException e) {
            throw new IOException("text recognition failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } finally {
            bitmap.recycle();
        }
    }

    @Override
    public void close() {
        recognizer.close();
    }
}
