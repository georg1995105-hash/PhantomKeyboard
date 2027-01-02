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

/** Private no-backup, compare-before-commit state. The existing lock also
 * records a pending opt-out independently of a failed AtomicFile read/write.
 * One byte holds two suspension flags and, for Undo, a bounded rule position.
 * No transcripts, words, pairs or context hashes live in the lock. */
final class CorrectionStore {
    static final String NAME="phantom-qa28-corrections-v1.bin";
    private static final Object LOCK=new Object();
    static final String AUTO_NAME="phantom-contextual-rules-v2.bin";
    // Each queued operation owns a fresh store. A lock conflict is retryable,
    // a missing or invalid profile is not a successful write.
    private boolean busy;
    private CorrectionMemory conflict;
    static final class Access {
        final CorrectionMemory memory;
        final boolean busy;
        final CorrectionMemory conflict;
        private Access(CorrectionMemory memory,boolean busy,CorrectionMemory conflict){
            this.memory=memory;this.busy=busy;this.conflict=conflict;
        }
        private static FileLock acquire(FileChannel channel)throws IOException{
            try{return channel.tryLock();}
            catch(OverlappingFileLockException overlap){return null;}
        }
        static Access guarded(File guard,Function<RandomAccessFile,CorrectionMemory> action){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=acquire(g.getChannel())){
                return lock==null?new Access(null,true,null):new Access(action.apply(g),false,null);
            }catch(IOException|RuntimeException ex){return new Access(null,false,null);}
        }
    }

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
        private <T> void submit(Function<CorrectionStore,T> work,Consumer<T> done){
            try{
                IO.execute(()->{
                    T result=null;
                    try{
                        if(app!=null)result=work.apply(new CorrectionStore(app));
                    }catch(IOException|RuntimeException|LinkageError ignored){}
                    T snapshot=result;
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
                read(worker,done,()->done.accept(null));
            }
            void read(Async worker,Consumer<CorrectionMemory> done,Runnable busy){
                long id=++sequence;
                worker.submit(CorrectionStore::read,result->{
                    if(id!=sequence)return;
                    if(result!=null&&result.busy)busy.run();
                    else done.accept(result==null?null:result.memory);
                });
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
            submit(s->s.save(expected,next),done);
        }
        void saveUndo(CorrectionMemory expected,CorrectionMemory next,Consumer<CorrectionMemory> done,
                      Runnable busy,Consumer<CorrectionMemory> stale){
            this.<Access>submit(s->new Access(s.save(expected,next),s.busy,s.conflict),result->{
                if(result!=null&&result.busy)busy.run();
                else if(result!=null&&result.conflict!=null)stale.accept(result.conflict);
                else done.accept(result==null?null:result.memory);
            });
        }
        void reset(CorrectionMemory expected,Consumer<CorrectionMemory> done){
            submit(s->s.reset(expected)?CorrectionMemory.empty():null,done);
        }
    }

    private final AtomicFile file,automatic;
    private final File guard;
    CorrectionStore(Context ctx)throws IOException{
        File root=ctx.getNoBackupFilesDir().getCanonicalFile();
        File path=new File(root,NAME);
        guard=new File(root,NAME+".lock");
        if(!path.equals(path.getCanonicalFile())||!guard.equals(guard.getCanonicalFile()))
            throw new IOException("Unexpected path");
        File rules=new File(root,AUTO_NAME);
        if(!rules.equals(rules.getCanonicalFile()))throw new IOException("Unexpected rules path");
        file=new AtomicFile(path);automatic=new AtomicFile(rules);
    }
    private boolean missing(){return missing(file)&&missing(automatic);}
    private static boolean missing(AtomicFile file){
        return !file.getBaseFile().exists()&&!new File(file.getBaseFile()+".bak").exists()&&
                !new File(file.getBaseFile()+".new").exists();
    }
    CorrectionMemory load(){return read().memory;}
    private Access read(){
        synchronized(LOCK){
            if(missing()&&!guard.exists())return new Access(CorrectionMemory.empty(),false,null);
            return Access.guarded(guard,g->{
                try{return snapshot(readLocked(),pending(g));}
                catch(IOException ex){return null;}
            });
        }
    }
    // The high bit marks an Undo. Bits 2..6 identify one of the 32 ordered
    // rules in the locked profile. The low two bits are the existing mode holds.
    private static final int UNDO=0x80;
    private static int undoSlot(int mask){return (mask&UNDO)==0?-1:(mask&0x7c)>>>2;}
    private static CorrectionMemory snapshot(CorrectionMemory raw,int mask){
        if(raw==null||undoSlot(mask)>=raw.auto.size())return null;
        return raw.withPending(mask);
    }
    // A legacy or clean lock is empty. Unknown nonempty records suspend both
    // modes. Keep the same inode so all processes continue to share the lock.
    private static int pending(RandomAccessFile g)throws IOException{
        long size=g.length();
        if(size==0)return 0;
        if(size!=1)return CorrectionMemory.HOLD_BOTH;
        g.seek(0);
        int bits=g.readUnsignedByte();
        if((bits&UNDO)!=0&&(bits&CorrectionMemory.HOLD_AUTO)!=0)return bits;
        return bits>=1&&bits<=CorrectionMemory.HOLD_BOTH?bits:CorrectionMemory.HOLD_BOTH;
    }
    private static void record(RandomAccessFile g,int bits)throws IOException{
        if(bits==0)g.setLength(0);
        else{g.seek(0);g.writeByte(bits);g.setLength(1);}
        g.getFD().sync();
        if(pending(g)!=bits)throw new IOException("Opt-out not confirmed");
    }
    private CorrectionMemory readLocked(){
        CorrectionMemory manual=readPart(file);
        if(manual==null||missing(automatic))return manual;
        CorrectionMemory rules=readPart(automatic);
        if(rules==null||rules.enabled||rules.size()!=0||rules.autoChoice==CorrectionMemory.AUTO_UNSET)
            return null;
        return manual.withAutomatic(rules);
    }
    private static CorrectionMemory readPart(AtomicFile file){
        try(InputStream in=file.openRead()){
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[1024];
            for(int n;(n=in.read(b))!=-1;){
                if(n==0||out.size()>CorrectionMemory.BYTES-n)return null;
                out.write(b,0,n);
            }
            return CorrectionMemory.read(out.toByteArray());
        }catch(FileNotFoundException ex){return missing(file)?CorrectionMemory.empty():null;}
        catch(IOException|RuntimeException ex){return null;}
    }
    CorrectionMemory save(CorrectionMemory expected,CorrectionMemory memory){
        if(expected==null||memory==null)return null;
        synchronized(LOCK){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=Access.acquire(g.getChannel())){
                busy=lock==null;conflict=null;
                if(busy)return null;
                int mask=pending(g);
                CorrectionMemory current=readLocked();
                // Do not change another panel's newer choice or overwrite its pairs.
                if(mask!=expected.pending||current!=null&&!CorrectionMemory.sameProfile(expected,current)){
                    conflict=snapshot(current,mask);return null;
                }
                int previous=mask;
                int undo=undoSlot(mask);
                if(undo>=0&&current!=null){
                    // The process may have restarted. Retry the pending rejection
                    // on any successful write, even on a manual-only edit or Off.
                    String key=current.auto.keyAt(undo);
                    if(key==null)return null;
                    memory=memory.rejectAuto(key);
                }
                boolean personalOff=expected.enabled&&!memory.enabled;
                boolean autoOff=expected.autoEnabled()&&!memory.autoEnabled();
                int pause=personalOff?CorrectionMemory.HOLD_BOTH:autoOff?CorrectionMemory.HOLD_AUTO:0;
                int blocked=expected.auto.blockedSlot(memory.auto);
                if(blocked>=0){
                    pause|=CorrectionMemory.HOLD_AUTO;
                    // A panel may predate a reset and a different rule order.
                    // Only persist a position after validating the current
                    // ordered snapshot above. Never replace a prior pending Undo.
                    if(current!=null){
                        if(blocked>=32||undo>=0&&blocked!=undo)return null;
                        pause|=UNDO|(blocked<<2);
                    }
                }
                // Even if the profile is unreadable, persist the refusal alone.
                // A failed or interrupted main write must leave this hold intact.
                if((mask|pause)!=mask){mask|=pause;record(g,mask);}
                if(current==null||!writeLocked(current,memory))return null;
                // Only a verified change to this choice can release its hold.
                // Saving an unrelated pair must not restore a refused mode.
                // A verified Undo commits the permanent block, not a change to
                // the automatic setting. Only previous mode holds can remain.
                int remaining=previous&CorrectionMemory.HOLD_BOTH;
                if(expected.enabled!=memory.enabled)remaining&=~CorrectionMemory.HOLD_PERSONAL;
                if(personalOff||expected.autoChoice!=memory.autoChoice)remaining&=~CorrectionMemory.HOLD_AUTO;
                if(remaining!=mask)record(g,remaining);
                return memory.withPending(remaining);
            }catch(IOException|RuntimeException ex){return null;}
        }
    }
    // Keep the installed version's exact suggestions format. A newer rule
    // file never contains manual pairs, and the previous reader ignores it.
    // The guard covers both files. Revocations are committed before manual
    // switches, so an interrupted dual update cannot enable learning.
    private boolean writeLocked(CorrectionMemory before,CorrectionMemory memory){
        CorrectionMemory incoming=memory.automaticOnly();
        CorrectionMemory manual=readPart(file);
        if(manual==null)return false;
        boolean combined=manual.autoChoice!=CorrectionMemory.AUTO_UNSET;
        if(!CorrectionMemory.same(before.automaticOnly(),incoming)||combined){
            if(incoming.autoChoice==CorrectionMemory.AUTO_UNSET)return false;
            if(!writePart(automatic,incoming,false))return false;
        }
        if(combined||!CorrectionMemory.same(before.manualOnly(),memory.manualOnly())){
            if(!writePart(file,memory.manualOnly(),true))return false;
        }
        return CorrectionMemory.sameProfile(readLocked(),memory);
    }
    private static boolean writePart(AtomicFile file,CorrectionMemory memory,boolean legacy){
        FileOutputStream out=null;
        try{
            out=file.startWrite();
            DataOutputStream d=new DataOutputStream(out);
            if(legacy)memory.writeLegacy(d);else memory.write(d);
            d.flush();
            file.finishWrite(out);out=null;
            return CorrectionMemory.same(readPart(file),memory);
        }catch(IOException|RuntimeException ex){
            if(out!=null)try{file.failWrite(out);}catch(RuntimeException ignored){}
            return false;
        }
    }
    /** Only explicit deletion of this profile. Refuse stale reset of newer
     * valid data. Clear the opt-out record only after confirmed removal. */
    boolean reset(CorrectionMemory expected){
        synchronized(LOCK){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=Access.acquire(g.getChannel())){
                if(lock==null||!CorrectionMemory.same(expected,snapshot(readLocked(),pending(g))))return false;
                record(g,CorrectionMemory.HOLD_BOTH);
                automatic.delete();
                if(!missing(automatic))return false;
                file.delete();
                if(!missing())return false;
                record(g,0);return true;
            }catch(IOException|RuntimeException ex){return false;}
        }
    }
}
