import java.io.*; import java.nio.file.*; import java.util.*; import org.json.*; import ru.aaeditor.core.*;
/** Проверка ядра на настоящем ROM: CoreTest rom.nds рабочая_папка */
public class CoreTest {
    static void ok(boolean b, String m) { if (!b) throw new AssertionError(m); System.out.println("ok  " + m); }
    static long t0; static String ms() { long t = System.currentTimeMillis(), d = t - t0; t0 = t; return " (" + d + " мс)"; }
    public static void main(String[] a) throws Exception {
        t0 = System.currentTimeMillis();
        File w = new File(a[1]); w.mkdirs(); for (File f : w.listFiles()) f.delete();
        File in = new File(w, "in.nds"); Files.copy(Paths.get(a[0]), in.toPath());
        Engine e = new Engine(w); e.openRom(in, "AAI2.nds");
        System.out.println(e.call("state", new JSONObject()) + ms());
        File out = new File(w, "out.nds"); e.build(out);
        ok(Engine.sha256(out).equals(Engine.sha256(new File(a[0]))), "сборка без правок байт в байт равна исходной" + ms());
        JSONObject ov = (JSONObject) e.call("overview", new JSONObject()); JSONArray cs = ov.getJSONArray("cases"); int sum = 0;
        for (int i = 0; i < cs.length(); i++) { JSONObject c = cs.getJSONObject(i); sum += c.getInt("n"); System.out.println("  " + c.getInt("c") + " " + c.getString("title") + ": сцен " + c.getJSONArray("scenes").length() + ", реплик " + c.getInt("n") + ", лимит " + c.getInt("limit") + ", прочее " + c.getInt("tags")); }
        ok(cs.length() == 6 && sum == 35239, "все реплики разложены по делам" + ms());
        JSONObject f = (JSONObject) e.call("search", new JSONObject().put("q", "На днях преступный синдикат, долго терзавший"));
        ok(f.getInt("total") > 0, "поиск через перенос строки: " + f.getJSONArray("items").get(0));
        String id = f.getJSONArray("items").getJSONObject(0).getString("id"), t = f.getJSONArray("items").getJSONObject(0).getString("text");
        String nt = t.replace("На днях преступный синдикат, долго", "ПРОВЕРКА ПРАВКИ: эту строку").replace("терзавший нашу страну, был", "я изменил прямо в редакторе,").replace("уничтожен!", "и она длиннее, чем была раньше!");
        ok(!nt.equals(t), "текст изменён"); JSONObject s = (JSONObject) e.call("save", new JSONObject().put("id", id).put("text", nt));
        System.out.println(s); ok(s.getJSONArray("issues").length() == 1 && s.getJSONArray("issues").toString().contains("игра покажет 2"), "третья строка не видна в игре — предупреждение");
        ms(); System.out.println(e.build(out) + ms());
        File p = new File(w, "p.xdelta"); System.out.println(e.patch(p) + ms());
        e.exportEdits(new File(w, "e.json"));
        Engine e2 = new Engine(w); e2.restore(); ok(((JSONObject) e2.call("state", new JSONObject())).getInt("edits") == 1, "правки пережили перезапуск");
        // второе поколение: собранный ROM открываем как базу и правим снова
        File w2 = new File(w, "g2"); w2.mkdirs(); for (File x : w2.listFiles()) x.delete();
        File in2 = new File(w2, "in.nds"); Files.copy(out.toPath(), in2.toPath()); Engine g = new Engine(w2); g.openRom(in2, "x.nds");
        JSONObject q = (JSONObject) g.call("search", new JSONObject().put("q", "проверка правки")); ok(q.getInt("total") == 1, "правка читается из собранного ROM");
        g.call("save", new JSONObject().put("id", id).put("text", nt + " Ещё длиннее.")); File o2 = new File(w2, "out.nds"); System.out.println(g.build(o2));
        ok(o2.length() == out.length(), "второе поколение не раздувает образ");
        for (String bad : new String[]{"{107", "{100:0}", "{107:1:2}", "}", "{zzz}"}) try { e.call("save", new JSONObject().put("id", id).put("text", bad)); throw new AssertionError(bad); } catch (IllegalArgumentException x) { System.out.println("ok  отказ: " + x.getMessage()); }
        System.out.println(e.call("check", new JSONObject().put("id", id).put("text", "漢字 очень-очень длинная строка, которая никак не помещается в окно\n1\n2\n3")));
        JSONObject all = (JSONObject) e.call("issues", new JSONObject().put("all", true)); System.out.println("замечаний во всём исходном переводе: " + all.getInt("total"));
        for (int i = 0; i < Math.min(5, all.getInt("total")); i++) System.out.println("   " + all.getJSONArray("items").get(i));
        // чужие патчи (созданы настоящим xdelta3)
        for (int i = 2; i < a.length; i++) { File d = new File(w, "applied.nds"); e.apply(new File(a[i]), d); ok(Engine.sha256(d).equals(Engine.sha256(out)), "применён " + a[i] + ms()); }
        dossier(e, w, id);
        time(a[0], w);
        try { File junk = new File(w, "j"); Files.write(junk.toPath(), "hello world".getBytes()); e.apply(junk, new File(w, "k")); throw new AssertionError(); } catch (IllegalArgumentException x) { System.out.println("ok  отказ: " + x.getMessage()); }
    }
    static Map<Integer, byte[]> diff(File a, File b) throws Exception { byte[] x = Files.readAllBytes(a.toPath()), y = Files.readAllBytes(b.toPath()); Map<Integer, byte[]> r = new TreeMap<>(); for (int i = 0; i < x.length; i++) if (x[i] != y[i]) r.put(i, new byte[]{x[i], y[i]}); return r; }
    static JSONObject re(Engine e, String id, String t, Object... kv) throws Exception { JSONObject q = o(kv); q.put("id", id).put("text", t); return (JSONObject) e.call("retime", q); }
    /** Скорость, время показа, мелкий шрифт. */
    static void time(String rom, File w) throws Exception {
        File d = new File(w, "time"); d.mkdirs(); for (File f : d.listFiles()) f.delete(); File in = new File(d, "in.nds"), src = new File(rom); Files.copy(src.toPath(), in.toPath());
        Engine e = new Engine(d); e.openRom(in, "t.nds"); JSONObject st = (JSONObject) e.call("state", o()); ok(st.getBoolean("smallOk") && !st.getBoolean("small") && !st.getBoolean("changed"), "мелкий шрифт доступен и выключен");
        JSONObject all = (JSONObject) e.call("issues", o("all", true)); System.out.println("виды замечаний: " + all.getJSONObject("kinds"));
        String id = "52.3.1"; JSONObject b = null; JSONArray bl = ((JSONObject) e.call("scene", o("i", 52))).getJSONArray("blocks"); for (int i = 0; i < bl.length(); i++) if (bl.getJSONObject(i).getString("id").equals(id)) b = bl.getJSONObject(i);
        String t = b.getString("text"); System.out.println(t + " " + ((JSONObject) e.call("check", o("id", id, "text", t))));
        JSONObject r = re(e, id, t, "speed", 2); ok(r.getJSONObject("time").getInt("speed") == 2 && re(e, id, r.getString("text"), "speed", 5).getJSONObject("time").getInt("speed") == 5, "темп: " + r);
        r = re(e, id, t, "hold", 90); ok(r.getJSONObject("time").getInt("ownHold") == 90, "время показа: " + r); ok(re(e, id, r.getString("text"), "hold", 5).getJSONObject("time").getInt("ownHold") == 5, "и обратно");
        ok(((JSONObject) e.call("check", o("id", id, "text", r.getString("text")))).getJSONArray("issues").toString().indexOf("Пропали") < 0, "новый темп — не потерянный код");
        String m = "{107:4}Раз{108:20}, {107:9}два{107:4} три{108:10}{040}{108:30}"; r = re(e, id, m, "speed", 6); ok(r.getString("text").equals("{107:6}Раз{108:20}, {107:9}два{107:6} три{108:10}{040}{108:30}"), "особый темп внутри фразы цел"); r = re(e, id, m, "hold", 60); ok(r.getString("text").endsWith("три{108:10}{040}{108:50}"), "пауза из двух частей: " + r.getString("text")); r = re(e, id, m, "hold", 7); ok(r.getJSONObject("time").getInt("ownHold") == 7, "короче первой части: " + r.getString("text"));
        ok(re(e, id, "Без кодов", "speed", 7, "hold", 30).getString("text").equals("{107:7}Без кодов{108:30}"), "коды добавлены");
        ms(); JSONObject f = (JSONObject) e.call("fitAll", o()); System.out.println(f + ms()); all = (JSONObject) e.call("issues", o("all", true)); System.out.println(all.getJSONObject("kinds")); ok(all.getJSONObject("kinds").getInt("time") == f.getInt("left"), "время исправлено");
        for (int i = 0; i < f.getJSONArray("ids").length(); i++) System.out.println("   " + f.getJSONArray("ids").getString(i));
        File fit = new File(w, "fit.nds"); System.out.println(e.build(fit) + ms());
        st = (JSONObject) e.call("view", o("small", true, "pace", 134, "extra", 60)); ok(st.getBoolean("small") && st.getBoolean("changed"), "настройки приняты");
        all = (JSONObject) e.call("issues", o("all", true)); System.out.println("с мелким шрифтом: " + all.getJSONObject("kinds"));
        ms(); File big = new File(w, "view.nds"); System.out.println(e.build(big) + ms()); System.out.println(e.patch(new File(w, "view.xdelta")) + ms());
        Engine e2 = new Engine(d); e2.restore(); ok(((JSONObject) e2.call("state", o())).getInt("pace") == 134 && ((JSONObject) e2.call("state", o())).getBoolean("small"), "настройки пережили перезапуск");
        // собранный образ открываем заново и выключаем шрифт
        File d2 = new File(w, "time2"); d2.mkdirs(); for (File x : d2.listFiles()) x.delete(); File in2 = new File(d2, "in.nds"); Files.copy(big.toPath(), in2.toPath()); Engine g = new Engine(d2); g.openRom(in2, "v.nds"); st = (JSONObject) g.call("state", o()); ok(st.getBoolean("small") && !st.getBoolean("changed"), "включённый шрифт распознан");
        // только шрифт: в образе меняются считанные байты
        for (File x : d.listFiles()) if (x.getName().startsWith("edits")) x.delete(); Engine e3 = new Engine(d); e3.restore(); e3.call("view", o("small", true)); File s = new File(w, "small.nds"); e3.build(s); Map<Integer, byte[]> df = diff(src, s); System.out.println("изменённых байт: " + df.keySet()); ok(df.size() < 8, "только шрифт");
        File d4 = new File(w, "time4"); d4.mkdirs(); for (File x : d4.listFiles()) x.delete(); File in4 = new File(d4, "in.nds"); Files.copy(s.toPath(), in4.toPath()); Engine h = new Engine(d4); h.openRom(in4, "v.nds"); h.call("view", o("small", false)); File back = new File(w, "back.nds"); h.build(back); ok(Engine.sha256(back).equals(Engine.sha256(src)), "шрифт выключается без следа");
    }
    static JSONObject o(Object... kv) { JSONObject r = new JSONObject(); for (int i = 0; i < kv.length; i += 2) r.put((String) kv[i], kv[i + 1]); return r; }
    static void dossier(Engine e, File w, String id) throws Exception {
        ms(); JSONObject d = (JSONObject) e.call("dossier", o()); System.out.println("персонажей " + d.getJSONArray("chars").length() + ", пар ты/вы " + d.getJSONObject("forms").length() + ms());
        System.out.println("  Эджворт→Гамшу " + d.getJSONObject("forms").get("0-1") + ", Гамшу→Эджворт " + d.getJSONObject("forms").get("1-0"));
        ok(d.getJSONObject("forms").getJSONArray("1-0").getInt(1) > 5 * d.getJSONObject("forms").getJSONArray("1-0").getInt(0), "Гамшу говорит Эджворту «вы»");
        JSONArray it = (JSONArray) e.call("items", o()); System.out.println("улик и профилей " + it.length()); JSONArray n = new JSONArray(), fc = new JSONArray(); for (int i = 0; i < it.length(); i++) n.put(it.getJSONObject(i).getInt("i")); for (int i = 0; i < 41; i++) fc.put(i);
        JSONObject art = (JSONObject) e.call("art", o("items", n, "faces", fc)); int bad = 0; for (String k : art.keySet()) if (art.getString(k).length() < 200) { bad++; System.out.println("пусто " + k); }
        ok(bad == 0 && art.length() == n.length() + 41, "картинок " + art.length() + ms()); Files.write(new File(w, "art.json").toPath(), art.toString().getBytes());
        JSONObject sc = (JSONObject) e.call("scene", o("i", 6)); boolean plash = false; JSONArray br = sc.getJSONArray("branch"); for (int i = 0; i < br.length(); i++) plash |= br.getJSONObject(i).getInt("s") == 11 && br.getJSONObject(i).getJSONArray("ev").toString().equals("[16,17,18]");
        JSONArray fk = (JSONArray) e.call("forks", o()); int lost = 0, good = 0; Map<String, Integer> kinds = new TreeMap<>(); JSONObject coat = null;
        for (int i = 0; i < fk.length(); i++) { JSONObject f = fk.getJSONObject(i); kinds.merge(f.getString("kind"), 1, Integer::sum); if (f.getString("id").equals("9.27.choice")) coat = f; for (int k = 0; k < f.getJSONArray("opts").length(); k++) { JSONObject q = f.getJSONArray("opts").getJSONObject(k); if (q.getString("v").equals("good")) good++; if (q.getString("k").equals("pic") && !q.has("pic")) lost++; } }
        System.out.println("развилок " + fk.length() + " " + kinds + ", верных вариантов " + good);
        ok(fk.length() > 600 && lost == 0 && coat != null && coat.getJSONArray("opts").getJSONObject(0).getString("v").equals("good") && coat.getJSONArray("opts").getJSONObject(1).getString("v").equals("bad"), "ветки: красный дождевик принадлежит Танаке");
        ok(br.length() == 4 && plash, "ветка допроса: «нет доказательств, что он ранен» ← Красный плащ");
        e.call("char", o("n", 0, "v", o("name", "Эджворт", "voice", "сухо", "matrix", o("1", "на «ты»")))); e.call("terms", o("v", new JSONArray().put(o("src", "Logic", "dst", "Логика")).put(o("src", "", "dst", "")))); e.call("puns", o("v", new JSONArray().put(o("src", "yatagarasu", "dst", "Ятагарасу", "note", "трёхлапый ворон"))));
        e.call("note", o("id", id, "v", "дословно: …")); e.call("mark", o("scene", 6, "on", true)); e.call("last", o("id", id));
        JSONObject cur = ((JSONObject) e.call("search", o("q", "проверка правки"))).getJSONArray("items").getJSONObject(0); String t = cur.getString("text");
        for (String f : new String[]{"json", "script", "po", "aapack"}) {
            File x = new File(w, "x." + f); e.export(f, x); File w3 = new File(w, "imp-" + f); w3.mkdirs(); for (File y : w3.listFiles()) y.delete(); File in = new File(w3, "in"); Files.copy(new File(w, "base.nds").toPath(), in.toPath());
            Engine g = new Engine(w3); g.openRom(in, "y.nds"); JSONObject r = g.importEdits(x); JSONObject q = (JSONObject) g.call("search", o("q", "проверка правки"));
            ok(r.getInt("ok") == 1 && r.getInt("skipped") == 0 && q.getInt("total") == 1 && q.getJSONArray("items").getJSONObject(0).getString("text").equals(t), f + ": " + x.length() / 1024 + " КБ, правка перенесена" + ms());
            if (!f.equals("po")) { JSONObject dd = (JSONObject) g.call("dossier", o()); ok(dd.getJSONArray("terms").length() == 1 && dd.getJSONArray("puns").length() == 1 && dd.getJSONArray("chars").getJSONObject(0).getJSONObject("matrix").getString("1").equals("на «ты»") && ((JSONObject) g.call("overview", o())).getJSONArray("cases").getJSONObject(0).getInt("done") > 50, f + ": справочник и отметки перенесены"); }
            if (f.equals("json")) { Engine g2 = new Engine(w3); g2.restore(); ok(((JSONObject) g2.call("dossier", o())).getJSONArray("terms").length() == 1, "справочник пережил перезапуск"); }
            if (f.equals("aapack")) { try { g.importEdits(new File(w, "p.xdelta")); throw new AssertionError(); } catch (IllegalArgumentException z) { System.out.println("ok  отказ: " + z.getMessage()); } File sr = new File(w3, "ref"); Files.copy(new File(w, "base.nds").toPath(), sr.toPath()); System.out.println(g.openRef(sr, "en.nds", "en") + ms()); JSONObject b0 = ((JSONObject) g.call("scene", o("i", 6))).getJSONArray("blocks").getJSONObject(0); ok(b0.has("en") && b0.getBoolean("enExact") && !new File(w3, "ref").exists(), "второй ROM даёт текст источника"); }
        }
        JSONArray s6 = sc.getJSONArray("blocks"); JSONObject b = null; for (int i = 0; i < s6.length(); i++) if (s6.getJSONObject(i).getString("text").contains("{043}")) { b = s6.getJSONObject(i); break; }
        String broken = b.getString("text").replace("{043}", "").replace("\n", " "); JSONObject fx = (JSONObject) e.call("fix", o("id", b.getString("id"), "text", broken)); System.out.println(broken + " → " + fx); ok(fx.getJSONArray("left").length() == 0, "«Исправить» вернул код и перенос");
        ok(e.call("check", o("id", time(e), "text", "Просто текст")).toString().contains("fact"), "пропажа времени замечена");
    }
    static String time(Engine e) throws Exception { return ((JSONObject) e.call("search", o("q", "15:27"))).getJSONArray("items").getJSONObject(0).getString("id"); }
}
