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
