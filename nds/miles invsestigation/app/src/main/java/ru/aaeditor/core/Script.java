package ru.aaeditor.core;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Один скрипт « TPS» из spt.bin: набор секций, слова u16 закрыты XOR 0x55AA. */
final class Script {
    static final int KEY = 0x55AA;

    static final class Block {
        String id;
        int section, ordinal, start, end; // границы в словах внутри секции
        int speaker = -1, plate = -1;
        boolean dialogue; // реплика в окне диалога, иначе строка списка
        boolean auto;     // закрывается сама, без нажатия (команда 104)
        int speed = Timing.DEFAULT; // темп печати, доставшийся от предыдущего текста
        String text;
        int clean; // исходный текст: 0 — не проверяли, 1 — без замечаний, 2 — есть замечания
        String norm; // для поиска, считается один раз
    }

    final int index;
    final byte[] raw;
    final int[] sectionOffset, sectionWords;
    final List<Block> blocks = new ArrayList<>();
    /** Уникальные данные секций по смещению: несколько секций могут ссылаться на одни данные. */
    private final TreeMap<Integer, Integer> owners = new TreeMap<>();

    static boolean isScript(byte[] b) {
        return b.length >= 12 && b[0] == ' ' && b[1] == 'T' && b[2] == 'P' && b[3] == 'S';
    }

    Script(int index, byte[] raw) {
        this.index = index;
        this.raw = raw;
        int n = Rom.u16(raw, 6);
        sectionOffset = new int[n];
        sectionWords = new int[n];
        if (12 + n * 8 > raw.length) throw new IllegalArgumentException("Повреждён скрипт " + index);
        for (int i = 0; i < n; i++) {
            sectionOffset[i] = Rom.u16(raw, 12 + i * 8);
            sectionWords[i] = Rom.u16(raw, 14 + i * 8);
            if (!owners.containsKey(sectionOffset[i])) owners.put(sectionOffset[i], i);
            else if (sectionWords[owners.get(sectionOffset[i])] != sectionWords[i])
                throw new IllegalArgumentException("Неизвестная раскладка скрипта " + index);
        }
        int p = 12 + n * 8;
        for (Map.Entry<Integer, Integer> e : owners.entrySet()) {
            if (e.getKey() != p) throw new IllegalArgumentException("Неизвестная раскладка скрипта " + index);
            p += sectionWords[e.getValue()] * 2 + 2;
        }
        if (p != raw.length) throw new IllegalArgumentException("Неизвестная раскладка скрипта " + index);
        for (int s = 0; s < n; s++) if (owners.get(sectionOffset[s]) == s) scan(s);
    }

    private int word(int s, int i) { return Rom.u16(raw, sectionOffset[s] + i * 2) ^ KEY; }

    /** Слова секции без шифра. */
    int[] words(int s) {
        int[] r = new int[sectionWords[s]];
        for (int i = 0; i < r.length; i++) r[i] = word(s, i);
        return r;
    }

    private void scan(int s) {
        int n = sectionWords[s], ord = 0, start = 0, speaker = -1, plate = -1, speed = Timing.DEFAULT, before = speed;
        boolean text = false;
        for (int i = 0; i <= n; ) {
            int w = i < n ? word(s, i) : 0xE100;
            if (i == n || Opcodes.isBreak(w)) {
                if (text) {
                    Block b = new Block();
                    b.section = s; b.ordinal = ord; b.id = index + "." + s + "." + ord++;
                    b.start = start; b.end = i; b.speaker = speaker; b.plate = plate;
                    b.dialogue = w != 0xE106;
                    b.auto = w == 0xE104;
                    b.speed = before;
                    int[] ws = new int[i - start];
                    for (int k = 0; k < ws.length; k++) ws[k] = word(s, start + k);
                    b.text = TextCodec.decode(ws);
                    blocks.add(b);
                }
                if (i == n) break;
                text = false;
                int a = Math.min(Opcodes.args(w), n - i - 1);
                if (w == 0xE101 && a >= 2) { speaker = word(s, i + 1); plate = word(s, i + 2); }
                i += 1 + a;
                start = i;
                before = speed;
            } else if (Opcodes.isCommand(w)) {
                if (w == 0xE107 && i + 1 < n) speed = word(s, i + 1);
                i = Math.min(n, i + 1 + Opcodes.args(w));
            } else {
                text = true;
                i++;
            }
        }
    }

    /** Показание допроса и секции, куда ведут «Надавить» и «Предъявить». */
    static final class Statement {
        int statement, press, present;
        final java.util.TreeSet<Integer> evidence = new java.util.TreeSet<>();
    }

    /** Команда 11F: номер, показание, надавить, предъявить. Команда 1DF: секция и верная улика. */
    List<Statement> statements() {
        TreeMap<Integer, Statement> r = new TreeMap<>();
        Map<Integer, java.util.TreeSet<Integer>> proof = new java.util.HashMap<>();
        int n = sectionOffset.length;
        for (int s = 0; s < n; s++) {
            if (owners.get(sectionOffset[s]) != s) continue;
            for (int i = 0; i < sectionWords[s]; ) {
                int w = word(s, i), a = Opcodes.isCommand(w) ? Opcodes.args(w) : 0;
                if (i + a < sectionWords[s]) {
                    if (w == 0xE11F && a >= 4 && word(s, i + 2) < n) {
                        Statement x = r.get(word(s, i + 2));
                        // показание меняется после «Надавить» — важен последний, самый полный вариант
                        if (x == null) r.put(word(s, i + 2), x = new Statement());
                        x.statement = word(s, i + 2); x.press = word(s, i + 3); x.present = word(s, i + 4);
                    } else if (w == 0xE1DF && a >= 2) {
                        if (!proof.containsKey(word(s, i + 1))) proof.put(word(s, i + 1), new java.util.TreeSet<Integer>());
                        proof.get(word(s, i + 1)).add(word(s, i + 2));
                    }
                }
                i += 1 + a;
            }
        }
        for (Statement x : r.values()) if (proof.containsKey(x.present)) for (int item : proof.get(x.present)) if (reply(x.present, item) >= 0) x.evidence.add(item);
        return new ArrayList<>(r.values());
    }

    /**
     * Секция с ответом на улику, предъявленную в секции s. Команда 11B: улика, секция.
     * Если такие команды есть, но улики среди них нет, игра даёт общий ответ со штрафом: вернётся −1.
     */
    int reply(int s, int item) {
        if (s >= sectionOffset.length) return -1;
        boolean any = false;
        for (int i = 0; i + 2 < sectionWords[s]; ) {
            int w = word(s, i);
            if (w == 0xE11B) { any = true; if (word(s, i + 1) == item) return word(s, i + 2); }
            i += 1 + (Opcodes.isCommand(w) ? Opcodes.args(w) : 0);
        }
        return any ? -1 : s;
    }

    /** Собирает скрипт с заменёнными блоками. Без правок результат байт в байт равен исходному. */
    byte[] rebuild(Map<String, String> edits) {
        int n = sectionOffset.length;
        ByteArrayOutputStream body = new ByteArrayOutputStream(raw.length + 256);
        int[] off = new int[n], words = new int[n];
        int base = 12 + n * 8, max = 0;
        Map<Integer, Integer> newOff = new TreeMap<>(), newLen = new TreeMap<>();
        for (Map.Entry<Integer, Integer> e : owners.entrySet()) {
            int s = e.getValue(), at = base + body.size(), pos = 0;
            for (Block b : blocks) {
                if (b.section != s) continue;
                String t = edits.get(b.id);
                if (t == null) continue;
                for (; pos < b.start; pos++) put(body, word(s, pos));
                for (int w : TextCodec.encode(t)) put(body, w);
                pos = b.end;
            }
            for (; pos < sectionWords[s]; pos++) put(body, word(s, pos));
            int len = (base + body.size() - at) / 2;
            put(body, Rom.u16(raw, sectionOffset[s] + sectionWords[s] * 2) ^ KEY);
            if (at > 0xFFFF || len > 0xFFFF)
                throw new IllegalArgumentException("Сцена " + index + ": слишком много текста, секция не помещается в 64 КБ. Сократите правки в этой сцене.");
            newOff.put(e.getKey(), at);
            newLen.put(e.getKey(), len);
        }
        for (int i = 0; i < n; i++) {
            off[i] = newOff.get(sectionOffset[i]);
            words[i] = newLen.get(sectionOffset[i]);
            max = Math.max(max, words[i]);
        }
        byte[] out = new byte[base + body.size()];
        System.arraycopy(raw, 0, out, 0, base);
        Rom.put16(out, 8, max);
        for (int i = 0; i < n; i++) {
            Rom.put16(out, 12 + i * 8, off[i]);
            Rom.put16(out, 14 + i * 8, words[i]);
        }
        byte[] bd = body.toByteArray();
        System.arraycopy(bd, 0, out, base, bd.length);
        return out;
    }

    private static void put(ByteArrayOutputStream o, int w) {
        w ^= KEY;
        o.write(w & 0xFF);
        o.write(w >> 8);
    }
}
