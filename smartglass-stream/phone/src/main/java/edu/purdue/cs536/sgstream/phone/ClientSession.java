package edu.purdue.cs536.sgstream.phone;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

import edu.purdue.cs536.sgstream.protocol.Packet;
import edu.purdue.cs536.sgstream.protocol.Protocol;

/**
 * One laptop viewer. Raw clients receive a plain Annex-B H.264 byte stream (playable by
 * ffplay/VLC); framed clients receive the full protocol including timestamps.
 *
 * <p>Each client has its own queue and writer thread, so a slow laptop never stalls the
 * glasses or other viewers: if its queue overflows it skips ahead to the next key frame.
 * Framed clients may send PING packets; the PONG answer jumps the queue so the measured
 * round trip is not inflated by queued video.
 */
final class ClientSession {
    private static final String TAG = "SGS.ClientSession";
    private static final int QUEUE_CAPACITY = 60;

    private final Socket socket;
    private final boolean framed;
    private final RelayServer server;
    private final LinkedBlockingDeque<Packet> queue = new LinkedBlockingDeque<>(QUEUE_CAPACITY + 1);
    private volatile boolean waitingForKeyFrame = true;
    private volatile boolean closed;

    ClientSession(Socket socket, boolean framed, RelayServer server) {
        this.socket = socket;
        this.framed = framed;
        this.server = server;
    }

    /** "framed 127.0.0.1" / "raw 10.0.0.5", for trace events. */
    String describe() {
        return (framed ? "framed " : "raw ") + socket.getInetAddress().getHostAddress();
    }

    void start() {
        String name = "client-" + socket.getInetAddress().getHostAddress();
        Thread t = new Thread(this::writeLoop, name);
        t.setDaemon(true);
        t.start();
        if (framed) {
            Thread r = new Thread(this::readLoop, name + "-ping");
            r.setDaemon(true);
            r.start();
        }
    }

    /** Answers clock-sync pings from framed clients. */
    private void readLoop() {
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            while (!closed) {
                Packet p = Packet.readFrom(in);
                if (p.type == Protocol.TYPE_PING) {
                    long now = System.currentTimeMillis() * 1000;
                    queue.offerFirst(new Packet(Protocol.TYPE_PONG, 0, 0, p.wallClockUs, now, new byte[0]));
                }
            }
        } catch (IOException e) {
            // Client closed its side or sent garbage; the writer notices on its next write.
        }
    }

    /** Called from the ingest thread for every packet received from the glasses. */
    void offer(Packet p) {
        if (closed) return;
        if (p.type != Protocol.TYPE_FRAME) {
            if (framed) enqueue(p);
            // New parameter sets (e.g. the glasses reconnected): resend them before the next
            // key frame, which raw viewers need since they only ever see CONFIG that way.
            if (p.type == Protocol.TYPE_CONFIG) waitingForKeyFrame = true;
            return;
        }
        if (waitingForKeyFrame) {
            if (!p.isKeyFrame()) return;
            // Start (or restart) decoding cleanly: parameter sets, then the key frame.
            Packet cfg = server.config();
            if (cfg != null) enqueue(cfg);
            waitingForKeyFrame = false;
        }
        enqueue(p);
    }

    private void enqueue(Packet p) {
        if (queue.size() >= QUEUE_CAPACITY || !queue.offer(p)) {
            Log.w(TAG, "client too slow, skipping to next key frame");
            queue.clear();
            waitingForKeyFrame = true;
            server.requestKeyFrame();
        }
    }

    private void writeLoop() {
        try {
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);
            if (framed) {
                Protocol.writeMagic(out);
                Packet hello = server.hello();
                if (hello != null) hello.writeTo(out);
                out.flush();
            }
            while (!closed) {
                Packet p = queue.poll(500, TimeUnit.MILLISECONDS);
                if (p == null) continue;
                if (framed) {
                    p.writeTo(out);
                } else {
                    out.write(p.payload);
                }
                if (queue.isEmpty()) out.flush();
            }
        } catch (IOException | InterruptedException e) {
            Log.i(TAG, "client " + socket.getInetAddress().getHostAddress() + " gone: " + e.getMessage());
        } finally {
            close();
        }
    }

    void close() {
        closed = true;
        RelayServer.closeQuietly(socket);
        server.removeClient(this);
    }
}
