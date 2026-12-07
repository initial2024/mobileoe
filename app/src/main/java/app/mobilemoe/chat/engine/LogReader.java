package app.mobilemoe.chat.engine;

import java.util.List;

/** Source of logcat lines (threadtime + epoch format). Injected so the engine stays testable. */
public interface LogReader {
    /** @param sinceMs wall clock time (ms) when the run started; implementations may use it to limit output */
    List<String> read(long sinceMs);
}
