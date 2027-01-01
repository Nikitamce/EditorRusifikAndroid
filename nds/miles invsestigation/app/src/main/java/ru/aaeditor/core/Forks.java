package ru.aaeditor.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Развилки диалогов: где игрок выбирает и куда ведёт каждый вариант.
 * Итог варианта выведен из команд: 1C1 — штраф в споре, 22E — потеря времени в поединке, 081 — переход.
 */
final class Forks {
    /** ARM9: номер варианта из команды 187 → картинка idlocal.bin, по 4 байта на запись. */
    private static final int CHOICE_TABLE = 0x6241C, CHOICES = 162;
    static final int DUEL_SCRIPT = 453, TOPIC_SCRIPT = 454;

    static final class Option {
        String kind = "";              // pic, text, wait, item, other, place, topic, press, leave
        String label;                  // картинка или номер блока с текстом
        final Set<Integer> items = new TreeSet<>();
        int section, from;             // ответ начинается в этой секции с этого слова
        boolean hint;                  // вариант появляется, когда добыта зацепка
        final List<String> say = new ArrayList<>();
        boolean random;                // игра берёт одну из реплик случайно
        String verdict = "same";       // good, same, bad
        boolean penalty;
        String end = "free";           // again, fork, exam, menu, earlier, part, free
        String next;                   // следующая развилка
    }

    static final class Fork {
        String id, kind, question;     // choice, duel, topics, show, point, deduce, exam
        int scene, section, ask;       // ask — секция, где звучит вопрос
        final List<Option> options = new ArrayList<>();
    }

    private final Script s;
    private final byte[] arm9;
    private final int n;
    private final int[][] words;
    private final Map<Integer, Fork> at = new HashMap<>();
    private final Map<Integer, List<Script.Block>> blocks = new HashMap<>();
    final List<Fork> list = new ArrayList<>();

    Forks(Script s, byte[] arm9) {
        this.s = s; this.arm9 = arm9;
        n = s.sectionOffset.length;
        words = new int[n][];
        for (int i = 0; i < n; i++) words[i] = s.words(i);
        for (Script.Block b : s.blocks) {
            if (!blocks.containsKey(b.section)) blocks.put(b.section, new ArrayList<Script.Block>());
            blocks.get(b.section).add(b);
        }
        for (int i = 0; i < n; i++) find(i);
        exam();
        for (Fork f : list) { for (Option o : f.options) walk(f, o); judge(f); }
    }

    private static int step(int w) { return 1 + (Opcodes.isCommand(w) ? Opcodes.args(w) : 0); }

    private boolean has(int sec, int cmd) {
        for (int i = 0; i < words[sec].length; i += step(words[sec][i])) if (words[sec][i] == cmd) return true;
        return false;
    }

    /** Последняя реплика секции до слова end. */
    private String lastBlock(int sec, int end) {
        String r = null;
        if (blocks.containsKey(sec)) for (Script.Block b : blocks.get(sec)) if (b.start < end) r = b.id;
        return r;
    }

    private Option option(Fork f, String kind, String label, int section, int from) {
        Option o = new Option();
        o.kind = kind; o.label = label; o.section = section; o.from = from;
        if (section >= 0 && section < n) f.options.add(o);
        return o;
    }

    private Fork fork(int sec, String kind) {
        Fork f = new Fork();
        f.scene = s.index; f.section = f.ask = sec; f.kind = kind; f.id = s.index + "." + sec + "." + kind;
        return f;
    }

    private void add(Fork f) {
        if (f.options.isEmpty()) return;
        if (f.question == null) f.question = before(f.section, 0);
        list.add(f);
        if (!at.containsKey(f.section)) at.put(f.section, f);
        if (!at.containsKey(f.ask)) at.put(f.ask, f);
    }

    private void find(int sec) {
        int[] w = words[sec];
        Fork choice = fork(sec, "choice"), duel = fork(sec, "duel"), topics = fork(sec, "topics"), show = fork(sec, "show"), point = fork(sec, "point"), deduce = fork(sec, "deduce");
        int first = w.length, ask = -1, goods = -1;
        for (int i = 0; i < w.length; i += step(w[i])) {
            if (!Opcodes.isCommand(w[i]) || i + step(w[i]) > w.length) continue;
            switch (w[i]) {
                case 0xE187: option(choice, "pic", picture(w[i + 1]), w[i + 2], 0); break;
                case 0xE081: if (ask < 0 && w[i + 1] < n && has(w[i + 1], 0xE185)) ask = w[i + 1]; break;
                case 0xE185: if (ask < 0) ask = sec; break;
                case 0xE200: first = Math.min(first, i); option(duel, "text", DUEL_SCRIPT + "." + (w[i + 2] - 1) + ".0", w[i + 3], 0).hint = w[i + 4] > 0; break;
                case 0xE201: option(duel, "wait", null, w[i + 1], 0); break;
                case 0xE1FD: case 0xE20A: first = Math.min(first, i); option(topics, "topic", TOPIC_SCRIPT + "." + (w[i + 2] - 1) + ".0", w[i + 3], 0); break;
                case 0xE163: first = Math.min(first, i); break;
                case 0xE164: goods = merge(show, w[i + 1], w[i + 2]); first = Math.min(first, i); show.ask = i + 3; break; // ask временно: начало ответа на неверную улику
                case 0xE160: first = Math.min(first, i); break;
                case 0xE161: option(point, "place", null, w[i + 2], 0); break;
                case 0xE162: option(point, "other", null, w[i + 1], 0); break;
                case 0xE16B: first = Math.min(first, i); break;
                case 0xE16C: merge(deduce, w[i + 1], w[i + 3]); break;
                case 0xE16D: option(deduce, "other", null, w[i + 1], 0); break;
                case 0xE16E: option(deduce, "leave", null, w[i + 1], 0); break;
                default:
            }
        }
        if (!choice.options.isEmpty()) {
            choice.ask = ask < 0 ? sec : ask;
            choice.question = lastBlock(choice.ask, Integer.MAX_VALUE);
            add(choice);
        }
        if (goods >= 0) { option(show, "other", null, sec, show.ask); show.ask = sec; }
        // одно и то же место на картинке может быть отмечено несколькими областями
        for (int i = point.options.size() - 1; i > 0; i--) for (int k = 0; k < i; k++)
            if (point.options.get(i).kind.equals("place") && point.options.get(k).section == point.options.get(i).section) { point.options.remove(i); break; }
        for (Fork f : new Fork[]{duel, show, point, deduce, topics}) { f.question = lastBlock(sec, first); add(f); }
    }

    private int merge(Fork f, int item, int section) {
        for (Option o : f.options) if (o.kind.equals("item") && o.section == section) { o.items.add(item); return section; }
        option(f, "item", null, section, 0).items.add(item);
        return section;
    }

    private String picture(int id) {
        int p = CHOICE_TABLE + (id - 1) * 4;
        return id < 1 || id > CHOICES || p + 4 > arm9.length || Rom.u16(arm9, p + 2) != 0x6002 ? null : "idlocal.bin/" + Rom.u16(arm9, p) + "/0";
    }

    /** Каждое показание допроса — своя развилка. Ответ на неверную улику общий: его секция стоит у показаний без верной улики. */
    private void exam() {
        List<Script.Statement> l = s.statements();
        int wrong = -1;
        for (Script.Statement x : l) if (x.evidence.isEmpty() && x.present > 0 && x.present < n) wrong = x.present;
        for (Script.Statement x : l) {
            Fork f = fork(x.statement, "exam");
            f.question = lastBlock(x.statement, Integer.MAX_VALUE);
            if (f.question == null) continue;
            if (x.press < n && blocks.containsKey(x.press)) option(f, "press", null, x.press, 0);
            for (int item : x.evidence) merge(f, item, s.reply(x.present, item));
            if (wrong >= 0) option(f, "other", null, wrong, 0);
            if (!f.options.isEmpty()) list.add(f);
        }
    }

    /** Вопрос бывает в секции, откуда пришли к развилке. */
    private String before(int sec, int depth) {
        for (int p = 0; p < n; p++) {
            if (p == sec) continue;
            for (int i = 0; i + 1 < words[p].length; i += step(words[p][i])) if (words[p][i] == 0xE081 && words[p][i + 1] == sec) {
                String r = lastBlock(p, i);
                if (r == null && depth < 3) r = before(p, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** Идёт по ответу: первая секция — сами реплики, дальше ищет, чем кончится вариант. */
    private void walk(Fork f, Option o) {
        Set<Integer> seen = new HashSet<>();
        int sec = o.section, from = o.from;
        for (int hop = 0; hop < 40; hop++) {
            boolean inside = hop == 0 && from > 0;
            if (hop > 0) {
                if (sec == f.section || sec == f.ask) { o.end = f.kind.equals("exam") ? "exam" : "again"; return; }
                if (!seen.contains(sec) && sec < f.section && !f.kind.equals("exam") && !f.kind.equals("duel")) { o.end = has(sec, 0xE1FE) ? "menu" : has(sec, 0xE11F) ? "exam" : "earlier"; return; }
            }
            if (!seen.add(sec)) { o.end = "earlier"; return; }
            int to = scan(o, sec, from, hop == 0 || o.say.isEmpty(), inside, 0);
            if (to == -2) {
                if (hop > 0 && o.end.equals("fork")) o.say.clear(); // это уже вопрос следующей развилки
                return;
            }
            if (to < 0 || to >= n) return;
            sec = to; from = 0;
        }
    }

    /** Возвращает секцию перехода, −1 — переход не найден, −2 — конец уже определён. */
    private int scan(Option o, int sec, int from, boolean say, boolean inside, int depth) {
        int[] w = words[sec];
        List<Script.Block> bl = blocks.containsKey(sec) ? blocks.get(sec) : new ArrayList<Script.Block>();
        int b = 0;
        while (b < bl.size() && bl.get(b).start < from) b++;
        for (int i = from; i < w.length; i += step(w[i])) {
            while (b < bl.size() && bl.get(b).end <= i) { if (say) o.say.add(bl.get(b).id); b++; }
            if (!Opcodes.isCommand(w[i]) || i + step(w[i]) > w.length) continue;
            switch (w[i]) {
                case 0xE1C1: case 0xE22E: o.penalty = true; break;
                case 0xE080: if (depth < 3 && w[i + 1] < n) scan(o, w[i + 1], 0, say, false, depth + 1); break;
                case 0xE0B0: // четыре пары «вес, секция»
                    o.random = true;
                    for (int k = 1; k < 8 && depth < 3; k += 2) if (w[i + k] > 0 && w[i + k + 1] < n) scan(o, w[i + k + 1], 0, say, false, depth + 1);
                    break;
                case 0xE121: if (depth == 0) o.end = "exam"; return depth == 0 ? -2 : -1;
                case 0xE081: case 0xE184: return w[i + 1];
                case 0xE145: if (depth == 0) o.end = "part"; return -2;
                case 0xE1FE: if (depth == 0) o.end = "menu"; return -2;
                case 0xE11F: if (depth == 0) o.end = "exam"; return -2;
                case 0xE187: case 0xE185: case 0xE200: case 0xE201: case 0xE163: case 0xE160: case 0xE16B: case 0xE1FD:
                    if (inside || depth > 0) break;
                    if (at.containsKey(sec)) { o.end = "fork"; o.next = at.get(sec).id; }
                    return -2;
                default:
            }
        }
        while (b < bl.size()) { if (say) o.say.add(bl.get(b).id); b++; }
        return -1;
    }

    /** Верный вариант — единственный, что ведёт дальше, когда остальные штрафуют или возвращают к вопросу. */
    private void judge(Fork f) {
        int[] tier = new int[f.options.size()];
        int best = 0, count = 0, lower = 0;
        for (int i = 0; i < tier.length; i++) {
            Option o = f.options.get(i);
            tier[i] = o.penalty ? 0 : o.end.equals("again") ? 1 : o.end.equals("earlier") || o.end.equals("exam") ? 2 : 3;
            best = Math.max(best, tier[i]);
        }
        for (int t : tier) { if (t == best) count++; else lower++; }
        for (int i = 0; i < tier.length; i++) {
            Option o = f.options.get(i);
            boolean good;
            if (f.kind.equals("choice")) good = tier[i] == best && best > 0 && count == 1 && lower > 0;
            else if (f.kind.equals("duel")) good = !o.penalty && lower > 0 && penalized(f);
            else good = o.kind.equals("item") || o.kind.equals("place");
            o.verdict = good ? "good" : o.penalty ? "bad" : f.kind.equals("exam") && o.kind.equals("other") ? "bad" : "same";
        }
    }

    private static boolean penalized(Fork f) { for (Option o : f.options) if (o.penalty) return true; return false; }

    static Map<String, Fork> all(Rom rom) {
        Map<String, Fork> r = new LinkedHashMap<>();
        byte[] a = rom.arm9();
        for (Script s : rom.scripts.values()) if (Bxoj.sceneCase(s.index) > 0) for (Fork f : new Forks(s, a).list) r.put(f.id, f);
        return r;
    }
}
