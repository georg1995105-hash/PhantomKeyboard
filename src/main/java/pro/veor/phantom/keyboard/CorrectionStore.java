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
        return memory!=null&&saveChecked(expected,memory).memory==memory;
    }
    Access saveChecked(CorrectionMemory expected,CorrectionMemory memory){
        if(expected==null||memory==null)return new Access(null,false);
        synchronized(LOCK){
            return Access.guarded(guard,()->CorrectionMemory.same(expected,readLocked())&&
                    writeLocked(memory)?memory:null);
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
