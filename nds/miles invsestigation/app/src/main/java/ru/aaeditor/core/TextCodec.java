package ru.aaeditor.core;

import java.util.ArrayList;
import java.util.List;

/** Текст ⇄ слова u16. Команда записывается как {107:3}: код без ведущей E, аргументы в десятичном виде. */
public final class TextCodec {
    static String decode(int[] w) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < w.length; ) {
            int c = w[i++];
            if (Opcodes.isCommand(c)) {
                sb.append('{').append(String.format("%03x", c - 0xE000));
                for (int a = Opcodes.args(c); a > 0 && i < w.length; a--) sb.append(':').append(w[i++]);
                sb.append('}');
            } else if (c == '\n') sb.append('\n');
            else if (c < 32 || c == '{' || c == '}' || (c >= 0xD800 && c < 0xF900) || c >= 0xFFFE)
                sb.append("{#").append(Integer.toHexString(c)).append('}');
            else sb.append((char) c);
        }
        return sb.toString();
    }

    public static int[] encode(String s) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') continue;
            if (c == '}') throw new IllegalArgumentException("Лишняя скобка }");
            if (c != '{') { out.add((int) c); continue; }
            int e = s.indexOf('}', i);
            if (e < 0) throw new IllegalArgumentException("Повреждён код: не хватает скобки }");
            String t = s.substring(i + 1, e);
            i = e;
            try {
                if (t.startsWith("#")) {
                    int v = Integer.parseInt(t.substring(1), 16);
                    if (v < 0 || v > 0xFFFF || Opcodes.isCommand(v)) throw new NumberFormatException();
                    out.add(v);
                    continue;
                }
                String[] p = t.split(":", -1);
                int op = Integer.parseInt(p[0], 16) + 0xE000;
                if (p[0].length() != 3 || !Opcodes.known(op) || Opcodes.isBreak(op) || Opcodes.args(op) != p.length - 1)
                    throw new NumberFormatException();
                out.add(op);
                for (int k = 1; k < p.length; k++) {
                    int v = Integer.parseInt(p[k]);
                    if (v < 0 || v > 0xFFFF) throw new NumberFormatException();
                    out.add(v);
                }
            } catch (NumberFormatException x) {
                throw new IllegalArgumentException("Повреждён код {" + t + "}");
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    public static List<String> tags(String s) {
        List<String> r = new ArrayList<>();
        for (int i = s.indexOf('{'); i >= 0; ) {
            int e = s.indexOf('}', i);
            if (e < 0) break;
            r.add(s.substring(i, e + 1));
            i = s.indexOf('{', e);
        }
        return r;
    }

    /** Текст без кодов {…}. Вызывается для всех 35 тысяч блоков, поэтому без регулярных выражений. */
    public static String plain(String s) {
        int i = s.indexOf('{');
        if (i < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int from = 0;
        while (i >= 0) {
            int e = s.indexOf('}', i);
            if (e < 0) break;
            sb.append(s, from, i);
            from = e + 1;
            i = s.indexOf('{', from);
        }
        return sb.append(s, from, s.length()).toString();
    }

    private TextCodec() {}
}
