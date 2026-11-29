package edu.purdue.cs536.sgstream.glass;

import android.content.Intent;

import edu.purdue.cs536.sgstream.protocol.Protocol;

/**
 * Streaming settings. All of them can be overridden with intent extras, e.g.
 * {@code adb shell am start -n edu.purdue.cs536.sgstream.glass/.MainActivity --es host 10.0.0.1 --ei width 640}.
 */
final class StreamConfig {
    /** Phone address; null means discover it (UDP beacon, then the Wi-Fi gateway). */
    final String host;
    final int port;
    final int width;
    final int height;
    final int fps;
    final int bitrateBps;
    /** Camera id; null means the first back-facing camera. */
    final String cameraId;
    /** Part C experiment label: write traces to files/traces/&lt;trace&gt;/; null = no tracing. */
    final String trace;

    private StreamConfig(String host, int port, int width, int height, int fps, int bitrateBps,
                         String cameraId, String trace) {
        this.host = host;
        this.port = port;
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrateBps = bitrateBps;
        this.cameraId = cameraId;
        this.trace = trace;
    }

    static StreamConfig fromIntent(Intent intent) {
        String host = intent.getStringExtra("host");
        if (host != null && host.trim().isEmpty()) host = null;
        return new StreamConfig(
                host,
                intent.getIntExtra("port", Protocol.GLASS_INGEST_PORT),
                intent.getIntExtra("width", 1280),
                intent.getIntExtra("height", 720),
                intent.getIntExtra("fps", 30),
                intent.getIntExtra("bitrate", 2_000_000),
                intent.getStringExtra("camera"),
                intent.getStringExtra("trace"));
    }
}
