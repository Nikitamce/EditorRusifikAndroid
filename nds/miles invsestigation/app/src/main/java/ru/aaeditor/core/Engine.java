package ru.aaeditor.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Проект: загруженный ROM, правки, проверки, сборка. Не зависит от Android, вызывается из одного потока. */
public final class Engine {
    private static final String FORMAT = "aa-editor-edits";
    private static final int MAX_PX = 232;

    private final File dir;
    Rom rom;
    private Rom.Font font, smallFont; // smallFont — если его можно поставить в окно диалога
    /** Как игра показывает текст: мелкий шрифт в диалогах, темп печати в процентах, добавка к самозакрытию в кадрах. */
    private boolean small;
    private int pace = 100, extra = 0;
    String sha = "", name = "";
    final Map<String, String> edits = new TreeMap<>();
    /** Проверенные реплики. */
    final Set<String> done = new TreeSet<>();
    /** Подстрочники и пометки переводчика: id → текст. */
    final Map<String, String> notes = new TreeMap<>();
    /** Персонажи: номер подписи → {name, gender, role, voice, matrix:{номер: обращение}}. */
    JSONObject chars = new JSONObject();
    JSONArray terms = new JSONArray(), puns = new JSONArray();
    private JSONObject itemNames = new JSONObject();
    private String last = "";
    /** Тексты других версий игры: en, jp. */
    final Map<String, Source> sources = new HashMap<>();
    private final Map<Integer, int[]> summary = new HashMap<>(); // сцена → счётчики, см. count()
    private JSONObject forms; // «ты/вы» по тексту игры
    private Studio studio;
    private java.util.Map<String, Forks.Fork> forks;
    /** Описания улик: в «Записях» они идут мелким шрифтом в узком окне. */
    private final Set<String> descriptions = new HashSet<>();
    private static final int DESC_PX = 140, THOUGHT_PX = 130;

    /** Читает PNG, JPG или WebP; на телефоне это делает система. */
    interface Decoder { Gfx.Image decode(byte[] file) throws IOException; }
    private Decoder decoder;
    public void setDecoder(final Pixels p) {
        decoder = new Decoder() { public Gfx.Image decode(byte[] f) throws IOException {
            int[] px = p.read(f); // ширина, высота, точки
            Gfx.Image r = new Gfx.Image(px[0], px[1]);
            System.arraycopy(px, 2, r.px, 0, r.px.length);
            return r;
        } };
    }
    public interface Pixels { int[] read(byte[] file) throws IOException; }

    static final class Source {
        String name = "";
        final Map<String, String> text = new HashMap<>();
        final Map<String, Integer> size = new HashMap<>(); // «скрипт.секция» → сколько в ней реплик
    }

    public Engine(File dir) { this.dir = dir; dir.mkdirs(); }

    private File file(String n) { return new File(dir, n); }

    // ---- загрузка ----

    /** Восстанавливает прошлый сеанс; если файл не читается, начинает с чистого листа. */
    public void restore() {
        try {
            if (!file("state.json").exists() || !file("base.nds").exists()) return;
            JSONObject s = new JSONObject(read(file("state.json")));
            load(s.getString("name"), s.getString("sha"));
            if (s.has("ref") && file("ref.nds").exists()) { // проект версии 1.1
                openRef(file("ref.nds"), s.getString("ref"), "jp");
                saveState();
            }
        } catch (Exception e) {
            if (rom == null) { sha = ""; name = ""; }
        }
    }

    public void openRom(File incoming, String fileName) throws Exception {
        new Rom(incoming); // сначала проверяем, потом заменяем текущий
        String h = sha256(incoming);
        move(incoming, file("base.nds"));
        load(fileName, h);
        saveState();
    }

    /** Берёт из другой версии игры только текст; сам образ не хранится. */
    public JSONObject openRef(File incoming, String fileName, String lang) throws Exception {
        need();
        if (!lang.equals("en") && !lang.equals("jp")) throw new IllegalArgumentException("Неизвестный язык");
        Rom r = new Rom(incoming);
        Source s = new Source();
        s.name = fileName;
        for (Script x : r.scripts.values()) for (Script.Block b : x.blocks) {
            s.text.put(b.id, TextCodec.plain(b.text));
            String k = x.index + "." + b.section;
            s.size.put(k, (s.size.containsKey(k) ? s.size.get(k) : 0) + 1);
        }
        incoming.delete();
        saveSource(lang, s);
        int same = 0;
        for (String id : rom.blocks.keySet()) if (s.text.containsKey(id)) same++;
        return new JSONObject().put("matched", same).put("total", rom.blocks.size());
    }

    private File sourceFile(String lang) { return file("src-" + lang + "-" + sha.substring(0, 16) + ".json"); }

    void saveSource(String lang, Source s) throws Exception {
        write(sourceFile(lang), new JSONObject().put("name", s.name).put("text", new JSONObject(s.text)).put("size", new JSONObject(s.size)).toString());
        sources.put(lang, s);
    }

    private void loadSource(String lang) {
        sources.remove(lang);
        if (!sourceFile(lang).exists()) return;
        try {
            JSONObject o = new JSONObject(read(sourceFile(lang))), t = o.getJSONObject("text"), z = o.getJSONObject("size");
            Source s = new Source();
            s.name = o.getString("name");
            for (Iterator<String> i = t.keys(); i.hasNext(); ) { String k = i.next(); s.text.put(k, t.getString(k)); }
            for (Iterator<String> i = z.keys(); i.hasNext(); ) { String k = i.next(); s.size.put(k, z.getInt(k)); }
            sources.put(lang, s);
        } catch (Exception e) { sourceFile(lang).delete(); }
    }

    private static void move(File a, File b) throws IOException {
        if (!a.renameTo(b)) throw new IOException("Не удалось сохранить файл в памяти приложения");
    }

    private void load(String fileName, String h) throws Exception {
        rom = new Rom(file("base.nds"));
        font = rom.font();
        smallFont = rom.smallOk ? rom.small() : null;
        studio = new Studio(rom, dir, h, isBxoj());
        forks = null;
        findDescriptions();
        small = rom.smallFont; pace = 100; extra = 0;
        name = fileName;
        sha = h;
        edits.clear(); done.clear(); notes.clear(); summary.clear();
        chars = new JSONObject(); terms = new JSONArray(); puns = new JSONArray(); itemNames = new JSONObject();
        last = "";
        forms = null;
        loadSource("en");
        loadSource("jp");
        if (editsFile().exists()) {
            JSONObject o = new JSONObject(read(editsFile()));
            merge(o);
            last = o.optString("last");
        }
    }

    private File editsFile() { return file("edits-" + sha.substring(0, 16) + ".json"); }

    private void saveState() throws Exception { write(file("state.json"), new JSONObject().put("name", name).put("sha", sha).toString()); }

    private void saveEdits() throws Exception { write(editsFile(), project().put("last", last).toString()); }

    private JSONObject project() throws JSONException {
        JSONObject e = new JSONObject();
        for (Map.Entry<String, String> x : edits.entrySet())
            e.put(x.getKey(), new JSONObject().put("base", rom.blocks.get(x.getKey()).text).put("text", x.getValue()));
        return new JSONObject().put("format", FORMAT).put("version", 2).put("rom", name).put("romSha256", sha).put("edits", e)
                .put("done", new JSONArray(done)).put("notes", new JSONObject(notes)).put("chars", chars)
                .put("terms", terms).put("puns", puns).put("items", itemNames)
                .put("view", new JSONObject().put("small", small).put("pace", pace).put("extra", extra));
    }

    /** Добавляет к проекту чужие данные. Свои записи о персонажах и терминах не затираются пустыми. */
    void mergeDossier(JSONObject o) throws JSONException {
        JSONObject c = o.optJSONObject("chars");
        if (c != null) for (Iterator<String> i = c.keys(); i.hasNext(); ) { String k = i.next(); chars.put(k, cleanChar(c.getJSONObject(k))); }
        JSONObject sp = o.optJSONObject("speakers"); // проект версии 1.x
        if (sp != null) for (Iterator<String> i = sp.keys(); i.hasNext(); ) {
            String k = i.next(), v = sp.optString(k).trim();
            if (!v.isEmpty() && !v.equals(speakerName(Integer.parseInt(k)))) chars.put(k, new JSONObject().put("name", v));
        }
        addNew(terms, o.optJSONArray("terms"));
        addNew(puns, o.optJSONArray("puns"));
        JSONObject it = o.optJSONObject("items");
        if (it != null) for (Iterator<String> i = it.keys(); i.hasNext(); ) { String k = i.next(); itemNames.put(k, it.optString(k)); }
        JSONObject n = o.optJSONObject("notes");
        if (n != null) for (Iterator<String> i = n.keys(); i.hasNext(); ) { String k = i.next(); if (rom.blocks.containsKey(k)) notes.put(k, n.optString(k)); }
        JSONArray d = o.optJSONArray("done");
        if (d != null) for (int i = 0; i < d.length(); i++) if (rom.blocks.containsKey(d.getString(i))) done.add(d.getString(i));
        summary.clear();
    }

    private static JSONArray cleanTerms(JSONArray a) throws JSONException {
        JSONArray r = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.getJSONObject(i);
            String s = x.optString("src").trim(), d = x.optString("dst").trim();
            if (s.isEmpty() && d.isEmpty()) continue;
            r.put(new JSONObject().put("src", s).put("dst", d).put("cat", x.optString("cat").trim()).put("note", x.optString("note").trim()).put("id", x.optString("id")));
        }
        return r;
    }

    private static void addNew(JSONArray to, JSONArray from) throws JSONException {
        if (from == null) return;
        Set<String> have = new HashSet<>();
        for (int i = 0; i < to.length(); i++) have.add(to.getJSONObject(i).getString("src") + "\n" + to.getJSONObject(i).getString("dst"));
        from = cleanTerms(from);
        for (int i = 0; i < from.length(); i++) {
            JSONObject x = from.getJSONObject(i);
            if (have.add(x.getString("src") + "\n" + x.getString("dst"))) to.put(x);
        }
    }

    private static JSONObject cleanChar(JSONObject x) throws JSONException {
        JSONObject r = new JSONObject(), m = new JSONObject(), from = x.optJSONObject("matrix");
        for (String k : new String[]{"name", "gender", "role", "voice"}) if (!x.optString(k).trim().isEmpty()) r.put(k, x.optString(k).trim());
        if (from != null) for (Iterator<String> i = from.keys(); i.hasNext(); ) {
            String k = i.next(), v = from.optString(k).trim();
            if (k.matches("\\d{1,5}") && !v.isEmpty()) m.put(k, v);
        }
        if (m.length() > 0) r.put("matrix", m);
        return r;
    }

    String speakerName(int plate) {
        JSONObject c = chars.optJSONObject(String.valueOf(plate));
        if (c != null && c.has("name")) return c.optString("name");
        String n = isBxoj() ? Bxoj.plate(plate) : null;
        return n == null ? "" : n;
    }

    private boolean isBxoj() { return rom.gameCode.equals("BXOJ"); }

    private int[] merge(JSONObject o) throws JSONException {
        if (!FORMAT.equals(o.optString("format"))) throw new IllegalArgumentException("Это не файл правок редактора");
        JSONObject e = o.getJSONObject("edits");
        int ok = 0, skipped = 0;
        for (Iterator<String> it = e.keys(); it.hasNext(); ) {
            String id = it.next();
            JSONObject x = e.getJSONObject(id);
            if (accept(id, x.getString("base"), x.getString("text"))) ok++; else skipped++;
        }
        mergeDossier(o);
        JSONObject v = o.optJSONObject("view");
        if (v != null && !changedView()) view(v); // свои настройки чужой проект не меняет
        return new int[]{ok, skipped};
    }

    // ---- время и вид текста ----

    private boolean changedView() { return small != rom.smallFont || pace != 100 || extra != 0; }

    /** Проект открытой игры чем-то отличается от неё самой. */
    private boolean changedGame() { return !edits.isEmpty() || changedView() || !studio.art.changed.isEmpty(); }

    private void view(JSONObject v) {
        small = rom.smallOk && v.optBoolean("small", small);
        pace = Math.max(25, Math.min(400, v.optInt("pace", pace)));
        extra = Math.max(0, Math.min(300, v.optInt("extra", extra)));
        summary.clear();
        for (Script.Block b : rom.blocks.values()) b.clean = 0;
    }

    private int[] cutscene(Script.Block b) { return isBxoj() ? Bxoj.cutscene(sceneOf(b)) : null; }

    private static int sceneOf(Script.Block b) { return Integer.parseInt(b.id.substring(0, b.id.indexOf('.'))); }

    /** Реплика с общими настройками темпа — такой она попадёт в игру. Ролики идут по своим часам, их не трогаем. */
    private String paced(final Script.Block b, String t) {
        if (!b.dialogue || cutscene(b) != null) return t;
        if (pace != 100) t = Timing.map(t, "107", new Timing.Change() {
            public int to(int v, boolean lead) { return v == 0 ? 0 : Math.max(1, Math.min(60, Math.round(v * pace / 100f))); }
        });
        if (extra > 0 && b.auto) { // короткие паузы — это нарочно оборванные фразы
            int h = Timing.of(t, b.speed).hold;
            if (h >= 20) t = Timing.hold(t, h + extra);
        }
        return t;
    }

    /** Правки вместе с общими настройками. */
    private Map<String, String> output() {
        if (pace == 100 && extra == 0) return edits;
        Map<String, String> r = new HashMap<>(edits);
        for (Script.Block b : rom.blocks.values()) {
            String t = current(b), p = paced(b, t);
            if (!p.equals(t)) r.put(b.id, p);
        }
        return r;
    }

    /** Реплики той же части ролика. */
    private List<Script.Block> part(Script.Block b) {
        List<Script.Block> r = new ArrayList<>();
        for (Script.Block x : rom.scripts.get(sceneOf(b)).blocks) if (x.section == b.section) r.add(x);
        return r;
    }

    /** Время реплики в кадрах; для роликов — сколько отведено и когда текст пропадёт. */
    private JSONObject time(Script.Block b, String text) throws JSONException {
        if (!b.dialogue) return new JSONObject();
        Timing own = Timing.of(text, b.speed), t = Timing.of(paced(b, text), b.speed);
        JSONObject r = new JSONObject().put("speed", own.speed).put("ownHold", own.hold).put("real", t.speed)
                .put("typing", t.typing).put("hold", t.hold).put("letters", t.letters).put("auto", b.auto).put("from", b.speed);
        int[] w = cutscene(b);
        if (w == null || b.section >= w.length) return r;
        int before = 0, all = 0;
        boolean seen = false;
        for (Script.Block x : part(b)) {
            Timing y = x == b ? t : Timing.of(current(x), x.speed);
            seen |= x == b;
            if (!seen) before += y.typing + y.hold;
            all += y.typing + y.hold;
        }
        return r.put("window", w[b.section]).put("need", all).put("stays", w[b.section] - before - t.typing);
    }

    private static String sec(int frames) { return String.format(Locale.ROOT, "%.1f", frames / 60f).replace('.', ','); }

    /** Замечание о времени или null. */
    private String late(Script.Block b, String text) {
        if (!b.auto) return null;
        try {
            JSONObject t = time(b, text);
            if (t.has("window")) {
                int stays = t.getInt("stays"), typing = t.getInt("typing");
                if (stays + typing <= 0) return "Не появится в игре: ролик сменится раньше";
                if (stays < 0) return "Обрывается на полуслове: ролику не хватает " + sec(-stays) + " с";
                if (stays < Timing.CLOSED && stays < t.getInt("hold")) return "Исчезает через " + sec(stays) + " с после последней буквы";
                return null;
            }
            if (t.getInt("hold") >= 20) return null;
        } catch (JSONException e) { return null; }
        // фразы на «…» и «—» и крики игра обрывает нарочно
        String p = TextCodec.plain(text).trim();
        while (p.endsWith("»") || p.endsWith(")")) p = p.substring(0, p.length() - 1);
        Set<Character> kinds = new HashSet<>();
        for (int i = 0; i < p.length(); i++) if (Character.isLetter(p.charAt(i))) kinds.add(Character.toLowerCase(p.charAt(i)));
        boolean whole = kinds.size() > 9 && !p.contains("-А-") && !p.endsWith("…") && !p.endsWith("...") && (p.endsWith(".") || p.endsWith("!") || p.endsWith("?"));
        return whole ? "Исчезает сразу после последней буквы" : null;
    }

    /** Исправляет время одной реплики или, для ролика, всей его части. Возвращает id изменённых. */
    private List<String> fitTime(Script.Block b) throws Exception {
        List<Script.Block> l = new ArrayList<>();
        List<String> texts = new ArrayList<>(), ids = new ArrayList<>();
        int[] w = cutscene(b);
        if (w != null && b.section < w.length) {
            l = part(b);
            int[] from = new int[l.size()];
            for (int i = 0; i < from.length; i++) { from[i] = l.get(i).speed; texts.add(current(l.get(i))); }
            texts = Timing.fit(texts, from, w[b.section] - 24);
        } else { l.add(b); texts.add(Timing.hold(current(b), 60)); }
        for (int i = 0; i < texts.size(); i++) {
            String id = l.get(i).id;
            if (texts.get(i).equals(current(l.get(i)))) continue;
            save(id, texts.get(i), false);
            ids.add(id);
        }
        return ids;
    }

    /** Исправляет время во всей игре. */
    private JSONObject fitAll() throws Exception {
        Set<String> ids = new TreeSet<>();
        int left = 0;
        for (Script s : rom.scripts.values()) for (Script.Block b : s.blocks) {
            if (late(b, current(b)) == null) continue;
            ids.addAll(fitTime(b));
            if (late(b, current(b)) != null) left++;
        }
        return new JSONObject().put("ids", new JSONArray(ids)).put("left", left);
    }

    /** Меняет темп и время показа в тексте, ничего не сохраняя. */
    private JSONObject retime(Script.Block b, JSONObject a) throws JSONException {
        String t = a.getString("text");
        TextCodec.encode(t);
        if (a.has("speed")) t = Timing.speed(t, b.speed, Math.max(1, Math.min(60, a.getInt("speed"))));
        if (a.has("hold")) t = Timing.hold(t, Math.max(0, Math.min(1200, a.getInt("hold"))));
        return new JSONObject().put("text", t).put("time", time(b, t));
    }

    // ---- команды интерфейса ----

    public Object call(String m, JSONObject a) throws Exception {
        if (m.equals("state")) return state();
        need();
        switch (m) {
            case "font": return fontJson();
            case "overview": return overview();
            case "scene": return scene(a.getInt("i"));
            case "search": return search(a.getString("q"));
            case "edits": return editList();
            case "issues": return issueList(a.optBoolean("all"), a.optInt("case", -1));
            case "check": {
                Script.Block b = block(a.getString("id"));
                List<String[]> x = check(b, a.getString("text"));
                return new JSONObject().put("issues", issuesJson(x)).put("time", time(b, a.getString("text")));
            }
            case "retime": return retime(block(a.getString("id")), a);
            case "fitTime": return new JSONObject().put("ids", new JSONArray(fitTime(block(a.getString("id")))));
            case "fitAll": return fitAll();
            case "view": view(a); saveEdits(); return state();
            case "fix": return fix(block(a.getString("id")), a.getString("text"), a.optBoolean("tagsOnly"));
            case "save": return save(a.getString("id"), a.getString("text"), a.optBoolean("done"));
            case "mark": return mark(a);
            case "note": {
                String id = block(a.getString("id")).id, v = a.getString("v").trim();
                if (v.isEmpty()) notes.remove(id); else notes.put(id, v);
                saveEdits();
                return new JSONObject();
            }
            case "last": last = block(a.getString("id")).id; saveEdits(); return new JSONObject();
            case "twins": return twins(a.getString("id"));
            case "dossier": return dossier();
            case "char": chars.put(String.valueOf(a.getInt("n")), cleanChar(a.getJSONObject("v"))); saveEdits(); return dossier();
            case "terms": terms = cleanTerms(a.getJSONArray("v")); saveEdits(); return dossier();
            case "puns": puns = cleanTerms(a.getJSONArray("v")); saveEdits(); return dossier();
            case "itemName": {
                String v = a.getString("v").trim();
                if (v.isEmpty()) itemNames.remove(a.getString("i")); else itemNames.put(a.getString("i"), v);
                saveEdits();
                return dossier();
            }
            case "items": return items();
            case "thoughts": return thoughts();
            case "forks": return forks();
            case "art": return art(a);
            default: {
                Object r = studio.call(m, a);
                if (r == null) throw new IllegalArgumentException("Неизвестная команда " + m);
                return r;
            }
        }
    }

    private void need() { if (rom == null) throw new IllegalStateException("Сначала откройте файл .nds"); }

    private Script.Block block(String id) {
        Script.Block b = rom.blocks.get(id);
        if (b == null) throw new IllegalArgumentException("Нет такой реплики");
        return b;
    }

    private JSONObject state() throws JSONException {
        JSONObject s = new JSONObject().put("loaded", rom != null);
        if (rom != null) {
            s.put("name", name).put("title", rom.title).put("code", rom.gameCode).put("size", rom.size)
                .put("sha", sha).put("blocks", rom.blocks.size()).put("edits", edits.size()).put("maxPx", MAX_PX).put("vwf", font != null)
                .put("smallOk", rom.smallOk).put("small", small).put("pace", pace).put("extra", extra).put("changed", changedGame()).put("pics", studio.art.changed.size());
            for (String l : new String[]{"en", "jp"}) s.put(l, sources.containsKey(l) ? sources.get(l).name : JSONObject.NULL);
        }
        return s;
    }

    /** Обычный шрифт и мелкий, если он есть. */
    private JSONObject fontJson() throws JSONException {
        return new JSONObject().put("big", fontJson(font)).put("small", fontJson(smallFont));
    }

    private static JSONObject fontJson(Rom.Font font) throws JSONException {
        JSONObject o = new JSONObject();
        if (font != null) for (Map.Entry<Integer, Integer> e : font.width.entrySet()) {
            StringBuilder sb = new StringBuilder();
            for (byte b : font.glyph.get(e.getKey())) sb.append(String.format("%02x", b));
            o.put(String.valueOf(e.getKey()), new JSONArray().put((int) e.getValue()).put(sb.toString()));
        }
        return o;
    }

    String current(Script.Block b) { String t = edits.get(b.id); return t == null ? b.text : t; }

    String caseTitle(int c) {
        if (!isBxoj() || c == 0) return c == 0 && isBxoj() ? "Меню и описания" : rom.title;
        Script.Block b = rom.blocks.get(Bxoj.TITLES_SCRIPT + "." + Bxoj.TITLE[c] + ".0");
        if (b == null) return "Дело " + c;
        return TextCodec.plain(current(b)).split("•")[0].trim();
    }

    int caseOf(int scene) { return isBxoj() ? Bxoj.sceneCase(scene) : 0; }

    /** Счётчики сцены: реплик, проверено, изменено, превышен лимит, коды и прочее. */
    private int[] count(Script s) {
        int[] r = summary.get(s.index);
        if (r != null) return r;
        r = new int[6];
        for (Script.Block b : s.blocks) {
            r[0]++;
            if (done.contains(b.id)) r[1]++;
            boolean e = edits.containsKey(b.id);
            if (e) r[2]++;
            if (!e && b.clean == 1) continue;
            List<String[]> x = check(b, current(b));
            if (!e) b.clean = x.isEmpty() ? 1 : 2;
            boolean lim = false, other = false, time = false;
            for (String[] i : x) if (i[0].equals("limit")) lim = true; else if (i[0].equals("time")) time = true; else other = true;
            if (lim) r[3]++;
            if (other) r[4]++;
            if (time) r[5]++;
        }
        summary.put(s.index, r);
        return r;
    }

    /** Подпись сцены: место и время из игры, название показаний или первая фраза. */
    private String sceneTitle(Script s) {
        if (!descriptions.isEmpty() && s.index == Bxoj.DESC_SCRIPT) return "Описания улик и профилей";
        if (!descriptions.isEmpty() && s.index == Bxoj.THOUGHT_SCRIPT) return "Описания мыслей «Логики»";
        String first = "";
        for (Script.Block b : s.blocks) {
            if (b.ordinal > 0 && b.section > 0 && !first.isEmpty()) continue;
            String p = TextCodec.plain(current(b)).replace('\n', ' ').trim();
            if (p.startsWith("—") && p.endsWith("—") && p.length() > 6) return p.substring(1, p.length() - 1).trim();
            if (p.length() < 70 && hasTime(p)) return p;
            if (first.isEmpty() && p.length() > 3) first = p;
        }
        return first;
    }

    private static boolean hasTime(String p) {
        int i = p.indexOf(':');
        return i > 0 && i + 2 < p.length() && Character.isDigit(p.charAt(i - 1)) && Character.isDigit(p.charAt(i + 1)) && Character.isDigit(p.charAt(i + 2));
    }

    private JSONObject counts(JSONObject o, int[] c) throws JSONException {
        return o.put("n", c[0]).put("done", c[1]).put("edited", c[2]).put("limit", c[3]).put("tags", c[4]).put("time", c[5]);
    }

    private JSONObject overview() throws JSONException {
        JSONObject r = new JSONObject();
        JSONArray cases = new JSONArray();
        int[] order = isBxoj() ? new int[]{1, 2, 3, 4, 5, 0} : new int[]{0};
        for (int c : order) {
            int[] sum = new int[6];
            JSONArray sc = new JSONArray();
            for (Script s : rom.scripts.values()) {
                if (caseOf(s.index) != c) continue;
                int[] k = count(s);
                for (int i = 0; i < 6; i++) sum[i] += k[i];
                boolean dlg = false;
                for (Script.Block b : s.blocks) dlg |= b.dialogue;
                sc.put(counts(new JSONObject().put("i", s.index).put("title", sceneTitle(s)).put("dlg", dlg), k));
            }
            cases.put(counts(new JSONObject().put("c", c).put("title", caseTitle(c)).put("scenes", sc), sum));
        }
        r.put("cases", cases);
        if (rom.blocks.containsKey(last)) {
            int scene = Integer.parseInt(last.substring(0, last.indexOf('.')));
            int n = 0;
            for (Script.Block b : rom.scripts.get(scene).blocks) { n++; if (b.id.equals(last)) break; }
            r.put("last", new JSONObject().put("id", last).put("scene", scene).put("c", caseOf(scene)).put("n", n)
                    .put("title", sceneTitle(rom.scripts.get(scene))).put("text", current(rom.blocks.get(last))));
        }
        return r;
    }

    private JSONObject brief(Script.Block b) throws JSONException {
        return new JSONObject().put("id", b.id).put("text", current(b)).put("lines", maxLines(b)).put("edited", edits.containsKey(b.id))
                .put("done", done.contains(b.id)).put("speaker", b.speaker).put("plate", b.plate).put("dlg", b.dialogue).put("mini", isDesc(b)).put("px", maxPx(b));
    }

    /** Окно диалога рисует две строки, мелким шрифтом — три; лишние строки в игре не видны. */
    private int maxLines(Script.Block b) { return b.dialogue ? small ? 3 : 2 : Math.max(3, b.text.split("\n", -1).length); }

    private Rom.Font fontOf(Script.Block b) { return b.dialogue && small || isDesc(b) ? smallFont : font; }

    private boolean isDesc(Script.Block b) { return smallFont != null && descriptions.contains(b.id); }

    private int maxPx(Script.Block b) { return !isDesc(b) ? MAX_PX : b.id.startsWith(Bxoj.THOUGHT_SCRIPT + ".") ? THOUGHT_PX : DESC_PX; }

    private void findDescriptions() {
        descriptions.clear();
        if (!isBxoj()) return;
        byte[] a = rom.arm9();
        if (!hasItems(a)) return;
        for (int i = 1; i < Bxoj.ITEM_COUNT; i++) descriptions.add(Bxoj.DESC_SCRIPT + "." + Rom.u16(a, Bxoj.ITEMS + i * 28 + 20) + ".0");
        for (int n = 1; n <= Bxoj.THOUGHTS; n++) if (!Bxoj.noThought(n)) descriptions.add(thoughtId(n));
    }

    private static String thoughtId(int n) { return Bxoj.THOUGHT_SCRIPT + "." + (n - 1) + ".0"; }

    /** Мысли «Логики»: описание из скрипта; название — картинка. */
    private JSONArray thoughts() throws JSONException {
        JSONArray r = new JSONArray();
        for (int n = 1; n <= Bxoj.THOUGHTS; n++) {
            Script.Block b = descriptions.contains(thoughtId(n)) ? rom.blocks.get(thoughtId(n)) : null;
            if (b != null) r.put(new JSONObject().put("n", n).put("id", b.id).put("desc", TextCodec.plain(current(b))).put("c", Bxoj.thoughtCase(n)).put("edited", edits.containsKey(b.id)));
        }
        return r;
    }

    /** Развилки диалогов с текущим текстом вопросов и вариантов. */
    private JSONArray forks() throws JSONException {
        JSONArray r = new JSONArray();
        if (!isBxoj()) return r;
        if (forks == null) forks = Forks.all(rom);
        byte[] a = rom.arm9();
        for (Forks.Fork f : forks.values()) {
            JSONArray l = new JSONArray();
            for (Forks.Option o : f.options) {
                JSONObject x = new JSONObject().put("k", o.kind).put("sec", o.section).put("say", new JSONArray(o.say)).put("v", o.verdict).put("fine", o.penalty)
                        .put("end", o.end).put("hint", o.hint).put("rnd", o.random).put("items", new JSONArray(o.items));
                if (o.next != null) x.put("next", o.next);
                java.util.Set<String> names = new java.util.LinkedHashSet<>();
                for (int i : o.items) {
                    String own = itemNames.optString(String.valueOf(i));
                    int k = hasItems(a) && i < Bxoj.ITEM_COUNT ? Rom.u16(a, Bxoj.ITEMS + i * 28) - Bxoj.NAME_BASE : -1;
                    names.add(!own.isEmpty() ? own : k >= 0 && k < Bxoj.NAMES.length && !Bxoj.NAMES[k].isEmpty() ? Bxoj.NAMES[k] : "Улика " + i);
                }
                x.put("names", new JSONArray(names));
                if (o.kind.equals("pic") && o.label != null) x.put("pic", o.label);
                Script.Block b = o.label == null ? null : rom.blocks.get(o.label);
                if (b != null) x.put("id", b.id).put("text", TextCodec.plain(current(b)));
                l.put(x);
            }
            JSONObject x = new JSONObject().put("id", f.id).put("kind", f.kind).put("scene", f.scene).put("c", caseOf(f.scene)).put("opts", l);
            if (f.question != null) x.put("q", f.question).put("text", TextCodec.plain(current(rom.blocks.get(f.question))));
            r.put(x);
        }
        return r;
    }

    private static boolean hasItems(byte[] a) { return Bxoj.ITEMS + Bxoj.ITEM_COUNT * 28 <= a.length && Rom.u16(a, Bxoj.ITEMS) == Bxoj.NAME_BASE; }

    private JSONObject scene(int i) throws JSONException {
        Script s = rom.scripts.get(i);
        if (s == null) throw new IllegalArgumentException("Нет такой сцены");
        JSONArray r = new JSONArray();
        Map<Integer, Integer> size = new HashMap<>();
        for (Script.Block b : s.blocks) size.put(b.section, (size.containsKey(b.section) ? size.get(b.section) : 0) + 1);
        for (int k = 0; k < s.blocks.size(); k++) {
            Script.Block b = s.blocks.get(k);
            JSONObject o = brief(b).put("base", b.text).put("sec", b.section).put("to", listener(s, k));
            if (notes.containsKey(b.id)) o.put("note", notes.get(b.id));
            for (Map.Entry<String, Source> x : sources.entrySet()) {
                String t = x.getValue().text.get(b.id);
                if (t == null) continue;
                Integer n = x.getValue().size.get(i + "." + b.section);
                o.put(x.getKey(), t).put(x.getKey() + "Exact", n == null || n.equals(size.get(b.section)));
            }
            r.put(o);
        }
        JSONArray br = new JSONArray();
        for (Script.Statement x : s.statements())
            br.put(new JSONObject().put("s", x.statement).put("press", x.press).put("present", x.present).put("ev", new JSONArray(x.evidence)));
        return new JSONObject().put("blocks", r).put("branch", br);
    }

    /** Собеседник: ближайший другой персонаж в том же отрезке сцены; -1 — неизвестен. */
    private static int listener(Script s, int k) {
        Script.Block b = s.blocks.get(k);
        if (!isPerson(b.plate)) return -1;
        for (int d = 1; d <= 6; d++) for (int i : new int[]{k - d, k + d}) {
            if (i < 0 || i >= s.blocks.size()) continue;
            Script.Block x = s.blocks.get(i);
            if (x.section == b.section && x.plate != b.plate && isPerson(x.plate)) return x.plate;
        }
        return -1;
    }

    private static boolean isPerson(int plate) { return plate >= 0 && plate < 59; }

    // ---- справочник ----

    private static final Set<String> YOU = new HashSet<>(Arrays.asList("ты", "тебя", "тебе", "тобой", "тобою", "твой", "твоя", "твоё", "твое", "твои", "твоего", "твоей", "твоих", "твоим", "твоему", "твою"));
    private static final Set<String> YOU_POLITE = new HashSet<>(Arrays.asList("вы", "вас", "вам", "вами", "ваш", "ваша", "ваше", "ваши", "вашего", "вашей", "ваших", "вашим", "вашему", "вашу"));

    /** Сколько реплик «на ты» и «на вы» говорит каждый персонаж каждому: «кто-кому» → [ты, вы]. */
    private JSONObject forms() throws JSONException {
        if (forms != null) return forms;
        Map<String, int[]> m = new TreeMap<>();
        for (Script s : rom.scripts.values()) for (int k = 0; k < s.blocks.size(); k++) {
            Script.Block b = s.blocks.get(k);
            if (!b.dialogue || !isPerson(b.plate)) continue;
            String t = TextCodec.plain(b.text).toLowerCase(Locale.ROOT);
            if (t.startsWith("(")) continue; // мысли
            boolean ty = false, vy = false;
            for (int i = 0; i < t.length(); ) {
                int j = i;
                while (j < t.length() && Character.isLetter(t.charAt(j))) j++;
                if (j > i) { String w = t.substring(i, j); ty |= YOU.contains(w); vy |= YOU_POLITE.contains(w); }
                i = j + 1;
            }
            if (ty == vy) continue;
            int to = listener(s, k);
            if (to < 0) continue;
            String key = b.plate + "-" + to;
            if (!m.containsKey(key)) m.put(key, new int[2]);
            m.get(key)[ty ? 0 : 1]++;
        }
        forms = new JSONObject();
        for (Map.Entry<String, int[]> e : m.entrySet()) forms.put(e.getKey(), new JSONArray().put(e.getValue()[0]).put(e.getValue()[1]));
        return forms;
    }

    private JSONObject dossier() throws JSONException {
        Map<Integer, Integer> lines = new TreeMap<>(), face = new HashMap<>();
        for (Script s : rom.scripts.values()) for (Script.Block b : s.blocks) if (b.dialogue && b.plate >= 0 && b.plate < 65535) {
            lines.put(b.plate, (lines.containsKey(b.plate) ? lines.get(b.plate) : 0) + 1);
            if (b.speaker >= 0 && b.speaker < 65535 && !face.containsKey(b.plate)) face.put(b.plate, b.speaker);
        }
        JSONArray c = new JSONArray();
        for (Map.Entry<Integer, Integer> e : lines.entrySet()) {
            int p = e.getKey();
            JSONObject u = chars.optJSONObject(String.valueOf(p));
            JSONObject o = u == null ? new JSONObject() : new JSONObject(u.toString());
            if (!o.has("name")) o.put("name", speakerName(p));
            if (!o.has("gender") && isBxoj() && p < Bxoj.GENDER.length() && Bxoj.GENDER.charAt(p) != '-') o.put("gender", String.valueOf(Bxoj.GENDER.charAt(p)));
            if (isBxoj()) o.put("face", p < Bxoj.SPEAKER.length ? Bxoj.SPEAKER[p] : -1);
            else o.put("face", -1);
            c.put(o.put("n", p).put("lines", e.getValue()).put("person", isPerson(p)));
        }
        return new JSONObject().put("chars", c).put("terms", terms).put("puns", puns).put("forms", forms());
    }

    /** Улики и профили: название (в игре это картинка), описание из скрипта, иконка. */
    JSONArray items() throws JSONException {
        JSONArray r = new JSONArray();
        if (!isBxoj()) return r;
        byte[] a = rom.arm9();
        if (!hasItems(a)) return r;
        for (int i = 1; i < Bxoj.ITEM_COUNT; i++) {
            int p = Bxoj.ITEMS + i * 28, n = Rom.u16(a, p) - Bxoj.NAME_BASE;
            Script.Block b = rom.blocks.get(Bxoj.DESC_SCRIPT + "." + Rom.u16(a, p + 20) + ".0");
            if (b == null || n < 0 || n >= Bxoj.NAMES.length) continue;
            String d = TextCodec.plain(current(b)), own = itemNames.optString(String.valueOf(i));
            if (Bxoj.NAMES[n].isEmpty() || d.contains("миниатюра") || d.contains("削除")) continue; // заготовки, которых нет в игре
            r.put(new JSONObject().put("i", i).put("name", own.isEmpty() ? Bxoj.NAMES[n] : own).put("desc", d).put("id", b.id)
                    .put("pic", "idlocal.bin/" + Rom.u16(a, p) + "/0").put("c", Bxoj.itemCase(i)).put("profile", Rom.u16(a, p + 24) == 1));
        }
        return r;
    }

    /** Картинки: items — номера улик, faces — номера говорящих. */
    private JSONObject art(JSONObject q) throws JSONException {
        JSONObject r = new JSONObject();
        if (!isBxoj()) return r;
        JSONArray it = q.optJSONArray("items"), fc = q.optJSONArray("faces");
        byte[] a = rom.arm9();
        Gfx.Pack icons = new Gfx.Pack(rom, "idcom.bin");
        if (it != null) for (int k = 0; k < it.length(); k++) {
            int i = it.getInt(k);
            try { r.put("i" + i, icons.sprite(Rom.u16(a, Bxoj.ITEMS + i * 28 + 4)).dataUri()); } catch (RuntimeException e) { r.put("i" + i, ""); }
        }
        if (fc != null) for (int k = 0; k < fc.length(); k++) {
            int s = fc.getInt(k);
            try {
                int[] h = Bxoj.HEAD[s == 0 ? 0 : s == 5 ? 1 : 2];
                Gfx.Image im = Bxoj.FACE[s] > 0 ? icons.sprite(Bxoj.FACE[s]) : new Gfx.Pack(rom, "bustup.bin").sprite(Bxoj.BUST[s]).crop(h[0], h[1], h[2], h[2]);
                r.put("f" + s, im.dataUri());
            } catch (RuntimeException e) { r.put("f" + s, ""); }
        }
        return r;
    }

    private JSONObject mark(JSONObject a) throws Exception {
        boolean on = a.getBoolean("on");
        List<String> ids = new ArrayList<>();
        if (a.has("id")) ids.add(block(a.getString("id")).id);
        else for (Script.Block b : rom.scripts.get(a.getInt("scene")).blocks) ids.add(b.id);
        for (String id : ids) { if (on) done.add(id); else done.remove(id); changed(id); }
        saveEdits();
        return new JSONObject().put("n", ids.size());
    }

    private void changed(String id) {
        int i = Integer.parseInt(id.substring(0, id.indexOf('.')));
        summary.remove(i);
        if (isBxoj() && Bxoj.cutscene(i) != null) for (Script.Block b : rom.scripts.get(i).blocks) b.clean = 0; // время делят соседи
    }

    private static String norm(String s) {
        String p = TextCodec.plain(s).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(p.length() + 4);
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '…') sb.append("...");
            else if (c == '\n' || c == ' ' || c == '\t') { if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' '); }
            else sb.append(c == 'ё' ? 'е' : c);
        }
        return sb.toString().trim();
    }

    private static String baseNorm(Script.Block b) {
        if (b.norm == null) b.norm = norm(b.text);
        return b.norm;
    }

    private String currentNorm(Script.Block b) {
        String t = edits.get(b.id);
        return t == null ? baseNorm(b) : norm(t);
    }

    private JSONObject search(String q) throws JSONException {
        String n = norm(q);
        JSONArray r = new JSONArray();
        int total = 0;
        if (n.length() > 0) for (Script s : rom.scripts.values()) for (Script.Block b : s.blocks)
            if (currentNorm(b).contains(n) && total++ < 200) r.put(brief(b));
        return new JSONObject().put("total", total).put("items", r);
    }

    /** Та же фраза в других местах: игра хранит копии реплик, и править нужно каждую. */
    private JSONArray twins(String id) throws JSONException {
        String n = norm(rom.blocks.get(id).text);
        JSONArray r = new JSONArray();
        if (n.length() < 12) return r;
        for (Script s : rom.scripts.values()) for (Script.Block b : s.blocks)
            if (!b.id.equals(id) && baseNorm(b).equals(n) && r.length() < 20) r.put(brief(b));
        return r;
    }

    private JSONArray editList() throws JSONException {
        JSONArray r = new JSONArray();
        for (Script s : rom.scripts.values()) for (Script.Block b : s.blocks)
            if (edits.containsKey(b.id)) r.put(brief(b).put("base", b.text));
        return r;
    }

    private static JSONArray issuesJson(List<String[]> l) throws JSONException {
        JSONArray r = new JSONArray();
        for (String[] x : l) r.put(new JSONObject().put("k", x[0]).put("m", x[1]));
        return r;
    }

    private JSONObject issueList(boolean all, int only) throws JSONException {
        JSONArray r = new JSONArray();
        int total = 0;
        JSONObject kinds = new JSONObject().put("limit", 0).put("tag", 0).put("fact", 0).put("time", 0);
        for (Script s : rom.scripts.values()) {
            if (only >= 0 && caseOf(s.index) != only) continue;
            int[] c = count(s);
            if (c[3] + c[4] + c[5] == 0) continue;
            int n = 0;
            for (Script.Block b : s.blocks) {
                n++;
                boolean own = edits.containsKey(b.id);
                if (!all && !own || !own && b.clean == 1) continue;
                List<String[]> x = check(b, current(b));
                if (x.isEmpty()) continue;
                Set<String> k = new HashSet<>();
                for (String[] i : x) k.add(i[0]);
                for (String i : k) kinds.put(i, kinds.getInt(i) + 1);
                if (total++ < 300) r.put(brief(b).put("num", n).put("issues", issuesJson(x)));
            }
        }
        return new JSONObject().put("total", total).put("items", r).put("kinds", kinds);
    }

    private JSONObject save(String id, String text, boolean checked) throws Exception {
        Script.Block b = block(id);
        text = text.replace("\r", "");
        TextCodec.encode(text);
        String old = edits.get(id);
        boolean was = done.contains(id);
        if (text.equals(b.text)) edits.remove(id); else edits.put(id, text);
        if (checked) done.add(id);
        try {
            rom.scripts.get(Integer.parseInt(id.substring(0, id.indexOf('.')))).rebuild(edits);
            saveEdits();
        } catch (Exception e) {
            if (old == null) edits.remove(id); else edits.put(id, old);
            if (!was) done.remove(id);
            throw e;
        }
        changed(id);
        return new JSONObject().put("edited", edits.containsKey(id)).put("done", done.contains(id)).put("count", edits.size()).put("issues", issuesJson(check(b, text)));
    }

    /** Предлагает исправление: возвращает пропавшие коды и цвет, раскладывает текст по строкам. Ничего не сохраняет. */
    private JSONObject fix(Script.Block b, String text, boolean tagsOnly) throws JSONException {
        List<String> lost = lost(b.text, text);
        StringBuilder sb = new StringBuilder(text);
        for (String t : lost) {
            int at = b.text.indexOf(t), plainAt = TextCodec.plain(b.text.substring(0, at)).length(), len = Math.max(1, TextCodec.plain(b.text).length());
            int want = Math.round(TextCodec.plain(sb.toString()).length() * (float) plainAt / len), pos = 0;
            for (int seen = 0; pos < sb.length() && seen < want; ) {
                if (sb.charAt(pos) == '{') pos = sb.indexOf("}", pos) + 1; else { pos++; seen++; }
            }
            while (pos > 0 && pos < sb.length() && want > 0 && Character.isLetterOrDigit(sb.charAt(pos))) pos++; // не режем слово
            sb.insert(pos, t);
        }
        String r = openColor(sb.toString()) ? sb + "{040}" : sb.toString();
        boolean wide = false;
        for (String[] x : check(b, r)) wide |= x[0].equals("limit");
        if (wide && font != null && !tagsOnly) {
            String w = wrap(r, fontOf(b), maxPx(b));
            if (w.split("\n", -1).length <= maxLines(b)) r = w;
        }
        return new JSONObject().put("text", r).put("left", issuesJson(check(b, r)));
    }

    /** Раскладывает слова по строкам, коды остаются на своих местах. */
    private static String wrap(String t, Rom.Font font, int max) {
        StringBuilder out = new StringBuilder();
        int line = 0;
        for (String word : t.replace('\n', ' ').split(" +")) {
            int w = width(TextCodec.plain(word), font);
            if (line > 0 && w > 0) {
                if (line + width(" ", font) + w > max) { out.append('\n'); line = 0; }
                else { out.append(' '); line += width(" ", font); }
            }
            out.append(word);
            line += w;
        }
        return out.toString();
    }

    private static boolean openColor(String t) {
        boolean open = false;
        for (String c : TextCodec.tags(t)) if (c.equals("{040}")) open = false; else if (c.equals("{041}") || c.equals("{042}") || c.equals("{043}")) open = true;
        return open;
    }

    // ---- проверки ----

    /** Коды, которых не хватает. Темп и длина паузы — дело вкуса, важно только, что код на месте. */
    private static List<String> lost(String base, String text) {
        List<String> have = new ArrayList<>(), r = new ArrayList<>();
        for (String t : TextCodec.tags(text)) have.add(kind(t));
        for (String t : TextCodec.tags(base)) if (!have.remove(kind(t))) r.add(t);
        return r;
    }

    private static String kind(String t) { return t.startsWith("{107:") || t.startsWith("{108:") ? t.substring(0, 4) : t; }

    private static int width(String line, Rom.Font font) {
        int w = 0;
        for (int i = 0; i < line.length(); i++) {
            Integer c = font.width.get((int) line.charAt(i));
            w += c == null ? 14 : c;
        }
        return w;
    }

    private static int widest(String t, Rom.Font font) {
        int m = 0;
        for (String l : TextCodec.plain(t).split("\n", -1)) m = Math.max(m, width(l, font));
        return m;
    }

    /** Замечания: {вид, текст}; виды: limit — не влезает, tag — коды, fact — пропали данные. */
    private List<String[]> check(Script.Block b, String text) {
        List<String[]> r = new ArrayList<>();
        try { TextCodec.encode(text); } catch (IllegalArgumentException e) { r.add(new String[]{"tag", e.getMessage()}); return r; }
        String plain = TextCodec.plain(text);
        String[] lines = plain.split("\n", -1);
        int maxLines = maxLines(b), last = lines.length;
        Rom.Font font = fontOf(b);
        while (last > 1 && lines[last - 1].trim().isEmpty()) last--;
        if (last > maxLines) r.add(new String[]{"limit", "Строк " + last + ", " + (b.dialogue ? "игра покажет " : "помещается ") + maxLines});
        boolean own = !text.equals(b.text);
        if (font != null) {
            int lim = own && !isDesc(b) ? Math.max(MAX_PX, widest(b.text, font)) : maxPx(b);
            for (int i = 0; i < lines.length; i++) {
                int w = width(lines[i], font);
                if (w > lim) r.add(new String[]{"limit", "Строка " + (i + 1) + ": " + w + " из " + lim + " px"});
            }
            StringBuilder miss = new StringBuilder();
            for (int i = 0; i < plain.length(); i++) {
                char c = plain.charAt(i);
                if (c != '\n' && !font.width.containsKey((int) c) && miss.indexOf(String.valueOf(c)) < 0) miss.append(c);
            }
            if (miss.length() > 0) r.add(new String[]{"tag", "Нет в шрифте игры: " + miss});
        }
        if (plain.trim().isEmpty()) r.add(new String[]{"tag", "Пустой текст"});
        String late = late(b, text);
        if (late != null) r.add(new String[]{"time", late});
        if (!own) return r;
        List<String> lost = lost(b.text, text);
        if (!lost.isEmpty()) r.add(new String[]{"tag", "Пропали коды: " + join(lost)});
        if (openColor(text) && !openColor(b.text)) r.add(new String[]{"tag", "Не закрыт цвет: после цветного текста нужен код {040}"});
        // время, даты и номера — это улики: их потеря ломает противоречие
        List<String> facts = numbers(TextCodec.plain(b.text)), have = numbers(plain);
        for (String t : have) facts.remove(t);
        if (!facts.isEmpty()) r.add(new String[]{"fact", "Пропали данные: " + join(facts)});
        return r;
    }

    private static List<String> numbers(String s) {
        List<String> r = new ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) continue;
            int j = i;
            while (j < s.length() && (Character.isDigit(s.charAt(j)) || (s.charAt(j) == ':' || s.charAt(j) == '.') && j + 1 < s.length() && Character.isDigit(s.charAt(j + 1)))) j++;
            r.add(s.substring(i, j));
            i = j;
        }
        return r;
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() > 0 ? " " : "").append(s);
        return sb.toString();
    }

    // ---- файлы ----

    public String romName() { return name; }

    /** Собирает ROM, затем открывает его заново и сверяет каждую реплику. */
    public JSONObject build(File out) throws Exception {
        need();
        Map<String, String> edits = output();
        rom.build(edits, small, studio.art.files(), out);
        Rom check = new Rom(out);
        if (check.blocks.size() < rom.blocks.size() - edits.size()) throw new IOException("Самопроверка сборки не прошла");
        for (Script s : rom.scripts.values()) {
            byte[] want = s.rebuild(edits);
            Script got = check.scripts.get(s.index);
            if (got == null ? hasText(s) : !java.util.Arrays.equals(want, got.raw)) throw new IOException("Самопроверка сборки не прошла: сцена " + s.index);
        }
        studio.verify(check);
        if (rom.smallOk && check.smallFont != small) throw new IOException("Самопроверка сборки не прошла: шрифт");
        JSONArray warn = new JSONArray();
        for (Script s : check.scripts.values()) if (s.raw.length > rom.largestScript)
            warn.put("Сцена " + s.index + " стала больше самой большой сцены игры. Проверьте её в эмуляторе.");
        return new JSONObject().put("size", out.length()).put("edits", this.edits.size()).put("pics", studio.art.changed.size()).put("warnings", warn);
    }

    private boolean hasText(Script s) {
        for (Script.Block b : s.blocks) if (!TextCodec.plain(current(b)).isEmpty()) return true;
        return false;
    }

    /** Патч «открытый ROM → ROM с правками». Проверяется обратным применением. */
    public JSONObject patch(File out) throws Exception {
        need();
        if (!changedGame()) throw new IllegalArgumentException("Правок пока нет — патч был бы пустым");
        File built = file("patch.nds"), back = file("verify.nds");
        try {
            build(built);
            Vcdiff.encode(file("base.nds"), built, out);
            Vcdiff.decode(file("base.nds"), out, back);
            if (!sha256(built).equals(sha256(back))) throw new IOException("Самопроверка патча не прошла");
            return new JSONObject().put("size", out.length()).put("edits", edits.size());
        } finally { built.delete(); back.delete(); }
    }

    /** Применяет чужой патч к открытому ROM (без учёта ваших правок). */
    public JSONObject apply(File patch, File out) throws Exception {
        need();
        Vcdiff.decode(file("base.nds"), patch, out);
        return new JSONObject().put("size", out.length());
    }

    public void exportEdits(File out) throws Exception { need(); write(out, project().put("graphics", studio.json()).toString(1)); }

    /** fmt: json — только правки, script — весь текст, po — для Poedit и Weblate, aapack — пакет для команды. */
    public void export(String fmt, File out) throws Exception {
        need();
        switch (fmt) {
            case "json": exportEdits(out); break;
            case "script": write(out, Exchange.manifest(this).toString(1)); break;
            case "po": write(out, Exchange.po(this)); break;
            case "aapack": Exchange.zip(Exchange.manifest(this).put("graphics", studio.json()).toString(), out); break;
            default:
                if (!fmt.startsWith("pic")) throw new IllegalArgumentException("Неизвестный формат");
                studio.export(fmt, out);
        }
    }

    public JSONObject importEdits(File in) throws Exception {
        need();
        String t = Exchange.text(in);
        int[] r, g = {0, 0};
        if (t.startsWith("{")) {
            JSONObject o;
            try { o = new JSONObject(t); } catch (JSONException e) { throw new IllegalArgumentException("Файл повреждён или это не проект редактора"); }
            try { r = o.has("cases") && o.has("formatVersion") ? Exchange.readManifest(this, o) : merge(o); }
            catch (JSONException e) { load(name, sha); throw new IllegalArgumentException("Файл повреждён: " + e.getMessage()); }
            g = studio.merge(o.optJSONObject("graphics"));
        } else if (t.contains("msgctxt")) r = Exchange.readPo(this, t);
        else throw new IllegalArgumentException("Это не файл правок, не .po и не .aapack");
        summary.clear();
        saveEdits();
        return new JSONObject().put("ok", r[0]).put("skipped", r[1]).put("pics", g[0]).put("picsSkipped", g[1]);
    }

    /** Архив картинок, выгруженный из раздела графики. */
    public JSONObject importPics(File in) throws Exception { need(); return studio.importZip(in, decoder); }

    /** Имя файла для выгрузки картинок. */
    public static String picName(String what) {
        String[] w = what.split(":");
        return w[0].equals("pic") ? Studio.fileName(w[1]) : "pictures_" + w[1] + ".zip";
    }

    /** Принимает чужую правку, если она сделана к такому же исходному тексту. */
    boolean accept(String id, String base, String text) {
        Script.Block b = rom.blocks.get(id);
        if (b == null || !b.text.equals(base)) return false;
        try { TextCodec.encode(text); } catch (IllegalArgumentException e) { return false; }
        if (text.equals(b.text)) edits.remove(id); else edits.put(id, text);
        return true;
    }

    static String read(File f) throws IOException {
        try (InputStream i = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 16];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void write(File f, String s) throws IOException {
        File t = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(s.getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
        move(t, f);
    }

    public static String sha256(File f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream i = new FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = i.read(b)) > 0; ) d.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte b : d.digest()) s.append(String.format("%02x", b));
        return s.toString();
    }
}
