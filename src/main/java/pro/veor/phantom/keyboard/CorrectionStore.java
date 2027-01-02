package pro.veor.phantom.keyboard;

import android.content.Context;
import android.util.AtomicFile;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.*;
import java.nio.channels.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;

/** Private no-backup, compare-before-commit state. One zero-byte lock file is
 * created only at explicit write/reset; guard both panel and process races.
 * If lock/storage uncertain, fail closed. No network, export or shared prefs. */
final class CorrectionStore {
    static final String NAME="phantom-qa28-corrections-v1.bin";
    private static final Object LOCK=new Object();

    /** One bounded FIFO for all panels. Even path resolution and lock acquisition
     * occur on its worker. No caller-runs policy or waiting on the UI thread. */
    static final class Async {
        private static final ThreadPoolExecutor IO=new ThreadPoolExecutor(
                1,1,30L,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16),
                task->new Thread(task,"KeyboardCorrectionStore"));
        static { IO.allowCoreThreadTimeOut(true); }
        private final Handler owner=new Handler(Looper.getMainLooper());
        private final Context app;
        Async(Context context){app=context.getApplicationContext();}
        private void submit(Function<CorrectionStore,CorrectionMemory> work,Consumer<CorrectionMemory> done){
            try{
                IO.execute(()->{
                    CorrectionMemory result=null;
                    try{
                        if(app!=null)result=work.apply(new CorrectionStore(app));
                    }catch(IOException|RuntimeException|LinkageError ignored){}
                    CorrectionMemory snapshot=result;
                    owner.post(()->done.accept(snapshot));
                });
            }catch(RejectedExecutionException ex){
                // Optional corrections must not block or strand ordinary dictation.
                owner.post(()->done.accept(null));
            }
        }
        void load(Consumer<CorrectionMemory> done){submit(CorrectionStore::load,done);}

        // A dismissed menu or a newer user action invalidates older reads.
        static final class MenuRequest {
            private long sequence;
            void read(Async worker,Consumer<CorrectionMemory> done){
                long id=++sequence;
                worker.load(now->{if(id==sequence)done.accept(now);});
            }
            void close(){sequence++;}
        }

        // Both the deadline and the worker acknowledgement run on the owner.
        // Drop the continuation on timeout so a late read cannot retain or rerun it.
        private final class Pending implements Runnable {
            private Consumer<CorrectionMemory> action;
            private final long deadline;
            Pending(long budget,Consumer<CorrectionMemory> done){
                action=done;deadline=SystemClock.elapsedRealtime()+budget;
            }
            @Override public void run(){loaded(null);}
            void loaded(CorrectionMemory now){
                Consumer<CorrectionMemory> resume=action;
                if(resume==null)return;
                action=null;owner.removeCallbacks(this);
                resume.accept(SystemClock.elapsedRealtime()<deadline?now:null);
            }
        }
        void loadForFinal(long budget,Consumer<CorrectionMemory> done){
            Pending pending=new Pending(budget,done);
            if(!owner.postDelayed(pending,budget)){pending.run();return;}
            load(pending::loaded);
        }
        void save(CorrectionMemory expected,CorrectionMemory next,Consumer<CorrectionMemory> done){
            submit(s->s.save(expected,next)?next:null,done);
        }
        void reset(CorrectionMemory expected,Consumer<CorrectionMemory> done){
            submit(s->s.reset(expected)?CorrectionMemory.empty():null,done);
        }
    }

    private final AtomicFile file;
    private final File guard;
    CorrectionStore(Context ctx)throws IOException{
        File root=ctx.getNoBackupFilesDir().getCanonicalFile();
        File path=new File(root,NAME);
        guard=new File(root,NAME+".lock");
        if(!path.equals(path.getCanonicalFile())||!guard.equals(guard.getCanonicalFile()))
            throw new IOException("Unexpected path");
        file=new AtomicFile(path);
    }
    private boolean missing(){
        return !file.getBaseFile().exists()&&!new File(file.getBaseFile()+".bak").exists()&&
                !new File(file.getBaseFile()+".new").exists();
    }
    CorrectionMemory load(){
        synchronized(LOCK){
            if(missing()&&!guard.exists())return CorrectionMemory.empty();
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=g.getChannel().tryLock()){
                return lock==null?null:readLocked();
            }catch(IOException|RuntimeException ex){return null;}
        }
    }
    private CorrectionMemory readLocked(){
        try(InputStream in=file.openRead()){
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[1024];
            for(int n;(n=in.read(b))!=-1;){
                if(n==0||out.size()>CorrectionMemory.BYTES-n)return null;
                out.write(b,0,n);
            }
            return CorrectionMemory.read(out.toByteArray());
        }catch(FileNotFoundException ex){return missing()?CorrectionMemory.empty():null;}
        catch(IOException|RuntimeException ex){return null;}
    }
    boolean save(CorrectionMemory expected,CorrectionMemory memory){
        if(expected==null||memory==null)return false;
        synchronized(LOCK){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=g.getChannel().tryLock()){
                if(lock==null||!CorrectionMemory.same(expected,readLocked()))return false;
                return writeLocked(memory);
            }catch(IOException|RuntimeException ex){return false;}
        }
    }
    private boolean writeLocked(CorrectionMemory memory){
        FileOutputStream out=null;
        try{
            out=file.startWrite();
            DataOutputStream d=new DataOutputStream(out);
            memory.write(d);d.flush();
            file.finishWrite(out);out=null;
            return CorrectionMemory.same(readLocked(),memory);
        }catch(IOException|RuntimeException ex){
            if(out!=null)try{file.failWrite(out);}catch(RuntimeException ignored){}
            return false;
        }
    }
    /** Only explicit deletion of this profile. Refuse stale reset of newer
     * valid data. Keep the empty lock inode so other processes share the lock. */
    boolean reset(CorrectionMemory expected){
        synchronized(LOCK){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=g.getChannel().tryLock()){
                if(lock==null||!CorrectionMemory.same(expected,readLocked()))return false;
                file.delete();return missing();
            }catch(IOException|RuntimeException ex){return false;}
        }
    }
}
