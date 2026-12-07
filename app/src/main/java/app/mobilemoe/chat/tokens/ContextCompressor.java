package app.mobilemoe.chat.tokens;

import java.util.ArrayList;
import java.util.List;

/**
 * One-click context compression: older messages are folded into a short summary that is sent as
 * part of the system block, so the conversation can go on without the window overflowing.
 *
 * Two modes: with the model, summaryPrompt() builds the prompt for one extra llama_main run; without
 * inference, quickDigest() builds a digest locally. The caller marks the folded messages and stores
 * the summary. Pure Java.
 */
public final class ContextCompressor {
    private ContextCompressor() {}

    public static final String SUMMARY_SYSTEM = "You write compact, faithful summaries of conversations.";

    public static final class Plan {
        /** How many of the oldest turns to fold. */
        public final int foldCount;
        public final int tokensBefore;
        /** Upper estimate of the prompt size after folding. */
        public final int tokensAfter;
        /** max_new_tokens to use for the summarising run. */
        public final int summaryMaxTokens;

        Plan(int foldCount, int tokensBefore, int tokensAfter, int summaryMaxTokens) {
            this.foldCount = foldCount;
            this.tokensBefore = tokensBefore;
            this.tokensAfter = tokensAfter;
            this.summaryMaxTokens = summaryMaxTokens;
        }

        /** false when there is too little history to be worth folding. */
        public boolean worthIt() { return foldCount >= 2; }
    }

    /**
     * @param turns the messages that are currently sent, oldest first
     * @param keepLast how many of the newest turns stay verbatim (at least 2); the kept part always starts with a user turn
     */
    public static Plan plan(PromptFormat f, String systemPrompt, String extraSystem, String existingSummary,
                            List<Turn> turns, int ctxTokens, int maxNewTokens, int keepLast, TokenCounter counter) {
        ContextUsage before = ContextUsage.compute(f, systemPrompt, extraSystem, existingSummary, turns, "", "",
                ctxTokens, maxNewTokens, counter);
        TokenCounter tc = counter == null ? SIMPLE : counter;
        int keep = Math.max(2, keepLast);
        int foldCount = turns.size() - keep;
        while (foldCount > 0 && !turns.get(foldCount).user) foldCount--;
        if (foldCount < 2) return new Plan(0, before.prompt(), before.prompt(), 0);

        int foldedTokens = 0;
        for (int i = 0; i < foldCount; i++) foldedTokens += turnTokens(f, turns.get(i), tc);
        String old = existingSummary == null ? "" : existingSummary.trim();
        int oldTokens = old.isEmpty() ? 0 : tc.count(ContextUsage.SUMMARY_HEADER + old);
        int summaryMax = Math.max(80, Math.min(400, foldedTokens / 4 + oldTokens / 2));
        int after = Math.max(0, before.prompt() - foldedTokens - oldTokens + summaryMax + tc.count(ContextUsage.SUMMARY_HEADER));
        return new Plan(foldCount, before.prompt(), after, summaryMax);
    }

    /** true when the window is filled at least thresholdPercent and folding is possible. */
    public static boolean shouldCompress(ContextUsage usage, int thresholdPercent, Plan plan) {
        return plan.worthIt() && usage.fraction() * 100 >= thresholdPercent;
    }

    /**
     * The prompt for the summarising run. The transcript is shortened (middle of long messages,
     * then the oldest messages) until it fits the window.
     */
    public static String summaryPrompt(PromptFormat f, String existingSummary, List<Turn> folded,
                                       int ctxTokens, int summaryMaxTokens, TokenCounter counter) {
        TokenCounter tc = counter == null ? SIMPLE : counter;
        int words = Math.max(40, (int) (summaryMaxTokens * 0.7));
        String instruction = "Summarize the conversation below so that the summary can replace the original messages "
                + "as context for the rest of the chat. Keep names, numbers, decisions, user preferences, code "
                + "identifiers and unanswered questions. Do not invent anything. Use at most " + words
                + " words, in the same language as the conversation. Output only the summary.";
        int budget = Math.max(200, ctxTokens - summaryMaxTokens - 120 - tc.count(instruction));
        String old = existingSummary == null ? "" : existingSummary.trim();
        int cap = 3000;
        int start = 0;
        String transcript = transcript(old, folded, start, cap);
        while (tc.count(transcript) > budget) {
            if (cap > 60) cap = Math.max(60, cap * 3 / 4);
            else if (start < folded.size() - 2) start++;
            else break;
            transcript = transcript(old, folded, start, cap);
        }
        return f.bos + f.system(SUMMARY_SYSTEM) + f.user(instruction + "\n\n" + transcript) + f.generationPrefix;
    }

    private static String transcript(String old, List<Turn> folded, int start, int cap) {
        StringBuilder b = new StringBuilder();
        if (!old.isEmpty()) b.append("[Earlier summary]\n").append(trimMiddle(old, Math.max(cap, 600))).append("\n\n");
        b.append("[Conversation]\n");
        if (start > 0) b.append("(older messages omitted)\n");
        for (int i = start; i < folded.size(); i++) {
            Turn t = folded.get(i);
            b.append(t.user ? "User: " : "Assistant: ").append(trimMiddle(t.text.trim(), cap));
            if (!t.attachments.isEmpty()) b.append("\n[attachments: ").append(trimMiddle(t.attachments.trim(), Math.max(40, cap / 3))).append(']');
            b.append('\n');
        }
        return b.toString();
    }

    /** Local digest without inference: one short line per folded message; the oldest lines go first if it is too long. */
    public static String quickDigest(String existingSummary, List<Turn> folded, int maxChars) {
        List<String> lines = new ArrayList<>();
        String old = existingSummary == null ? "" : existingSummary.trim();
        if (!old.isEmpty()) for (String l : old.split("\n")) if (!l.trim().isEmpty()) lines.add(l.trim());
        for (Turn t : folded) {
            String s = firstSentence(t.text.trim(), 140);
            if (s.isEmpty()) continue;
            lines.add((t.user ? "User: " : "Assistant: ") + s);
        }
        int total = 0;
        for (String l : lines) total += l.length() + 1;
        while (total > maxChars && lines.size() > 1) total -= lines.remove(0).length() + 1;
        StringBuilder b = new StringBuilder();
        for (String l : lines) {
            if (b.length() > 0) b.append('\n');
            b.append(l);
        }
        return b.toString();
    }

    /** Cleans the model's answer to the summarising prompt; "" if nothing usable is left. */
    public static String cleanSummary(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("(?s)^```[a-zA-Z]*\\s*(.*?)\\s*```$", "$1").trim();
        s = s.replaceFirst("(?i)^(summary( of the (conversation|chat))?|assistant)\\s*[:\\-]\\s*", "");
        s = s.replaceAll("\\n{3,}", "\n\n").trim();
        if (s.length() > 3000) s = s.substring(0, 3000).trim();
        return s;
    }

    private static int turnTokens(PromptFormat f, Turn t, TokenCounter tc) {
        String body = t.text.trim();
        return tc.count(t.user ? f.user(body) : f.assistant(body)) + (t.attachments.isEmpty() ? 0 : tc.count(t.attachments));
    }

    static String firstSentence(String text, int max) {
        String line = text;
        int nl = line.indexOf('\n');
        if (nl >= 0) line = line.substring(0, nl);
        line = line.trim();
        int cut = -1;
        for (int i = 0; i < line.length() && i < max; i++) {
            char ch = line.charAt(i);
            if (ch == '.' || ch == '!' || ch == '?' || ch == '\u3002' || ch == '\uff01' || ch == '\uff1f') { cut = i + 1; break; }
        }
        if (cut > 0) return line.substring(0, cut);
        if (line.length() <= max) return line;
        return safeSubstring(line, max) + "...";
    }

    static String trimMiddle(String s, int cap) {
        if (s.length() <= cap) return s;
        int head = cap * 6 / 10;
        int tail = cap - head;
        if (head > 0 && Character.isHighSurrogate(s.charAt(head - 1))) head--;
        int tailStart = s.length() - tail;
        if (tailStart < s.length() && Character.isLowSurrogate(s.charAt(tailStart))) tailStart++;
        return s.substring(0, head) + " [...] " + s.substring(tailStart);
    }

    private static String safeSubstring(String s, int to) {
        int end = Math.min(to, s.length());
        if (end > 0 && end < s.length() && Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end);
    }

    private static final TokenCounter SIMPLE = new TokenCounter() {
        @Override public int count(String text) { return text == null ? 0 : (int) Math.ceil(text.length() * 0.35); }
    };
}
