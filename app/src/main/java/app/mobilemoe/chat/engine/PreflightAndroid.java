package app.mobilemoe.chat.engine;

import android.Manifest;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Fills {@link Preflight.Input} from the Android environment. */
public final class PreflightAndroid {
    public static final String DEFAULT_BINARY_NAME = "libllama_main.so";

    private PreflightAndroid() {}

    public static Preflight.Input inputFor(Context ctx, String modelPath, String tokenizerPath, String dataPaths) {
        return inputFor(ctx, DEFAULT_BINARY_NAME, modelPath, tokenizerPath, dataPaths);
    }

    /** @param binaryName file name of the runner inside the native library directory */
    public static Preflight.Input inputFor(Context ctx, String binaryName, String modelPath,
                                           String tokenizerPath, String dataPaths) {
        Preflight.Input in = new Preflight.Input();
        in.supportedAbis = Build.SUPPORTED_ABIS == null ? new String[0] : Build.SUPPORTED_ABIS;
        in.sdkInt = Build.VERSION.SDK_INT;
        in.binaryPath = ctx.getApplicationInfo().nativeLibraryDir + "/" + binaryName;
        in.modelPath = modelPath;
        in.tokenizerPath = tokenizerPath;
        in.dataPaths = dataPaths;
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            in.totalRamBytes = mi.totalMem;
            in.availRamBytes = mi.availMem;
        }
        in.cpuInfo = readText("/proc/cpuinfo", 128 * 1024);
        in.allFilesAccess = hasAllFilesAccess(ctx);
        return in;
    }

    public static boolean hasAllFilesAccess(Context ctx) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private static String readText(String path, int maxBytes) {
        try (InputStream in = new FileInputStream(path)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1 && bos.size() < maxBytes) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
