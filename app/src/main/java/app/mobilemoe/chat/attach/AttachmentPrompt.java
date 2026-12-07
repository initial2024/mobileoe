package app.mobilemoe.chat.attach;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import app.mobilemoe.chat.tokens.TokenCounter;

/**
 * Puts the text of attachments into the user message within a token budget. The budget is shared
 * fairly: short files keep all their text, long ones split what is left and are cut in the middle
 * (head and tail are kept). Pure Java.
 */
public final class AttachmentPrompt {
    private AttachmentPrompt() {}

    private static final int HEADER_TOKENS = 30;

    /** Used when the caller has no counter: roughly 3.3 ASCII characters per token. */
    private static final TokenCounter SIMPLE = new TokenCounter() {
        @Override public int count(String text) { return text == null ? 0 : (int) Math.ceil(text.length() * 0.35); }
    };

    public static final class Item {
        public final String name;
        public final String kind;
        public final String text;
        /** Characters in the original (before the extractor's own cap), for the header line. */
        public final int totalChars;
        public final boolean extractionShortened;

        public Item(String name, String kind, String text, int totalChars) {
            this(name, kind, text, totalChars, false);
        }

        public Item(String name, String kind, String text, int totalChars, boolean extractionShortened) {
            this.name = name == null || name.isEmpty() ? "file" : name;
            this.kind = kind == null ? "text" : kind;
            this.text = text == null ? "" : text;
            this.totalChars = Math.max(totalChars, this.text.length());
            this.extractionShortened = extractionShortened;
        }
    }

    public static final class Prepared {
        public final String text;
        public final boolean shortened;

        Prepared(String text, boolean shortened) {
            this.text = text;
            this.shortened = shortened;
        }
    }

    /** @return the attachment block ("" if there are no items) */
    public static String build(List<Item> items, int tokenBudget, TokenCounter counter) {
        return prepare(items, tokenBudget, counter).text;
    }

    /** Reports both budget cuts and earlier extraction cuts in the supplied files. */
    public static Prepared prepare(List<Item> items, int tokenBudget, TokenCounter counter) {
        if (items == null || items.isEmpty()) return new Prepared("", false);
        TokenCounter tc = counter == null ? SIMPLE : counter;
        final int n = items.size();
        final int[] cost = new int[n];
        for (int i = 0; i < n; i++) cost[i] = tc.count(items.get(i).text);
        int budget = Math.max(60 * n, tokenBudget - n * HEADER_TOKENS);

        // water-filling: small items take what they need, big ones share the rest
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) order.add(i);
        Collections.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) { return Integer.compare(cost[a], cost[b]); }
        });
        int[] alloc = new int[n];
        int remaining = budget;
        int left = n;
        for (int idx : order) {
            int share = remaining / left;
            alloc[idx] = Math.min(cost[idx], share);
            remaining -= alloc[idx];
            left--;
        }

        StringBuilder b = new StringBuilder();
        boolean shortened = false;
        for (int i = 0; i < n; i++) {
            Item it = items.get(i);
            String body = it.text;
            boolean cut = false;
            if (cost[i] > alloc[i] && cost[i] > 0) {
                int chars = (int) ((long) body.length() * alloc[i] / cost[i]);
                body = headTail(body, Math.max(40, chars));
                cut = true;
            }
            if (b.length() > 0) b.append("\n\n");
            b.append("[Attachment ").append(i + 1).append(": ").append(it.name).append(" (").append(it.kind).append(", ")
                    .append(it.totalChars).append(" chars");
            if (cut || it.extractionShortened || it.totalChars > it.text.length()) {
                b.append(", shortened");
                shortened = true;
            }
            b.append(")]\n").append(body).append("\n[End of attachment ").append(i + 1).append(']');
        }
        return new Prepared(b.toString(), shortened);
    }

    /** Attachment block followed by the user's own text (or a default request if that is empty). */
    public static String compose(String attachmentsBlock, String userText) {
        String u = userText == null ? "" : userText.trim();
        if (attachmentsBlock == null || attachmentsBlock.isEmpty()) return u;
        if (u.isEmpty()) u = "Please read the attachment(s) above and summarize them.";
        return attachmentsBlock + "\n\n" + u;
    }

    /** Keeps the first 70 % and the last 30 % of the allowed length. */
    static String headTail(String s, int maxChars) {
        if (s.length() <= maxChars) return s;
        int head = maxChars * 7 / 10;
        int tail = maxChars - head;
        if (head > 0 && Character.isHighSurrogate(s.charAt(head - 1))) head--;
        int tailStart = s.length() - tail;
        if (tailStart < s.length() && Character.isLowSurrogate(s.charAt(tailStart))) tailStart++;
        int omitted = tailStart - head;
        return s.substring(0, head) + "\n[... " + omitted + " characters omitted ...]\n" + s.substring(tailStart);
    }
}
