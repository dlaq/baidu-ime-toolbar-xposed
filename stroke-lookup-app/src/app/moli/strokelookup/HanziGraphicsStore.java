package app.moli.strokelookup;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Path;
import android.util.LruCache;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.zip.InflaterInputStream;

/**
 * Random-access reader for optional MHZG v1 stroke vector animation asset (hanzi_graphics.mhzg).
 * Gracefully degrades to unavailable if the asset is not bundled or a character is absent.
 */
public final class HanziGraphicsStore {
    private static final String ASSET_NAME = "hanzi_graphics.mhzg";
    private static volatile HanziGraphicsStore sInstance;
    private static volatile boolean sUnavailable = false;

    public static final class GlyphData {
        public final Path[] strokes;
        public final float[][][] medians;

        GlyphData(Path[] strokes, float[][][] medians) {
            this.strokes = strokes;
            this.medians = medians;
        }
    }

    private final Context appContext;
    private final int[] cps;
    private final int blockSize;
    private final int[] blockFileOffsets;
    private final int[] blockCompLens;
    private final int[] blockRawLens;
    private final LruCache<Integer, GlyphData> cache = new LruCache<>(24);

    private HanziGraphicsStore(Context appContext, int[] cps, int blockSize,
                               int[] blockFileOffsets, int[] blockCompLens, int[] blockRawLens) {
        this.appContext = appContext;
        this.cps = cps;
        this.blockSize = blockSize;
        this.blockFileOffsets = blockFileOffsets;
        this.blockCompLens = blockCompLens;
        this.blockRawLens = blockRawLens;
    }

    public static HanziGraphicsStore get(Context context) {
        if (sUnavailable) {
            return null;
        }
        HanziGraphicsStore inst = sInstance;
        if (inst != null) {
            return inst;
        }
        synchronized (HanziGraphicsStore.class) {
            if (sUnavailable) {
                return null;
            }
            inst = sInstance;
            if (inst == null) {
                try {
                    inst = open(context.getApplicationContext());
                    sInstance = inst;
                } catch (Throwable t) {
                    sUnavailable = true;
                    return null;
                }
            }
            return inst;
        }
    }

    private static HanziGraphicsStore open(Context appContext) throws IOException {
        try (AssetFileDescriptor afd = appContext.getAssets().openFd(ASSET_NAME);
             FileInputStream fis = afd.createInputStream();
             DataInputStream dis = new DataInputStream(fis)) {
            byte[] magic = new byte[5];
            dis.readFully(magic);
            if (magic[0] != 'M' || magic[1] != 'H' || magic[2] != 'Z' || magic[3] != 'G' || magic[4] != 1) {
                throw new IOException("Invalid MHZG header");
            }
            int charCount = dis.readInt();
            int blockCount = dis.readUnsignedShort();
            int blockSize = dis.readUnsignedByte();

            int[] cps = new int[charCount];
            for (int i = 0; i < charCount; i++) {
                cps[i] = dis.readInt();
            }
            int[] fileOffsets = new int[blockCount];
            int[] compLens = new int[blockCount];
            int[] rawLens = new int[blockCount];
            for (int i = 0; i < blockCount; i++) {
                fileOffsets[i] = dis.readInt();
                compLens[i] = dis.readInt();
                rawLens[i] = dis.readInt();
            }
            return new HanziGraphicsStore(appContext, cps, blockSize, fileOffsets, compLens, rawLens);
        }
    }

    public boolean hasGlyph(int cp) {
        return Arrays.binarySearch(cps, cp) >= 0;
    }

    public GlyphData getGlyph(int cp) {
        GlyphData cached = cache.get(cp);
        if (cached != null) {
            return cached;
        }
        int idx = Arrays.binarySearch(cps, cp);
        if (idx < 0) {
            return null;
        }
        int blockIdx = idx / blockSize;
        int inBlockIdx = idx % blockSize;
        try {
            byte[] rawBlock = readBlock(blockIdx);
            GlyphData gd = decodeEntry(rawBlock, inBlockIdx, blockIdx);
            if (gd != null) {
                cache.put(cp, gd);
            }
            return gd;
        } catch (Throwable t) {
            return null;
        }
    }

    private synchronized byte[] readBlock(int blockIdx) throws IOException {
        int fileOff = blockFileOffsets[blockIdx];
        int compLen = blockCompLens[blockIdx];
        int rawLen = blockRawLens[blockIdx];

        byte[] compBuf = new byte[compLen];
        try (AssetFileDescriptor afd = appContext.getAssets().openFd(ASSET_NAME);
             FileInputStream fis = afd.createInputStream();
             FileChannel ch = fis.getChannel()) {
            ch.position(afd.getStartOffset() + fileOff);
            ByteBuffer bb = ByteBuffer.wrap(compBuf);
            while (bb.hasRemaining()) {
                int r = ch.read(bb);
                if (r < 0) {
                    throw new EOFException("Unexpected EOF reading MHZG block");
                }
            }
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream(rawLen);
        byte[] tmp = new byte[4096];
        try (InflaterInputStream iis = new InflaterInputStream(new ByteArrayInputStream(compBuf))) {
            int n;
            while ((n = iis.read(tmp)) != -1) {
                baos.write(tmp, 0, n);
            }
        }
        return baos.toByteArray();
    }

    private GlyphData decodeEntry(byte[] rawBlock, int inBlockIdx, int blockIdx) throws IOException {
        int m = Math.min(blockSize, cps.length - blockIdx * blockSize);
        if (inBlockIdx >= m) {
            return null;
        }
        int tableBytes = m * 4;
        int relOff = readInt(rawBlock, inBlockIdx * 4);
        int pos = tableBytes + relOff;

        int strokeCount = rawBlock[pos++] & 0xFF;
        Path[] strokes = new Path[strokeCount];
        float[][][] medians = new float[strokeCount][][];

        for (int s = 0; s < strokeCount; s++) {
            int opCount = ((rawBlock[pos] & 0xFF) << 8) | (rawBlock[pos + 1] & 0xFF);
            pos += 2;
            Path path = new Path();
            for (int o = 0; o < opCount; o++) {
                int op = rawBlock[pos++] & 0xFF;
                switch (op) {
                    case 0: {
                        float x = readShort(rawBlock, pos);
                        float y = 900f - readShort(rawBlock, pos + 2);
                        pos += 4;
                        path.moveTo(x, y);
                        break;
                    }
                    case 1: {
                        float x = readShort(rawBlock, pos);
                        float y = 900f - readShort(rawBlock, pos + 2);
                        pos += 4;
                        path.lineTo(x, y);
                        break;
                    }
                    case 2: {
                        float cx = readShort(rawBlock, pos);
                        float cy = 900f - readShort(rawBlock, pos + 2);
                        float x = readShort(rawBlock, pos + 4);
                        float y = 900f - readShort(rawBlock, pos + 6);
                        pos += 8;
                        path.quadTo(cx, cy, x, y);
                        break;
                    }
                    case 3: {
                        float c1x = readShort(rawBlock, pos);
                        float c1y = 900f - readShort(rawBlock, pos + 2);
                        float c2x = readShort(rawBlock, pos + 4);
                        float c2y = 900f - readShort(rawBlock, pos + 6);
                        float x = readShort(rawBlock, pos + 8);
                        float y = 900f - readShort(rawBlock, pos + 10);
                        pos += 12;
                        path.cubicTo(c1x, c1y, c2x, c2y, x, y);
                        break;
                    }
                    case 4: {
                        path.close();
                        break;
                    }
                    default:
                        throw new IOException("Unknown SVG op: " + op);
                }
            }
            strokes[s] = path;

            int medCount = rawBlock[pos++] & 0xFF;
            float[][] med = new float[medCount][2];
            for (int p = 0; p < medCount; p++) {
                med[p][0] = readShort(rawBlock, pos);
                med[p][1] = 900f - readShort(rawBlock, pos + 2);
                pos += 4;
            }
            medians[s] = med;
        }
        return new GlyphData(strokes, medians);
    }

    private static int readInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static short readShort(byte[] b, int off) {
        return (short) (((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF));
    }
}
