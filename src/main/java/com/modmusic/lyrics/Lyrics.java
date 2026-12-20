package com.modmusic.lyrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Текст песни с таймингами. Поддерживает обычный LRC ([mm:ss.xx] строка) и расширенный LRC с
 * таймингом слов ([mm:ss.xx] &lt;mm:ss.xx&gt;слово &lt;mm:ss.xx&gt;слово) — для настоящего караоке.
 */
public final class Lyrics {
    public record Word(long timeMs, String text) {
    }

    public record Line(long timeMs, String text, List<Word> words) {
    }

    private static final Pattern TIME = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern WORD = Pattern.compile("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>");
    private static final Pattern OFFSET = Pattern.compile("\\[offset:\\s*([+-]?\\d+)]", Pattern.CASE_INSENSITIVE);

    public final List<Line> lines;
    public final boolean synced;
    public final String source;

    public Lyrics(List<Line> lines, boolean synced, String source) {
        this.lines = lines;
        this.synced = synced;
        this.source = source;
    }

    public static Lyrics parseLrc(String lrc, String source) {
        List<Line> lines = new ArrayList<>();
        long offset = 0;
        for (String raw : lrc.split("\\r?\\n")) {
            Matcher om = OFFSET.matcher(raw);
            if (om.find()) {
                offset = Long.parseLong(om.group(1));
                continue;
            }
            Matcher m = TIME.matcher(raw);
            List<Long> times = new ArrayList<>();
            int end = 0;
            while (m.find() && m.start() == end) {
                times.add(toMs(m.group(1), m.group(2), m.group(3)));
                end = m.end();
            }
            if (times.isEmpty()) continue;
            String rest = raw.substring(end);
            for (long t : times) {
                lines.add(parseLine(t, rest));
            }
        }
        if (offset != 0) {
            long off = offset;
            lines.replaceAll(l -> new Line(l.timeMs - off, l.text,
                    l.words.stream().map(w -> new Word(w.timeMs - off, w.text)).toList()));
        }
        lines.sort(Comparator.comparingLong(Line::timeMs));
        return new Lyrics(lines, true, source);
    }

    private static Line parseLine(long lineTime, String rest) {
        Matcher wm = WORD.matcher(rest);
        List<Word> words = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        int last = 0;
        long lastTime = -1;
        while (wm.find()) {
            String before = rest.substring(last, wm.start());
            if (lastTime >= 0 && !before.isEmpty()) words.add(new Word(lastTime, before));
            else if (lastTime < 0 && !before.isEmpty()) words.add(new Word(lineTime, before));
            plain.append(before);
            lastTime = toMs(wm.group(1), wm.group(2), wm.group(3));
            last = wm.end();
        }
        String tail = rest.substring(last);
        if (!words.isEmpty() || lastTime >= 0) {
            if (!tail.isEmpty()) words.add(new Word(Math.max(lastTime, lineTime), tail));
        }
        plain.append(tail);
        return new Line(lineTime, plain.toString().trim(), words);
    }

    /** Нерасставленный текст: строки распределяются равномерно по длительности трека */
    public static Lyrics fromPlain(String text, long durationMs, String source) {
        String[] rows = text.split("\\r?\\n");
        List<String> nonEmpty = new ArrayList<>();
        for (String r : rows) if (!r.isBlank()) nonEmpty.add(r.trim());
        List<Line> lines = new ArrayList<>();
        long dur = durationMs > 0 ? durationMs : nonEmpty.size() * 4000L;
        long step = nonEmpty.isEmpty() ? 0 : dur / (nonEmpty.size() + 1);
        for (int i = 0; i < nonEmpty.size(); i++) {
            lines.add(new Line(step * (i + 1) - step / 2, nonEmpty.get(i), List.of()));
        }
        return new Lyrics(lines, false, source);
    }

    private static long toMs(String min, String sec, String frac) {
        long ms = Long.parseLong(min) * 60_000L + Long.parseLong(sec) * 1000L;
        if (frac != null) {
            ms += switch (frac.length()) {
                case 1 -> Long.parseLong(frac) * 100;
                case 2 -> Long.parseLong(frac) * 10;
                default -> Long.parseLong(frac);
            };
        }
        return ms;
    }

    /** Индекс текущей строки или -1 до первой строки */
    public int indexAt(long posMs) {
        int lo = 0, hi = lines.size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= posMs) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    /**
     * Доля «спетой» части строки 0..1 (для подсветки). Если есть тайминги слов — точная,
     * иначе линейно до начала следующей строки.
     */
    public float progress(int idx, long posMs, long trackDurationMs) {
        if (idx < 0 || idx >= lines.size()) return 0;
        Line l = lines.get(idx);
        if (l.text.isEmpty()) return 1;
        long end = idx + 1 < lines.size() ? lines.get(idx + 1).timeMs
                : (trackDurationMs > l.timeMs ? Math.min(trackDurationMs, l.timeMs + 6000) : l.timeMs + 4000);
        if (!l.words.isEmpty()) {
            int total = 0;
            for (Word w : l.words) total += w.text.length();
            int done = 0;
            for (int i = 0; i < l.words.size(); i++) {
                Word w = l.words.get(i);
                long wEnd = i + 1 < l.words.size() ? l.words.get(i + 1).timeMs : end;
                if (posMs >= wEnd) {
                    done += w.text.length();
                } else if (posMs >= w.timeMs) {
                    float f = (float) (posMs - w.timeMs) / Math.max(1, wEnd - w.timeMs);
                    done += Math.round(w.text.length() * Math.min(1, f));
                    break;
                } else {
                    break;
                }
            }
            return total == 0 ? 1 : Math.min(1f, (float) done / total);
        }
        // строке отводим до 90% интервала, чтобы подсветка заканчивалась чуть раньше следующей
        long span = Math.max(500, (long) ((end - l.timeMs) * 0.9));
        return Math.max(0, Math.min(1f, (float) (posMs - l.timeMs) / span));
    }
}
