package app.mobilemoe.chat.gguf;
import java.util.concurrent.atomic.AtomicBoolean;
/** Shared process-level exclusive lease for PTE and GGUF heavy generation. */
public final class EngineLease implements AutoCloseable {
 private static final AtomicBoolean BUSY=new AtomicBoolean(false);
 private final AtomicBoolean closed=new AtomicBoolean(false);
 private EngineLease(){}
 public static EngineLease tryAcquire(){return BUSY.compareAndSet(false,true)?new EngineLease():null;}
 public void close(){if(closed.compareAndSet(false,true))BUSY.set(false);}
}
