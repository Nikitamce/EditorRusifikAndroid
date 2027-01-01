import java.io.*; import java.nio.file.*; import org.json.*; import ru.aaeditor.core.*;
/** Готовит два ROM для проверки в эмуляторе: точечная правка и массовая (почти все реплики игры). */
public class EmuRoms {
    public static void main(String[] a) throws Exception {
        for (int mode = 0; mode < 2; mode++) {
            File w = new File(a[1] + mode); w.mkdirs(); for (File f : w.listFiles()) f.delete();
            File in = new File(w, "in.nds"); Files.copy(Paths.get(a[0]), in.toPath());
            Engine e = new Engine(w); e.openRom(in, "x.nds");
            JSONArray hit = ((JSONObject) e.call("search", new JSONObject().put("q", "На днях преступный синдикат"))).getJSONArray("items");
            JSONObject ed = new JSONObject();
            if (mode == 0) for (int i = 0; i < hit.length(); i++) {
                JSONObject b = hit.getJSONObject(i); System.out.println(b + " twins " + e.call("twins", b));
                ed.put(b.getString("id"), new JSONObject().put("base", b.getString("text")).put("text", b.getString("text").replace("На днях преступный", "ПРАВКА ИЗ РЕДАКТОРА:").replace("терзавший", "очень-очень")));
            } else {
                final int n0 = 465; // номера скриптов spt.bin; пустые вернут ошибку
                for (int i = 0; i < n0; i++) { JSONArray bl; try { bl = ((JSONObject) e.call("scene", new JSONObject().put("i", i))).getJSONArray("blocks"); } catch (Exception x) { continue; }
                    for (int k = 0; k < bl.length(); k++) { JSONObject b = bl.getJSONObject(k); String t = b.getString("text"); if (!b.getBoolean("dlg")) continue;
                        // первая буква текста → «+++» и она же: каждая реплика длиннее на три символа
                        String n = t.replaceFirst("^((?:\\{[^{}]*\\})*)", "$1+++"); ed.put(b.getString("id"), new JSONObject().put("base", t).put("text", n)); } }
            }
            for (Object k : ed.keySet().toArray()) if (((String) k).startsWith("290.")) ed.remove((String) k); // сцена у предела 64 КБ
            File j = new File(w, "e.json"); Files.write(j.toPath(), new JSONObject().put("format", "aa-editor-edits").put("edits", ed).toString().getBytes("UTF-8"));
            System.out.println(e.importEdits(j)); long t = System.currentTimeMillis();
            System.out.println(e.build(new File(w, "out.nds"))); System.out.println(e.patch(new File(w, "p.xdelta")) + " " + (System.currentTimeMillis() - t) + " мс");
        }
    }
}
