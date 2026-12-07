package app.mobilemoe.chat.tokens;

import java.util.ArrayList;
import java.util.List;

/**
 * How full the context window would be if the conversation were sent now: a breakdown by part,
 * the share of the window, and a warning level. Pure Java.
 */
public final class ContextUsage {
    public static final String SUMMARY_HEADER = "Summary of the earlier conversation:\n";

    public enum Level { OK, WARN, FULL }

    public static final class Row {
        public final String key;
        public final int tokens;

        Row(String key, int tokens) {
            this.key = key;
            this.tokens = tokens;
        }

        public String label(boolean chinese) { return ContextUsage.label(key, chinese); }
    }

    /** Context window size in tokens. */
    public final int limit;
    public final int system;
    public final int summary;
    public final int history;
    public final int attachments;
    public final int input;
    public final int overhead;
    /** Tokens reserved for the reply (max new tokens). */
    public final int reserve;

    private ContextUsage(int limit, int system, int summary, int history, int attachments, int input, int overhead, int reserve) {
        this.limit = limit;
        this.system = system;
        this.summary = summary;
        this.history = history;
        this.attachments = attachments;
        this.input = input;
        this.overhead = overhead;
        this.reserve = reserve;
    }

    /** Estimated size of the prompt itself. */
    public int prompt() { return system + summary + history + attachments + input + overhead; }

    /** The prompt displayed in the composer. A blank chat has no submitted or drafted turn. */
    public int displayedPrompt() {
        return summary == 0 && history == 0 && attachments == 0 && input == 0 ? 0 : prompt();
    }

    public double displayedFraction() { return limit <= 0 ? 0 : (double) displayedPrompt() / limit; }

    public int displayedPercent() { return (int) Math.round(displayedFraction() * 100); }

    /** Prompt plus the reserve for the reply. */
    public int total() { return prompt() + reserve; }

    public int free() { return Math.max(0, limit - total()); }

    /** total() / limit; 1.0 = exactly full, above 1.0 = older turns will be dropped from the prompt. */
    public double fraction() { return limit <= 0 ? 0 : (double) total() / limit; }

    public int percent() { return (int) Math.round(fraction() * 100); }

    public Level level(int warnPercent) {
        double f = fraction();
        if (f >= 1.0) return Level.FULL;
        if (f * 100 >= warnPercent) return Level.WARN;
        return Level.OK;
    }

    /** Parts that are not empty, plus the reserve, in display order. */
    public List<Row> rows() {
        List<Row> r = new ArrayList<>();
        if (system > 0) r.add(new Row("system", system));
        if (summary > 0) r.add(new Row("summary", summary));
        if (history > 0) r.add(new Row("history", history));
        if (attachments > 0) r.add(new Row("attachments", attachments));
        if (input > 0) r.add(new Row("input", input));
        if (overhead > 0) r.add(new Row("overhead", overhead));
        r.add(new Row("reserve", reserve));
        return r;
    }

    public static String label(String key, boolean chinese) {
        switch (key) {
            case "system": return chinese ? "系统提示" : "System prompt";
            case "summary": return chinese ? "早先摘要" : "Summary";
            case "history": return chinese ? "对话历史" : "History";
            case "attachments": return chinese ? "附件" : "Attachments";
            case "input": return chinese ? "当前输入" : "Input";
            case "overhead": return chinese ? "模板开销" : "Template";
            case "reserve": return chinese ? "预留给回复" : "Reply reserve";
            default: return key;
        }
    }

    /**
     * @param extraSystem extra system text such as the tool instructions, may be empty
     * @param turns the messages that will be sent (folded and error messages must already be left out)
     * @param pendingAttachments attachment block of the message being typed, may be empty
     * @param pendingInput text typed but not sent yet, may be empty
     * @param counter token estimator, null = about 3.3 ASCII characters per token
     */
    public static ContextUsage compute(PromptFormat f, String systemPrompt, String extraSystem, String summary,
                                       List<Turn> turns, String pendingAttachments, String pendingInput,
                                       int ctxTokens, int maxNewTokens, TokenCounter counter) {
        TokenCounter tc = counter == null ? SIMPLE : counter;
        String sys = join(systemPrompt, extraSystem);
        String sum = summary == null ? "" : summary.trim();
        int systemTokens = tc.count(f.bos) + (sys.isEmpty() ? 0 : tc.count(f.system(sys)));
        int summaryTokens = 0;
        if (!sum.isEmpty()) {
            summaryTokens = tc.count(SUMMARY_HEADER + sum);
            if (sys.isEmpty()) summaryTokens += tc.count(f.system(""));
        }
        int historyTokens = 0;
        int attachmentTokens = 0;
        for (Turn t : turns) {
            String body = t.text.trim();
            historyTokens += tc.count(t.user ? f.user(body) : f.assistant(body));
            if (!t.attachments.isEmpty()) attachmentTokens += tc.count(t.attachments);
        }
        String att = pendingAttachments == null ? "" : pendingAttachments.trim();
        String inp = pendingInput == null ? "" : pendingInput.trim();
        if (!att.isEmpty()) attachmentTokens += tc.count(att);
        int inputTokens = (att.isEmpty() && inp.isEmpty()) ? 0 : tc.count(f.user(inp));
        int overheadTokens = tc.count(f.generationPrefix);
        return new ContextUsage(ctxTokens, systemTokens, summaryTokens, historyTokens, attachmentTokens,
                inputTokens, overheadTokens, Math.max(0, maxNewTokens));
    }

    /** System prompt and extra system text as one block ("" if both are empty). */
    public static String join(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        if (x.isEmpty()) return y;
        if (y.isEmpty()) return x;
        return x + "\n\n" + y;
    }

    private static final TokenCounter SIMPLE = new TokenCounter() {
        @Override public int count(String text) { return text == null ? 0 : (int) Math.ceil(text.length() * 0.35); }
    };
}
