package edu.purdue.cs536.sgstream.phone;

import android.media.MediaFormat;

import java.nio.ByteBuffer;

import edu.purdue.cs536.sgstream.protocol.Protocol;
import edu.purdue.cs536.sgstream.protocol.StreamInfo;

/** Builds the H.264 MediaFormat shared by the on-screen decoder and the recorder. */
final class AvcFormats {
    static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;

    private AvcFormats() {}

    /** Format for the glasses' stream, with SPS/PPS from the CONFIG packet as csd-0/csd-1. */
    static MediaFormat create(StreamInfo info, byte[] csd) {
        MediaFormat format = MediaFormat.createVideoFormat(MIME, info.width, info.height);
        for (byte[] unit : Protocol.splitAnnexB(csd)) {
            int type = Protocol.nalType(unit);
            if (type == Protocol.NAL_SPS) format.setByteBuffer("csd-0", ByteBuffer.wrap(unit));
            if (type == Protocol.NAL_PPS) format.setByteBuffer("csd-1", ByteBuffer.wrap(unit));
        }
        return format;
    }
}
