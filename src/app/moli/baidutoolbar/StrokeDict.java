package app.moli.baidutoolbar;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Lightweight lazy-loaded offline 5-stroke lookup table embedded via StrokeData.CHUNKS.
 * Decodes MSTK v1 in memory without needing APK asset file paths under NPatch --hidelibs.
 */
final class StrokeDict {
    private static final char[] CODE_CHARS = {'h', 's', 'p', 'n', 'z'};
    private static volatile StrokeDict sInstance;

    static final class Entry {
        final int codePoint;
        final String strokes;
        final String pinyin;

        Entry(int codePoint, String strokes, String pinyin) {
            this.codePoint = codePoint;
            this.strokes = strokes;
            this.pinyin = pinyin;
        }

        String charString() {
            return new String(Character.toChars(codePoint));
        }
    }

    private final int[] cps;
    private final byte[] lens;
    private final int[] offsets;
    private final byte[] packed;
    private final int[] pyIdx;
    private final String[] pyTable;

    private StrokeDict(int[] cps, byte[] lens, int[] offsets, byte[] packed, int[] pyIdx, String[] pyTable) {
        this.cps = cps;
        this.lens = lens;
        this.offsets = offsets;
        this.packed = packed;
        this.pyIdx = pyIdx;
        this.pyTable = pyTable;
    }

    static StrokeDict get() {
        StrokeDict inst = sInstance;
        if (inst != null) {
            return inst;
        }
        synchronized (StrokeDict.class) {
            inst = sInstance;
            if (inst == null) {
                try {
                    inst = decodeFromChunks(StrokeData.CHUNKS);
                    sInstance = inst;
                } catch (Throwable t) {
                    return null;
                }
            }
            return inst;
        }
    }

    static StrokeDict decodeFromChunks(String[] chunks) throws IOException {
        int totalLen = 0;
        for (String c : chunks) {
            totalLen += c.length();
        }
        StringBuilder sb = new StringBuilder(totalLen);
        for (String c : chunks) {
            sb.append(c);
        }
        byte[] gz = Base64.getDecoder().decode(sb.toString());
        byte[] data;
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz));
             ByteArrayOutputStream baos = new ByteArrayOutputStream(81920)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = gis.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            data = baos.toByteArray();
        }
        return loadFromStream(new ByteArrayInputStream(data));
    }

    static StrokeDict loadFromStream(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(81920);
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        byte[] data = baos.toByteArray();
        if (data.length < 11
                || data[0] != 'M' || data[1] != 'S' || data[2] != 'T' || data[3] != 'K'
                || data[4] != 1) {
            throw new IOException("Invalid MSTK v1 header");
        }
        int pos = 5;
        int charCount = ((data[pos] & 0xFF) << 24)
                | ((data[pos + 1] & 0xFF) << 16)
                | ((data[pos + 2] & 0xFF) << 8)
                | (data[pos + 3] & 0xFF);
        pos += 4;
        int pyCount = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
        pos += 2;

        String[] pyTable = new String[pyCount];
        for (int i = 0; i < pyCount; i++) {
            int len = data[pos++] & 0xFF;
            pyTable[i] = new String(data, pos, len, StandardCharsets.US_ASCII);
            pos += len;
        }

        int[] cps = new int[charCount];
        byte[] lens = new byte[charCount];
        int[] offsets = new int[charCount];
        int[] pyIdx = new int[charCount];
        ByteArrayOutputStream packedOut = new ByteArrayOutputStream(charCount * 4);

        int prevCp = 0;
        for (int i = 0; i < charCount; i++) {
            int delta = 0;
            int shift = 0;
            while (true) {
                int b = data[pos++] & 0xFF;
                delta |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    break;
                }
                shift += 7;
            }
            int cp = prevCp + delta;
            prevCp = cp;
            cps[i] = cp;

            int slen = data[pos++] & 0xFF;
            lens[i] = (byte) slen;
            int nbytes = (slen + 2) / 3;
            offsets[i] = packedOut.size();
            packedOut.write(data, pos, nbytes);
            pos += nbytes;

            int pid = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            pyIdx[i] = pid;
            pos += 1; // skip freq byte
        }
        return new StrokeDict(cps, lens, offsets, packedOut.toByteArray(), pyIdx, pyTable);
    }

    int size() {
        return cps.length;
    }

    Entry lookup(int cp) {
        int idx = Arrays.binarySearch(cps, cp);
        if (idx < 0) {
            return null;
        }
        int slen = lens[idx] & 0xFF;
        int off = offsets[idx];
        char[] out = new char[slen];
        int pos = 0;
        int nbytes = (slen + 2) / 3;
        for (int b = 0; b < nbytes; b++) {
            int v = packed[off + b] & 0xFF;
            out[pos++] = CODE_CHARS[v % 5];
            if (pos < slen) {
                out[pos++] = CODE_CHARS[(v / 5) % 5];
            }
            if (pos < slen) {
                out[pos++] = CODE_CHARS[(v / 25) % 5];
            }
        }
        int pid = pyIdx[idx];
        String py = (pid == 0xFFFF || pid >= pyTable.length) ? "" : pyTable[pid];
        return new Entry(cp, new String(out), py);
    }

    int[] extractKnownCjk(CharSequence text, int maxCount, boolean fromEnd) {
        if (text == null || text.length() == 0 || maxCount <= 0) {
            return new int[0];
        }
        List<Integer> list = new ArrayList<>();
        if (!fromEnd) {
            int i = 0;
            while (i < text.length() && list.size() < maxCount) {
                int cp = Character.codePointAt(text, i);
                i += Character.charCount(cp);
                if (Arrays.binarySearch(cps, cp) >= 0) {
                    list.add(cp);
                }
            }
        } else {
            int i = text.length();
            while (i > 0 && list.size() < maxCount) {
                int cp = Character.codePointBefore(text, i);
                i -= Character.charCount(cp);
                if (Arrays.binarySearch(cps, cp) >= 0) {
                    list.add(0, cp);
                }
            }
        }
        int[] res = new int[list.size()];
        for (int k = 0; k < list.size(); k++) {
            res[k] = list.get(k);
        }
        return res;
    }

    static char toGlyph(char c) {
        switch (c) {
            case 'h': return '一';
            case 's': return '丨';
            case 'p': return '丿';
            case 'n': return '丶';
            case 'z': return '乙';
            default: return '?';
        }
    }

    static char toDigit(char c) {
        switch (c) {
            case 'h': return '1';
            case 's': return '2';
            case 'p': return '3';
            case 'n': return '4';
            case 'z': return '5';
            default: return '?';
        }
    }
}
