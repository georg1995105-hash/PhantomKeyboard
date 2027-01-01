package pro.veor.phantom.keyboard;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.channels.*;

/** Private no-backup, compare-before-commit state. One zero-byte lock file is
 * created only at explicit write/reset; guard both panel and process races.
 * If lock/storage uncertain, fail closed. No network, export or shared prefs. */
final class CorrectionStore {
    static final String NAME="phantom-qa28-corrections-v1.bin";
    private static final Object LOCK=new Object();
    static final String AUTO_NAME="phantom-contextual-rules-v2.bin";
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
    // Only inability to acquire the guard is retryable. A missing, corrupt or
    // superseded profile must never be treated as a temporary lock conflict.
    static final class Access {
        final CorrectionMemory memory;
        final boolean busy;
        private Access(CorrectionMemory memory,boolean busy){this.memory=memory;this.busy=busy;}
        private static FileLock acquire(FileChannel channel)throws IOException{
            try{return channel.tryLock();}
            catch(OverlappingFileLockException overlap){return null;}
        }
        static Access guarded(File guard,java.util.function.Supplier<CorrectionMemory> action){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=acquire(g.getChannel())){
                return lock==null?new Access(null,true):new Access(action.get(),false);
            }catch(IOException|RuntimeException ex){return new Access(null,false);}
        }
    }
    CorrectionMemory load(){return read().memory;}
    Access read(){
        synchronized(LOCK){
            if(missing()&&!guard.exists())return new Access(CorrectionMemory.empty(),false);
            return Access.guarded(guard,this::readLocked);
        }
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
    boolean save(CorrectionMemory expected,CorrectionMemory memory){
        return memory!=null&&saveChecked(expected,memory).memory==memory;
    }
    Access saveChecked(CorrectionMemory expected,CorrectionMemory memory){
        if(expected==null||memory==null)return new Access(null,false);
        synchronized(LOCK){
            return Access.guarded(guard,()->CorrectionMemory.same(expected,readLocked())&&
                    writeLocked(expected,memory)?memory:null);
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
        return CorrectionMemory.same(readLocked(),memory);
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
     * valid data. Keep the empty lock inode so other processes share the lock. */
    boolean reset(CorrectionMemory expected){
        synchronized(LOCK){
            try(RandomAccessFile g=new RandomAccessFile(guard,"rw");FileLock lock=g.getChannel().tryLock()){
                if(lock==null||!CorrectionMemory.same(expected,readLocked()))return false;
                automatic.delete();if(!missing(automatic))return false;
                file.delete();return missing();
            }catch(IOException|RuntimeException ex){return false;}
        }
    }
}
