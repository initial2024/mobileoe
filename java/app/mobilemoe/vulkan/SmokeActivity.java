package app.mobilemoe.vulkan;
import android.app.Activity;
import android.app.ActivityManager;
import android.os.Bundle;
import android.os.PowerManager;
import android.widget.Button;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;

public final class SmokeActivity extends Activity {
 private static native String runNative(byte[] shader);
 @Override public void onCreate(Bundle b){
  super.onCreate(b);
  LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);layout.setPadding(24,24,24,24);
  TextView result=new TextView(this);result.setTextIsSelectable(true);
  Button go=new Button(this);go.setText("Run one offline Vulkan compute smoke");
  layout.addView(go);layout.addView(result);setContentView(layout);
  result.setText("No model. One 44 KiB buffer, fixed synthetic input. Not a model benchmark.");
  go.setOnClickListener(new View.OnClickListener(){
   @Override public void onClick(View v){
   ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
   ActivityManager.MemoryInfo m=new ActivityManager.MemoryInfo();am.getMemoryInfo(m);
   PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
   if(m.lowMemory||m.availMem<1610612736L||pm.getCurrentThermalStatus()>PowerManager.THERMAL_STATUS_LIGHT){result.setText("BLOCKED: memory or thermal gate");return;}
   go.setEnabled(false);
   new Thread(new Runnable(){
    @Override public void run(){
    String r;
    try(InputStream in=getAssets().open("smoke.spv");ByteArrayOutputStream out=new ByteArrayOutputStream()){
     byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(out.size()+n>262144)throw new IllegalArgumentException("shader too large");out.write(buf,0,n);}
     System.loadLibrary("vulkan_smoke");r=runNative(out.toByteArray());
    }catch(Throwable e){r="FAIL: "+e.getClass().getSimpleName()+": "+e.getMessage();}
    final String receipt=r;runOnUiThread(new Runnable(){
     @Override public void run(){result.setText(receipt);}
    });
    }
   },"vulkan-smoke").start();
   }
  });
 }
}
