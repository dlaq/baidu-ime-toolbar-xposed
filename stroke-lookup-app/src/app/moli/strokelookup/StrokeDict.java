package app.moli.strokelookup;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Offline single-character 5-stroke dictionary backed by MSTK v1 binary asset.
 */
public final class StrokeDict {
    private static final char[] CODE_CHARS = {'h', 's', 'p', 'n', 'z'};

    private static volatile StrokeDict sInstance;

    public static final class Entry {
        public final int codePoint;
        public final String strokes;
        public final String pinyin;
        public final int freq;

        public Entry(int codePoint, String strokes, String pinyin, int freq) {
            this.codePoint = codePoint;
            this.strokes = strokes;
            this.pinyin = pinyin;
            this.freq = freq;
        }

        public String getCharString() {
            return new String(Character.toChars(codePoint));
        }
    }

    private final int[] cps;
    private final byte[] lens;
    private final int[] offsets;
    private final byte[] packed;
    private final int[] pyIdx;
    private final int[] freqs;
    private final String[] pyTable;

    private StrokeDict(int[] cps, byte[] lens, int[] offsets, byte[] packed,
                       int[] pyIdx, int[] freqs, String[] pyTable) {
        this.cps = cps;
        this.lens = lens;
        this.offsets = offsets;
        this.packed = packed;
        this.pyIdx = pyIdx;
        this.freqs = freqs;
        this.pyTable = pyTable;
    }

    public static StrokeDict get(Context context) throws IOException {
        StrokeDict inst = sInstance;
        if (inst != null) {
            return inst;
        }
        synchronized (StrokeDict.class) {
            inst = sInstance;
            if (inst == null) {
                try (InputStream in = context.getAssets().open("stroke_order.bin")) {
                    inst = loadFromStream(in);
                }
                sInstance = inst;
            }
            return inst;
        }
    }

    public static StrokeDict loadFromStream(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(81920);
        byte[] buf = new byte[8192];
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
        int[] freqs = new int[charCount];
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
            freqs[i] = data[pos++] & 0xFF;
        }

        return new StrokeDict(cps, lens, offsets, packedOut.toByteArray(), pyIdx, freqs, pyTable);
    }

    public int size() {
        return cps.length;
    }

    public Entry lookup(int cp) {
        int idx = Arrays.binarySearch(cps, cp);
        if (idx < 0) {
            return null;
        }
        return entryAt(idx);
    }

    private Entry entryAt(int idx) {
        int pid = pyIdx[idx];
        String py = (pid == 0xFFFF || pid >= pyTable.length) ? "" : pyTable[pid];
        return new Entry(cps[idx], decodeStrokes(idx), py, freqs[idx]);
    }

    private String decodeStrokes(int idx) {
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
        return new String(out);
    }

    private boolean matchesPrefix(int idx, char[] prefix) {
        int slen = lens[idx] & 0xFF;
        if (slen < prefix.length) {
            return false;
        }
        int off = offsets[idx];
        for (int i = 0; i < prefix.length; i++) {
            int v = packed[off + (i / 3)] & 0xFF;
            int rem = i % 3;
            int d = rem == 0 ? (v % 5) : (rem == 1 ? ((v / 5) % 5) : ((v / 25) % 5));
            if (CODE_CHARS[d] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    public List<Entry> searchByPinyin(String rawQuery, int limit) {
        if (rawQuery == null) {
            return Collections.emptyList();
        }
        String q = rawQuery.trim().toLowerCase().replace("ü", "v");
        if (q.isEmpty()) {
            return Collections.emptyList();
        }
        List<Integer> exact = new ArrayList<>();
        List<Integer> prefix = new ArrayList<>();
        for (int i = 0; i < cps.length; i++) {
            int pid = pyIdx[i];
            if (pid == 0xFFFF || pid >= pyTable.length) {
                continue;
            }
            String py = pyTable[pid];
            boolean isExact = false;
            boolean isPref = false;
            int start = 0;
            while (start <= py.length()) {
                int slash = py.indexOf('/', start);
                String part = slash < 0 ? py.substring(start) : py.substring(start, slash);
                if (part.equals(q)) {
                    isExact = true;
                    break;
                } else if (part.startsWith(q)) {
                    isPref = true;
                }
                if (slash < 0) {
                    break;
                }
                start = slash + 1;
            }
            if (isExact) {
                exact.add(i);
            } else if (isPref) {
                prefix.add(i);
            }
        }
        exact.sort((a, b) -> Integer.compare(freqs[b], freqs[a]));
        prefix.sort((a, b) -> Integer.compare(freqs[b], freqs[a]));

        List<Entry> out = new ArrayList<>(Math.min(limit, exact.size() + prefix.size()));
        for (int idx : exact) {
            out.add(entryAt(idx));
            if (out.size() >= limit) {
                return out;
            }
        }
        for (int idx : prefix) {
            out.add(entryAt(idx));
            if (out.size() >= limit) {
                return out;
            }
        }
        return out;
    }

    public static String normalizeStrokeQuery(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '1':
                case '一':
                case 'h':
                case 'H':
                    sb.append('h');
                    break;
                case '2':
                case '丨':
                case 's':
                case 'S':
                    sb.append('s');
                    break;
                case '3':
                case '丿':
                case 'p':
                case 'P':
                    sb.append('p');
                    break;
                case '4':
                case '丶':
                case 'n':
                case 'N':
                    sb.append('n');
                    break;
                case '5':
                case '乙':
                case 'z':
                case 'Z':
                    sb.append('z');
                    break;
                default:
                    break;
            }
        }
        return sb.toString();
    }

    public List<Entry> searchByStrokePrefix(String rawQuery, int limit) {
        String norm = normalizeStrokeQuery(rawQuery);
        if (norm.isEmpty()) {
            return Collections.emptyList();
        }
        char[] prefix = norm.toCharArray();
        List<Integer> hits = new ArrayList<>();
        for (int i = 0; i < cps.length; i++) {
            if (matchesPrefix(i, prefix)) {
                hits.add(i);
            }
        }
        hits.sort((a, b) -> {
            int cmp = Integer.compare(lens[a] & 0xFF, lens[b] & 0xFF);
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(freqs[b], freqs[a]);
        });
        List<Entry> out = new ArrayList<>(Math.min(limit, hits.size()));
        for (int i = 0; i < hits.size() && i < limit; i++) {
            out.add(entryAt(hits.get(i)));
        }
        return out;
    }

    public List<Entry> extractKnownCjk(CharSequence text, int maxCount) {
        if (text == null || text.length() == 0 || maxCount <= 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>();
        int i = 0;
        while (i < text.length() && out.size() < maxCount) {
            int cp = Character.codePointAt(text, i);
            i += Character.charCount(cp);
            Entry e = lookup(cp);
            if (e != null) {
                out.add(e);
            }
        }
        return out;
    }

    public static char toGlyph(char c) {
        switch (c) {
            case 'h': return '一';
            case 's': return '丨';
            case 'p': return '丿';
            case 'n': return '丶';
            case 'z': return '乙';
            default: return '?';
        }
    }

    public static char toDigit(char c) {
        switch (c) {
            case 'h': return '1';
            case 's': return '2';
            case 'p': return '3';
            case 'n': return '4';
            case 'z': return '5';
            default: return '?';
        }
    }

    public static String toName(char c) {
        switch (c) {
            case 'h': return "横(含提)";
            case 's': return "竖(含竖钩)";
            case 'p': return "撇";
            case 'n': return "捺(含点)";
            case 'z': return "折(含钩弯)";
            default: return "";
        }
    }

    public static String toShortName(char c) {
        switch (c) {
            case 'h': return "横";
            case 's': return "竖";
            case 'p': return "撇";
            case 'n': return "点/捺";
            case 'z': return "折";
            default: return "";
        }
    }

    public static String toDigits(String strokes) {
        StringBuilder sb = new StringBuilder(strokes.length());
        for (int i = 0; i < strokes.length(); i++) {
            sb.append(toDigit(strokes.charAt(i)));
        }
        return sb.toString();
    }

    public static String toGroupedGlyphs(String strokes) {
        StringBuilder sb = new StringBuilder(strokes.length() + strokes.length() / 4);
        for (int i = 0; i < strokes.length(); i++) {
            if (i > 0 && (i % 4) == 0) {
                sb.append(' ');
            }
            sb.append(toGlyph(strokes.charAt(i)));
        }
        return sb.toString();
    }
}
