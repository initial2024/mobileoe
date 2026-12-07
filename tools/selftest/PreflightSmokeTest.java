import app.mobilemoe.chat.engine.Preflight;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class PreflightSmokeTest {
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok) {
        if (ok) pass++; else { fail++; System.out.println("FAIL: " + name); }
    }

    static boolean has(List<Preflight.Finding> l, String code) {
        for (Preflight.Finding f : l) if (f.code.equals(code)) return true;
        return false;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("pf");
        Path model = dir.resolve("model.pte");
        byte[] pte = new byte[2 * 1024 * 1024];
        pte[4] = 'E'; pte[5] = 'T'; pte[6] = '1'; pte[7] = '2';
        Files.write(model, pte);
        Path tok = Files.createDirectory(dir.resolve("tok"));
        Files.write(tok.resolve("tokenizer.json"), "{}".getBytes("UTF-8"));

        Preflight.Input in = new Preflight.Input();
        in.supportedAbis = new String[] {"arm64-v8a"};
        in.sdkInt = 34;
        in.modelPath = model.toString();
        in.tokenizerPath = tok.toString();
        in.totalRamBytes = 12L << 30;
        in.availRamBytes = 6L << 30;
        in.cpuInfo = "processor : 0\nFeatures : fp asimd evtstrm aes pmull sha1 sha2 crc32 asimdhp asimddp\n";

        List<Preflight.Finding> l = Preflight.run(in);
        check("model ok", has(l, "MODEL_OK"));
        check("cpu with dotprod ok", !has(l, "CPU_NO_DOTPROD"));
        check("tokenizer folder ok", !has(l, "TOKENIZER_DIR_EMPTY") && !has(l, "TOKENIZER_MISSING"));

        in.cpuInfo = "processor : 0\nFeatures : fp asimd evtstrm aes\n";
        check("no dotprod -> error", has(Preflight.run(in), "CPU_NO_DOTPROD"));
        check("hasErrors true", Preflight.hasErrors(Preflight.run(in)));

        Files.write(model, "version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 123\n".getBytes("UTF-8"));
        check("git-lfs pointer detected", has(Preflight.run(in), "MODEL_LFS_POINTER"));
        Files.write(model, "<!DOCTYPE html><html>login</html>".getBytes("UTF-8"));
        check("html page detected", has(Preflight.run(in), "MODEL_HTML"));

        in.modelPath = "";
        check("unset model", has(Preflight.run(in), "MODEL_UNSET"));
        in.modelPath = dir.resolve("nope.pte").toString();
        check("missing model", has(Preflight.run(in), "MODEL_MISSING"));
        in.supportedAbis = new String[] {"x86_64"};
        check("wrong abi", has(Preflight.run(in), "ABI_UNSUPPORTED"));

        System.out.println("preflight passed=" + pass + " failed=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
