package edu.purdue.cs536.sgstream.protocol;

import java.util.LinkedHashMap;
import java.util.Map;

/** Stream parameters announced by the glasses in the HELLO packet. */
public final class StreamInfo {
    public final int width;
    public final int height;
    public final int fps;
    public final int bitrateBps;
    public final String device;

    public StreamInfo(int width, int height, int fps, int bitrateBps, String device) {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrateBps = bitrateBps;
        this.device = device;
    }

    public Packet toHello() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("codec", "h264");
        fields.put("w", Integer.toString(width));
        fields.put("h", Integer.toString(height));
        fields.put("fps", Integer.toString(fps));
        fields.put("bitrate", Integer.toString(bitrateBps));
        fields.put("device", device.replace(';', ' ').replace('=', ' '));
        return Packet.hello(Protocol.encodeHello(fields));
    }

    public static StreamInfo fromHello(Packet hello) {
        Map<String, String> f = Protocol.decodeHello(hello.payload);
        return new StreamInfo(
                parseInt(f.get("w")), parseInt(f.get("h")), parseInt(f.get("fps")),
                parseInt(f.get("bitrate")), f.containsKey("device") ? f.get("device") : "?");
    }

    private static int parseInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public String toString() {
        return width + "x" + height + "@" + fps + " " + (bitrateBps / 1000) + "kbps (" + device + ")";
    }
}
