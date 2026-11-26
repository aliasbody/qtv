package home.qtv;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.media3.common.MimeTypes;

import org.junit.Test;

import java.util.List;

/**
 * Unit tests for {@link FourCcFix#detect}: the codec is named from the first video frame's start codes (an Xvid
 * keyframe becomes MPEG-4 Part 2 with its header as codec data; MPEG-2 and H.264 are recognised too), and bytes
 * with no known start code give null.
 */
public class FourCcFixTest {
    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    @Test public void xvidKeyframeIsMpeg4WithItsHeader() {
        // VOS, VO, VOL ... then the first picture (00 00 01 B6)
        byte[] f = bytes(0, 0, 1, 0xB0, 0xF5, 0, 0, 1, 0xB5, 0x09, 0, 0, 1, 0x00, 0, 0, 1, 0x20, 0x08, 0x88, 0, 0, 1, 0xB6, 0x10, 0x22);
        Object[] r = FourCcFix.detect(f, f.length);
        assertEquals(MimeTypes.VIDEO_MP4V, r[0]);
        @SuppressWarnings("unchecked") List<byte[]> csd = (List<byte[]>) r[1];
        assertArrayEquals(java.util.Arrays.copyOf(f, 20), csd.get(0));
    }

    @Test public void otherCodecs() {
        assertEquals(MimeTypes.VIDEO_MPEG2, FourCcFix.detect(bytes(0, 0, 1, 0xB3, 0x2D, 0x01), 6)[0]);
        assertEquals(MimeTypes.VIDEO_H264, FourCcFix.detect(bytes(0, 0, 0, 1, 0x67, 0x64, 0, 0x1F), 8)[0]);
        assertEquals(MimeTypes.VIDEO_MP4V, FourCcFix.detect(bytes(0, 0, 1, 0xB6, 0x50), 5)[0]);
        assertNull(FourCcFix.detect(bytes(0x12, 0x34, 0x56, 0x78), 4));
    }
}
