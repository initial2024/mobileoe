package app.mobilemoe.chat.tokens;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Token estimate that learns from the runner. After every run the real prompt token count is
 * known; this class fits  tokens ~ a * (ASCII chars) + b * (other chars)  to those observations
 * (decayed least squares, regularised towards a prior), so English and Chinese texts are both
 * estimated well after a few turns. Special-token markers such as {@code <|eot|>} count as one
 * token each. Thread-safe. Pure Java.
 */
public final class TokenCalibrator implements TokenCounter {
    private static final Pattern SPECIAL = Pattern.compile("<\\|[A-Za-z0-9_]{1,40}\\|>");
    private static final double PRIOR_A = 0.30;
    private static final double PRIOR_B = 1.0;
    private static final double LAMBDA = 20000.0;
    private static final double DECAY = 0.9;

    private double a = PRIOR_A;
    private double b = PRIOR_B;
    private double saa, sab, sbb, sat, sbt;
    private int observations;

    /** @return {ascii chars, other chars, special tokens} */
    static int[] measure(String s) {
        int ascii = 0, other = 0, special = 0, last = 0;
        Matcher m = SPECIAL.matcher(s);
        while (m.find()) {
            special++;
            for (int i = last; i < m.start(); i++) { if (s.charAt(i) < 0x80) ascii++; else other++; }
            last = m.end();
        }
        for (int i = last; i < s.length(); i++) { if (s.charAt(i) < 0x80) ascii++; else other++; }
        return new int[]{ascii, other, special};
    }

    @Override
    public synchronized int count(String s) {
        if (s == null || s.isEmpty()) return 0;
        int[] m = measure(s);
        return (int) Math.ceil(a * m[0] + b * m[1]) + m[2];
    }

    /**
     * @param prompt the exact prompt text that was sent
     * @param realTokens the runner's prompt_tokens for it
     * @param extraTokens tokens the runner added on its own (for example from --num_bos), usually 0
     */
    public synchronized void observe(String prompt, int realTokens, int extraTokens) {
        if (prompt == null || realTokens <= 0) return;
        int[] m = measure(prompt);
        double y = realTokens - m[2] - Math.max(0, extraTokens);
        if (y < 1 || m[0] + m[1] < 8) return;
        saa = DECAY * saa + (double) m[0] * m[0];
        sab = DECAY * sab + (double) m[0] * m[1];
        sbb = DECAY * sbb + (double) m[1] * m[1];
        sat = DECAY * sat + m[0] * y;
        sbt = DECAY * sbt + m[1] * y;
        observations++;
        solve();
    }

    private void solve() {
        double m00 = saa + LAMBDA, m01 = sab, m11 = sbb + LAMBDA;
        double r0 = sat + LAMBDA * PRIOR_A, r1 = sbt + LAMBDA * PRIOR_B;
        double det = m00 * m11 - m01 * m01;
        if (Math.abs(det) < 1e-9) return;
        double na = (r0 * m11 - m01 * r1) / det;
        double nb = (m00 * r1 - m01 * r0) / det;
        a = Math.min(1.2, Math.max(0.08, na));
        b = Math.min(4.0, Math.max(0.3, nb));
    }

    public synchronized double tokensPerAsciiChar() { return a; }

    public synchronized double tokensPerOtherChar() { return b; }

    public synchronized int observations() { return observations; }

    /** Compact text form for SharedPreferences. */
    public synchronized String save() {
        return String.format(Locale.US, "%.6f,%.6f,%.3f,%.3f,%.3f,%.3f,%.3f,%d", a, b, saa, sab, sbb, sat, sbt, observations);
    }

    /** Restores a saved state; anything unreadable gives a fresh calibrator. */
    public static TokenCalibrator load(String saved) {
        TokenCalibrator c = new TokenCalibrator();
        if (saved == null) return c;
        try {
            String[] p = saved.trim().split(",");
            if (p.length != 8) return c;
            double na = Double.parseDouble(p[0]), nb = Double.parseDouble(p[1]);
            if (Double.isNaN(na) || Double.isNaN(nb)) return c;
            c.a = Math.min(1.2, Math.max(0.08, na));
            c.b = Math.min(4.0, Math.max(0.3, nb));
            c.saa = Double.parseDouble(p[2]);
            c.sab = Double.parseDouble(p[3]);
            c.sbb = Double.parseDouble(p[4]);
            c.sat = Double.parseDouble(p[5]);
            c.sbt = Double.parseDouble(p[6]);
            c.observations = Integer.parseInt(p[7]);
        } catch (NumberFormatException e) {
            return new TokenCalibrator();
        }
        return c;
    }
}
