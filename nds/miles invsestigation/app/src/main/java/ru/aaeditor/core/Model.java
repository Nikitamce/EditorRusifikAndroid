package ru.aaeditor.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 3D-модели Nintendo: BMD0 → треугольники для показа, BTX0 → текстуры, которые можно менять. */
final class Model {
    private Model() {}

    /** Словарь Nintendo: имена и данные записей. */
    private static List<Object[]> dict(byte[] b, int o) {
        List<Object[]> r = new ArrayList<>();
        int n = b[o + 1] & 255, e = o + Rom.u16(b, o + 6), size = Rom.u16(b, e), names = e + Rom.u16(b, e + 2);
        for (int i = 0; i < n; i++) {
            int l = 0;
            while (l < 16 && b[names + i * 16 + l] != 0) l++;
            r.add(new Object[]{new String(b, names + i * 16, l, java.nio.charset.StandardCharsets.ISO_8859_1), e + 4 + i * size});
        }
        return r;
    }

    private static int tex0(byte[] b) {
        for (int i = 0; i < Rom.u16(b, 14); i++) if (Gfx.is2(b, Rom.u32(b, 16 + i * 4), "TEX0")) return Rom.u32(b, 16 + i * 4);
        throw new IllegalArgumentException("Нет текстур");
    }

    static List<String> textures(byte[] b) {
        int t = tex0(b);
        List<String> r = new ArrayList<>();
        for (Object[] x : dict(b, t + Rom.u16(b, t + 14))) r.add((String) x[0]);
        return r;
    }

    /** Текстуры на 4, 16 и 256 цветов; других в игре нет. */
    static Art.Pic texture(byte[] b, int n) {
        int t = tex0(b);
        List<Object[]> tx = dict(b, t + Rom.u16(b, t + 14)), pl = dict(b, t + Rom.u16(b, t + 0x34));
        if (n < 0 || n >= tx.size()) throw new IllegalArgumentException("Нет такой картинки");
        int v = Rom.u32(b, (Integer) tx.get(n)[1]), fmt = v >> 26 & 7, bits = fmt == 2 ? 2 : fmt == 3 ? 4 : fmt == 4 ? 8 : 0;
        if (bits == 0) throw new IllegalArgumentException("Такой вид текстуры не поддерживается");
        Object[] pal = pl.get(Math.min(n, pl.size() - 1));
        for (Object[] x : pl) if (x[0].equals(tx.get(n)[0] + "_pl")) pal = x;
        Art.Pic r = new Art.Pic(8 << (v >> 20 & 7), 8 << (v >> 23 & 7));
        r.clear = (v >> 29 & 1) != 0;
        int data = (t + Rom.u32(b, t + 0x14) + ((v & 0xFFFF) << 3)) * 8 / bits, bank = t + Rom.u32(b, t + 0x38) + (Rom.u16(b, (Integer) pal[1]) << 3);
        int next = b.length, same = 0;
        for (Object[] x : pl) { int q = t + Rom.u32(b, t + 0x38) + (Rom.u16(b, (Integer) x[1]) << 3); if (q > bank) next = Math.min(next, q); if (q == bank) same++; }
        r.colors = Math.min(1 << bits, (next - bank) / 2);
        r.solo = same == 1 && tx.size() == pl.size() && pal[0].equals(tx.get(n)[0] + "_pl");
        for (int i = 0; i < r.at.length; i++) { r.at[i] = data + i; r.bits[i] = (byte) bits; r.bank[i] = bank; }
        return r;
    }

    private static final int[] ARGS = new int[256];
    static {
        int[][] a = {{0x10, 1}, {0x12, 1}, {0x13, 1}, {0x14, 1}, {0x16, 16}, {0x17, 12}, {0x18, 16}, {0x19, 12}, {0x1A, 9}, {0x1B, 3}, {0x1C, 3}, {0x20, 1}, {0x21, 1}, {0x22, 1}, {0x23, 2},
                {0x24, 1}, {0x25, 1}, {0x26, 1}, {0x27, 1}, {0x28, 1}, {0x29, 1}, {0x2A, 1}, {0x2B, 1}, {0x30, 1}, {0x31, 1}, {0x32, 1}, {0x33, 1}, {0x34, 32}, {0x40, 1}};
        for (int[] x : a) ARGS[x[0]] = x[1];
    }

    private static float fx(int v) { return v / 4096f; }
    private static int s16(byte[] b, int o) { return (short) Rom.u16(b, o); }

    /** Матрица 3×4 по столбцам: x' = m0*x + m3*y + m6*z + m9. */
    private static float[] mul(float[] a, float[] b) {
        float[] r = new float[12];
        for (int c = 0; c < 4; c++) for (int i = 0; i < 3; i++) {
            r[c * 3 + i] = a[i] * b[c * 3] + a[3 + i] * b[c * 3 + 1] + a[6 + i] * b[c * 3 + 2] + (c == 3 ? a[9 + i] : 0);
        }
        return r;
    }

    private static float[] unit() { return new float[]{1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0}; }

    /** Положение узла: перенос, поворот (полный или сжатый), масштаб. */
    private static float[] node(byte[] b, int o) {
        int f = Rom.u16(b, o), p = o + 4;
        float[] m = unit(), s = {1, 1, 1};
        if ((f & 1) == 0) { for (int i = 0; i < 3; i++) m[9 + i] = fx(Rom.u32(b, p + i * 4)); p += 12; }
        if ((f & 8) != 0) { // сжатый поворот: одна ось и два числа
            float x = fx(s16(b, p)), y = fx(s16(b, p + 2)), one = (f & 0x100) != 0 ? -1 : 1;
            float c = (f & 0x200) != 0 ? -y : y, d = (f & 0x400) != 0 ? -x : x;
            int k = f >> 4 & 15, row = k / 3, col = k % 3;
            float[] q = {x, y, c, d};
            for (int i = 0; i < 9; i++) m[i] = 0;
            m[k] = one;
            int n = 0;
            for (int i = 0; i < 9; i++) if (i / 3 != row && i % 3 != col) m[i] = q[n++];
            p += 4;
        } else if ((f & 2) == 0) {
            m[0] = fx(s16(b, o + 2));
            for (int i = 1; i < 9; i++) m[i] = fx(s16(b, p + (i - 1) * 2));
            p += 16;
        }
        if ((f & 4) == 0) for (int i = 0; i < 3; i++) s[i] = fx(Rom.u32(b, p + i * 4));
        for (int i = 0; i < 9; i++) m[i] *= s[i / 3];
        return m;
    }

    private static final class Mesh { String tex = ""; int wrap; int color = 0xFFFFFFFF; final ByteArrayOutputStream out = new ByteArrayOutputStream(); }

    /** {name, parts:[{tex, color, n, data: base64 от float32 x,y,z,u,v,свет}]}; u, v — в точках текстуры. */
    static JSONObject mesh(byte[] b) throws JSONException {
        int mdl = Rom.u32(b, 16);
        Object[] head = dict(b, mdl + 8).get(0);
        int o = mdl + Rom.u32(b, (Integer) head[1]), sbc = o + Rom.u32(b, o + 4), mat = o + Rom.u32(b, o + 8), shp = o + Rom.u32(b, o + 12);
        float up = fx(Rom.u32(b, o + 0x1C));
        List<Object[]> nodes = dict(b, o + 0x40), mats = dict(b, mat + 4), shapes = dict(b, shp);
        List<Mesh> list = new ArrayList<>();
        String[] tex = new String[mats.size()];
        int td = mat + Rom.u16(b, mat);
        for (Object[] x : dict(b, td)) {
            int e = (Integer) x[1], at = mat + Rom.u16(b, e);
            for (int i = 0; i < (b[e + 2] & 255); i++) if ((b[at + i] & 255) < tex.length) tex[b[at + i] & 255] = (String) x[0];
        }
        float[][] stack = new float[64][];
        float[] cur = unit();
        Mesh m = new Mesh();
        for (int p = sbc; p < mat; ) {
            int c = b[p] & 255, op = c & 31, fl = c >> 5;
            if (op == 1) break;
            switch (op) {
                case 0: p++; break;
                case 2: p += 3; break; // видимость
                case 3: { float[] s = stack[b[p + 1] & 63]; cur = s == null ? unit() : s; p += 2; break; }
                case 4: {
                    int k = b[p + 1] & 255, e = mat + Rom.u32(b, (Integer) mats.get(k)[1]);
                    m = new Mesh();
                    m.tex = tex[k] == null ? "" : tex[k];
                    m.wrap = Rom.u32(b, e + 0x14) >> 16 & 15; // повтор и отражение по двум осям
                    m.color = Art.rgb(Rom.u16(b, e + 4));
                    list.add(m);
                    p += 2;
                    break;
                }
                case 5: {
                    int e = shp + Rom.u32(b, (Integer) shapes.get(b[p + 1] & 255)[1]);
                    draw(b, e + Rom.u32(b, e + 8), Rom.u32(b, e + 12), cur, stack, up, m);
                    p += 2;
                    break;
                }
                case 6: {
                    int id = b[p + 1] & 255, q = p + 4;
                    int store = (fl & 1) != 0 ? b[q++] & 63 : -1, load = (fl & 2) != 0 ? b[q++] & 63 : -1;
                    float[] base = load >= 0 ? stack[load] : cur;
                    cur = mul(base == null ? unit() : base, node(b, o + 0x40 + Rom.u32(b, (Integer) nodes.get(id)[1])));
                    if (store >= 0) stack[store] = cur;
                    p = q;
                    break;
                }
                case 7: case 8: p += 2 + ((fl & 1) != 0 ? 1 : 0) + ((fl & 2) != 0 ? 1 : 0); break;
                case 9: { // точка тянется за несколькими узлами: среднее их матриц с весами
                    int n = b[p + 2] & 255, dst = b[p + 1] & 63, inv = o + Rom.u32(b, o + 16);
                    float[] sum = new float[12];
                    for (int i = 0; i < n; i++) {
                        int q = p + 3 + i * 3;
                        float[] s = stack[b[q] & 63], bind = new float[12];
                        for (int k = 0; k < 12; k++) bind[k] = fx(Rom.u32(b, inv + (b[q + 1] & 255) * 84 + k * 4));
                        s = mul(s == null ? unit() : s, bind);
                        for (int k = 0; k < 12; k++) sum[k] += s[k] * (b[q + 2] & 255) / 256f;
                    }
                    stack[dst] = cur = sum;
                    p += 3 + n * 3;
                    break;
                }
                case 10: p += 5; break;
                case 11: p++; break; // масштаб учтён при выводе
                case 12: case 13: p += 3; break;
                default: throw new IllegalArgumentException("Неизвестная команда модели " + op);
            }
        }
        JSONArray parts = new JSONArray();
        for (Mesh x : list) if (x.out.size() > 0) parts.put(new JSONObject().put("tex", x.tex).put("wrap", x.wrap).put("color", x.color & 0xFFFFFF).put("n", x.out.size() / 24).put("data", Gfx.base64(x.out.toByteArray())));
        return new JSONObject().put("name", head[0]).put("parts", parts);
    }

    private static void draw(byte[] b, int p, int len, float[] cur, float[][] stack, float up, Mesh m) {
        int end = p + len, type = 0, vx = 0, vy = 0, vz = 0;
        float u = 0, v = 0;
        float[] mt = cur, nv = {0, 0, 1};
        boolean lit = false;
        int color = 31 | 31 << 5 | 31 << 10;
        List<float[]> strip = new ArrayList<>();
        while (p + 4 <= end) {
            int cmds = Rom.u32(b, p);
            p += 4;
            for (int k = 0; k < 4; k++, cmds >>>= 8) {
                int c = cmds & 255, a = p;
                p += ARGS[c] * 4;
                boolean vertex = true;
                switch (c) {
                    case 0x23: vx = s16(b, a); vy = s16(b, a + 2); vz = s16(b, a + 4); break;
                    case 0x24: { int w = Rom.u32(b, a); vx = (w << 22 >> 22) << 6; vy = (w << 12 >> 22) << 6; vz = (w << 2 >> 22) << 6; break; }
                    case 0x25: vx = s16(b, a); vy = s16(b, a + 2); break;
                    case 0x26: vx = s16(b, a); vz = s16(b, a + 2); break;
                    case 0x27: vy = s16(b, a); vz = s16(b, a + 2); break;
                    case 0x28: { int w = Rom.u32(b, a); vx += w << 22 >> 22; vy += w << 12 >> 22; vz += w << 2 >> 22; break; }
                    default:
                        vertex = false;
                        if (c == 0x14) { float[] s = stack[b[a] & 31]; if (s != null) mt = s; }
                        else if (c == 0x20) { color = Rom.u16(b, a); lit = false; }
                        else if (c == 0x21) { int w = Rom.u32(b, a); nv = new float[]{(w << 22 >> 22) / 512f, (w << 12 >> 22) / 512f, (w << 2 >> 22) / 512f}; lit = true; }
                        else if (c == 0x22) { u = s16(b, a) / 16f; v = s16(b, a + 2) / 16f; }
                        else if (c == 0x40) { type = b[a] & 3; strip.clear(); }
                }
                if (!vertex) continue;
                float x = fx(vx) * up, y = fx(vy) * up, z = fx(vz) * up;
                float light = 1;
                if (lit) {
                    float nx = mt[0] * nv[0] + mt[3] * nv[1] + mt[6] * nv[2], ny = mt[1] * nv[0] + mt[4] * nv[1] + mt[7] * nv[2], nz = mt[2] * nv[0] + mt[5] * nv[1] + mt[8] * nv[2];
                    float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                    light = l == 0 ? 1 : .72f + .28f * (.3f * nx + .6f * ny + .74f * nz) / l;
                } else light = ((color & 31) + (color >> 5 & 31) + (color >> 10 & 31)) / 93f;
                strip.add(new float[]{mt[0] * x + mt[3] * y + mt[6] * z + mt[9], mt[1] * x + mt[4] * y + mt[7] * z + mt[10], mt[2] * x + mt[5] * y + mt[8] * z + mt[11], u, v, light});
                int n = strip.size();
                if (type == 0 && n == 3) { tri(m, strip, 0, 1, 2); strip.clear(); }
                else if (type == 1 && n == 4) { tri(m, strip, 0, 1, 2); tri(m, strip, 0, 2, 3); strip.clear(); }
                else if (type == 2 && n >= 3) { if ((n & 1) == 1) tri(m, strip, n - 3, n - 2, n - 1); else tri(m, strip, n - 2, n - 3, n - 1); }
                else if (type == 3 && n >= 4 && (n & 1) == 0) { tri(m, strip, n - 4, n - 3, n - 1); tri(m, strip, n - 4, n - 1, n - 2); }
            }
        }
    }

    private static void tri(Mesh m, List<float[]> l, int a, int b, int c) {
        for (int i : new int[]{a, b, c}) for (float f : l.get(i)) {
            int x = Float.floatToIntBits(f);
            m.out.write(x); m.out.write(x >> 8); m.out.write(x >> 16); m.out.write(x >> 24);
        }
    }
}
