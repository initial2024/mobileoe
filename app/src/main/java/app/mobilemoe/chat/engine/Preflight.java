package app.mobilemoe.chat.engine;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks everything that can be checked before llama_main is started, so that common mistakes
 * produce a readable message instead of an exit code: wrong CPU, missing dot-product support,
 * wrong or broken files, not enough RAM. Pure Java (inputs are plain values, see
 * PreflightAndroid for the Android side). Messages are provided in Chinese and English.
 */
public final class Preflight {
    private Preflight() {}

    public enum Severity { OK, INFO, WARN, ERROR }

    public static final class Finding {
        public final Severity severity;
        /** Stable identifier, e.g. "MODEL_MISSING". */
        public final String code;
        public final String zh;
        public final String en;

        Finding(Severity severity, String code, String zh, String en) {
            this.severity = severity;
            this.code = code;
            this.zh = zh;
            this.en = en;
        }

        public String text(boolean chinese) { return chinese ? zh : en; }

        @Override public String toString() { return severity + " " + code + ": " + en; }
    }

    public static final class Input {
        public String[] supportedAbis = new String[0];
        public int sdkInt = 0;
        public String binaryPath = "";
        public String modelPath = "";
        public String tokenizerPath = "";
        /** Comma separated optional .ptd files. */
        public String dataPaths = "";
        public long totalRamBytes = 0;
        public long availRamBytes = 0;
        /** Contents of /proc/cpuinfo, null if unknown. */
        public String cpuInfo = null;
        public boolean allFilesAccess = false;
    }

    private static final long MIB = 1024L * 1024L;
    private static final long GIB = 1024L * MIB;

    public static List<Finding> run(Input in) {
        List<Finding> out = new ArrayList<>();
        checkSystem(in, out);
        checkBinary(in, out);
        checkModel(in, out);
        checkTokenizer(in, out);
        checkData(in, out);
        return out;
    }

    public static boolean hasErrors(List<Finding> list) {
        for (Finding f : list) if (f.severity == Severity.ERROR) return true;
        return false;
    }

    public static int count(List<Finding> list, Severity s) {
        int n = 0;
        for (Finding f : list) if (f.severity == s) n++;
        return n;
    }

    public static String format(List<Finding> list, boolean chinese) {
        StringBuilder b = new StringBuilder();
        for (Finding f : list) {
            b.append(symbol(f.severity)).append(' ').append(f.text(chinese)).append('\n');
        }
        return b.toString().trim();
    }

    public static String summaryLine(List<Finding> list, boolean chinese) {
        int e = count(list, Severity.ERROR);
        int w = count(list, Severity.WARN);
        if (chinese) return e == 0 && w == 0 ? "自检通过" : "自检发现 " + e + " 个错误、" + w + " 个警告";
        return e == 0 && w == 0 ? "All checks passed" : e + " error(s), " + w + " warning(s)";
    }

    private static String symbol(Severity s) {
        switch (s) {
            case OK: return "[OK]";
            case INFO: return "[i]";
            case WARN: return "[!]";
            default: return "[X]";
        }
    }

    /** CPU features present on every core listed in /proc/cpuinfo (empty if no Features line). */
    public static Set<String> features(String cpuInfo) {
        Set<String> inter = null;
        if (cpuInfo == null) return new HashSet<>();
        for (String line : cpuInfo.split("\n")) {
            String l = line.trim();
            if (!l.toLowerCase(Locale.ROOT).startsWith("features")) continue;
            int c = l.indexOf(':');
            if (c < 0) continue;
            Set<String> s = new HashSet<>();
            for (String t : l.substring(c + 1).trim().split("\\s+")) if (!t.isEmpty()) s.add(t);
            if (inter == null) inter = s; else inter.retainAll(s);
        }
        return inter == null ? new HashSet<String>() : inter;
    }

    // ------------------------------------------------------------------ system

    private static void checkSystem(Input in, List<Finding> out) {
        boolean arm64 = false;
        for (String a : in.supportedAbis) if ("arm64-v8a".equals(a)) arm64 = true;
        if (in.supportedAbis.length > 0 && !arm64) {
            add(out, Severity.ERROR, "ABI_UNSUPPORTED",
                    "这台设备不支持 arm64-v8a，而内置的 runner 只有 arm64 版本。",
                    "This device does not support arm64-v8a, and the bundled runner is arm64 only.");
        } else if (arm64) {
            add(out, Severity.OK, "ABI_OK", "CPU 架构：arm64-v8a", "CPU architecture: arm64-v8a");
        }
        if (in.sdkInt > 0 && in.sdkInt < 26) {
            add(out, Severity.ERROR, "SDK_TOO_OLD",
                    "Android 版本太低（API " + in.sdkInt + "），runner 需要 Android 8.0（API 26）或更高。",
                    "Android is too old (API " + in.sdkInt + "); the runner needs Android 8.0 (API 26) or newer.");
        }
        if (in.totalRamBytes > 0) {
            if (in.totalRamBytes < 4 * GIB) {
                add(out, Severity.WARN, "RAM_SMALL",
                        "设备内存只有 " + gb(in.totalRamBytes) + "，较大的模型很可能被系统杀掉（退出码 137）。",
                        "Device RAM is only " + gb(in.totalRamBytes) + "; large models are likely to be killed by the system (exit code 137).");
            } else {
                add(out, Severity.OK, "RAM_OK",
                        "内存：共 " + gb(in.totalRamBytes) + "，当前可用 " + gb(in.availRamBytes),
                        "RAM: " + gb(in.totalRamBytes) + " total, " + gb(in.availRamBytes) + " available now");
            }
        }
        if (in.cpuInfo != null && !in.cpuInfo.isEmpty()) {
            Set<String> f = features(in.cpuInfo);
            if (f.isEmpty()) {
                add(out, Severity.INFO, "CPU_UNKNOWN", "无法从 /proc/cpuinfo 读出 CPU 特性。", "Could not read CPU features from /proc/cpuinfo.");
            } else if (!f.contains("asimddp")) {
                add(out, Severity.ERROR, "CPU_NO_DOTPROD",
                        "CPU 不支持 Arm NEON 点积指令（asimddp）。runner 的 MoE 算子要求它，没有它模型会直接中止。",
                        "The CPU lacks Arm NEON dot product (asimddp). The runner's MoE kernel requires it and aborts without it.");
            } else {
                String extra = (f.contains("i8mm") ? " i8mm" : "") + (f.contains("bf16") ? " bf16" : "") + (f.contains("sve") ? " sve" : "");
                add(out, Severity.OK, "CPU_OK",
                        "CPU 支持 NEON 点积（asimddp）" + (extra.isEmpty() ? "" : "，另有：" + extra.trim()),
                        "CPU supports NEON dot product (asimddp)" + (extra.isEmpty() ? "" : "; also: " + extra.trim()));
            }
        }
    }

    // ------------------------------------------------------------------ runner binary

    private static void checkBinary(Input in, List<Finding> out) {
        String path = nz(in.binaryPath).trim();
        if (path.isEmpty()) {
            add(out, Severity.ERROR, "BINARY_UNSET", "没有指定 runner 路径。", "No runner path given.");
            return;
        }
        File f = new File(path);
        if (!f.isFile()) {
            add(out, Severity.ERROR, "BINARY_MISSING",
                    "找不到 runner：" + path + "。请确认 APK 的 lib/arm64-v8a 里有它，并且清单里设置了 extractNativeLibs=true。",
                    "Runner not found: " + path + ". Make sure the APK contains it under lib/arm64-v8a and extractNativeLibs=true is set.");
            return;
        }
        if (!f.canExecute()) {
            add(out, Severity.ERROR, "BINARY_NOT_EXECUTABLE", "runner 没有执行权限：" + path, "Runner is not executable: " + path);
            return;
        }
        byte[] h = readHead(f, 20);
        if (h.length < 20 || h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') {
            add(out, Severity.ERROR, "BINARY_NOT_ELF", "runner 不是有效的 ELF 可执行文件。", "Runner is not a valid ELF executable.");
            return;
        }
        int machine = (h[18] & 0xff) | ((h[19] & 0xff) << 8);
        if (h[4] != 2 || machine != 183) {
            add(out, Severity.ERROR, "BINARY_WRONG_ARCH",
                    "runner 不是 arm64 程序（ELF 机器类型 " + machine + "）。",
                    "Runner is not an arm64 program (ELF machine type " + machine + ").");
            return;
        }
        add(out, Severity.OK, "BINARY_OK", "runner 就绪（arm64 ELF，可执行）", "Runner is ready (arm64 ELF, executable)");
    }

    // ------------------------------------------------------------------ model / tokenizer / data

    private static void checkModel(Input in, List<Finding> out) {
        String path = nz(in.modelPath).trim();
        if (path.isEmpty()) {
            add(out, Severity.ERROR, "MODEL_UNSET", "还没有选择模型文件（.pte）。", "No model file (.pte) selected.");
            return;
        }
        File f = new File(path);
        if (f.isDirectory()) {
            add(out, Severity.ERROR, "MODEL_IS_DIR", "模型路径是一个文件夹，需要指向 .pte 文件。", "The model path is a folder; it must point to the .pte file.");
            return;
        }
        if (!f.exists()) {
            add(out, Severity.ERROR, "MODEL_MISSING", "找不到模型文件：" + path + hintZh(path, in),
                    "Model file not found: " + path + hintEn(path, in));
            return;
        }
        if (!f.canRead()) {
            add(out, Severity.ERROR, "MODEL_UNREADABLE", "模型文件无法读取：" + path + hintZh(path, in),
                    "Model file is not readable: " + path + hintEn(path, in));
            return;
        }
        long size = f.length();
        if (size <= 0) {
            add(out, Severity.ERROR, "MODEL_EMPTY", "模型文件是空的（0 字节），下载可能失败了。", "The model file is empty (0 bytes); the download probably failed.");
            return;
        }
        byte[] head = readHead(f, 64);
        String bad = sniffBad(head);
        if (bad != null) {
            add(out, Severity.ERROR, "MODEL_" + bad.toUpperCase(Locale.ROOT).replace('-', '_'),
                    "这不是模型文件，而是一个" + badZh(bad) + "。请重新下载真正的 .pte 文件。",
                    "This is not the model; it is " + badEn(bad) + ". Download the real .pte file again.");
            return;
        }
        if (size < MIB) {
            add(out, Severity.WARN, "MODEL_TINY", "模型文件只有 " + size + " 字节，对一个 LLM 来说太小，可能下载不完整。",
                    "The model file is only " + size + " bytes, far too small for an LLM; the download may be incomplete.");
        }
        if (!path.toLowerCase(Locale.ROOT).endsWith(".pte")) {
            add(out, Severity.WARN, "MODEL_EXT", "模型文件的扩展名不是 .pte，请确认选对了文件。", "The model file does not end in .pte; make sure it is the right file.");
        }
        if (head.length >= 8 && !(head[4] == 'E' && head[5] == 'T')) {
            add(out, Severity.WARN, "MODEL_MAGIC", "文件头不像 ExecuTorch 的 .pte（第 4 字节处应是 \"ET\" 开头的标识）。",
                    "The file header does not look like an ExecuTorch .pte (an identifier starting with \"ET\" is expected at byte 4).");
        } else {
            add(out, Severity.OK, "MODEL_OK", "模型文件：" + gb(size), "Model file: " + gb(size));
        }
        if (in.totalRamBytes > 0 && size > in.totalRamBytes * 85 / 100) {
            add(out, Severity.WARN, "MODEL_BIG_FOR_RAM",
                    "模型（" + gb(size) + "）相对内存（" + gb(in.totalRamBytes) + "）太大，推理时很可能被系统杀掉。",
                    "The model (" + gb(size) + ") is very large for this device's RAM (" + gb(in.totalRamBytes) + "); the system will probably kill it.");
        } else if (in.availRamBytes > 0 && size > in.availRamBytes) {
            add(out, Severity.INFO, "MODEL_BIGGER_THAN_FREE_RAM",
                    "当前可用内存（" + gb(in.availRamBytes) + "）小于模型大小，关掉其他应用后更稳。",
                    "Available RAM (" + gb(in.availRamBytes) + ") is below the model size; closing other apps helps.");
        }
    }

    private static void checkTokenizer(Input in, List<Finding> out) {
        String path = nz(in.tokenizerPath).trim();
        if (path.isEmpty()) {
            add(out, Severity.ERROR, "TOKENIZER_UNSET", "还没有选择分词器文件。", "No tokenizer file selected.");
            return;
        }
        File f = new File(path);
        if (f.isDirectory()) {
            if (new File(f, "tokenizer.json").isFile()) {
                add(out, Severity.INFO, "TOKENIZER_DIR", "分词器路径是文件夹，将使用其中的 tokenizer.json。", "The tokenizer path is a folder; its tokenizer.json will be used.");
            } else {
                add(out, Severity.ERROR, "TOKENIZER_DIR_EMPTY", "分词器文件夹里没有 tokenizer.json。", "There is no tokenizer.json in the tokenizer folder.");
            }
            return;
        }
        if (!f.exists()) {
            add(out, Severity.ERROR, "TOKENIZER_MISSING", "找不到分词器文件：" + path + hintZh(path, in),
                    "Tokenizer file not found: " + path + hintEn(path, in));
            return;
        }
        if (!f.canRead()) {
            add(out, Severity.ERROR, "TOKENIZER_UNREADABLE", "分词器文件无法读取：" + path + hintZh(path, in),
                    "Tokenizer file is not readable: " + path + hintEn(path, in));
            return;
        }
        if (f.length() <= 0) {
            add(out, Severity.ERROR, "TOKENIZER_EMPTY", "分词器文件是空的。", "The tokenizer file is empty.");
            return;
        }
        String bad = sniffBad(readHead(f, 64));
        if (bad != null) {
            add(out, Severity.ERROR, "TOKENIZER_" + bad.toUpperCase(Locale.ROOT).replace('-', '_'),
                    "这不是分词器文件，而是一个" + badZh(bad) + "。请重新下载。",
                    "This is not a tokenizer; it is " + badEn(bad) + ". Download it again.");
            return;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".model") || lower.endsWith(".json") || lower.endsWith(".bin")) {
            add(out, Severity.OK, "TOKENIZER_OK", "分词器文件就绪", "Tokenizer file is ready");
        } else {
            add(out, Severity.INFO, "TOKENIZER_EXT", "分词器扩展名不常见（常见的是 .model / .json / .bin），请确认选对了文件。",
                    "Unusual tokenizer extension (usual ones are .model / .json / .bin); make sure it is the right file.");
        }
    }

    private static void checkData(Input in, List<Finding> out) {
        String raw = nz(in.dataPaths).trim();
        if (raw.isEmpty()) return;
        for (String p : raw.split(",")) {
            String path = p.trim();
            if (path.isEmpty()) continue;
            File f = new File(path);
            if (!f.isFile() || !f.canRead()) {
                add(out, Severity.ERROR, "DATA_MISSING", "找不到或无法读取附加数据文件（.ptd）：" + path + hintZh(path, in),
                        "Extra data file (.ptd) missing or unreadable: " + path + hintEn(path, in));
            } else {
                add(out, Severity.OK, "DATA_OK", "附加数据文件就绪：" + f.getName(), "Extra data file ready: " + f.getName());
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void add(List<Finding> out, Severity s, String code, String zh, String en) {
        out.add(new Finding(s, code, zh, en));
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static boolean looksExternal(String path) {
        return path.startsWith("/storage/") || path.startsWith("/sdcard/") || path.startsWith("/mnt/");
    }

    private static String hintZh(String path, Input in) {
        return looksExternal(path) && !in.allFilesAccess
                ? " 如果文件确实在手机上，请授予“所有文件访问权限”，或使用“导入”把它复制进应用目录。" : "";
    }

    private static String hintEn(String path, Input in) {
        return looksExternal(path) && !in.allFilesAccess
                ? " If the file really is on the phone, grant \"All files access\" or use Import to copy it into the app folder." : "";
    }

    private static String gb(long bytes) {
        if (bytes >= GIB) return String.format(Locale.US, "%.1f GB", bytes / (double) GIB);
        return String.format(Locale.US, "%.0f MB", bytes / (double) MIB);
    }

    /** Returns "html", "lfs-pointer" or "error-json" when the head shows a failed download, else null. */
    static String sniffBad(byte[] head) {
        String s = new String(head, StandardCharsets.ISO_8859_1).trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("<!doctype") || s.startsWith("<html") || s.startsWith("<?xml")) return "html";
        if (s.startsWith("version https://git-lfs")) return "lfs-pointer";
        if (s.startsWith("{\"error\"")) return "error-json";
        return null;
    }

    private static String badZh(String bad) {
        if (bad.equals("html")) return "网页（常见于下载被拦截、需要登录或同意协议）";
        if (bad.equals("lfs-pointer")) return "Git LFS 指针文件（只有几十字节的占位文件，不是真正的内容）";
        return "错误提示（JSON）";
    }

    private static String badEn(String bad) {
        if (bad.equals("html")) return "a web page (typical when the download was blocked or needs login / license acceptance)";
        if (bad.equals("lfs-pointer")) return "a Git LFS pointer (a tiny placeholder, not the real content)";
        return "an error message (JSON)";
    }

    private static byte[] readHead(File f, int n) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[n];
            int got = 0;
            while (got < n) {
                int r = in.read(b, got, n - got);
                if (r < 0) break;
                got += r;
            }
            return got == n ? b : java.util.Arrays.copyOf(b, got);
        } catch (IOException e) {
            return new byte[0];
        }
    }
}
