package app.mobilemoe.chat.gguf;
/** Optional actual kernel counters. Missing/denied is unknown (-1), never fabricated 0. */
public final class ProcCounters {
 public final long start,minflt,majflt,utime,stime,readBytes;
 ProcCounters(long start,long minflt,long majflt,long utime,long stime,long readBytes){
  this.start=start;this.minflt=minflt;this.majflt=majflt;this.utime=utime;this.stime=stime;this.readBytes=readBytes;
 }
 public static ProcCounters parse(String stat,String io,int parent){
  int end=stat.lastIndexOf(") ");if(end<0)throw new IllegalArgumentException("stat");
  String[] f=stat.substring(end+2).split(" ");if(f.length<20||!f[1].equals(Integer.toString(parent)))throw new IllegalArgumentException("not own child");
  long start=number(f[19]),min=number(f[7]),maj=number(f[9]),u=number(f[11]),s=number(f[12]),bytes=-1;
  if(io!=null)for(String line:io.split("\n"))if(line.startsWith("read_bytes:"))try{bytes=number(line.substring(11).trim());}catch(RuntimeException ignored){}
  return new ProcCounters(start,min,maj,u,s,bytes);
 }
 private static long number(String s){if(!s.matches("[0-9]+"))throw new IllegalArgumentException("counter");return Long.parseLong(s);}
 public String delta(ProcCounters end){
  if(end==null||start!=end.start||end.minflt<minflt||end.majflt<majflt||end.utime<utime||end.stime<stime)return "I/O/CPU=未知";
  String io=readBytes<0||end.readBytes<readBytes?"未知":Long.toString(end.readBytes-readBytes);
  return "观测 read_bytes="+io+" · minflt="+(end.minflt-minflt)+" · majflt="+(end.majflt-majflt)+" · CPU ticks="+(end.utime-utime+end.stime-stime);
 }
}
