package ru.aaeditor.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Раздел «Графика»: группы картинок, логические цепочки, 3D-модели, хранение и обмен заменами. */
final class Studio {
    private static final int LIMIT = 24 << 20;
    final Art art;
    private final Rom rom;
    private final File dir;
    private final String prefix;
    private final boolean known;
    private final Map<String, Group> groups = new LinkedHashMap<>();

    private static final class Group {
        final String title, hint, file;
        final int from, to;
        List<String> ids;
        Group(String title, String hint, String file, int from, int to) { this.title = title; this.hint = hint; this.file = file; this.from = from; this.to = to; }
    }

    Studio(Rom rom, File dir, String sha, boolean known) {
        this.rom = rom; this.dir = dir; this.known = known;
        prefix = "gfx-" + sha.substring(0, 16) + "-";
        art = new Art(rom);
        if (known) {
            add("names", "Названия улик и профилей", "Плашки в «Записях»", "idlocal.bin", 88, 270);
            add("logic", "Мысли «Логики»", "Плашки, которые соединяет игрок", "logic_keyword_local.bin", 1, 133);
            add("logicline", "Мысли «Логики» строкой", "Та же мысль белой строкой в списке", "logic_keyword_local.bin", 135, 267);
            add("answers", "Варианты ответов", "", "idlocal.bin", 364, 532);
            add("topics", "Темы разговоров", "", "idlocal.bin", 534, 670);
            add("plates", "Имена над окном диалога", "", "idlocal.bin", 27, 86);
            add("ui", "Кнопки, выкрики, карты", "«Протест!», «Записи», «Логика», планы мест", "idlocal.bin", 1, 26);
            add("ui2", "Кнопки и карты, часть 2", "", "idlocal.bin", 271, 363);
        } else add("all1", "Надписи", "", "idlocal.bin", 0, 9999);
        add("screens", "Документы и экраны с текстом", "Газеты, схемы, отчёты, титры", "upcut_local.bin", 0, 9999);
        add("title", "Заставка", "", "title_local.bin", 0, 9999);
        add("save", "Меню сохранений", "", "save_local.bin", 0, 9999);
        add("open", "Начало игры", "", "opening_local.bin", 0, 9999);
        add("cutl", "Предметы в сценах, с текстом", "", "cutobj_local.bin", 0, 9999);
        add("tex3dl", "3D: текстуры с текстом", "Записка из сумки, бирка перчатки", "modelitemlocal.bin", 0, 9999);
        add("tex3d", "3D: текстуры улик", "", "modelitem.bin", 0, 9999);
        add("texchess", "3D: шахматные фигуры", "", "modelexam.bin", 0, 9999);
        add("upcut", "Картинки во весь экран", "Общие для всех языков", "upcut.bin", 0, 9999);
        add("icons", "Иконки улик и интерфейс", "", "idcom.bin", 0, 9999);
        add("logicpic", "Рисунки мыслей", "", "logic_keyword.bin", 0, 9999);
        add("logicbg", "Фоны «Логики»", "", "logicbg.bin", 0, 9999);
        add("logicmat", "Экран «Логики»", "", "logicmat.bin", 0, 9999);
        add("logicin", "Начало «Логики»", "", "logicin.bin", 0, 9999);
        add("logo", "Логотипы", "", "logo.bin", 0, 9999);
        add("opening", "Вступление", "", "opening.bin", 0, 9999);
        add("savec", "Фоны меню", "", "save.bin", 0, 9999);
        add("cut", "Предметы в сценах", "", "cutobj.bin", 0, 9999);
        add("bust", "Персонажи крупно", "", "bustup.bin", 0, 9999);
        add("mapbg", "Места", "", "mapbg.bin", 0, 9999);
        add("mapobj", "Объекты на местах", "", "mapobj.bin", 0, 9999);
        add("mapchar", "Персонажи на местах", "", "mapchar.bin", 0, 9999);
        load();
    }

    private void add(String id, String title, String hint, String file, int from, int to) {
        if (rom.file(file) != null) groups.put(id, new Group(title, hint, file, from, to));
    }

    private Group group(String id) {
        Group g = groups.get(id);
        if (g == null) throw new IllegalArgumentException("Нет такого раздела");
        return g;
    }

    private List<String> ids(Group g) {
        if (g.ids != null) return g.ids;
        g.ids = new ArrayList<>();
        for (String s : art.list(g.file)) {
            int i = Integer.parseInt(s.substring(0, s.indexOf('/')));
            if (i >= g.from && i <= g.to && !(known && g.file.equals("logic_keyword_local.bin") && Bxoj.noThought(i > 134 ? i - 134 : i))) g.ids.add(g.file + "/" + s);
        }
        return g.ids;
    }

    private String groupOf(String id) {
        int a = id.indexOf('/'), i = Integer.parseInt(id.substring(a + 1, id.lastIndexOf('/')));
        for (Map.Entry<String, Group> e : groups.entrySet()) if (e.getValue().file.equals(id.substring(0, a)) && i >= e.getValue().from && i <= e.getValue().to) return e.getKey();
        throw new IllegalArgumentException("Нет такой картинки");
    }

    private String title(String id) {
        String[] p = id.split("/");
        int i = Integer.parseInt(p[1]);
        if (known && p[0].equals("idlocal.bin") && i >= Bxoj.NAME_BASE && i < Bxoj.NAME_BASE + Bxoj.NAMES.length) return Bxoj.NAMES[i - Bxoj.NAME_BASE];
        if (known && p[0].equals("idlocal.bin") && i >= 27 && i <= 86 && Bxoj.plate(i - 27) != null) return Bxoj.plate(i - 27);
        if (p[0].equals("logic_keyword_local.bin")) return "Мысль " + (i > 134 ? i - 134 : i);
        if (p[0].startsWith("model")) return Model.textures(art.original(p[0] + "/" + i)).get(Integer.parseInt(p[2]));
        return "№ " + i + (p[2].equals("0") ? "" : "." + p[2]);
    }

    // ---- команды ----

    Object call(String m, JSONObject a) throws Exception {
        switch (m) {
            case "picGroups": return list();
            case "picList": {
                List<String> l = ids(group(a.getString("g")));
                if (a.optBoolean("only")) {
                    List<String> c = new ArrayList<>();
                    for (String s : l) if (art.touched(s) && art.isChanged(s)) c.add(s);
                    l = c;
                }
                JSONArray r = new JSONArray();
                for (int i = a.optInt("from"); i < l.size() && r.length() < a.optInt("count", 60); i++) r.put(new JSONObject().put("id", l.get(i)).put("name", title(l.get(i))).put("changed", art.touched(l.get(i)) && art.isChanged(l.get(i))));
                return new JSONObject().put("total", l.size()).put("items", r);
            }
            case "thumbs": {
                JSONObject r = new JSONObject();
                JSONArray l = a.getJSONArray("ids");
                for (int i = 0; i < l.length(); i++) r.put(l.getString(i), thumb(l.getString(i)));
                return r;
            }
            case "pic": return pic(a.getString("id"));
            case "blank": return blank(a.getString("id"));
            case "picSave": return save(a);
            case "picReset": {
                JSONArray l = a.getJSONArray("ids");
                for (int i = 0; i < l.length(); i++) art.reset(l.getString(i));
                store();
                return new JSONObject().put("changed", art.changed.size());
            }
            case "logic": return logic();
            case "models": return models();
            case "model": {
                String id = a.getString("id");
                return Model.mesh(art.original(id));
            }
            default: return null;
        }
    }

    private JSONArray list() throws JSONException {
        JSONArray r = new JSONArray();
        for (Map.Entry<String, Group> e : groups.entrySet()) {
            Group g = e.getValue();
            int n = 0;
            for (String k : art.changed.keySet()) {
                int i = Integer.parseInt(k.substring(k.lastIndexOf('/') + 1));
                if (k.startsWith(g.file + "/") && i >= g.from && i <= g.to && !art.kinds(g.file)[i].equals("RLCN")) n++;
            }
            r.put(new JSONObject().put("id", e.getKey()).put("title", g.title).put("hint", g.hint).put("n", ids(g).size()).put("changed", n));
        }
        return r;
    }

    private String thumb(String id) {
        try {
            Gfx.Image im = art.render(art.pic(id));
            for (int c : im.px) if (c != 0) return im.dataUri();
        } catch (RuntimeException e) { /* пустая заготовка */ }
        return "";
    }

    private JSONObject pic(String id) throws JSONException {
        Art.Pic p = art.pic(id);
        String g = groupOf(id);
        return new JSONObject().put("id", id).put("name", title(id)).put("g", g).put("group", groups.get(g).title).put("w", p.w).put("h", p.h).put("uri", art.render(p).dataUri())
                .put("was", art.render(art.pic(id, true)).dataUri()).put("changed", art.isChanged(id)).put("own", art.ownPalette(id, p)).put("clear", p.clear).put("shared", p.shared)
                .put("others", others(id, p));
    }

    /** Другие картинки, которые рисуются теми же точками и изменятся вместе с этой. */
    private int others(String id, Art.Pic p) {
        int n = 0;
        java.util.Set<Integer> mine = new java.util.HashSet<>();
        for (int x : p.at) if (x >= 0) mine.add(x);
        for (String s : ids(groups.get(groupOf(id)))) {
            if (s.equals(id) || !s.substring(0, s.lastIndexOf('/')).equals(id.substring(0, id.lastIndexOf('/')))) continue;
            Art.Pic q = art.pic(s);
            for (int x : q.at) if (x >= 0 && mine.contains(x)) { n++; break; }
        }
        return n;
    }

    private Object blank(String id) throws JSONException {
        List<String> like = new ArrayList<>();
        String cell = id.substring(id.lastIndexOf('/'));
        for (String s : ids(groups.get(groupOf(id)))) if (s.endsWith(cell)) like.add(s);
        Art.Blank b = art.blank(id, like);
        if (b == null) return new JSONObject();
        return new JSONObject().put("uri", b.image.dataUri()).put("color", String.format("#%06x", b.color & 0xFFFFFF)).put("box", new JSONArray().put(b.box[0]).put(b.box[1]).put(b.box[2]).put(b.box[3])).put("page", b.page);
    }

    /** pics: [{id, data: base64 точек RGBA}] */
    private JSONObject save(JSONObject a) throws Exception {
        JSONArray l = a.getJSONArray("pics");
        Map<String, byte[]> back = new TreeMap<>(art.changed);
        int n = 0;
        JSONArray uris = new JSONArray();
        try {
            for (int i = 0; i < l.length(); i++) {
                String id = l.getJSONObject(i).getString("id");
                byte[] d = Gfx.unbase64(l.getJSONObject(i).getString("data"));
                int[] px = new int[d.length / 4];
                for (int k = 0; k < px.length; k++) px[k] = (d[k * 4 + 3] & 255) << 24 | (d[k * 4] & 255) << 16 | (d[k * 4 + 1] & 255) << 8 | d[k * 4 + 2] & 255;
                n += art.put(id, px, a.optBoolean("repaint"));
                uris.put(thumb(id));
            }
            store();
        } catch (Exception e) {
            art.changed.clear();
            art.changed.putAll(back);
            throw e;
        }
        return new JSONObject().put("n", n).put("uris", uris).put("changed", art.changed.size());
    }

    /** Цепочки: мысль + мысль → сцена с выводом → новая мысль. */
    private JSONArray logic() throws JSONException {
        JSONArray r = new JSONArray();
        if (!known) return r;
        for (int[] c : Bxoj.CHAINS) {
            if (Bxoj.noThought(c[0]) || Bxoj.noThought(c[1])) continue; // остатки, до которых игра не доходит
            JSONArray on = new JSONArray();
            int bg = 6;
            for (int[] b : Bxoj.BOARD) if (b[0] == c[2]) { bg = b[1]; for (int i = 2; i < b.length; i++) on.put(b[i]); }
            r.put(new JSONObject().put("bg", bg).put("on", on).put("a", c[0]).put("b", c[1]).put("scene", c[2]).put("r", c[3] == 0 || Bxoj.noThought(c[3]) ? 0 : c[3]).put("c", Bxoj.sceneCase(c[2])));
        }
        return r;
    }

    private JSONArray models() throws JSONException {
        JSONArray r = new JSONArray();
        for (String f : new String[]{"modelitemlocal.bin", "modelitem.bin", "modelexam.bin"}) {
            if (rom.file(f) == null) continue;
            String[] k = art.kinds(f);
            for (int i = 0; i + 1 < k.length; i++) {
                if (!k[i].equals("BMD0") || !k[i + 1].equals("BTX0")) continue;
                JSONArray t = new JSONArray();
                List<String> n = Model.textures(art.original(f + "/" + (i + 1)));
                for (int x = 0; x < n.size(); x++) t.put(new JSONObject().put("id", f + "/" + (i + 1) + "/" + x).put("name", n.get(x)));
                r.put(new JSONObject().put("id", f + "/" + i).put("tex", t).put("local", f.equals("modelitemlocal.bin")).put("changed", art.changed.containsKey(f + "/" + (i + 1))));
            }
        }
        return r;
    }

    // ---- хранение: по файлу на изменённую запись ----

    private File fileOf(String key) { return new File(dir, prefix + key.replace('/', '-')); }

    private final Map<String, byte[]> stored = new HashMap<>();

    void store() throws IOException {
        for (String k : new ArrayList<>(stored.keySet())) if (!art.changed.containsKey(k)) { fileOf(k).delete(); stored.remove(k); }
        for (Map.Entry<String, byte[]> e : art.changed.entrySet()) {
            if (stored.get(e.getKey()) == e.getValue()) continue;
            File t = new File(dir, "gfx.tmp");
            try (FileOutputStream o = new FileOutputStream(t)) { o.write(deflate(e.getValue())); o.getFD().sync(); }
            if (!t.renameTo(fileOf(e.getKey()))) throw new IOException("Не удалось сохранить картинку");
            stored.put(e.getKey(), e.getValue());
        }
    }

    private void load() {
        File[] l = dir.listFiles();
        if (l != null) for (File f : l) {
            if (!f.getName().startsWith(prefix)) continue;
            int d = f.getName().lastIndexOf('-');
            String key = f.getName().substring(prefix.length(), d) + "/" + f.getName().substring(d + 1);
            try (InputStream i = new FileInputStream(f)) {
                byte[] b = inflate(i);
                if (b.length != art.original(key).length) throw new IOException();
                art.changed.put(key, b);
                stored.put(key, b);
            } catch (Exception e) { f.delete(); }
        }
    }

    private static byte[] deflate(byte[] b) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        Deflater d = new Deflater(9);
        try (DeflaterOutputStream z = new DeflaterOutputStream(o, d)) { z.write(b); }
        d.end();
        return o.toByteArray();
    }

    private static byte[] inflate(InputStream i) throws IOException { return all(new InflaterInputStream(i)); }

    private static byte[] all(InputStream i) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 14];
        for (int n; (n = i.read(b)) > 0; ) {
            if (o.size() + n > LIMIT) throw new IllegalArgumentException("Файл слишком большой");
            o.write(b, 0, n);
        }
        return o.toByteArray();
    }

    private static long crc(byte[] b) { CRC32 c = new CRC32(); c.update(b, 0, b.length); return c.getValue(); }

    /** Замены для файла проекта: запись → {crc исходной, data}. */
    JSONObject json() throws JSONException {
        JSONObject r = new JSONObject();
        try {
            for (Map.Entry<String, byte[]> e : art.changed.entrySet())
                r.put(e.getKey(), new JSONObject().put("crc", crc(art.original(e.getKey()))).put("data", Gfx.base64(deflate(e.getValue()))));
        } catch (IOException e) { throw new IllegalStateException(e); }
        return r;
    }

    /** Принимает замены, сделанные к таким же исходным картинкам: {принято, пропущено}. */
    int[] merge(JSONObject o) throws JSONException, IOException {
        int ok = 0, skipped = 0;
        if (o != null) for (Iterator<String> i = o.keys(); i.hasNext(); ) {
            String k = i.next();
            try {
                int s = k.lastIndexOf('/');
                if (!k.matches("[a-z_0-9]+\\.bin/\\d+") || rom.file(k.substring(0, s)) == null) throw new IllegalArgumentException();
                byte[] was = art.original(k), b = inflate(new java.io.ByteArrayInputStream(Gfx.unbase64(o.getJSONObject(k).getString("data"))));
                if (b.length != was.length || crc(was) != o.getJSONObject(k).getLong("crc")) throw new IllegalArgumentException();
                art.changed.put(k, b);
                ok++;
            } catch (IOException | RuntimeException e) { skipped++; }
        }
        store();
        return new int[]{ok, skipped};
    }

    // ---- обмен картинками PNG ----

    static String fileName(String id) { return id.replace(".bin/", "_").replace('/', '_') + ".png"; }

    static byte[] scaled(Gfx.Image m, int k) {
        Gfx.Image r = new Gfx.Image(m.w * k, m.h * k);
        for (int i = 0; i < r.px.length; i++) r.px[i] = m.px[i / r.w / k * m.w + i % r.w / k];
        return r.png();
    }

    /** what: «pic:id:масштаб» — одна картинка, «pics:раздел:масштаб» — архив раздела. */
    void export(String what, File out) throws IOException {
        String[] w = what.split(":");
        int k = Math.max(1, Math.min(8, Integer.parseInt(w[2])));
        try (FileOutputStream f = new FileOutputStream(out)) {
            if (w[0].equals("pic")) { f.write(scaled(art.render(art.pic(w[1])), k)); return; }
            try (ZipOutputStream z = new ZipOutputStream(f)) {
                for (String id : ids(group(w[1]))) {
                    if (thumb(id).isEmpty()) continue;
                    z.putNextEntry(new ZipEntry(fileName(id)));
                    z.write(scaled(art.render(art.pic(id)), k));
                    z.closeEntry();
                }
            }
        }
    }

    /** Архив с PNG: картинки находятся по имени файла, размер подгоняется. */
    JSONObject importZip(File in, Engine.Decoder dec) throws Exception {
        Map<String, String> names = new HashMap<>();
        for (Group g : groups.values()) for (String id : ids(g)) names.put(fileName(id), id);
        int ok = 0, same = 0, unknown = 0;
        TreeSet<String> bad = new TreeSet<>();
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(in))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String n = e.getName().substring(e.getName().lastIndexOf('/') + 1);
                if (e.isDirectory() || n.startsWith(".")) continue;
                String id = names.get(n.replaceFirst("(?i)\\.(png|jpe?g|webp)$", ".png"));
                if (id == null) { unknown++; continue; }
                byte[] data = all(z);
                try {
                    Gfx.Image im = dec.decode(data);
                    Art.Pic p = art.pic(id);
                    if (p.w == 48 && p.h == 24 && im.w == im.h * 18) throw new IOException("Плашка из версии 1.4: полоса 144×8");
                    if (art.put(id, fit(im, p.w, p.h).px, false) > 0) ok++; else same++;
                } catch (RuntimeException | IOException x) { bad.add(n); }
            }
        }
        store();
        if (ok + same + bad.size() == 0) throw new IllegalArgumentException("В архиве нет картинок с именами из игры. Имена файлов менять нельзя.");
        return new JSONObject().put("ok", ok).put("same", same).put("unknown", unknown).put("bad", new JSONArray(bad)).put("changed", art.changed.size());
    }

    /** Увеличенная в целое число раз картинка возвращается точно, остальные усредняются. */
    static Gfx.Image fit(Gfx.Image s, int w, int h) {
        if (s.w == w && s.h == h) return s;
        Gfx.Image r = new Gfx.Image(w, h);
        if (s.w < 1 || s.h < 1) return r;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int x0 = (int) ((long) x * s.w / w), x1 = Math.max(x0 + 1, (int) ((long) (x + 1) * s.w / w)), y0 = (int) ((long) y * s.h / h), y1 = Math.max(y0 + 1, (int) ((long) (y + 1) * s.h / h));
            long a = 0, cr = 0, cg = 0, cb = 0, n = 0;
            for (int j = y0; j < y1; j++) for (int i = x0; i < x1; i++) {
                int c = s.px[j * s.w + i], al = c >>> 24;
                a += al; cr += (c >> 16 & 255) * al; cg += (c >> 8 & 255) * al; cb += (c & 255) * al; n++;
            }
            if (a * 2 >= n * 255) r.px[y * w + x] = 0xFF000000 | (int) (cr / a) << 16 | (int) (cg / a) << 8 | (int) (cb / a);
        }
        return r;
    }

    /** Собранный образ содержит именно эти картинки. */
    void verify(Rom built) throws IOException {
        Art b = new Art(built);
        for (Map.Entry<String, byte[]> e : art.changed.entrySet())
            if (!java.util.Arrays.equals(b.original(e.getKey()), e.getValue())) throw new IOException("Самопроверка сборки не прошла: картинка " + e.getKey());
        for (String f : art.files().keySet()) for (int i : sample(b.pack(f).count))
            if (!art.changed.containsKey(f + "/" + i) && !java.util.Arrays.equals(b.original(f + "/" + i), art.original(f + "/" + i))) throw new IOException("Самопроверка сборки не прошла: " + f + " " + i);
    }

    private static List<Integer> sample(int n) {
        List<Integer> r = new ArrayList<>();
        for (int i = 0; i < n; i++) r.add(i);
        Collections.shuffle(r, new java.util.Random(1));
        return r.subList(0, Math.min(n, 60));
    }
}
