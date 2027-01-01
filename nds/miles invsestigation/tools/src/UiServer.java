import com.sun.net.httpserver.*; import java.io.*; import java.net.*; import java.nio.file.*; import java.util.concurrent.*; import org.json.*; import ru.aaeditor.core.*;
/** Интерфейс приложения в обычном браузере поверх настоящего ядра: UiServer rom.nds папка index.html [порт] */
public class UiServer {
    static String out = "", folder = ""; static long time;
    public static void main(String[] a) throws Exception {
        File w = new File(a[1]); w.mkdirs(); for (File f : w.listFiles()) f.delete();
        Engine e = new Engine(w); e.setDecoder(GfxTest.dec); HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", a.length > 3 ? Integer.parseInt(a[3]) : 8099), 0);
        s.setExecutor(Executors.newSingleThreadExecutor());
        s.createContext("/", x -> { byte[] b = (new String(Files.readAllBytes(Paths.get(a[2])), "UTF-8").replace("<script>\n'use strict';", "<script>window.Native={call:(i,m,a)=>fetch('/call?'+m,{method:'POST',body:a}).then(async r=>{const t=await r.text();onNative(i,r.ok,JSON.parse(t))}),exit(){window.exited=1}}</script><script>\n'use strict';")).getBytes("UTF-8");
            x.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8"); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
        s.createContext("/call", x -> { int code = 200; String r; try {
                String m = x.getRequestURI().getQuery(); JSONObject q = new JSONObject(new String(x.getRequestBody().readAllBytes(), "UTF-8")); File t = new File(w, "t");
                switch (m) {
                    case "host.openRom": Files.copy(Paths.get(a[0]), t.toPath(), StandardCopyOption.REPLACE_EXISTING); e.openRom(t, "AAI2_RU_DS.nds"); r = "{}"; break;
                    case "host.openRef": Files.copy(Paths.get(a[0]), t.toPath(), StandardCopyOption.REPLACE_EXISTING); r = e.openRef(t, "original.nds", q.getString("lang")).toString(); break;
                    case "host.folder": folder = "Download/SuperNDS"; r = "{}"; break;
                    case "host.build": out = q.getString("name") + ".nds"; time = System.currentTimeMillis(); r = e.build(new File(w, "built.nds")).put("name", out).toString(); break;
                    case "host.buildAs": r = e.build(new File(w, "built.nds")).toString(); break;
                    case "host.launch": r = "{}"; break;
                    case "host.file": { String k = q.getString("what"); File f = new File(w, "x." + k); if (k.startsWith("pic")) f = new File(w, Engine.picName(k)); if (k.equals("patch")) e.patch(f); else e.export(k, f); r = new JSONObject().put("name", f.getName()).put("size", f.length()).toString(); break; }
                    case "host.pickImage": r = new JSONObject().put("uri", "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(new File(w, "pick.png").toPath()))).toString(); break;
                    case "host.importPics": r = e.importPics(new File(w, "pics.zip")).toString(); break;
                    case "host.import": r = e.importEdits(new File(w, "x.aapack")).toString(); break;
                    default: Object o = e.call(m, q); if (m.equals("state")) ((JSONObject) o).put("lastOut", out).put("outTime", time).put("folder", folder).put("emu", "SuperNDS"); r = o.toString();
                } } catch (Throwable z) { code = 500; r = JSONObject.quote(String.valueOf(z.getMessage())); }
            byte[] b = r.getBytes("UTF-8"); x.sendResponseHeaders(code, b.length); x.getResponseBody().write(b); x.close(); });
        s.start(); System.out.println("http://127.0.0.1:" + s.getAddress().getPort());
    }
}
