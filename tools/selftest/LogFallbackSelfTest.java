import app.mobilemoe.chat.engine.LogParser;
import app.mobilemoe.chat.engine.RunStats;

import java.util.ArrayList;
import java.util.List;

/** Plain-JVM checks for the Java logcat helpers (adapted from the reference module's self test). */
public class LogFallbackSelfTest {
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok) {
        if (ok) pass++; else { fail++; System.out.println("FAIL: " + name); }
    }

    static boolean near(double a, double b) { return Math.abs(a - b) < 0.01; }

    static String observer(long start) {
        return "{\"prompt_tokens\":20,\"generated_tokens\":50,\"model_load_start_ms\":" + (start - 2000)
                + ",\"model_load_end_ms\":" + start + ",\"inference_start_ms\":" + start
                + ",\"inference_end_ms\":" + (start + 5000) + ",\"prompt_eval_end_ms\":" + (start + 500)
                + ",\"first_token_ms\":" + (start + 600) + ",\"aggregate_sampling_time_ms\":10,"
                + "\"SCALING_FACTOR_UNITS_PER_SECOND\":1000}";
    }

    public static void main(String[] args) {
        long start = 1764400000000L;
        RunStats s = RunStats.parseObserver(observer(start), 0);
        check("stats parsed", s != null);
        if (s != null) {
            check("prefill tps", near(s.prefillTps, 40.0));
            check("decode tps", near(s.decodeTps, 50 / 4.5));
            check("load sec", near(s.loadSec, 2.0));
            check("ttft", near(s.ttftSec, 0.6));
        }
        check("stale stats rejected", RunStats.parseObserver(observer(start), start + 60000) == null);
        check("garbage rejected", RunStats.parseObserver("PyTorchObserver nothing", 0) == null);

        List<String> lines = new ArrayList<>();
        lines.add("1764399000.000  4242  4242 E ExecuTorch: old.cpp:1] stale error from an earlier run");
        lines.add("1764400000.100  4242  4242 I ExecuTorch: text_llm_runner.cpp:231] PyTorchObserver " + observer(start));
        lines.add("1764400000.200  4242  4242 E ExecuTorch: method.cpp:10] Failed to load model");
        lines.add("1764400000.300  1111  1111 E MyApp: java side error");
        lines.add("1764400000.400  4242  4242 F libc    : Fatal signal 11 (SIGSEGV), code 1");

        LogParser.Info a = LogParser.parse(lines, start - 5000, 4242);
        check("pid filter: stats found", a.stats != null && a.stats.generatedTokens == 50);
        check("pid filter: errors", a.errors.size() == 2 && a.errors.get(0).contains("Failed to load model"));
        LogParser.Info b = LogParser.parse(lines, start - 5000, 0);
        check("tag filter: other app tag excluded", b.errors.size() == 2 && !b.errors.toString().contains("java side"));
        check("old lines excluded", !a.errors.toString().contains("stale") && !b.errors.toString().contains("stale"));
        check("null lines ok", LogParser.parse(null, 0, 0).stats == null);

        System.out.println("passed=" + pass + " failed=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
