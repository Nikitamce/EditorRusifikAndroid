package ru.aaeditor.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Время реплики в кадрах (60 в секунду). {107:N} — N кадров на букву, {108:N} — пауза N кадров;
 * перенос строки времени не занимает. Проверено замерами в эмуляторе.
 */
final class Timing {
    static final int DEFAULT = 3, CLOSED = 45; // обычный темп игры; сколько самое меньшее должен провисеть готовый текст

    /** Темп первой буквы, печать до последней буквы (с паузами внутри), пауза после неё, число букв. */
    int speed, typing, hold, letters;

    static Timing of(String text, int inherited) {
        Timing r = new Timing();
        int sp = inherited;
        r.speed = -1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                int e = text.indexOf('}', i);
                if (e < 0) break;
                int v = arg(text, i, "107");
                if (v >= 0) sp = v;
                v = arg(text, i, "108");
                if (v >= 0) r.hold += v;
                if (text.charAt(i + 1) == '#') r.letters++;
                i = e;
            } else if (c != '\n') {
                if (r.speed < 0) r.speed = sp;
                r.typing += r.hold + sp;
                r.hold = 0;
                r.letters++;
            }
        }
        if (r.speed < 0) r.speed = sp;
        return r;
    }

    /** Аргумент кода, если на этом месте стоит именно он; иначе -1. */
    private static int arg(String t, int i, String code) {
        if (!t.startsWith("{" + code + ":", i)) return -1;
        try { return Integer.parseInt(t.substring(i + 5, t.indexOf('}', i))); } catch (NumberFormatException e) { return -1; }
    }

    interface Change { int to(int value, boolean lead); }

    /** Меняет значение каждого кода 107 или 108; lead — код стоит до первой буквы. */
    static String map(String t, String code, Change f) {
        StringBuilder sb = new StringBuilder(t.length() + 8);
        boolean lead = true;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c != '{') { if (c != '\n') lead = false; sb.append(c); continue; }
            int e = t.indexOf('}', i), v = arg(t, i, code);
            if (e < 0) return sb.append(t, i, t.length()).toString();
            if (v < 0) sb.append(t, i, e + 1); else sb.append('{').append(code).append(':').append(f.to(v, lead)).append('}');
            i = e;
        }
        return sb.toString();
    }

    private static boolean leads(String t) {
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '{') { if (arg(t, i, "107") >= 0) return true; i = t.indexOf('}', i); if (i < 0) return false; }
            else if (c != '\n') return false;
        }
        return false;
    }

    /** Новый основной темп. Места, где автор нарочно менял темп, остаются. */
    static String speed(String t, final int inherited, final int n) {
        final int old = of(t, inherited).speed;
        String r = map(t, "107", new Change() { public int to(int v, boolean lead) { return lead || v == old ? n : v; } });
        return leads(r) || n == inherited ? r : "{107:" + n + "}" + r;
    }

    /** Темп не медленнее n. */
    static String atMost(String t, int inherited, final int n) {
        String r = map(t, "107", new Change() { public int to(int v, boolean lead) { return Math.min(v, n); } });
        return leads(r) || inherited <= n ? r : "{107:" + n + "}" + r;
    }

    /** Сколько кадров текст держится после последней буквы. */
    static String hold(String t, int n) {
        int last = t.lastIndexOf("{108:"), end = tail(t), rest = 0;
        if (last < end) return n == 0 ? t : t + "{108:" + n + "}";
        StringBuilder sb = new StringBuilder(t.substring(0, end));
        for (int i = end; i < last; i++) { int v = arg(t, i, "108"); if (v > 0) rest += v; }
        String mid = t.substring(end, last);
        if (rest >= n) { mid = map(mid, "108", new Change() { public int to(int v, boolean lead) { return 1; } }); rest = 0; for (int i = 0; i < mid.length(); i++) if (arg(mid, i, "108") >= 0) rest++; }
        return sb.append(mid).append("{108:").append(Math.max(1, n - rest)).append('}').append(t.substring(t.indexOf('}', last) + 1)).toString();
    }

    /** Место сразу за последней буквой. */
    private static int tail(String t) {
        int end = 0;
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) == '{') { int e = t.indexOf('}', i); if (e < 0) break; i = e; }
            else if (t.charAt(i) != '\n') end = i + 1;
        }
        return end;
    }

    /**
     * Укладывает реплики одного отрезка ролика в window кадров: сначала ускоряет печать до обычного темпа,
     * потом сокращает паузы и только затем ускоряет дальше. Меняет не больше, чем нужно.
     */
    static List<String> fit(List<String> texts, int[] inherited, int window) {
        List<String> r = texts;
        for (int k = 0; k < 11; k++) for (int n = k < 9 ? 20 : DEFAULT - 1; n >= (k < 9 ? DEFAULT : 1); n--) {
            final int cut = Math.min(k, 8);
            r = new ArrayList<>();
            int sum = 0;
            for (int i = 0; i < texts.size(); i++) {
                String t = map(atMost(texts.get(i), inherited[i], n), "108", new Change() {
                    public int to(int v, boolean lead) { return cut == 0 ? v : Math.max(Math.min(v, 6), v * (10 - cut) / 10); }
                });
                Timing x = of(t, inherited[i]);
                if (i == texts.size() - 1 && x.hold < CLOSED) x.hold = CLOSED; // хвост последней реплики обрезает сам ролик
                sum += x.typing + x.hold;
                r.add(t);
            }
            if (sum <= window) return r;
        }
        return r;
    }
}
