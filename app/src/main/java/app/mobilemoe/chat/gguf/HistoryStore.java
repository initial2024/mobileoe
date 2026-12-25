package app.mobilemoe.chat.gguf;
import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.util.*;
/** Opt-in on explicit save/load/delete only. Private app data, no auto-upload. */
public final class HistoryStore {
 private final AtomicFile file;
 public HistoryStore(Context c){this(c,GgufCore.MODEL_SHA);}
 public HistoryStore(Context c,String sha){
  if(!GgufSlot.validSha(sha))throw new IllegalArgumentException("model sha");
  String name=GgufCore.MODEL_SHA.equals(sha)?"gguf-conversation-v1":"gguf-conversation-v1-"+sha;
  file=new AtomicFile(new File(c.getFilesDir(),name));
 }
 public synchronized boolean exists(){return file.getBaseFile().isFile();}
 public synchronized void save(List<HistoryCodec.Turn> turns)throws IOException{
  byte[] bytes=HistoryCodec.encode(turns);FileOutputStream out=file.startWrite();
  try{out.write(bytes);file.finishWrite(out);}catch(IOException|RuntimeException e){file.failWrite(out);throw e;}
 }
 public synchronized List<HistoryCodec.Turn> load()throws IOException{
  try(InputStream in=file.openRead()){
   ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n;
   while((n=in.read(buf))>0){if(out.size()+n>HistoryCodec.MAX_BYTES)throw new IOException("history size");out.write(buf,0,n);}
   return HistoryCodec.decode(out.toByteArray());
  }
 }
 public synchronized void delete(){file.delete();}
}
