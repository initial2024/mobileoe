package app.mobilemoe.vulkanops;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.FileReader;
import java.util.concurrent.atomic.AtomicBoolean;

public final class OpActivity extends Activity {
 public interface ProgressListener { void onProgress(String text); }
 private static native String runNative(ProgressListener listener);
 private static final AtomicBoolean STARTED=new AtomicBoolean(false);
 private static final AtomicBoolean ACTIVE=new AtomicBoolean(false);
 private static final Object PROGRESS_LOCK=new Object();
 private static String partial="No case completed yet";
 private static final long RESERVE=1610612736L, MAX_RSS_KIB=1048576L, MAX_MS=60000;
 private LinearLayout root;
 private TextView result;
 private Button go;
 private boolean prompted=false,visible=false;
 private String receipt="就绪：尚未运行 GPU";
 private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
 private LinearLayout.LayoutParams line(){return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);}
 private void copy(String s){
  ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
  clipboard.setPrimaryClip(ClipData.newPlainText("MobileMoE Vulkan",s));
 }
 @Override public void onCreate(Bundle b){
  super.onCreate(b);
  root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Color.WHITE);
  root.setPadding(dp(20),dp(24),dp(20),dp(20));root.setForceDarkAllowed(false);
  root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener(){
   @Override public WindowInsets onApplyWindowInsets(View view,WindowInsets wi){
    int top=0,bottom=0,left=0,right=0;
    if(Build.VERSION.SDK_INT>=30){
     Insets in=wi.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
     top=in.top;bottom=in.bottom;left=in.left;right=in.right;
    }else{
     top=wi.getSystemWindowInsetTop();bottom=wi.getSystemWindowInsetBottom();
     left=wi.getSystemWindowInsetLeft();right=wi.getSystemWindowInsetRight();
    }
    root.setPadding(dp(20)+left,dp(24)+top,dp(20)+right,dp(20)+bottom);
    return wi;
   }
  });
  TextView title=new TextView(this);title.setText("MobileMoE · 真实形状GPU检测");title.setTextSize(24);title.setTextColor(Color.BLACK);root.addView(title,line());
  TextView caption=new TextView(this);caption.setText("独立离线测试 · 不加载模型\n实际形状 IQ2_XXS / IQ4_NL / Q4_0");caption.setTextSize(16);caption.setTextColor(Color.DKGRAY);root.addView(caption,line());
  go=new Button(this);go.setText("点击一次 · 运行真实形状检测");go.setTextColor(Color.WHITE);go.setBackgroundColor(Color.rgb(31,78,121));go.setMinHeight(dp(56));go.setEnabled(!STARTED.get());root.addView(go,line());
  Button copy=new Button(this);copy.setText("复制当前结果");root.addView(copy,line());
  ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(Color.WHITE);
  result=new TextView(this);receipt=getSharedPreferences("diagnostic",MODE_PRIVATE).getString("last_result",receipt);
  if(getSharedPreferences("diagnostic",MODE_PRIVATE).contains("last_result")&&!receipt.startsWith("BLOCKED_")){STARTED.set(true);go.setEnabled(false);}
  result.setText(receipt);result.setTextColor(Color.BLACK);result.setTextSize(16);result.setTextIsSelectable(true);result.setPadding(dp(4),dp(16),dp(4),dp(16));scroll.addView(result,new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
  root.addView(scroll,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f));
  setContentView(root,new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
  root.requestApplyInsets();
  go.setOnClickListener(new View.OnClickListener(){@Override public void onClick(View v){runOnce();}});
  copy.setOnClickListener(new View.OnClickListener(){@Override public void onClick(View v){copy(receipt);}});
 }
 @Override protected void onPostResume(){
  super.onPostResume();visible=true;
  if(!prompted&&STARTED.get()&&!ACTIVE.get()){
   prompted=true;new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){@Override public void run(){if(visible&&!isFinishing()&&!isDestroyed())report(receipt,true);}},350);
   return;
  }
  if(!prompted&&!STARTED.get()){
   prompted=true;
   new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){@Override public void run(){
    if(!visible||isFinishing()||isDestroyed()||STARTED.get())return;
    // Separate window even if the OEM Activity content view fails to render.
    AlertDialog d=new AlertDialog.Builder(OpActivity.this,android.R.style.Theme_Material_Light_Dialog_Alert)
      .setTitle("真实形状GPU检测已就绪")
      .setMessage("离线、不加载模型。三种真实形状共9个小测试，最多60秒；点击一次运行。\n布局尺寸："+root.getWidth()+"×"+root.getHeight()+" px")
      .setPositiveButton("运行一次",new DialogInterface.OnClickListener(){@Override public void onClick(DialogInterface x,int which){runOnce();}})
      .setNegativeButton("暂不运行",null).create();
    d.show();
   }},350);
  }
 }
 @Override protected void onPause(){visible=false;super.onPause();}
 private void report(String s,boolean dialog){
  receipt=s;result.setText(s);persist(s);
  if(dialog&&visible&&!isFinishing()&&!isDestroyed()){
   new AlertDialog.Builder(this,android.R.style.Theme_Material_Light_Dialog_Alert)
    .setTitle("GPU 诊断结果").setMessage(s)
    .setPositiveButton("复制",new DialogInterface.OnClickListener(){@Override public void onClick(DialogInterface x,int w){copy(receipt);}})
    .setNegativeButton("关闭",null).show();
  }
 }
 private void persist(String detail){getSharedPreferences("diagnostic",MODE_PRIVATE).edit().putString("last_result",detail).commit();}
 private long ownRssKiB(){
  try(BufferedReader r=new BufferedReader(new FileReader("/proc/self/status"))){
   String line;while((line=r.readLine())!=null)if(line.startsWith("VmRSS:")){
    String[] p=line.trim().split("\\s+");if(p.length==3&&p[2].equals("kB"))return Long.parseLong(p[1]);
   }
  }catch(Exception ignored){}
  return -1;
 }
 private String gate(){
  try{
   ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
   ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();am.getMemoryInfo(m);
   PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
   long rss=ownRssKiB();
   if(rss<0)return "RSS_UNAVAILABLE";
   if(rss>MAX_RSS_KIB)return "RSS_LIMIT";
   if(m.lowMemory||m.availMem<RESERVE)return "SYSTEM_MEMORY";
   if(pm.getCurrentThermalStatus()>PowerManager.THERMAL_STATUS_LIGHT)return "THERMAL";
   return null;
  }catch(RuntimeException e){return "TELEMETRY_UNAVAILABLE";}
 }
 private void runOnce(){
  if(STARTED.get())return;
  String blocked=gate();if(blocked!=null){report("BLOCKED_"+blocked+" (未运行)",true);return;}
  if(!STARTED.compareAndSet(false,true))return;
  ACTIVE.set(true);synchronized(PROGRESS_LOCK){partial="No case completed yet";}go.setEnabled(false);report("IN_PROGRESS: 若退出后仍显示此内容，上一轮未返回。",false);
  final long start=SystemClock.elapsedRealtime();
  Thread monitor=new Thread(new Runnable(){@Override public void run(){
   while(ACTIVE.get()){
    String stop=gate();if(stop==null&&SystemClock.elapsedRealtime()-start>MAX_MS)stop="TIMEOUT";
    if(stop!=null&&ACTIVE.compareAndSet(true,false)){
     synchronized(PROGRESS_LOCK){persist("STOP_"+stop+" (未完整结束, 以下为已完成部分，非PASS_ALL_9)\n"+partial);}
     android.os.Process.killProcess(android.os.Process.myPid());return;
    }
    SystemClock.sleep(200);
   }
  }},"ggml-watchdog");monitor.setDaemon(true);monitor.start();
  new Thread(new Runnable(){@Override public void run(){
   String r;
   try{
       System.loadLibrary("ggml_smoke");
       r=runNative(new ProgressListener(){@Override public void onProgress(String text){
        synchronized(PROGRESS_LOCK){
         if(!ACTIVE.get()) return;
         if(text==null||text.length()>32768)throw new IllegalArgumentException("progress report");
         partial=text;persist("IN_PROGRESS (partial, not PASS_ALL_9)\n"+partial);
        }
       }});
      }
   catch(Throwable e){r="FAIL: "+e.getClass().getSimpleName()+": "+e.getMessage();}
   if(!ACTIVE.compareAndSet(true,false))return;
   final String text=r;persist(text);runOnUiThread(new Runnable(){@Override public void run(){report(text,true);}});
  }},"ggml-vulkan").start();
 }
}
