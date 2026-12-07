package android.content;

import android.content.pm.ApplicationInfo;

public abstract class Context {
    public static final String ACTIVITY_SERVICE = "activity";

    public abstract ApplicationInfo getApplicationInfo();
    public abstract Object getSystemService(String name);
    public abstract int checkSelfPermission(String permission);
    public abstract String getPackageName();
    public abstract ContentResolver getContentResolver();
}
