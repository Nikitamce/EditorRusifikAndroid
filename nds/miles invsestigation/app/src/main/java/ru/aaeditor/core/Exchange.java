package ru.aaeditor.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Обмен с другими людьми и программами: .aapack (zip с manifest.json), полный скрипт .json, .po. */
final class Exchange {
    private static final int LIMIT = 64 << 20;
    private Exchange() {}

    static void zip(String json, File out) throws IOException {
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(out))) {
            z.putNextEntry(new ZipEntry("manifest.json"));
            z.write(json.getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
    }

    /** Текст файла; из архива достаёт manifest.json. */
    static String text(File f) throws IOException {
        byte[] b;
        try (InputStream i = new FileInputStream(f)) { b = all(i); }
        if (b.length > 2 && b[0] == 'P' && b[1] == 'K') {
            b = null;
            try (ZipInputStream z = new ZipInputStream(new FileInputStream(f))) {
                for (ZipEntry e; b == null && (e = z.getNextEntry()) != null; ) if (e.getName().endsWith("manifest.json")) b = all(z);
            }
            if (b == null) throw new IllegalArgumentException("В пакете нет manifest.json");
        }
        String s = new String(b, StandardCharsets.UTF_8);
        return s.startsWith("\uFEFF") ? s.substring(1).trim() : s.trim();
    }

    private static byte[] all(InputStream i) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 16];
        for (int n; (n = i.read(b)) > 0; ) {
            if (o.size() + n > LIMIT) throw new IllegalArgumentException("Файл слишком большой");
            o.write(b, 0, n);
        }
        return o.toByteArray();
    }

    // ---- manifest.json по схеме .aapack 1.0 ----

    static JSONObject manifest(Engine e) throws JSONException {
        JSONArray cs = new JSONArray(), ev = new JSONArray(), gl = new JSONArray(), cases = new JSONArray();
        for (Iterator<String> i = e.chars.keys(); i.hasNext(); ) {
            String k = i.next();
            JSONObject c = e.chars.getJSONObject(k), o = new JSONObject().put("id", k).put("nameRu", e.speakerName(Integer.parseInt(k)));
            String g = c.optString("gender");
            if (!g.isEmpty()) o.put("gender", g.equals("m") ? "male" : g.equals("f") ? "female" : "neutral");
            if (c.has("voice")) o.put("voiceNotes", c.getString("voice"));
            if (c.has("role")) o.put("role", c.getString("role"));
            if (c.has("matrix")) o.put("formalityMatrix", c.getJSONObject("matrix"));
            cs.put(o);
        }
        JSONArray it = e.items();
        for (int i = 0; i < it.length(); i++) {
            JSONObject x = it.getJSONObject(i);
            ev.put(new JSONObject().put("id", String.valueOf(x.getInt("i"))).put("titleRu", x.getString("name")).put("descriptionRu", x.getString("desc")));
        }
        for (int i = 0; i < e.terms.length(); i++) {
            JSONObject t = e.terms.getJSONObject(i);
            gl.put(new JSONObject().put("source", t.getString("src")).put("target", t.getString("dst")).put("category", t.optString("cat")).put("note", t.optString("note")));
        }
        Map<Integer, JSONArray> scenes = new java.util.TreeMap<>();
        for (Script s : e.rom.scripts.values()) {
            JSONArray bl = new JSONArray();
            for (Script.Block b : s.blocks) {
                JSONObject o = new JSONObject().put("id", b.id).put("baseTranslationRu", b.text);
                String t = e.edits.get(b.id);
                if (t != null) o.put("editedTranslationRu", t);
                o.put("status", e.done.contains(b.id) ? "approved" : "draft");
                if (b.plate >= 0 && b.plate < 65535) o.put("speakerId", String.valueOf(b.plate));
                if (e.notes.containsKey(b.id)) o.put("literalNote", e.notes.get(b.id));
                for (String l : new String[]{"en", "jp"}) {
                    Engine.Source x = e.sources.get(l);
                    if (x != null && x.text.containsKey(b.id)) o.put(l.equals("en") ? "sourceEn" : "sourceJp", x.text.get(b.id));
                }
                bl.put(o);
            }
            int c = e.caseOf(s.index);
            if (!scenes.containsKey(c)) scenes.put(c, new JSONArray());
            scenes.get(c).put(new JSONObject().put("id", String.valueOf(s.index)).put("titleRu", "Сцена " + s.index).put("blocks", bl));
        }
        for (Map.Entry<Integer, JSONArray> x : scenes.entrySet())
            cases.put(new JSONObject().put("id", "case" + x.getKey()).put("titleRu", e.caseTitle(x.getKey())).put("scenes", x.getValue()));
        return new JSONObject().put("formatVersion", "1.0").put("projectName", e.name)
                .put("romProfile", new JSONObject().put("gameCode", e.rom.gameCode).put("baseRomSha256", e.sha).put("containerPath", "spt.bin")
                        .put("compression", "none").put("maxLines", 2).put("maxLinePx", 232))
                .put("characters", cs).put("evidence", ev).put("glossary", gl).put("puns", e.puns).put("cases", cases);
    }

    static int[] readManifest(Engine e, JSONObject o) throws Exception {
        JSONObject p = o.optJSONObject("romProfile");
        if (p != null && !p.optString("gameCode", e.rom.gameCode).equals(e.rom.gameCode)) throw new IllegalArgumentException("Пакет для другой игры: " + p.optString("gameCode"));
        JSONObject dossier = new JSONObject(), chars = new JSONObject(), notes = new JSONObject();
        JSONArray terms = new JSONArray(), done = new JSONArray(), a = o.optJSONArray("characters");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.getJSONObject(i);
            if (!c.optString("id").matches("\\d{1,5}")) continue; // персонажи привязаны к номеру подписи в игре
            String g = c.optString("gender");
            JSONObject x = new JSONObject().put("name", c.optString("nameRu")).put("voice", c.optString("voiceNotes")).put("role", c.optString("role"))
                    .put("gender", g.equals("male") ? "m" : g.equals("female") ? "f" : "");
            if (c.optJSONObject("formalityMatrix") != null) x.put("matrix", c.getJSONObject("formalityMatrix"));
            chars.put(c.getString("id"), x);
        }
        a = o.optJSONArray("glossary");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.getJSONObject(i);
            terms.put(new JSONObject().put("src", t.optString("source")).put("dst", t.optString("target")).put("cat", t.optString("category")).put("note", t.optString("note")));
        }
        Engine.Source en = new Engine.Source(), jp = new Engine.Source();
        int ok = 0, skipped = 0;
        JSONArray cases = o.getJSONArray("cases");
        for (int i = 0; i < cases.length(); i++) {
            JSONArray sc = cases.getJSONObject(i).optJSONArray("scenes");
            for (int k = 0; sc != null && k < sc.length(); k++) {
                JSONArray bl = sc.getJSONObject(k).optJSONArray("blocks");
                for (int n = 0; bl != null && n < bl.length(); n++) {
                    JSONObject b = bl.getJSONObject(n);
                    String id = b.getString("id");
                    if (b.has("sourceEn")) en.text.put(id, b.getString("sourceEn"));
                    if (b.has("sourceJp")) jp.text.put(id, b.getString("sourceJp"));
                    if (b.has("literalNote")) notes.put(id, b.getString("literalNote"));
                    if (b.optString("status").equals("approved")) done.put(id);
                    if (!b.has("editedTranslationRu")) continue;
                    if (e.accept(id, b.optString("baseTranslationRu"), b.getString("editedTranslationRu"))) ok++; else skipped++;
                }
            }
        }
        en.name = jp.name = o.optString("projectName", "пакет");
        if (!en.text.isEmpty() && !e.sources.containsKey("en")) e.saveSource("en", en);
        if (!jp.text.isEmpty() && !e.sources.containsKey("jp")) e.saveSource("jp", jp);
        e.mergeDossier(dossier.put("chars", chars).put("terms", terms).put("puns", o.optJSONArray("puns") == null ? new JSONArray() : o.getJSONArray("puns")).put("notes", notes).put("done", done));
        return new int[]{ok, skipped};
    }

    // ---- gettext .po: msgctxt — номер реплики, msgid — исходный перевод, msgstr — текущий ----

    static String po(Engine e) {
        StringBuilder s = new StringBuilder("msgid \"\"\nmsgstr \"\"\n\"Content-Type: text/plain; charset=UTF-8\\n\"\n\"Language: ru\\n\"\n");
        for (Script x : e.rom.scripts.values()) for (Script.Block b : x.blocks) {
            s.append('\n');
            String w = b.plate >= 0 && b.plate < 65535 ? e.speakerName(b.plate) : "";
            if (!w.isEmpty()) s.append("#. ").append(w.replace('\n', ' ')).append('\n');
            for (String l : new String[]{"en", "jp"}) {
                Engine.Source r = e.sources.get(l);
                if (r != null && r.text.containsKey(b.id)) s.append("#. ").append(l.toUpperCase(java.util.Locale.ROOT)).append(": ").append(r.text.get(b.id).replace('\n', ' ')).append('\n');
            }
            s.append("msgctxt ");
            quote(s, b.id);
            s.append("msgid ");
            quote(s, b.text);
            s.append("msgstr ");
            quote(s, e.current(b));
        }
        return s.toString();
    }

    private static void quote(StringBuilder s, String t) {
        s.append('"');
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"' || c == '\\') s.append('\\').append(c); else if (c == '\n') s.append("\\n"); else s.append(c);
        }
        s.append("\"\n");
    }

    static int[] readPo(Engine e, String t) {
        String[] f = new String[3]; // msgctxt, msgid, msgstr
        int cur = -1, ok = 0, skipped = 0;
        for (String line : (t + "\nmsgctxt \"\"").split("\r?\n")) {
            line = line.trim();
            int k = line.startsWith("msgctxt ") ? 0 : line.startsWith("msgid ") ? 1 : line.startsWith("msgstr ") ? 2 : -1;
            if (k == 0 || k == 1 && cur == 2) {
                if (f[0] != null && f[1] != null && f[2] != null && !f[0].isEmpty() && !f[2].isEmpty()) {
                    if (f[1].equals(f[2])) { /* в файле реплика не менялась — свою правку не трогаем */ }
                    else if (e.accept(f[0], f[1], f[2])) ok++; else skipped++;
                }
                f = new String[3];
            }
            if (k >= 0) { cur = k; f[k] = ""; line = line.substring(line.indexOf(' ') + 1).trim(); }
            if (cur >= 0 && line.length() > 1 && line.charAt(0) == '"' && line.endsWith("\"")) f[cur] += unquote(line.substring(1, line.length() - 1));
        }
        return new int[]{ok, skipped};
    }

    private static String unquote(String s) {
        StringBuilder r = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) { c = s.charAt(++i); r.append(c == 'n' ? '\n' : c == 't' ? '\t' : c); } else r.append(c);
        }
        return r.toString();
    }
}
