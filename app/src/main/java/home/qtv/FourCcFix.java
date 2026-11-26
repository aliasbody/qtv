package home.qtv;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Old rips put XviD/DivX (or MPEG-2, H.264) into MKV as a "VFW FourCC" track, which Media3's MKV reader labels
 * video/x-unknown: the film then plays as sound over a black screen. This names the codec from the first video frame's
 * start codes instead, so a hardware decoder for MPEG-4 Part 2, MPEG-2 or H.264 can take it.
 */
@OptIn(markerClass = UnstableApi.class)
final class FourCcFix implements ExtractorsFactory {
    private final DefaultExtractorsFactory base = new DefaultExtractorsFactory();

    @NonNull @Override
    public Extractor[] createExtractors() { return wrap(base.createExtractors()); }

    @NonNull @Override
    public Extractor[] createExtractors(@NonNull Uri uri, @NonNull Map<String, List<String>> headers) {
        return wrap(base.createExtractors(uri, headers));
    }

    private static Extractor[] wrap(Extractor[] in) {
        Extractor[] out = new Extractor[in.length];
        for (int i = 0; i < in.length; i++) out[i] = new Wrapped(in[i]);
        return out;
    }

    /** The codec from a frame's start codes, and for MPEG-4 Part 2 the header before the first picture; null if unknown. */
    static Object[] detect(byte[] b, int n) {
        for (int i = 0; i + 3 < n && i < 4096; i++) {
            if (b[i] != 0 || b[i + 1] != 0 || b[i + 2] != 1) continue;
            int code = b[i + 3] & 0xFF;
            if (code == 0xB0 || code == 0xB5 || (code >= 0x20 && code <= 0x2F)) {      // VOS / VO / VOL: MPEG-4 Part 2
                int vop = indexOf(b, n, 0xB6);
                List<byte[]> csd = vop > 0 ? Collections.singletonList(java.util.Arrays.copyOf(b, vop)) : null;
                return new Object[]{MimeTypes.VIDEO_MP4V, csd};
            }
            if (code == 0xB6) return new Object[]{MimeTypes.VIDEO_MP4V, null};          // a picture with no header
            if (code == 0xB3) return new Object[]{MimeTypes.VIDEO_MPEG2, null};         // MPEG-1/2 sequence header
            int nal = code & 0x1F;
            if (nal == 7 || nal == 9 || nal == 5) return new Object[]{MimeTypes.VIDEO_H264, null};
        }
        return null;
    }

    private static int indexOf(byte[] b, int n, int code) {
        for (int i = 0; i + 3 < n; i++) if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && (b[i + 3] & 0xFF) == code) return i;
        return -1;
    }

    private static final class Wrapped implements Extractor {
        private final Extractor inner;
        Wrapped(Extractor inner) { this.inner = inner; }

        @Override public boolean sniff(@NonNull ExtractorInput input) throws IOException { return inner.sniff(input); }
        @Override public int read(@NonNull ExtractorInput input, @NonNull PositionHolder seek) throws IOException { return inner.read(input, seek); }
        @Override public void seek(long position, long timeUs) { inner.seek(position, timeUs); }
        @Override public void release() { inner.release(); }
        @NonNull @Override public Extractor getUnderlyingImplementation() { return inner.getUnderlyingImplementation(); }

        @Override
        public void init(@NonNull ExtractorOutput output) {
            inner.init(new ExtractorOutput() {
                @NonNull @Override public TrackOutput track(int id, int type) { return new Fixing(output.track(id, type)); }
                @Override public void endTracks() { output.endTracks(); }
                @Override public void seekMap(@NonNull SeekMap seekMap) { output.seekMap(seekMap); }
            });
        }
    }

    /** Holds back a video/x-unknown format until the first frame says what it is. */
    private static final class Fixing implements TrackOutput {
        private final TrackOutput out;
        @Nullable private Format pending;

        Fixing(TrackOutput out) { this.out = out; }

        @Override
        public void format(@NonNull Format format) {
            if (MimeTypes.VIDEO_UNKNOWN.equals(format.sampleMimeType)) pending = format; else out.format(format);
        }

        @Override
        public int sampleData(@NonNull DataReader input, int length, boolean allowEndOfInput, int part) throws IOException {
            if (pending == null) return out.sampleData(input, length, allowEndOfInput, part);
            byte[] buf = new byte[length];
            int n = input.read(buf, 0, length);
            if (n == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT;
                throw new java.io.EOFException();
            }
            resolve(buf, n);
            out.sampleData(new ParsableByteArray(buf, n), n, part);
            return n;
        }

        @Override
        public void sampleData(@NonNull ParsableByteArray data, int length, int part) {
            if (pending != null) {
                byte[] buf = new byte[length];
                int start = data.getPosition();
                System.arraycopy(data.getData(), start, buf, 0, length);
                resolve(buf, length);
            }
            out.sampleData(data, length, part);
        }

        private void resolve(byte[] buf, int n) {
            Format f = pending;
            pending = null;
            Object[] found = detect(buf, n);
            if (found == null) { out.format(f); return; }
            @SuppressWarnings("unchecked") List<byte[]> csd = (List<byte[]>) found[1];
            Format.Builder b = f.buildUpon().setSampleMimeType((String) found[0]);
            if (csd != null) b.setInitializationData(new ArrayList<>(csd));
            android.util.Log.i("QTV", "unknown FourCC video read as " + found[0]);
            out.format(b.build());
        }

        @Override
        public void sampleMetadata(long timeUs, int flags, int size, int offset, @Nullable CryptoData cryptoData) {
            out.sampleMetadata(timeUs, flags, size, offset, cryptoData);
        }
    }
}
