package app.mobilemoe.chat.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts the runner's stats line and error lines from a logcat dump taken with
 * "-v threadtime -v epoch". llama_main sends ET_LOG output to logcat, not to stdout/stderr.
 */
public final class LogParser {
    private LogParser() {}

    public static final class Info {
        public RunStats stats;
        public final List<String> errors = new ArrayList<>();
    }

    private static final Pattern LINE =
            Pattern.compile("^\\s*(\\d+)\\.(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+(.*?)\\s*:\\s(.*)$");

    /**
     * @param sinceMs wall clock time (ms) when the run started
     * @param pid process id of the runner, or 0 if unknown
     */
    public static Info parse(List<String> lines, long sinceMs, long pid) {
        Info info = new Info();
        if (lines == null) return info;
        for (String line : lines) {
            if (line == null) continue;
            long ts = -1;
            long linePid = -1;
            char prio = '?';
            String tag = "";
            String msg = line;
            Matcher m = LINE.matcher(line);
            if (m.matches()) {
                try {
                    long sec = Long.parseLong(m.group(1));
                    StringBuilder frac = new StringBuilder(m.group(2));
                    while (frac.length() < 3) frac.append('0');
                    ts = sec * 1000 + Long.parseLong(frac.substring(0, 3));
                    linePid = Long.parseLong(m.group(3));
                } catch (NumberFormatException e) {
                    ts = -1;
                    linePid = -1;
                }
                prio = m.group(5).charAt(0);
                tag = m.group(6);
                msg = m.group(7);
            }
            if (ts >= 0 && sinceMs > 0 && ts + 1000 < sinceMs) continue;     // older than this run
            if (pid > 0 && linePid > 0 && linePid != pid) continue;           // another process
            int k = msg.indexOf("PyTorchObserver");
            if (k >= 0) {
                RunStats s = RunStats.parseObserver(msg.substring(k), sinceMs);
                if (s != null) info.stats = s;                                // keep the last valid one
                continue;
            }
            if (prio == 'E' || prio == 'F') {
                if ((pid > 0 && linePid == pid) || isRunnerTag(tag) || msg.contains("Fatal signal")) {
                    info.errors.add(msg.trim());
                }
            }
        }
        return info;
    }

    private static boolean isRunnerTag(String tag) {
        String t = tag.trim().toLowerCase(java.util.Locale.ROOT);
        return t.equals("et") || t.contains("executorch") || t.equals("tokenizers")
                || t.equals("libc") || t.equals("debug") || t.equals("llama_main");
    }
}
