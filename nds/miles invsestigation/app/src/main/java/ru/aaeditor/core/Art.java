package ru.aaeditor.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Картинки игры, которые можно заменить. Картинка — «файл/запись/номер»: кадр спрайта (NCER+NCGR), фон (NCGR),
 * экран из плиток (NSCR) или текстура 3D-модели (BTX0). Для каждой точки известно, где в данных лежит её цвет,
 * поэтому замена пишет только изменённые точки, а размер записи не меняется.
 */
final class Art {
    private final Rom rom;
    /** Изменённые записи: «файл/запись» → распакованные данные. */
    final Map<String, byte[]> changed = new TreeMap<>();
    private final Map<String, Gfx.Pack> packs = new HashMap<>();
    private final Map<String, String[]> kinds = new HashMap<>();

    Art(Rom rom) { this.rom = rom; }

    static final class Pic {
        int w, h;
        /** Адрес точки в данных: номер точки от начала записи при её глубине цвета; -1 — точки нет. */
        int[] at;
        /** Смещение палитры точки в записи с палитрой. */
        int[] bank;
        byte[] bits;
        String chars, pal;
        /** Цвет 0 прозрачный. */
        boolean clear, old;
        /** Сколько цветов в палитре (0 — сколько даёт глубина) и одна ли текстура ею пользуется. */
        int colors;
        boolean solo;
        /** Точек, у которых данные общие с другими точками этой же картинки. */
        int shared;

        Pic(int w, int h) {
            this.w = w; this.h = h;
            at = new int[w * h]; bank = new int[w * h]; bits = new byte[w * h];
            Arrays.fill(at, -1);
        }
    }

    // ---- записи ----

    Gfx.Pack pack(String file) {
        Gfx.Pack p = packs.get(file);
        if (p == null) packs.put(file, p = new Gfx.Pack(rom, file));
        return p;
    }

    byte[] original(String key) {
        int s = key.lastIndexOf('/');
        return pack(key.substring(0, s)).get(Integer.parseInt(key.substring(s + 1)));
    }

    byte[] entry(String key) {
        byte[] b = changed.get(key);
        return b != null ? b : original(key);
    }

    /** Вид каждой записи; для скорости распаковывается только начало. */
    String[] kinds(String file) {
        String[] r = kinds.get(file);
        if (r != null) return r;
        Gfx.Pack p = pack(file);
        r = new String[p.count];
        for (int i = 0; i < r.length; i++) {
            byte[] b;
            try { b = p.head(i, 16); } catch (RuntimeException e) { b = new byte[0]; }
            r[i] = b.length < 16 ? "" : Rom.u32(b, 0) == 12 && b[12] == 'R' && b[13] == 'E' ? "PACK" : b[0] >= 'A' && b[0] <= 'Z' ? new String(b, 0, 4, java.nio.charset.StandardCharsets.ISO_8859_1) : "";
        }
        kinds.put(file, r);
        return r;
    }

    private static int find(String[] k, String what, int... order) {
        for (int i : order) if (i >= 0 && i < k.length && k[i].equals(what)) return i;
        return -1;
    }

    /** Палитра стоит перед спрайтами или после них — для каждого файла одинаково. */
    private static boolean palFirst(String[] k) {
        for (String s : k) { if (s.equals("RLCN")) return true; if (s.equals("PACK") || s.equals("RGCN") && !k[0].equals("RNAN")) return false; }
        return true;
    }

    private static int before(String[] k, int i) {
        for (int j = i - 1; j >= 0; j--) if (k[j].equals("RLCN")) return j;
        for (int j = i + 1; j < k.length; j++) if (k[j].equals("RLCN")) return j;
        throw new IllegalArgumentException("Нет палитры");
    }

    private static int palFor(String[] k, int i) {
        if (k[i].equals("PACK")) return palFirst(k) || i + 1 >= k.length || !k[i + 1].equals("RLCN") ? before(k, i) : i + 1;
        boolean run = i > 0 && k[i - 1].equals("RGCN");
        return i + 1 < k.length && k[i + 1].equals("RLCN") && !run ? i + 1 : before(k, i);
    }

    private static int charsFor(String[] k, int i) {
        return k[i].equals("RECN") ? find(k, "RGCN", i + 1, i + 2, i - 1, i - 2) : find(k, "RGCN", i - 1, i - 2, i - 3, i + 1, i + 2);
    }

    /** Все картинки файла: «запись/номер». */
    List<String> list(String file) {
        String[] k = kinds(file);
        List<String> r = new ArrayList<>();
        Set<Integer> used = new HashSet<>();
        for (int i = 0; i < k.length; i++) if (k[i].equals("RECN") || k[i].equals("RCSN")) used.add(charsFor(k, i));
        for (int i = 0; i < k.length; i++) {
            int n = 0;
            try {
                if (k[i].equals("PACK") || k[i].equals("RECN")) {
                    byte[] b = pack(file).head(i, 48);
                    int c = k[i].equals("PACK") ? 0 : charsFor(k, i);
                    n = c < 0 ? 0 : Rom.u16(b, k[i].equals("PACK") ? 12 + 0x18 : 0x18);
                } else if (k[i].equals("RCSN")) n = charsFor(k, i) < 0 ? 0 : 1;
                else if (k[i].equals("RGCN")) n = used.contains(i) || Rom.u16(pack(file).head(i, 32), 0x18) > 255 ? 0 : 1;
                else if (k[i].equals("BTX0")) n = Model.textures(pack(file).get(i)).size();
            } catch (RuntimeException e) { n = 0; }
            for (int c = 0; c < n; c++) r.add(i + "/" + c);
        }
        return r;
    }

    // ---- разбор ----

    Pic pic(String id) { return pic(id, false); }

    private byte[] entry(String key, boolean old) { return old ? original(key) : entry(key); }

    /** old — картинка из открытой игры, без замен. */
    Pic pic(String id, boolean old) {
        String[] p = id.split("/");
        if (p.length != 3) throw new IllegalArgumentException("Нет такой картинки");
        String file = p[0];
        int i = Integer.parseInt(p[1]), n = Integer.parseInt(p[2]);
        String[] k = kinds(file);
        if (i < 0 || i >= k.length) throw new IllegalArgumentException("Нет такой картинки");
        Pic r;
        if (k[i].equals("BTX0")) {
            r = Model.texture(entry(file + "/" + i, old), n);
            r.chars = r.pal = file + "/" + i;
        } else if (k[i].equals("PACK")) {
            byte[] b = entry(file + "/" + i, old);
            r = cell(Arrays.copyOfRange(b, 12, Rom.u32(b, 4)), n, b, Rom.u32(b, 8));
            r.chars = file + "/" + i;
            r.pal = file + "/" + palFor(k, i);
        } else {
            if (!k[i].equals("RGCN") && !k[i].equals("RECN") && !k[i].equals("RCSN")) throw new IllegalArgumentException("Нет такой картинки");
            int c = k[i].equals("RGCN") ? i : charsFor(k, i);
            if (c < 0) throw new IllegalArgumentException("Нет такой картинки");
            byte[] g = entry(file + "/" + c, old);
            if (c == i) r = bitmap(g);
            else if (k[i].equals("RECN")) r = cell(entry(file + "/" + i, old), n, g, 0);
            else r = screen(entry(file + "/" + i, old), g);
            r.chars = file + "/" + c;
            r.pal = file + "/" + palFor(k, c);
            if (c == i && plate(file, r)) r = fold(r);
        }
        if (!k[i].equals("BTX0")) {
            byte[] b = entry(r.pal);
            int o = Rom.u32(b, 0x24) + 0x18;
            for (int x = 0; x < r.bank.length; x++) r.bank[x] += o;
        }
        int[] seen = r.at.clone();
        Arrays.sort(seen);
        r.old = old;
        for (int x = 1; x < seen.length; x++) if (seen[x] >= 0 && seen[x] == seen[x - 1]) r.shared++;
        return r;
    }

    /** Плашка имени над окном диалога: в файле три ряда по 48 точек лежат полосой, а палитра общая с окном. */
    private static final String PLATE_PAL = "idcom.bin/125";

    private boolean plate(String file, Pic p) {
        if (!file.equals("idlocal.bin") || p.w != 144 || p.h != 8 || p.bits[0] != 4 || rom.file("idcom.bin") == null) return false;
        String[] k = kinds("idcom.bin");
        return k.length > 125 && k[125].equals("RLCN");
    }

    private static Pic fold(Pic p) {
        Pic r = clear(new Pic(48, 24));
        for (int i = 0; i < r.at.length; i++) {
            int from = i / 48 % 8 * 144 + i / 48 / 8 * 48 + i % 48;
            r.at[i] = p.at[from]; r.bits[i] = p.bits[from]; r.bank[i] = p.bank[from];
        }
        r.chars = p.chars;
        r.pal = PLATE_PAL;
        r.colors = 7;
        return r;
    }

    private static Pic bitmap(byte[] g) {
        int h = Rom.u16(g, 0x18), w = Rom.u16(g, 0x1A), data = 0x18 + Rom.u32(g, 0x2C), bits = Rom.u32(g, 0x1C) == 3 ? 4 : 8;
        boolean linear = (Rom.u32(g, 0x24) & 1) != 0;
        Pic r = new Pic(w * 8, h * 8);
        for (int y = 0; y < r.h; y++) for (int x = 0; x < r.w; x++) {
            int q = data * 8 / bits + (linear ? y * r.w + x : ((y / 8) * w + x / 8) * 64 + (y & 7) * 8 + (x & 7));
            if ((q + 1) * bits <= g.length * 8) { r.at[y * r.w + x] = q; r.bits[y * r.w + x] = (byte) bits; }
        }
        return r;
    }

    private static Pic screen(byte[] s, byte[] g) {
        int w = Rom.u16(s, 0x18) / 8, h = Rom.u16(s, 0x1A) / 8, data = 0x18 + Rom.u32(g, 0x2C), bits = Rom.u32(g, 0x1C) == 3 ? 4 : 8;
        Pic r = new Pic(w * 8, h * 8);
        if (Rom.u32(s, 0x1C) == 2 && Rom.u32(s, 0x20) == w * h) return r;
        for (int ty = 0; ty < h; ty++) for (int tx = 0; tx < w; tx++) {
            int v = Rom.u16(s, 0x24 + (ty * w + tx) * 2);
            for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
                int q = data * 8 / bits + (v & 1023) * 64 + ((v & 2048) != 0 ? 7 - y : y) * 8 + ((v & 1024) != 0 ? 7 - x : x), o = (ty * 8 + y) * r.w + tx * 8 + x;
                if ((q + 1) * bits > g.length * 8) continue;
                r.at[o] = q;
                r.bits[o] = (byte) bits;
                r.bank[o] = bits == 4 ? (v >> 12) * 32 : 0;
            }
        }
        return r;
    }

    private static final int[][] SIZE = {{8, 8, 16, 16, 32, 32, 64, 64}, {16, 8, 32, 8, 32, 16, 64, 32}, {8, 16, 8, 32, 16, 32, 32, 64}};

    private static Pic cell(byte[] ce, int cell, byte[] g, int g0) {
        int cells = Rom.u16(ce, 0x18), size = (Rom.u16(ce, 0x1A) & 1) != 0 ? 16 : 8, at = 0x18 + Rom.u32(ce, 0x1C), shift = Rom.u32(ce, 0x20);
        if (cell < 0 || cell >= cells) throw new IllegalArgumentException("Нет такой картинки");
        int n = Rom.u16(ce, at + cell * size), oam = at + cells * size + Rom.u32(ce, at + cell * size + 4);
        int data = g0 + 0x18 + Rom.u32(g, g0 + 0x2C);
        boolean linear = (Rom.u32(g, g0 + 0x24) & 1) != 0;
        int l = 999, t = 999, r = -999, b = -999;
        int[][] o = new int[n][];
        for (int k = 0; k < n; k++) {
            int a0 = Rom.u16(ce, oam + k * 6), a1 = Rom.u16(ce, oam + k * 6 + 2), a2 = Rom.u16(ce, oam + k * 6 + 4), shape = a0 >> 14;
            if (shape > 2) continue;
            int w = SIZE[shape][(a1 >> 14) * 2], h = SIZE[shape][(a1 >> 14) * 2 + 1], x = (a1 & 511) > 255 ? (a1 & 511) - 512 : a1 & 511, y = (byte) a0;
            boolean turn = (a0 & 256) != 0;
            o[k] = new int[]{x, y, w, h, (a0 >> 13 & 1) != 0 ? 8 : 4, data + ((a2 & 1023) << shift) * 32, a2 >> 12, !turn && (a1 & 4096) != 0 ? 1 : 0, !turn && (a1 & 8192) != 0 ? 1 : 0};
            l = Math.min(l, x); t = Math.min(t, y); r = Math.max(r, x + w); b = Math.max(b, y + h);
        }
        if (r <= l) return clear(new Pic(1, 1));
        Pic p = clear(new Pic(r - l, b - t));
        boolean[] ink = new boolean[p.at.length];
        for (int[] c : o) { // первый спрайт лежит сверху
            if (c == null) continue;
            for (int y = 0; y < c[3]; y++) for (int x = 0; x < c[2]; x++) {
                int q = linear ? y * c[2] + x : ((y / 8) * (c[2] / 8) + x / 8) * 64 + (y & 7) * 8 + (x & 7);
                q += c[5] * 8 / c[4];
                if ((q + 1) * c[4] > g.length * 8) continue;
                int d = (c[1] - t + (c[8] != 0 ? c[3] - 1 - y : y)) * p.w + c[0] - l + (c[7] != 0 ? c[2] - 1 - x : x);
                if (ink[d]) continue;
                boolean v = get(g, q, c[4]) != 0;
                if (p.at[d] >= 0 && !v) continue;
                ink[d] = v;
                p.at[d] = q;
                p.bits[d] = (byte) c[4];
                p.bank[d] = c[4] == 4 ? c[6] * 32 : 0;
            }
        }
        return p;
    }

    private static Pic clear(Pic p) { p.clear = true; return p; }

    static int get(byte[] b, int at, int bits) { return (b[at * bits >> 3] & 255) >> (at * bits & 7) & (1 << bits) - 1; }

    private static void set(byte[] b, int at, int bits, int v) {
        int o = at * bits >> 3, s = at * bits & 7, m = (1 << bits) - 1 << s;
        b[o] = (byte) (b[o] & ~m | v << s);
    }

    static int rgb(int c) { return 0xFF000000 | (c & 31) * 255 / 31 << 16 | (c >> 5 & 31) * 255 / 31 << 8 | (c >> 10 & 31) * 255 / 31; }

    Gfx.Image render(Pic p) {
        byte[] g = entry(p.chars, p.old), c = entry(p.pal, p.old);
        Gfx.Image r = new Gfx.Image(p.w, p.h);
        for (int i = 0; i < p.at.length; i++) {
            if (p.at[i] < 0) continue;
            int v = get(g, p.at[i], p.bits[i]), o = p.bank[i] + v * 2;
            if (v == 0 && p.clear) continue;
            r.px[i] = o + 2 <= c.length ? rgb(Rom.u16(c, o)) : 0xFF000000;
        }
        return r;
    }

    // ---- замена ----

    /** Палитрой пользуется только эта картинка — её можно подобрать под новое изображение. */
    boolean ownPalette(String id, Pic p) {
        String file = id.substring(0, id.indexOf('/'));
        String[] k = kinds(file);
        if (k[Integer.parseInt(id.split("/")[1])].equals("BTX0")) return p.solo;
        if (p.clear || !k[Integer.parseInt(id.split("/")[1])].equals("RGCN") || p.bits[0] != 8) return false;
        int mine = Integer.parseInt(p.pal.substring(p.pal.indexOf('/') + 1)), users = 0;
        for (int i = 0; i < k.length; i++) if ((k[i].equals("RGCN") || k[i].equals("PACK")) && palFor(k, i) == mine) users++;
        return users == 1;
    }

    /** Записывает новое изображение того же размера. Возвращает, сколько точек изменилось. */
    int put(String id, int[] px, boolean repaint) {
        Pic p = pic(id);
        if (px.length != p.at.length) throw new IllegalArgumentException("Нужен размер " + p.w + "×" + p.h);
        int[] was = render(p).px;
        byte[] g = entry(p.chars).clone(), c = entry(p.pal);
        int n = 0;
        if (repaint && ownPalette(id, p)) {
            c = p.pal.equals(p.chars) ? g : c.clone();
            quantize(px, c, p.bank[0], (p.colors > 0 ? p.colors : 1 << p.bits[0]) - 1);
            changed.put(p.pal, c);
            was = null;
        }
        Map<Long, Integer> near = new HashMap<>();
        for (int i = 0; i < px.length; i++) {
            if (p.at[i] < 0) continue;
            int v = px[i] >>> 24 < 128 ? 0 : px[i] | 0xFF000000;
            if (was != null && v == was[i] || v == 0 && !p.clear) continue;
            int idx = 0;
            if (v != 0) {
                long key = (long) p.bank[i] << 36 | (long) p.bits[i] << 32 | v & 0xFFFFFFFFL;
                Integer k = near.get(key);
                if (k == null) near.put(key, k = nearest(v, c, p.bank[i], p.colors > 0 ? p.colors : 1 << p.bits[i], p.clear || was == null ? 1 : 0));
                idx = k;
            }
            if (get(g, p.at[i], p.bits[i]) != idx) n++;
            set(g, p.at[i], p.bits[i], idx);
        }
        if (n > 0 || was == null) changed.put(p.chars, g);
        for (int pass = 0; p.clear && pass < 4; pass++) { // под стёртой точкой мог открыться нижний слой
            Pic q = pic(id);
            g = entry(q.chars).clone();
            boolean more = false;
            for (int i = 0; i < px.length; i++) if (px[i] >>> 24 < 128 && q.at[i] >= 0 && get(g, q.at[i], q.bits[i]) != 0) { set(g, q.at[i], q.bits[i], 0); more = true; }
            if (!more) break;
            changed.put(q.chars, g);
        }
        tidy(p);
        return n;
    }

    private void tidy(Pic p) {
        for (String k : new String[]{p.chars, p.pal}) if (changed.containsKey(k) && Arrays.equals(changed.get(k), original(k))) changed.remove(k);
    }

    void reset(String id) {
        Pic p = pic(id);
        if (ownPalette(id, p) && !p.pal.equals(p.chars)) changed.remove(p.pal);
        if (!changed.containsKey(p.chars)) return;
        byte[] g = entry(p.chars).clone(), o = original(p.chars);
        for (Pic q : new Pic[]{p, pic(id, true)}) for (int i = 0; i < q.at.length; i++) if (q.at[i] >= 0) set(g, q.at[i], q.bits[i], get(o, q.at[i], q.bits[i]));
        if (p.solo) System.arraycopy(o, p.bank[0], g, p.bank[0], p.colors * 2);
        changed.put(p.chars, g);
        tidy(p);
    }

    /** Быстрая проверка: в этом файле вообще есть замены. */
    boolean touched(String id) {
        String f = id.substring(0, id.indexOf('/') + 1);
        for (String k : changed.keySet()) if (k.startsWith(f)) return true;
        return false;
    }

    boolean isChanged(String id) {
        if (changed.isEmpty()) return false;
        Pic p = pic(id);
        if (changed.containsKey(p.pal) && !p.pal.equals(p.chars)) return true;
        return changed.containsKey(p.chars) && !Arrays.equals(render(p).px, render(pic(id, true)).px);
    }

    private static int dist(int a, int b) {
        int r = (a >> 16 & 255) - (b >> 16 & 255), g = (a >> 8 & 255) - (b >> 8 & 255), l = (a & 255) - (b & 255);
        return 3 * r * r + 6 * g * g + l * l;
    }

    private static int nearest(int v, byte[] c, int at, int n, int from) {
        int best = from, d = Integer.MAX_VALUE;
        for (int i = from; i < n && at + i * 2 + 2 <= c.length; i++) {
            int x = dist(v, rgb(Rom.u16(c, at + i * 2)));
            if (x < d) { d = x; best = i; }
        }
        return best;
    }

    /** max цветов методом медианного сечения; цвет 0 игра использует как фон, он не меняется. */
    private static void quantize(int[] px, byte[] c, int at, int max) {
        Map<Integer, Integer> count = new HashMap<>();
        for (int v : px) {
            if (v >>> 24 < 128) continue;
            int q = (v >> 19 & 31) | (v >> 11 & 31) << 5 | (v >> 3 & 31) << 10;
            count.put(q, (count.containsKey(q) ? count.get(q) : 0) + 1);
        }
        List<List<int[]>> boxes = new ArrayList<>();
        List<int[]> all = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : count.entrySet()) all.add(new int[]{e.getKey() & 31, e.getKey() >> 5 & 31, e.getKey() >> 10, e.getValue()});
        boxes.add(all);
        while (boxes.size() < max) {
            int pick = -1, axis = 0;
            double top = 0;
            for (int i = 0; i < boxes.size(); i++) for (int a = 0; a < 3; a++) {
                int lo = 99, hi = -1;
                long n = 0;
                for (int[] x : boxes.get(i)) { lo = Math.min(lo, x[a]); hi = Math.max(hi, x[a]); n += x[3]; }
                double s = (hi - lo) * Math.sqrt(n);
                if (hi > lo && s > top) { top = s; pick = i; axis = a; }
            }
            if (pick < 0) break;
            final int a = axis;
            List<int[]> b = boxes.remove(pick);
            java.util.Collections.sort(b, new java.util.Comparator<int[]>() { public int compare(int[] x, int[] y) { return x[a] - y[a]; } });
            long half = 0, run = 0;
            for (int[] x : b) half += x[3];
            int cut = 1;
            for (int i = 0; i < b.size() - 1; i++) { run += b.get(i)[3]; cut = i + 1; if (run * 2 >= half) break; }
            boxes.add(new ArrayList<>(b.subList(0, cut)));
            boxes.add(new ArrayList<>(b.subList(cut, b.size())));
        }
        for (int i = 0; i < boxes.size(); i++) {
            long r = 0, g = 0, l = 0, n = 0;
            for (int[] x : boxes.get(i)) { r += x[0] * x[3]; g += x[1] * x[3]; l += x[2] * x[3]; n += x[3]; }
            if (n > 0) Rom.put16(c, at + 2 + i * 2, (int) ((r + n / 2) / n | (g + n / 2) / n << 5 | (l + n / 2) / n << 10));
        }
    }

    // ---- чистая подложка для новой надписи ----

    static final class Blank { Gfx.Image image; int color; int[] box; boolean page; }

    /** Подложка без текста: самый частый цвет каждой точки среди однотипных картинок либо сплошной фон страницы. */
    Blank blank(String id, List<String> like) {
        Pic p = pic(id);
        Gfx.Image me = render(p);
        Blank r = new Blank();
        List<int[]> all = new ArrayList<>();
        int step = Math.max(1, like.size() / 70);
        for (int i = 0; i < like.size(); i += step) {
            Pic q;
            try { q = pic(like.get(i)); } catch (RuntimeException e) { continue; }
            if (q.w == p.w && q.h == p.h && q.pal.equals(p.pal)) all.add(render(q).px);
        }
        if (all.size() < 5) return page(me, r);
        r.image = new Gfx.Image(p.w, p.h);
        for (int i = 0; i < me.px.length; i++) {
            Map<Integer, Integer> n = new HashMap<>();
            int best = 0, top = 0;
            for (int[] a : all) {
                int c = n.containsKey(a[i]) ? n.get(a[i]) + 1 : 1;
                n.put(a[i], c);
                if (c > top) { top = c; best = a[i]; }
            }
            r.image.px[i] = best;
        }
        int[] rows = new int[p.h], cols = new int[p.w];
        Map<Integer, Integer> ink = new HashMap<>();
        for (int[] a : all) {
            boolean[] row = new boolean[p.h], col = new boolean[p.w];
            for (int i = 0; i < a.length; i++) if (a[i] != r.image.px[i]) {
                row[i / p.w] = true; col[i % p.w] = true;
                if (a[i] != 0) ink.put(a[i], ink.containsKey(a[i]) ? ink.get(a[i]) + 1 : 1);
            }
            for (int i = 0; i < p.h; i++) if (row[i]) rows[i]++;
            for (int i = 0; i < p.w; i++) if (col[i]) cols[i]++;
        }
        r.color = top(ink, 0xFFFFFFFF);
        int few = Math.max(2, all.size() / 12), l = 0, t = 0, w = p.w, h = p.h;
        while (l < w - 1 && cols[l] <= few) l++;
        while (w > l + 1 && cols[w - 1] <= few) w--;
        while (t < h - 1 && rows[t] <= few) t++;
        while (h > t + 1 && rows[h - 1] <= few) h--;
        r.box = new int[]{l, t, w - l, h - t};
        // остатки букв, которые стоят на одном месте у многих картинок: внутри рамки строка одного цвета
        for (int y = t; y < h; y++) {
            Map<Integer, Integer> n = new HashMap<>();
            for (int x = l; x < w; x++) { int c = r.image.px[y * p.w + x]; n.put(c, n.containsKey(c) ? n.get(c) + 1 : 1); }
            int c = top(n, 0);
            if (n.get(c) * 5 >= (w - l) * 3) for (int x = l; x < w; x++) r.image.px[y * p.w + x] = c;
        }
        return r;
    }

    private static int top(Map<Integer, Integer> n, int other) {
        int best = other, c = 0;
        for (Map.Entry<Integer, Integer> e : n.entrySet()) if (e.getValue() > c) { c = e.getValue(); best = e.getKey(); }
        return best;
    }

    private static Blank page(Gfx.Image me, Blank r) {
        Map<Integer, Integer> n = new LinkedHashMap<>();
        for (int c : me.px) n.put(c, n.containsKey(c) ? n.get(c) + 1 : 1);
        int back = top(n, 0);
        if (n.get(back) < me.px.length * 7 / 10 || me.h < 16) return null;
        n.remove(back);
        r.image = new Gfx.Image(me.w, me.h);
        Arrays.fill(r.image.px, back);
        r.color = top(n, 0xFFFFFFFF);
        int l = me.w, t = me.h;
        for (int i = 0; i < me.px.length; i++) if (me.px[i] != back) { l = Math.min(l, i % me.w); t = Math.min(t, i / me.w); }
        l = Math.min(l, me.w / 4); t = Math.min(t, me.h / 2);
        r.box = new int[]{l, t, me.w - l - 2, me.h - t - 2};
        r.page = true;
        return r;
    }

    // ---- сборка файлов ----

    /** Новые версии файлов .bin с заменёнными записями. */
    Map<String, byte[]> files() {
        Map<String, Map<Integer, byte[]>> by = new TreeMap<>();
        for (Map.Entry<String, byte[]> e : changed.entrySet()) {
            int s = e.getKey().lastIndexOf('/');
            String f = e.getKey().substring(0, s);
            if (!by.containsKey(f)) by.put(f, new HashMap<Integer, byte[]>());
            by.get(f).put(Integer.parseInt(e.getKey().substring(s + 1)), e.getValue());
        }
        Map<String, byte[]> r = new TreeMap<>();
        for (Map.Entry<String, Map<Integer, byte[]>> e : by.entrySet()) r.put(e.getKey(), pack(e.getKey()).rebuild(e.getValue()));
        return r;
    }

}
