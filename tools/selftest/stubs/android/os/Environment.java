package android.os;

import java.io.File;

public class Environment {
    public static boolean isExternalStorageManager() { return false; }
    public static File getExternalStorageDirectory() { return null; }
}
