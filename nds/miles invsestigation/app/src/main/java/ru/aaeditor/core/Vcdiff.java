package ru.aaeditor.core;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import org.tukaani.xz.XZInputStream;

/** Патчи xdelta3 (VCDIFF, RFC 3284 + контрольная сумма Adler-32). Чистая Java, без NDK. */
public final class Vcdiff {
    private static final int BLOCK = 32, WINDOW = 1 << 22, MIN_COPY = 24;

    // ---------------------------------------------------------------- создание

    public static void encode(File source, File target, File patch) throws IOException {
        ByteBuffer s = Rom.map(source), t = Rom.map(target);
        int[] index = index(s);
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(patch))) {
            o.write(new byte[]{(byte) 0xD6, (byte) 0xC3, (byte) 0xC4, 0, 0});
            int n = t.limit();
            for (int p = 0; p < n; p += WINDOW) window(s, t, p, Math.min(WINDOW, n - p), index, o);
        }
    }

    private static int hash(ByteBuffer b, int p) {
        long h = b.getLong(p) * 0x9E3779B97F4A7C15L;
        h = (h ^ b.getLong(p + 8)) * 0xC2B2AE3D27D4EB4FL;
        h = (h ^ b.getLong(p + 16)) * 0x165667B19E3779F9L;
        h = (h ^ b.getLong(p + 24)) * 0x9E3779B97F4A7C15L;
        return (int) (h >>> 43); // 21 бит
    }

    private static int[] index(ByteBuffer s) {
        int[] t = new int[1 << 21];
        for (int p = s.limit() / BLOCK * BLOCK - BLOCK; p >= 0; p -= BLOCK) t[hash(s, p)] = p + 1;
        return t;
    }

    private static int match(ByteBuffer s, int sp, ByteBuffer t, int tp, int end) {
        int n = Math.min(s.limit() - sp, end - tp), i = 0;
        while (i + 8 <= n && s.getLong(sp + i) == t.getLong(tp + i)) i += 8;
        while (i < n && s.get(sp + i) == t.get(tp + i)) i++;
        return i;
    }

    private static void window(ByteBuffer s, ByteBuffer t, int from, int len, int[] index, OutputStream out) throws IOException {
        int end = from + len, p = from, lit = from, shift = 0, segLo = Integer.MAX_VALUE, segHi = 0, cnt = 0;
        int[] ops = new int[96]; // тройки: позиция в target, позиция в source, длина
        while (p < end) {
            int sp = p + shift, m = 0;
            if (sp >= 0 && sp < s.limit()) m = match(s, sp, t, p, end);
            if (m < MIN_COPY && shift != 0 && p < s.limit()) {
                int m2 = match(s, p, t, p, end);
                if (m2 >= MIN_COPY) { m = m2; sp = p; }
            }
            if (m < MIN_COPY && p + BLOCK <= end) {
                int c = index[hash(t, p)] - 1;
                if (c >= 0) { int m3 = match(s, c, t, p, end); if (m3 >= BLOCK) { m = m3; sp = c; } }
            }
            if (m < MIN_COPY) { p++; continue; }
            while (p > lit && sp > 0 && t.get(p - 1) == s.get(sp - 1)) { p--; sp--; m++; }
            if (cnt * 3 + 3 > ops.length) ops = Arrays.copyOf(ops, ops.length * 2);
            ops[cnt * 3] = p; ops[cnt * 3 + 1] = sp; ops[cnt * 3 + 2] = m;
            cnt++;
            segLo = Math.min(segLo, sp);
            segHi = Math.max(segHi, sp + m);
            shift = sp - p;
            p += m;
            lit = p;
        }
        ByteArrayOutputStream data = new ByteArrayOutputStream(), inst = new ByteArrayOutputStream(), addr = new ByteArrayOutputStream();
        int pos = from;
        for (int i = 0; i <= cnt; i++) {
            int next = i < cnt ? ops[i * 3] : end;
            if (next > pos) {
                inst.write(1); // ADD, размер отдельно
                num(inst, next - pos);
                data.write(Rom.bytes(t, pos, next - pos));
            }
            if (i == cnt) break;
            inst.write(19); // COPY, режим SELF, размер отдельно
            num(inst, ops[i * 3 + 2]);
            num(addr, ops[i * 3 + 1] - segLo);
            pos = next + ops[i * 3 + 2];
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        num(body, len);
        body.write(0);
        num(body, data.size());
        num(body, inst.size());
        num(body, addr.size());
        int a = adler(Rom.bytes(t, from, len), len);
        for (int k = 24; k >= 0; k -= 8) body.write(a >>> k);
        data.writeTo(body);
        inst.writeTo(body);
        addr.writeTo(body);
        out.write(cnt > 0 ? 5 : 4); // VCD_SOURCE | VCD_ADLER32
        if (cnt > 0) { num(out, segHi - segLo); num(out, segLo); }
        num(out, body.size());
        body.writeTo(out);
    }

    private static void num(OutputStream o, int v) throws IOException {
        for (int s = 28; s > 0; s -= 7) if (v >>> s != 0) o.write(v >>> s & 127 | 128);
        o.write(v & 127);
    }

    private static int adler(byte[] b, int n) {
        java.util.zip.Adler32 a = new java.util.zip.Adler32();
        a.update(b, 0, n);
        return (int) a.getValue();
    }

    // ---------------------------------------------------------------- применение

    private static final class In extends InputStream {
        final byte[] b; int p; final int end;
        In(byte[] b, int p, int end) {
            if (p < 0 || end < p || end > b.length) throw bad();
            this.b = b; this.p = p; this.end = end;
        }
        @Override public int read() { return p < end ? b[p++] & 255 : -1; }
        int u8() { if (p >= end) throw bad(); return b[p++] & 255; }
        int num() {
            long v = 0;
            for (int i = 0; i < 6; i++) {
                int c = u8();
                v = v << 7 | c & 127;
                if (c < 128) { if (v > Integer.MAX_VALUE) throw bad(); return (int) v; }
            }
            throw bad();
        }
        In sub(int n) { if (n > end - p) throw bad(); In r = new In(b, p, p + n); p += n; return r; }
    }

    private static IllegalArgumentException bad() { return new IllegalArgumentException("Патч повреждён или это не .xdelta"); }

    /** Вторичное сжатие LZMA: у каждого типа секций один поток xz, который тянется через все окна. */
    private static final class Lzma extends InputStream {
        private In part;
        private XZInputStream xz;
        @Override public int read() { return part.read(); }
        @Override public int read(byte[] b, int o, int n) {
            if (n == 0) return 0;
            int c = Math.min(n, part.end - part.p);
            if (c <= 0) return -1;
            System.arraycopy(part.b, part.p, b, o, c);
            part.p += c;
            return c;
        }
        In unpack(In in) throws IOException {
            int size = in.num();
            if (size > 1 << 28) throw bad();
            part = in;
            if (xz == null) xz = new XZInputStream(this, 1 << 17, false);
            byte[] r = new byte[size];
            for (int k = 0; k < size; ) {
                int c = xz.read(r, k, size - k);
                if (c <= 0) throw bad();
                k += c;
            }
            return new In(r, 0, size);
        }
    }

    private static final int[][] CODES = codes(); // {тип1, размер1, режим1, тип2, размер2, режим2}; 1 ADD, 2 RUN, 3 COPY

    private static int[][] codes() {
        int[][] t = new int[256][];
        int i = 0;
        t[i++] = new int[]{2, 0, 0, 0, 0, 0};
        for (int s = 0; s <= 17; s++) t[i++] = new int[]{1, s, 0, 0, 0, 0};
        for (int m = 0; m < 9; m++) {
            t[i++] = new int[]{3, 0, m, 0, 0, 0};
            for (int s = 4; s <= 18; s++) t[i++] = new int[]{3, s, m, 0, 0, 0};
        }
        for (int m = 0; m < 6; m++) for (int a = 1; a <= 4; a++) for (int s = 4; s <= 6; s++) t[i++] = new int[]{1, a, 0, 3, s, m};
        for (int m = 6; m < 9; m++) for (int a = 1; a <= 4; a++) t[i++] = new int[]{1, a, 0, 3, 4, m};
        for (int m = 0; m < 9; m++) t[i++] = new int[]{3, 4, m, 1, 1, 0};
        return t;
    }

    public static void decode(File source, File patch, File target) throws IOException {
        ByteBuffer s = Rom.map(source);
        byte[] pb;
        if (patch.length() > 200_000_000L) throw new IllegalArgumentException("Патч слишком большой");
        try (RandomAccessFile r = new RandomAccessFile(patch, "r")) { pb = new byte[(int) r.length()]; r.readFully(pb); }
        In in = new In(pb, 0, pb.length);
        if (in.u8() != 0xD6 || in.u8() != 0xC3 || in.u8() != 0xC4 || in.u8() != 0) throw bad();
        int hi = in.u8();
        if ((hi & 1) != 0) {
            int id = in.u8();
            if (id != 2) throw new IllegalArgumentException("Патч сжат методом " + (id == 1 ? "DJW" : id == 16 ? "FGK" : "№" + id) + ", он не поддерживается. Попросите автора создать патч с ключом «-S lzma» или «-S none».");
        }
        if ((hi & 2) != 0) throw new IllegalArgumentException("Патч с нестандартной таблицей кодов не поддерживается");
        if ((hi & 4) != 0) in.sub(in.num());
        Lzma[] lz = {new Lzma(), new Lzma(), new Lzma()};
        try (RandomAccessFile w = new RandomAccessFile(target, "rw")) {
            w.setLength(0);
            FileChannel c = w.getChannel();
            while (in.p < in.end) c.write(ByteBuffer.wrap(window(s, in, lz)));
        }
    }

    private static byte[] window(ByteBuffer s, In in, Lzma[] lz) throws IOException {
        int wi = in.u8(), segLen = 0, segPos = 0;
        if ((wi & 2) != 0) throw new IllegalArgumentException("Этот вид патча (VCD_TARGET) не поддерживается");
        if ((wi & 1) != 0) { segLen = in.num(); segPos = in.num(); }
        if ((long) segPos + segLen > s.limit()) throw new IllegalArgumentException("Патч сделан для другого файла: исходный ROM не подходит");
        In d = in.sub(in.num());
        int len = d.num();
        if (len > 1 << 28) throw bad();
        int di = d.u8(), nd = d.num(), ni = d.num(), na = d.num(), sum = 0;
        if ((wi & 4) != 0) for (int k = 0; k < 4; k++) sum = sum << 8 | d.u8();
        In data = d.sub(nd), inst = d.sub(ni), addr = d.sub(na);
        if ((di & 1) != 0) data = lz[0].unpack(data);
        if ((di & 2) != 0) inst = lz[1].unpack(inst);
        if ((di & 4) != 0) addr = lz[2].unpack(addr);
        byte[] out = new byte[len];
        int pos = 0, slot = 0;
        int[] near = new int[4], same = new int[768];
        while (inst.p < inst.end) {
            int[] op = CODES[inst.u8()];
            for (int k = 0; k < 6; k += 3) {
                int type = op[k];
                if (type == 0) continue;
                int n = op[k + 1] == 0 ? inst.num() : op[k + 1];
                if (n > len - pos) throw bad();
                if (type == 1) {
                    if (n > data.end - data.p) throw bad();
                    System.arraycopy(data.b, data.p, out, pos, n);
                    data.p += n;
                } else if (type == 2) Arrays.fill(out, pos, pos + n, (byte) data.u8());
                else {
                    int mode = op[k + 2], here = segLen + pos, a;
                    if (mode == 0) a = addr.num();
                    else if (mode == 1) a = here - addr.num();
                    else if (mode < 6) a = near[mode - 2] + addr.num();
                    else a = same[(mode - 6) * 256 + addr.u8()];
                    if (a < 0 || a >= here) throw bad();
                    near[slot] = a;
                    slot = (slot + 1) & 3;
                    same[a % 768] = a;
                    int i = 0;
                    if (a < segLen) {
                        i = Math.min(n, segLen - a);
                        ByteBuffer c = s.duplicate();
                        c.position(segPos + a);
                        c.get(out, pos, i);
                    }
                    for (; i < n; i++) out[pos + i] = out[a + i - segLen];
                }
                pos += n;
            }
        }
        if (pos != len) throw bad();
        if ((wi & 4) != 0 && adler(out, len) != sum)
            throw new IllegalArgumentException("Контрольная сумма не сошлась: патч сделан для другой версии ROM");
        return out;
    }

    private Vcdiff() {}
}
