package ru.aaeditor;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;
import ru.aaeditor.core.Engine;

public final class MainActivity extends Activity {
    // Живут дольше экрана: поворот и пересоздание Activity не теряют открытую игру.
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static Engine engine;

    private WebView web;
    private SharedPreferences prefs;
    private int waitingId;
    private String waitingFor, refLang;
    private File ready;       // готовый файл, для которого выбирают место
    private JSONObject readyInfo;

    private interface Job { Object run() throws Exception; }

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        final File dir = new File(getFilesDir(), "project");
        WORKER.execute(() -> {
            if (engine != null) return;
            deleteTemp();
            engine = new Engine(dir);
            engine.setDecoder(MainActivity::pixels);
            engine.restore();
        });
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.setBackgroundColor(0xFFFAF8F5);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private final class Bridge {
        @JavascriptInterface public void call(int id, String m, String args) {
            if (m.startsWith("host.")) {
                runOnUiThread(() -> { try { host(id, m.substring(5), new JSONObject(args)); } catch (JSONException e) { reply(id, false, "\"?\""); } });
                return;
            }
            work(id, () -> {
                Object r = engine.call(m, new JSONObject(args));
                if (m.equals("state") && ((JSONObject) r).getBoolean("loaded")) {
                    ResolveInfo emu = emulator();
                    ((JSONObject) r).put("lastOut", prefs.getString("outName", "")).put("outTime", prefs.getLong("outTime", 0))
                            .put("folder", prefs.getString("treeName", "")).put("emu", emu == null ? "" : emu.loadLabel(getPackageManager()).toString());
                }
                return r;
            });
        }
        @JavascriptInterface public void exit() { runOnUiThread(() -> moveTaskToBack(true)); }
    }

    // ---- обмен с интерфейсом ----

    private void work(int id, Job j) {
        WORKER.execute(() -> {
            try { reply(id, true, String.valueOf(j.run())); }
            catch (Later l) { /* ответ позже */ }
            catch (Throwable t) { deleteTemp(); reply(id, false, JSONObject.quote(message(t))); }
        });
    }

    private void reply(int id, boolean ok, String json) {
        runOnUiThread(() -> { if (!isDestroyed()) web.evaluateJavascript("onNative(" + id + "," + ok + "," + json + ")", null); });
    }

    private static String message(Throwable t) {
        if (t instanceof OutOfMemoryError) return "Не хватило памяти. Закройте другие приложения и попробуйте снова.";
        if (t instanceof IOException && String.valueOf(t.getMessage()).contains("ENOSPC")) return "На телефоне не хватает места";
        if (t instanceof SecurityException || t instanceof FileNotFoundException) return "Нет доступа к файлу. Выберите его ещё раз.";
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    // ---- файлы через системный выбор ----

    private void host(int id, String m, JSONObject a) throws JSONException {
        switch (m) {
            case "openRom": case "apply": case "import": case "importPics":
                pick(id, m, open());
                break;
            case "openRef": refLang = a.getString("lang"); pick(id, m, open()); break;
            case "pickImage": pick(id, m, open().setType("image/*")); break;
            case "folder": pick(id, m, new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)); break;
            case "build": { String n = a.getString("name"); boolean keep = a.getBoolean("keep"); work(id, () -> buildTo(n, keep)); break; }
            case "buildAs": produce(id, "build", suffix("_edit.nds"), f -> engine.build(f)); break;
            case "file": {
                String what = a.getString("what");
                boolean share = a.getString("to").equals("share");
                if (share || Build.VERSION.SDK_INT >= 29) work(id, () -> deliver(what, share));
                else produce(id, "export", naming(what), f -> make(what, f));
                break;
            }
            case "launch": launch(id); break;
            default: reply(id, false, "\"?\"");
        }
    }

    private static Intent open() { return new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"); }

    // ---- папка эмулятора ----

    /** Собирает игру в выбранную папку. Файлы, созданные не приложением, не трогает. */
    private JSONObject buildTo(String wanted, boolean keep) throws Exception {
        Uri tree = Uri.parse(prefs.getString("treeUri", ""));
        String n = wanted.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceFirst("(?i)\\.nds$", "").trim();
        if (n.isEmpty()) throw new IllegalArgumentException("Введите имя файла");
        if (!keep) n += "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
        n += ".nds";
        String dir = DocumentsContract.getTreeDocumentId(tree);
        Uri old = null;
        try (Cursor c = getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir),
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c == null) throw new FileNotFoundException();
            while (c.moveToNext()) if (n.equalsIgnoreCase(c.getString(1))) old = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
        } catch (IllegalArgumentException e) { throw new FileNotFoundException(); } // папку удалили
        Set<String> ours = new HashSet<>(prefs.getStringSet("ours", new HashSet<>()));
        if (old != null && !ours.contains(old.toString()))
            throw new IllegalArgumentException("В папке уже есть " + n + ", и он создан не этим приложением. Чтобы не затереть его, выберите другое имя.");
        File f = temp("out");
        JSONObject r = engine.build(f);
        Uri u = old != null ? old : DocumentsContract.createDocument(getContentResolver(), DocumentsContract.buildDocumentUriUsingTree(tree, dir), "application/octet-stream", n);
        if (u == null) throw new FileNotFoundException();
        ours.add(u.toString());
        prefs.edit().putStringSet("ours", ours).commit();
        copyTo(f, u);
        f.delete();
        built(u);
        return r.put("name", nameOf(u));
    }

    private void built(Uri u) {
        prefs.edit().putString("outUri", u.toString()).putString("outName", nameOf(u)).putLong("outTime", System.currentTimeMillis()).commit();
    }

    // ---- патч и файлы обмена ----

    private static String ending(String what) {
        switch (what) {
            case "patch": return "_edit.xdelta";
            case "script": return "_script.json";
            case "po": return ".po";
            case "aapack": return ".aapack";
            default: return "_edits.json";
        }
    }

    private Name naming(String what) { return what.startsWith("pic") ? () -> Engine.picName(what) : suffix(ending(what)); }

    /** Нейросети и редакторы принимают только файлы, названные картинками. */
    static String mime(String name) { return name.endsWith(".png") ? "image/png" : name.endsWith(".zip") ? "application/zip" : "application/octet-stream"; }

    // ---- картинки из файлов ----

    private static final int SIDE = 2048;

    private static Bitmap bitmap(byte[] b) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (o.outWidth <= 0) throw new IOException("Это не картинка или её вид не поддерживается");
        o.inJustDecodeBounds = false;
        o.inScaled = false;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > SIDE) o.inSampleSize *= 2;
        Bitmap m = BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (m == null) throw new IOException("Картинка не читается");
        return m;
    }

    private static int[] pixels(byte[] b) throws IOException {
        Bitmap m = bitmap(b);
        int w = m.getWidth(), h = m.getHeight();
        int[] r = new int[w * h + 2];
        r[0] = w; r[1] = h;
        m.getPixels(r, 2, w, 0, 0, w, h);
        m.recycle();
        return r;
    }

    private JSONObject picked(File f) throws Exception {
        ByteArrayOutputStream in = new ByteArrayOutputStream(), out = new ByteArrayOutputStream();
        try (InputStream i = new FileInputStream(f)) { copy(i, in); }
        Bitmap m = bitmap(in.toByteArray());
        m.compress(Bitmap.CompressFormat.PNG, 100, out);
        m.recycle();
        return new JSONObject().put("uri", "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
    }

    private JSONObject make(String what, File f) throws Exception {
        if (what.equals("patch")) return engine.patch(f);
        engine.export(what, f);
        return new JSONObject().put("size", f.length());
    }

    private JSONObject deliver(String what, boolean share) throws Exception {
        File d = ShareProvider.dir(this);
        d.mkdirs();
        File[] was = d.listFiles();
        if (was != null) for (File f : was) if (f.lastModified() < System.currentTimeMillis() - 3600000L) f.delete();
        File f = new File(d, naming(what).get());
        JSONObject r = make(what, f).put("name", f.getName());
        if (share) {
            Uri u = ShareProvider.uri(f);
            Intent i = new Intent(Intent.ACTION_SEND).setType(mime(f.getName())).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(ClipData.newRawUri(null, u));
            runOnUiThread(() -> startActivity(Intent.createChooser(i, null)));
        } else {
            download(f);
            f.delete();
        }
        return r;
    }

    @TargetApi(29) private void download(File f) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime(f.getName()));
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new FileNotFoundException();
        copyTo(f, u);
    }

    // ---- эмулятор ----

    private ResolveInfo emulator() {
        ResolveInfo best = null;
        int rank = 0;
        for (ResolveInfo x : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String s = (x.loadLabel(getPackageManager()) + " " + x.activityInfo.packageName).toLowerCase(Locale.ROOT).replace(" ", "");
            int r = s.contains("supernds") ? 3 : s.contains("melonds") || s.contains("drastic") ? 2 : s.contains("ndsemu") || s.contains("nds4droid") ? 1 : 0;
            if (r > rank) { rank = r; best = x; }
        }
        return best;
    }

    private void launch(int id) {
        Uri u = Uri.parse(prefs.getString("outUri", ""));
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/octet-stream").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(ClipData.newRawUri(null, u));
        ResolveInfo emu = emulator();
        try {
            if (emu != null) {
                try { startActivity(new Intent(i).setPackage(emu.activityInfo.packageName)); reply(id, true, "{}"); return; }
                catch (ActivityNotFoundException | SecurityException e) { // эмулятор не принимает файлы — просто запускаем его
                    Intent run = getPackageManager().getLaunchIntentForPackage(emu.activityInfo.packageName);
                    if (run != null) { startActivity(run); reply(id, true, "{\"manual\":true}"); return; }
                }
            }
            startActivity(Intent.createChooser(i, null));
            reply(id, true, "{}");
        } catch (RuntimeException e) { reply(id, false, "\"Не получилось открыть. Откройте файл в эмуляторе вручную.\""); }
    }

    private interface Maker { JSONObject make(File f) throws Exception; }
    private interface Name { String get() throws Exception; }

    private Name suffix(String s) {
        return () -> engine.romName().replaceFirst("(?i)\\.nds$", "").replaceFirst("_edit$", "") + s;
    }

    /** Сначала готовит файл, потом спрашивает, куда его положить. */
    private void produce(int id, String m, Name name, Maker maker) {
        WORKER.execute(() -> {
            try {
                File f = temp("out");
                JSONObject info = maker.make(f);
                String n = name.get();
                runOnUiThread(() -> {
                    ready = f;
                    readyInfo = info;
                    pick(id, m, new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime(n)).putExtra(Intent.EXTRA_TITLE, n));
                });
            } catch (Throwable t) { deleteTemp(); reply(id, false, JSONObject.quote(message(t))); }
        });
    }

    private void pick(int id, String m, Intent i) {
        waitingId = id;
        waitingFor = m;
        if (!Intent.ACTION_OPEN_DOCUMENT_TREE.equals(i.getAction())) i.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(i, 1); }
        catch (ActivityNotFoundException e) { waitingFor = null; reply(id, false, "\"На телефоне нет приложения для выбора файлов\""); }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        final int id = waitingId;
        final String m = waitingFor;
        waitingFor = null;
        if (m == null) return;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            WORKER.execute(this::deleteTemp);
            reply(id, false, "\"cancel\"");
            return;
        }
        final Uri u = data.getData();
        final File out = ready;
        final JSONObject info = readyInfo;
        work(id, () -> {
            if (m.equals("folder")) {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                String d = DocumentsContract.getTreeDocumentId(u);
                prefs.edit().putString("treeUri", u.toString()).putString("treeName", d.substring(d.indexOf(':') + 1)).commit();
                return new JSONObject();
            }
            if (m.equals("build") || m.equals("export")) {
                copyTo(out, u);
                out.delete();
                if (m.equals("build")) {
                    try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (SecurityException ignored) { }
                    built(u);
                }
                return info.put("name", nameOf(u));
            }
            File f = temp("in");
            copyFrom(u, f);
            switch (m) {
                case "openRom":
                    engine.openRom(f, nameOf(u));
                    prefs.edit().remove("outUri").remove("outName").remove("outTime").commit();
                    return new JSONObject();
                case "openRef": return engine.openRef(f, nameOf(u), refLang);
                case "pickImage": { JSONObject r = picked(f); f.delete(); return r; }
                case "importPics": { JSONObject r = engine.importPics(f); f.delete(); return r; }
                case "import": { JSONObject r = engine.importEdits(f); f.delete(); return r; }
                default: { // apply
                    File o = temp("out");
                    JSONObject r = engine.apply(f, o);
                    f.delete();
                    runOnUiThread(() -> {
                        ready = o;
                        readyInfo = r;
                        pick(id, "export", new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "patched.nds"));
                    });
                    throw new Later();
                }
            }
        });
    }

    /** Ответ придёт позже, после второго выбора файла. */
    private static final class Later extends Exception { }

    private File temp(String n) { return new File(getFilesDir(), "tmp-" + n); }
    private void deleteTemp() { temp("in").delete(); temp("out").delete(); }

    private String nameOf(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) { }
        return "game.nds";
    }

    private void copyFrom(Uri u, File f) throws IOException {
        try (InputStream i = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(f)) { copy(i, o); }
    }

    private void copyTo(File f, Uri u) throws IOException {
        ContentResolver r = getContentResolver();
        OutputStream o;
        try { o = r.openOutputStream(u, "wt"); } catch (FileNotFoundException | IllegalArgumentException | UnsupportedOperationException e) { o = r.openOutputStream(u, "rwt"); }
        try (InputStream i = new FileInputStream(f); OutputStream x = o) { copy(i, x); }
    }

    private static void copy(InputStream i, OutputStream o) throws IOException {
        if (i == null || o == null) throw new FileNotFoundException();
        byte[] b = new byte[1 << 17];
        for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
    }

    @Override public void onBackPressed() { web.evaluateJavascript("onBack()", null); }
    @Override protected void onPause() { web.evaluateJavascript("onPause()", null); super.onPause(); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
