package ru.aaeditor.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Образ .nds (только чтение), его скрипты и шрифт. */
public final class Rom {
    static int u16(byte[] b, int o) { return (b[o] & 255) | (b[o + 1] & 255) << 8; }
    static void put16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    static void put32(byte[] b, int o, int v) { put16(b, o, v); put16(b, o + 2, v >>> 16); }
    static int u32(byte[] b, int o) { return u16(b, o) | u16(b, o + 2) << 16; }

    public final String gameCode, title;
    final ByteBuffer data;
    final int size, sptStart, sptEnd, sptFatEntry;
    private final byte[] table; // таблица смещений spt.bin
    final int entries;
    final Map<Integer, Script> scripts = new LinkedHashMap<>();
    final Map<String, Script.Block> blocks = new HashMap<>();
    int largestScript;
    private final byte[] fnt;
    private final int fatOffset;

    static ByteBuffer map(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            MappedByteBuffer m = r.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, r.length());
            m.order(ByteOrder.LITTLE_ENDIAN);
            return m;
        }
    }

    static byte[] bytes(ByteBuffer d, int off, int len) {
        if (off < 0 || len < 0 || (long) off + len > d.limit()) throw new IllegalArgumentException("Файл повреждён или обрезан");
        byte[] b = new byte[len];
        ByteBuffer c = d.duplicate();
        c.position(off);
        c.get(b);
        return b;
    }

    public Rom(File file) throws IOException {
        if (file.length() < 0x4000 || file.length() > 0x20000000L) throw new IllegalArgumentException("Это не образ Nintendo DS");
        data = map(file);
        size = data.limit();
        byte[] h = bytes(data, 0, 0x200);
        if (crc16(h, 0x15E) != u16(h, 0x15E)) throw new IllegalArgumentException("Это не образ Nintendo DS (или он повреждён)");
        title = new String(h, 0, 12, "US-ASCII").replace("\0", "").trim();
        gameCode = new String(h, 12, 4, "US-ASCII");
        int fntOff = u32(h, 0x40), fatOff = u32(h, 0x48);
        fatOffset = fatOff;
        fnt = bytes(data, fntOff, u32(h, 0x44));
        int id = find(fnt, "spt.bin");
        if (id < 0) throw new IllegalArgumentException("В образе «" + title + "» (" + gameCode + ") нет файла spt.bin. Поддерживается Ace Attorney Investigations 2.");
        sptFatEntry = fatOff + id * 8;
        sptStart = data.getInt(sptFatEntry);
        sptEnd = data.getInt(sptFatEntry + 4);
        int t = data.getInt(sptStart);
        if (t < 8 || t % 8 != 0 || t > sptEnd - sptStart) throw new IllegalArgumentException("Неизвестный формат spt.bin");
        table = bytes(data, sptStart, t);
        entries = t / 8;
        for (int i = 0; i < entries; i++) {
            if (u32(table, i * 8 + 4) < 0) throw new IllegalArgumentException("Скрипты в этой версии игры сжаты — формат не поддерживается");
            byte[] e = entry(i);
            if (!Script.isScript(e)) continue;
            Script s = new Script(i, e);
            largestScript = Math.max(largestScript, e.length);
            if (s.blocks.isEmpty()) continue;
            scripts.put(i, s);
            for (Script.Block b : s.blocks) blocks.put(b.id, b);
        }
        if (blocks.isEmpty()) throw new IllegalArgumentException("В spt.bin не найден текст");
        detectSmall();
    }

    private byte[] entry(int i) { return bytes(data, sptStart + u32(table, i * 8), u32(table, i * 8 + 4)); }

    /** Начало и конец файла в образе, null — такого файла нет. */
    int[] file(String name) {
        int id = find(fnt, name);
        return id < 0 ? null : new int[]{data.getInt(fatOffset + id * 8), data.getInt(fatOffset + id * 8 + 4)};
    }

    byte[] arm9() {
        byte[] h = bytes(data, 0, 0x200);
        return bytes(data, u32(h, 0x20), u32(h, 0x2C));
    }

    private static int find(byte[] fnt, String name) {
        int dirs = u16(fnt, 6);
        for (int d = 0; d < dirs; d++) {
            int p = u32(fnt, d * 8), id = u16(fnt, d * 8 + 4);
            while (p < fnt.length && fnt[p] != 0) {
                int t = fnt[p++] & 255, n = t & 127;
                if ((t & 128) != 0) { p += n + 2; continue; }
                if (new String(fnt, p, n, java.nio.charset.StandardCharsets.ISO_8859_1).equalsIgnoreCase(name)) return id;
                id++;
                p += n;
            }
        }
        return -1;
    }

    private byte[] rebuildSpt(Map<String, String> edits) {
        Map<Integer, Map<String, String>> by = new HashMap<>();
        for (Map.Entry<String, String> e : edits.entrySet()) {
            int k = Integer.parseInt(e.getKey().substring(0, e.getKey().indexOf('.')));
            if (!by.containsKey(k)) by.put(k, new HashMap<String, String>());
            by.get(k).put(e.getKey(), e.getValue());
        }
        byte[][] parts = new byte[entries][];
        int total = table.length, pad = 4; // в части сборок записи выровнены по 4 байта
        for (int i = 0; i < entries; i++) if (u32(table, i * 8) % 4 != 0) pad = 1;
        for (int i = 0; i < entries; i++) {
            parts[i] = by.containsKey(i) ? scripts.get(i).rebuild(by.get(i)) : entry(i);
            total = (total + pad - 1) / pad * pad + parts[i].length;
        }
        byte[] out = new byte[total];
        int p = table.length;
        for (int i = 0; i < entries; i++) {
            p = (p + pad - 1) / pad * pad;
            put32(out, i * 8, p);
            put32(out, i * 8 + 4, parts[i].length);
            System.arraycopy(parts[i], 0, out, p, parts[i].length);
            p += parts[i].length;
        }
        return out;
    }

    /** Пишет новый образ в out. Исходный файл не меняется. files — новые версии других файлов игры. */
    void build(Map<String, String> edits, boolean small, Map<String, byte[]> files, File out) throws IOException {
        byte[] h = bytes(data, 0, 0x200);
        int used = u32(h, 0x80);
        List<byte[]> parts = new ArrayList<>();
        List<int[]> place = new ArrayList<>(); // начало, конец, где записан адрес
        parts.add(rebuildSpt(edits));
        place.add(new int[]{sptStart, sptEnd, sptFatEntry});
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            int e = fatOffset + find(fnt, f.getKey()) * 8;
            parts.add(f.getValue());
            place.add(new int[]{data.getInt(e), data.getInt(e + 4), e});
        }
        int last = lastUsed(h), tail = last, end = 0;
        // Влезает на старое место — пишем туда; иначе переносим в свободный хвост образа.
        for (int i = 0; i < parts.size(); i++) {
            int[] p = place.get(i);
            int next = nextUsed(h, p[0], p[1]);
            if (next == size && tail > last) next = p[1]; // за последним файлом уже лежат перенесённые
            if (parts.get(i).length > next - p[0]) p[0] = Math.max(used, tail) + 0x1FF & ~0x1FF;
            p[1] = p[0] + parts.get(i).length;
            tail = Math.max(tail, p[1]);
            end = Math.max(end, p[1]);
        }
        int newSize = size;
        while (newSize < end) newSize = Integer.highestOneBit(newSize) * 2;
        try (RandomAccessFile w = new RandomAccessFile(out, "rw")) {
            w.setLength(0);
            FileChannel c = w.getChannel();
            ByteBuffer src = data.duplicate();
            src.position(0);
            while (src.hasRemaining()) c.write(src);
            if (newSize > size) {
                byte[] ff = new byte[1 << 16];
                java.util.Arrays.fill(ff, (byte) 0xFF);
                for (int left = newSize - size; left > 0; left -= ff.length) w.write(ff, 0, Math.min(left, ff.length));
                h[0x14] = (byte) (31 - Integer.numberOfLeadingZeros(newSize) - 17);
            }
            for (int i = 0; i < parts.size(); i++) {
                w.seek(place.get(i)[0]);
                w.write(parts.get(i));
            }
            if (small != smallFont) {
                byte[] d = new byte[12];
                int arm = u32(h, 0x20);
                put32(d, 0, small ? DESC_SMALL : DESC_BIG);
                put32(d, 4, 1);
                put32(d, 8, small ? PTR_SMALL : PTR_BIG);
                w.seek(arm + DESC);
                w.write(d);
                w.seek(arm + GAP);
                w.write(small ? 3 : 4);
            }
            for (int[] p : place) {
                byte[] fat = new byte[8];
                put32(fat, 0, p[0]);
                put32(fat, 4, p[1]);
                w.seek(p[2]);
                w.write(fat);
            }
            if (end > used) put32(h, 0x80, end);
            put16(h, 0x15E, crc16(h, 0x15E));
            w.seek(0);
            w.write(h);
        }
    }

    private List<int[]> regions(byte[] h) {
        List<int[]> r = new ArrayList<>();
        int fat = u32(h, 0x48), n = u32(h, 0x4C) / 8;
        for (int i = 0; i < n; i++) r.add(new int[]{data.getInt(fat + i * 8), data.getInt(fat + i * 8 + 4)});
        int[][] own = {{0x20, 0x2C}, {0x30, 0x3C}, {0x40, 0x44}, {0x48, 0x4C}, {0x50, 0x54}, {0x58, 0x5C}};
        for (int[] o : own) r.add(new int[]{u32(h, o[0]), u32(h, o[0]) + u32(h, o[1])});
        int banner = u32(h, 0x68);
        if (banner != 0) r.add(new int[]{banner, banner + 0x23C0});
        return r;
    }

    private int nextUsed(byte[] h, int start, int end) {
        int next = size;
        for (int[] r : regions(h)) if (r[1] > r[0] && r[0] >= end && r[0] > start) next = Math.min(next, r[0]);
        return next;
    }

    private int lastUsed(byte[] h) {
        int last = sptEnd;
        for (int[] r : regions(h)) last = Math.max(last, r[1]);
        return last;
    }

    static int crc16(byte[] b, int n) {
        int c = 0xFFFF;
        for (int i = 0; i < n; i++) {
            c ^= b[i] & 255;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? c >>> 1 ^ 0xA001 : c >>> 1;
        }
        return c;
    }

    // ---- Шрифт: таблица {u16 символ, u16 ширина, u32 адрес глифа} в ARM9, глиф 16×16×1 бит ----

    /*
     * Окно диалога — холст 240×40. Обычный шрифт 16 px + просвет 4 = две строки. В ARM9 русской версии есть ещё
     * мелкий русский шрифт: если отдать его окну диалога с высотой 11 и просветом 3, строки идут через 14 px и
     * помещаются три. Описание шрифта — 12 байт: u8 ширина, u8 высота, u16 знаков, u32 бит на точку, u32 таблица.
     */
    private static final int DESC = 0x72DE0, GAP = 0x34432, PTR_BIG = 0x20379AC, PTR_SMALL = 0x2058510,
            DESC_BIG = 207 << 16 | 0x1010, DESC_SMALL = 207 << 16 | 0x0B10;
    /** Мелкий шрифт: можно ли включить и включён ли уже в этом образе. */
    boolean smallOk, smallFont;

    private void detectSmall() {
        byte[] a = arm9(), h = bytes(data, 0, 0x200);
        if (!gameCode.equals("BXOJ") || u32(h, 0x28) != 0x2000000 || a.length < DESC + 36 || a[GAP + 1] != 0x20) return;
        if (u32(a, DESC + 24) != (207 << 16 | 0x0E10) || u32(a, DESC + 28) != 1 || u32(a, DESC + 32) != PTR_SMALL || u32(a, DESC + 4) != 1) return;
        boolean big = u32(a, DESC) == DESC_BIG && u32(a, DESC + 8) == PTR_BIG && a[GAP] == 4;
        smallFont = u32(a, DESC) == DESC_SMALL && u32(a, DESC + 8) == PTR_SMALL && a[GAP] == 3;
        smallOk = big || smallFont;
    }

    /** Мелкий шрифт; глифы дополнены до 16 строк, как у обычного. */
    Font small() {
        byte[] a = arm9();
        Font f = new Font();
        for (int i = 0, p = PTR_SMALL - 0x2000000; i < 207; i++, p += 8) {
            int g = u32(a, p + 4) - 0x2000000;
            f.width.put(u16(a, p), u16(a, p + 2));
            f.glyph.put(u16(a, p), java.util.Arrays.copyOf(java.util.Arrays.copyOfRange(a, g, g + 22), 32));
        }
        return f;
    }

    public static final class Font {
        public final Map<Integer, Integer> width = new LinkedHashMap<>();
        public final Map<Integer, byte[]> glyph = new HashMap<>();
    }

    public Font font() {
        byte[] h = bytes(data, 0, 0x200), a = bytes(data, u32(h, 0x20), u32(h, 0x2C));
        int base = u32(h, 0x28);
        Font best = null;
        for (int p = 0; p + 16 < a.length; p += 4) {
            if (u16(a, p) != 0x20 || !entry(a, p, base, 0x20)) continue;
            Font f = new Font();
            int q = p, prev = -1, g0 = u32(a, p + 4);
            for (int i = 0; q + 8 <= a.length; q += 8, i++) {
                int c = u16(a, q), w = u16(a, q + 2), g = u32(a, q + 4) - base;
                if (c <= prev || w > 16 || g + base != g0 + i * 32 || g + 32 > a.length) break;
                prev = c;
                f.width.put(c, w);
                f.glyph.put(c, java.util.Arrays.copyOfRange(a, g, g + 32));
            }
            if (f.width.size() > 60 && (best == null || f.width.size() > best.width.size())) best = f;
        }
        return best;
    }

    private static boolean entry(byte[] a, int p, int base, int stride) {
        int g = u32(a, p + 4), g2 = u32(a, p + 12);
        return u16(a, p + 2) <= 16 && g >= base && g < base + a.length && g2 - g == stride;
    }
}
