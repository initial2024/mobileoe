package app.mobilemoe.chat.engine;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Dumps this app's own logcat (an app can only read its own uid's log lines, and the runner is a
 * child process with the same uid). Best effort: any failure just returns what was read so far.
 */
public final class LogcatReader implements LogReader {
    @Override
    public List<String> read(long sinceMs) {
        ArrayDeque<String> lines = new ArrayDeque<>();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/logcat", "-d", "-v", "threadtime", "-v", "epoch");
            pb.redirectErrorStream(true);
            p = pb.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                lines.addLast(line);
                if (lines.size() > 6000) lines.removeFirst();
            }
            p.waitFor(2, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
            // best effort only
        } finally {
            if (p != null) p.destroy();
        }
        return new ArrayList<>(lines);
    }
}
