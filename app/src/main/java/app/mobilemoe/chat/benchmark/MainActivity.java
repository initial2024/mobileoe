package app.mobilemoe.chat.benchmark;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.*;
import android.os.*;
import android.widget.*;
import android.view.ViewGroup;
import android.view.View;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public class MainActivity extends Activity {
 static { System.loadLibrary("mmoeprobe"); }
 private static native long[] nativeBudget(long avail,long total,long threshold,long current,int thermal,boolean low,int cores);
 private static native String nativeHardware();
 private static native String nativeStorage(String path);
 private final ExecutorService worker=Executors.newSingleThreadExecutor();
 private TextView report;
 private Button refresh, io;
 private final StringBuilder output=new StringBuilder();
 private boolean busy=false, destroyed=false;
 private long peakPss=0,peakRss=0, headroomTime=-15000;
 private float headroom=Float.NaN;
 private String previousIo="";
 private String hardware="";
 private final Handler handler=new Handler(Looper.getMainLooper());
 private static final long MIB=1024L*1024L;
 private static final long GIB=1024L*MIB;
 private long rss() {
  try(BufferedReader r=new BufferedReader(new FileReader("/proc/self/status"))){
    for(String line;(line=r.readLine())!=null;)if(line.startsWith("VmRSS:"))return Long.parseLong(line.trim().split("\\s+")[1])*1024L;
  }catch(Exception ignored){}
  return -1;
 }
 private static String gib(long b){return b<0?"未知":String.format(Locale.US,"%.3f GiB",b/(double)GIB);}
 private static String temp(int n){return n==Integer.MIN_VALUE?"未知":String.format(Locale.US,"%.1f ℃",n/10.0);}
 private int thermal(PowerManager p){try{return p.getCurrentThermalStatus();}catch(Exception ex){return -1;}}
 private String snapshot() {
  ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
  ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();am.getMemoryInfo(mi);
  PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);int th=thermal(pm);
  long now=SystemClock.elapsedRealtime();
  if(Build.VERSION.SDK_INT>=30 && now-headroomTime>=15000){
   headroomTime=now;try{headroom=pm.getThermalHeadroom(0);}catch(Exception ignored){headroom=Float.NaN;}
  }
  Debug.MemoryInfo dm=new Debug.MemoryInfo();Debug.getMemoryInfo(dm);
  long pss=1024L*dm.getTotalPss(),rss=rss();
  peakPss=Math.max(peakPss,pss); if(rss>=0)peakRss=Math.max(peakRss,rss);
  int cpus=Runtime.getRuntime().availableProcessors();
  long[] budget=nativeBudget(mi.availMem,mi.totalMem,mi.threshold,Math.max(pss,rss),th,mi.lowMemory,cpus);
  Intent bt=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
  int level=bt==null?-1:bt.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
  int scale=bt==null?-1:bt.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
  int temperature=bt==null?Integer.MIN_VALUE:bt.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
  BatteryManager bm=(BatteryManager)getSystemService(BATTERY_SERVICE);
  long charge=bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
  String[] why={"可继续诊断","热状态未知，保守降级","热状态中等，降级","热状态严重，暂停","系统可用内存不足，暂停","进程达到上限，暂停","遥测无效，暂停"};
  int code=(int)budget[4];
  return "设备: "+Build.MANUFACTURER+" "+Build.MODEL+" | Android "+Build.VERSION.RELEASE+" / API "+Build.VERSION.SDK_INT+
  "\nSoC: "+(Build.VERSION.SDK_INT>=31?(Build.SOC_MANUFACTURER+" "+Build.SOC_MODEL):"未知")+"\nABI: "+String.join(", ",Build.SUPPORTED_ABIS)+" | CPU数 "+cpus+
  "\n物理内存 "+gib(mi.totalMem)+" / 可用 "+gib(mi.availMem)+"\n系统低内存阈值 "+gib(mi.threshold)+" / lowMemory="+mi.lowMemory+
  "\n诊断App PSS "+gib(pss)+" / RSS "+gib(rss)+"\n已采样峰值 PSS "+gib(peakPss)+" / RSS "+gib(peakRss)+
  "\n热状态 "+(th<0?"未知":th)+"（0 无; 1 轻; 2 中; 3+ 严重） / headroom "+(Float.isFinite(headroom)?String.format(Locale.US,"%.3f",headroom):"未知")+"\n电量 "+(level>=0&&scale>0?(100*level/scale)+"%":"未知")+" / 电池温度 "+temp(temperature)+
  "\n电量计剩余 "+(charge==Long.MIN_VALUE?"未知":charge+" μAh")+
  "\n\n6 GiB 是研究上限，不分配\n动态有效上限 "+gib(budget[0])+" / 系统预留 "+gib(budget[1])+
  "\n允许新增估计 "+gib(budget[2])+" / 建议线程 "+budget[3]+"\n门禁: "+why[code]+
  "\n\n说明：该 PSS/RSS 仅是本诊断APK，不代表模型或其他App；没有启动任何模型。";
 }
 private void update() {
  output.setLength(0);output.append(snapshot()).append("\n\n--- GPU ---\n").append(hardware);
  if(!previousIo.isEmpty())output.append("\n\n--- 存储 ---\n").append(previousIo);
  report.setText(output.toString());
 }
 private final Runnable watch=new Runnable(){ public void run(){if(destroyed)return;update();handler.postDelayed(this,3000);} };
 @Override public void onCreate(Bundle state){
  super.onCreate(state);
  LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(24,28,24,16);
  TextView title=new TextView(this);title.setText("MobileMoE V2 · 第一阶段");title.setTextSize(22);root.addView(title);
  TextView caption=new TextView(this);caption.setText("离线硬件诊断 / 不包含模型 / 不修改原App\n仅供个人学习与非商业研究/性能测试，非正式产品");root.addView(caption);
  LinearLayout controls=new LinearLayout(this);controls.setOrientation(LinearLayout.HORIZONTAL);
  refresh=new Button(this);refresh.setText("刷新");io=new Button(this);io.setText("测存储");
  Button copy=new Button(this);copy.setText("复制报告");
  controls.addView(refresh,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
  controls.addView(io,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
  controls.addView(copy,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));root.addView(controls);
  ScrollView sc=new ScrollView(this);report=new TextView(this);report.setTextIsSelectable(true);report.setTextSize(14);sc.addView(report);
  root.addView(sc,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1));setContentView(root);
  refresh.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){update();} });
  copy.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
   android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
   cm.setPrimaryClip(ClipData.newPlainText("MobileMoE benchmark",output.toString()));Toast.makeText(MainActivity.this,"报告已复制",Toast.LENGTH_SHORT).show();
  } });
  io.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){runStorage();} });
  hardware="正在核验 Vulkan…";update();
  worker.execute(new Runnable(){ @Override public void run(){
   final String result=nativeHardware();
   runOnUiThread(new Runnable(){ @Override public void run(){if(!destroyed){hardware=result;update();}} });
  } });
 }
 @Override protected void onStart(){super.onStart();handler.removeCallbacks(watch);handler.post(watch);}
 @Override protected void onStop(){handler.removeCallbacks(watch);super.onStop();}
 @Override protected void onDestroy(){destroyed=true;handler.removeCallbacks(watch);worker.shutdown();super.onDestroy();}
 private void runStorage(){
  if(busy)return;
  ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();am.getMemoryInfo(m);
  int th=thermal((PowerManager)getSystemService(POWER_SERVICE));
  if(m.lowMemory||m.availMem<2*GIB||th<0||th>=3||getCacheDir().getUsableSpace()<256*MIB){
   previousIo="安全门禁：内存、热状态或剩余空间不足；未开始。";update();return;
  }
  busy=true;io.setEnabled(false);previousIo="正在进行64MiB直读…";update();
  worker.execute(new Runnable(){ @Override public void run(){File f=null;String result;
   try{File[] stale=getCacheDir().listFiles(new FilenameFilter(){ @Override public boolean accept(File dir,String name){return name.matches("moe-bench-[0-9]+\\.tmp");} }); if(stale!=null)for(File old:stale)old.delete();f=File.createTempFile("moe-bench-", ".tmp", getCacheDir());result=nativeStorage(f.getAbsolutePath());}
   catch(Exception ex){result="本地测试失败: "+ex.getClass().getSimpleName();}
   finally{if(f!=null&&!f.delete())f.deleteOnExit();}
   final String text=result;runOnUiThread(new Runnable(){ @Override public void run(){if(!destroyed){busy=false;io.setEnabled(true);previousIo=text;update();}} });
  } });
 }
}
