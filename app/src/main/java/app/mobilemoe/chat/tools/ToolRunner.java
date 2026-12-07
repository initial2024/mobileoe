package app.mobilemoe.chat.tools;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs a tool call with a time limit. Never throws: failures come back as "ERROR: ..." text. */
public final class ToolRunner {
    private ToolRunner() {}

    private static final int MAX_RESULT_CHARS = 2000;

    public static String run(final ToolRegistry registry, final ToolCall call, long timeoutMs) {
        if (call == null) return "ERROR: no tool call";
        if (call.error != null) return "ERROR: " + call.error;
        final Tool tool = registry.get(call.name);
        if (tool == null) return "ERROR: unknown tool '" + call.name + "'. Available tools: " + registry.names();
        final FutureTask<String> task = new FutureTask<>(new Callable<String>() {
            @Override public String call() throws Exception { return tool.run(call.arguments); }
        });
        Thread th = new Thread(task, "tool-" + call.name);
        th.setDaemon(true);
        th.start();
        try {
            String r = task.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (r == null) r = "";
            if (r.length() > MAX_RESULT_CHARS) r = r.substring(0, MAX_RESULT_CHARS) + "... (cut)";
            return r;
        } catch (TimeoutException e) {
            task.cancel(true);
            return "ERROR: the tool took too long";
        } catch (ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            String m = c.getMessage();
            return "ERROR: " + (m == null || m.isEmpty() ? c.getClass().getSimpleName() : m);
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            return "ERROR: interrupted";
        }
    }

    /** The text of the synthetic user message that hands the result back to the model. */
    public static String resultMessage(ToolCall call, String result) {
        return "Tool result (" + call.name + "):\n" + result + "\n\nUse this result to answer my previous question.";
    }
}
