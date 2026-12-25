package app.mobilemoe.chat.gguf;
import java.util.*;
/** Stable per-model non-secret settings. Experimental toggles never persisted. */
public final class GgufLocalSettings {
 public final int threads,context,output;public final boolean thinking,prefillLarge;
 private GgufLocalSettings(int t,int c,int o,boolean th,boolean p){threads=t;context=c;output=o;thinking=th;prefillLarge=p;}
 public static GgufLocalSettings defaults(){return new GgufLocalSettings(6,512,128,false,false);}
 public static String key(String sha){if(sha==null||!sha.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("model sha");return "gguf_profile_v1_"+sha;}
 public static GgufLocalSettings validated(int t,int c,int o,boolean th,boolean p,boolean machineReady,long maxContext){
  if(t!=4&&t!=6&&t!=8)t=6;
  if(c!=512&&c!=1024&&c!=2048&&c!=4096&&c!=8192)c=512;
  if(c>maxContext||!machineReady)c=512;
  if(o!=64&&o!=128&&o!=256)o=128;if(!machineReady&&o>128)o=128;
  return new GgufLocalSettings(t,c,o,th,p);
 }
 public String encode(){return String.format(Locale.ROOT,"1,%d,%d,%d,%d,%d",threads,context,output,thinking?1:0,prefillLarge?1:0);}
 public static GgufLocalSettings decode(String s,boolean machineReady,long maxContext){
  if(s==null||s.length()>64)return defaults();
  String[] p=s.split(",",-1);if(p.length!=6||!p[0].equals("1")||(!p[4].equals("0")&&!p[4].equals("1"))||(!p[5].equals("0")&&!p[5].equals("1")))return defaults();
  try{return validated(Integer.parseInt(p[1]),Integer.parseInt(p[2]),Integer.parseInt(p[3]),p[4].equals("1"),p[5].equals("1"),machineReady,maxContext);}catch(RuntimeException e){return defaults();}
 }
}
