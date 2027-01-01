package ru.aaeditor.core;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/** Картинки игры: контейнеры .bin, сжатие LZ10/LZ11, спрайты NCER+NCGR с палитрой NCLR → PNG. */
final class Gfx {
    private Gfx() {}

    /** Контейнер: таблица {смещение, размер распакованных данных | признак сжатия}. */
    static final class Pack {
        private final Rom rom;
        private final int start, end;
        final int count;

        Pack(Rom rom, String file) {
            this.rom = rom;
            int[] r = rom.file(file);
            if (r == null) throw new IllegalArgumentException("Нет файла " + file);
            start = r[0];
            end = r[1];
            count = rom.data.getInt(start) / 8;
        }

        byte[] get(int i) {
            if (i < 0 || i >= count) throw new IllegalArgumentException("Нет записи " + i);
            int off = rom.data.getInt(start + i * 8), size = rom.data.getInt(start + i * 8 + 4);
            if (size >= 0) return Rom.bytes(rom.data, start + off, size);
            int next = end - start;
            if (i + 1 < count) next = rom.data.getInt(start + i * 8 + 8);
            return unlz(Rom.bytes(rom.data, start + off, next - off));
        }

        /** Начало записи, чтобы узнать её вид, не распаковывая целиком. */
        byte[] head(int i, int n) {
            int off = rom.data.getInt(start + i * 8), size = rom.data.getInt(start + i * 8 + 4);
            if (size >= 0) return Rom.bytes(rom.data, start + off, Math.min(n, size));
            return unlz(Rom.bytes(rom.data, start + off, Math.min(n * 2 + 16, end - start - off)), n);
        }

        /** Файл с новыми записями; остальные переносятся как есть. */
        byte[] rebuild(java.util.Map<Integer, byte[]> now) {
            byte[] table = Rom.bytes(rom.data, start, count * 8);
            ByteArrayOutputStream o = new ByteArrayOutputStream(end - start + 1024);
            o.write(table, 0, table.length);
            for (int i = 0; i < count; i++) {
                int off = Rom.u32(table, i * 8), size = Rom.u32(table, i * 8 + 4), next = i + 1 < count ? Rom.u32(table, i * 8 + 8) : end - start;
                byte[] b;
                if (now.containsKey(i)) {
                    b = now.get(i);
                    if (b.length != (size & 0x7FFFFFFF)) throw new IllegalArgumentException("Размер картинки изменился");
                    if (size < 0) b = lz11(b);
                } else b = Rom.bytes(rom.data, start + off, next - off);
                Rom.put32(table, i * 8, o.size());
                o.write(b, 0, b.length);
                if (now.containsKey(i)) while (o.size() % (off % 4 == 0 && next % 4 == 0 ? 4 : 2) != 0) o.write(0);
            }
            byte[] r = o.toByteArray();
            System.arraycopy(table, 0, r, 0, table.length);
            return r;
        }

        /** Ближайшая палитра перед записью i. */
        int[] palette(int i) {
            for (int k = i - 1; k >= 0; k--) {
                byte[] b = get(k);
                if (is(b, "RLCN")) return colors(b);
            }
            throw new IllegalArgumentException("Нет палитры");
        }

        Image sprite(int i) {
            byte[] b = get(i);
            if (Rom.u32(b, 0) != 12) throw new IllegalArgumentException("Не спрайт");
            byte[] cells = Arrays.copyOfRange(b, 12, Rom.u32(b, 4)), chars = Arrays.copyOfRange(b, Rom.u32(b, 8), b.length);
            return draw(cells, chars, palette(i)).trim();
        }
    }

    static final class Image {
        final int w, h;
        final int[] px;
        Image(int w, int h) { this.w = w; this.h = h; px = new int[w * h]; }

        Image crop(int x0, int y0, int cw, int ch) {
            Image r = new Image(cw, ch);
            for (int y = 0; y < ch; y++) for (int x = 0; x < cw; x++) {
                int sx = x + x0, sy = y + y0;
                if (sx >= 0 && sy >= 0 && sx < w && sy < h) r.px[y * cw + x] = px[sy * w + sx];
            }
            return r;
        }

        Image trim() {
            int l = w, t = h, r = 0, b = 0;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) if (px[y * w + x] != 0) {
                l = Math.min(l, x); r = Math.max(r, x + 1); t = Math.min(t, y); b = Math.max(b, y + 1);
            }
            return r <= l ? new Image(1, 1) : crop(l, t, r - l, b - t);
        }

        byte[] png() {
            byte[] raw = new byte[h * (w * 4 + 1)];
            for (int y = 0, p = 0; y < h; y++) {
                p++;
                for (int x = 0; x < w; x++) {
                    int c = px[y * w + x];
                    raw[p++] = (byte) (c >> 16); raw[p++] = (byte) (c >> 8); raw[p++] = (byte) c; raw[p++] = (byte) (c >> 24);
                }
            }
            Deflater d = new Deflater();
            d.setInput(raw);
            d.finish();
            ByteArrayOutputStream z = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!d.finished()) z.write(buf, 0, d.deflate(buf));
            d.end();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
            o.write(sig, 0, 8);
            byte[] head = new byte[13];
            be(head, 0, w); be(head, 4, h);
            head[8] = 8; head[9] = 6;
            chunk(o, "IHDR", head);
            chunk(o, "IDAT", z.toByteArray());
            chunk(o, "IEND", new byte[0]);
            return o.toByteArray();
        }

        String dataUri() { return "data:image/png;base64," + base64(png()); }
    }

    private static void be(byte[] b, int o, int v) { b[o] = (byte) (v >> 24); b[o + 1] = (byte) (v >> 16); b[o + 2] = (byte) (v >> 8); b[o + 3] = (byte) v; }

    private static void chunk(ByteArrayOutputStream o, String type, byte[] data) {
        byte[] b = new byte[data.length + 12];
        be(b, 0, data.length);
        for (int i = 0; i < 4; i++) b[4 + i] = (byte) type.charAt(i);
        System.arraycopy(data, 0, b, 8, data.length);
        CRC32 c = new CRC32();
        c.update(b, 4, data.length + 4);
        be(b, data.length + 8, (int) c.getValue());
        o.write(b, 0, b.length);
    }

    /** java.util.Base64 появился только в Android 8. */
    static String base64(byte[] b) {
        String a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder s = new StringBuilder(b.length * 4 / 3 + 4);
        for (int i = 0; i < b.length; i += 3) {
            int n = b.length - i, v = (b[i] & 255) << 16 | (n > 1 ? (b[i + 1] & 255) << 8 : 0) | (n > 2 ? b[i + 2] & 255 : 0);
            s.append(a.charAt(v >> 18)).append(a.charAt(v >> 12 & 63)).append(n > 1 ? a.charAt(v >> 6 & 63) : '=').append(n > 2 ? a.charAt(v & 63) : '=');
        }
        return s.toString();
    }

    static byte[] unbase64(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(s.length() * 3 / 4);
        for (int i = 0, n = 0, v = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : -1;
            if (d < 0) continue;
            v = v << 6 | d;
            if (++n % 4 != 1) o.write(v >> (3 - (n - 1) % 4) * 2);
        }
        return o.toByteArray();
    }

    static boolean is(byte[] b, String magic) {
        if (b.length < 4) return false;
        for (int i = 0; i < 4; i++) if (b[i] != magic.charAt(i)) return false;
        return true;
    }

    static boolean is2(byte[] b, int o, String magic) {
        if (o < 0 || o + 4 > b.length) return false;
        for (int i = 0; i < 4; i++) if (b[o + i] != magic.charAt(i)) return false;
        return true;
    }

    /** Сжатие LZ11: поиск повторов по цепочкам одинаковых троек байт. */
    static byte[] lz11(byte[] b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(b.length / 2 + 16);
        o.write(0x11); o.write(b.length); o.write(b.length >> 8); o.write(b.length >> 16);
        int[] head = new int[1 << 15], prev = new int[b.length];
        Arrays.fill(head, -1);
        byte[] part = new byte[33];
        for (int p = 0; p < b.length; ) {
            int flags = 0, n = 1;
            for (int k = 7; k >= 0 && p < b.length; k--) {
                int len = 0, dist = 0;
                if (p + 3 <= b.length) {
                    int max = Math.min(b.length - p, 0x110), tries = 64;
                    for (int q = head[hash(b, p)]; q >= 0 && p - q <= 4096 && tries-- > 0; q = prev[q]) {
                        if (p - q < 2) continue; // видеопамять принимает только по два байта
                        int l = 0;
                        while (l < max && b[q + l] == b[p + l]) l++;
                        if (l > len) { len = l; dist = p - q; if (l == max) break; }
                    }
                }
                if (len < 3) { len = 1; part[n++] = b[p]; }
                else {
                    flags |= 1 << k;
                    int d = dist - 1;
                    if (len <= 16) part[n++] = (byte) (len - 1 << 4 | d >> 8);
                    else { part[n++] = (byte) (len - 17 >> 4); part[n++] = (byte) (len - 17 << 4 | d >> 8); }
                    part[n++] = (byte) d;
                }
                for (int e = p + len; p < e; p++) if (p + 3 <= b.length) { int x = hash(b, p); prev[p] = head[x]; head[x] = p; }
            }
            part[0] = (byte) flags;
            o.write(part, 0, n);
        }
        return o.toByteArray();
    }

    private static int hash(byte[] b, int p) { return ((b[p] & 255) * 961 ^ (b[p + 1] & 255) * 31 ^ b[p + 2] & 255) & 0x7FFF; }

    static byte[] unlz(byte[] b) { return unlz(b, Integer.MAX_VALUE); }

    /** Распаковывает не больше limit байт. */
    static byte[] unlz(byte[] b, int limit) {
        int type = b[0] & 255, size = Math.min(limit, Rom.u32(b, 0) >>> 8), p = 4;
        if (type != 0x10 && type != 0x11 || size > 1 << 23) throw new IllegalArgumentException("Неизвестное сжатие");
        byte[] o = new byte[size];
        for (int n = 0; n < size; ) {
            int flags = b[p++] & 255;
            for (int k = 7; k >= 0 && n < size; k--) {
                if ((flags >> k & 1) == 0) { o[n++] = b[p++]; continue; }
                int x = b[p] & 255, hi = x >> 4, len, dist;
                if (type == 0x10) len = hi + 3;
                else if (hi == 0) { len = ((x & 15) << 4 | (b[p + 1] & 255) >> 4) + 0x11; p++; }
                else if (hi == 1) { len = ((x & 15) << 12 | (b[p + 1] & 255) << 4 | (b[p + 2] & 255) >> 4) + 0x111; p += 2; }
                else len = hi + 1;
                dist = ((b[p] & 15) << 8 | b[p + 1] & 255) + 1;
                p += 2;
                if (dist > n) throw new IllegalArgumentException("Повреждены сжатые данные");
                for (; len > 0 && n < size; len--, n++) o[n] = o[n - dist];
            }
        }
        return o;
    }

    private static int[] colors(byte[] b) {
        int o = Rom.u32(b, 0x24) + 0x18;
        int[] r = new int[(b.length - o) / 2];
        for (int i = 0; i < r.length; i++) {
            int c = Rom.u16(b, o + i * 2);
            r[i] = 0xFF000000 | (c & 31) * 255 / 31 << 16 | (c >> 5 & 31) * 255 / 31 << 8 | (c >> 10 & 31) * 255 / 31;
        }
        return r;
    }

    private static final int[][] SIZE = {{8, 8, 16, 16, 32, 32, 64, 64}, {16, 8, 32, 8, 32, 16, 64, 32}, {8, 16, 8, 32, 16, 32, 32, 64}};

    /** Рисует первый кадр. */
    private static Image draw(byte[] ce, byte[] cg, int[] pal) {
        Image im = new Image(512, 256);
        int cells = Rom.u16(ce, 0x18), wide = Rom.u16(ce, 0x1A), at = 0x18 + Rom.u32(ce, 0x1C), shift = Rom.u32(ce, 0x20);
        int oam = at + cells * ((wide & 1) != 0 ? 16 : 8) + Rom.u32(ce, at + 4), n = Rom.u16(ce, at);
        int data = 0x18 + Rom.u32(cg, 0x2C);
        for (int k = n - 1; k >= 0; k--) {
            int a0 = Rom.u16(ce, oam + k * 6), a1 = Rom.u16(ce, oam + k * 6 + 2), a2 = Rom.u16(ce, oam + k * 6 + 4);
            int shape = a0 >> 14, sz = a1 >> 14;
            if (shape > 2) continue;
            int w = SIZE[shape][sz * 2], h = SIZE[shape][sz * 2 + 1], y0 = (byte) a0, x0 = (a1 & 511) > 255 ? (a1 & 511) - 512 : a1 & 511;
            boolean b8 = (a0 >> 13 & 1) != 0;
            int base = data + ((a2 & 1023) << shift) * 32, bank = b8 ? 0 : (a2 >> 12) * 16;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int q = ((y / 8) * (w / 8) + x / 8) * 64 + (y & 7) * 8 + (x & 7), p = base + (b8 ? q : q / 2);
                if (p >= cg.length) continue;
                int v = cg[p] & 255;
                if (!b8) v = (q & 1) != 0 ? v >> 4 : v & 15;
                if (v == 0 || bank + v >= pal.length) continue;
                int dx = x0 + 256 + ((a1 >> 12 & 1) != 0 ? w - 1 - x : x), dy = y0 + 128 + ((a1 >> 13 & 1) != 0 ? h - 1 - y : y);
                if (dx >= 0 && dx < 512 && dy >= 0 && dy < 256) im.px[dy * 512 + dx] = pal[bank + v];
            }
        }
        return im;
    }
}
