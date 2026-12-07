package app.mobilemoe.chat.engine;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Speed numbers parsed from the runner's "PyTorchObserver {json}" log line. Pure Java. */
public final class RunStats {
    public int promptTokens;
    public int generatedTokens;
    public double loadSec = -1;
    public double ttftSec = -1;
    public double prefillTps;
    public double decodeTps;

    /**
     * @param s text starting at or containing the json object
     * @param notBeforeMs ignore stats whose inference started clearly before this wall-clock time (0 = no check)
     * @return stats, or null if the line is not a valid / current report
     */
    public static RunStats parseObserver(String s, long notBeforeMs) {
        if (s == null) return null;
        long pt = num(s, "prompt_tokens");
        long gt = num(s, "generated_tokens");
        long inferStart = num(s, "inference_start_ms");
        long inferEnd = num(s, "inference_end_ms");
        long evalEnd = num(s, "prompt_eval_end_ms");
        long first = num(s, "first_token_ms");
        long loadStart = num(s, "model_load_start_ms");
        long loadEnd = num(s, "model_load_end_ms");
        long scaleL = num(s, "SCALING_FACTOR_UNITS_PER_SECOND");
        if (pt < 0 || gt < 0 || inferStart < 0 || inferEnd < 0) return null;
        if (notBeforeMs > 0 && inferStart + 2000 < notBeforeMs) return null;
        double scale = scaleL > 0 ? (double) scaleL : 1000.0;

        RunStats r = new RunStats();
        r.promptTokens = (int) pt;
        r.generatedTokens = (int) gt;
        if (loadStart >= 0 && loadEnd >= loadStart) r.loadSec = (loadEnd - loadStart) / scale;
        if (first >= inferStart) r.ttftSec = (first - inferStart) / scale;
        if (evalEnd >= inferStart) {
            double prefill = (evalEnd - inferStart) / scale;
            if (prefill > 0) r.prefillTps = pt / prefill;
        }
        if (evalEnd >= 0 && inferEnd >= evalEnd) {
            double decode = (inferEnd - evalEnd) / scale;
            if (decode > 0) r.decodeTps = gt / decode;
        }
        return r;
    }

    private static long num(String s, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(s);
        if (m.find()) {
            try { return Long.parseLong(m.group(1)); } catch (NumberFormatException ignored) { }
        }
        return -1;
    }

    /** e.g. "prefill 85.2 tok/s | decode 31.4 tok/s | 128 tokens | load 1.9 s" */
    public String summary() {
        StringBuilder b = new StringBuilder();
        if (prefillTps > 0) b.append(String.format(Locale.US, "prefill %.1f tok/s", prefillTps));
        if (decodeTps > 0) {
            if (b.length() > 0) b.append(" \u00b7 ");
            b.append(String.format(Locale.US, "decode %.1f tok/s", decodeTps));
        }
        if (b.length() > 0) b.append(" \u00b7 ");
        b.append(generatedTokens).append(" tok");
        if (loadSec >= 0) b.append(String.format(Locale.US, " \u00b7 load %.1f s", loadSec));
        return b.toString();
    }
}
