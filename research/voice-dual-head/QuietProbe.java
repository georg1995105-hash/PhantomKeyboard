package pro.veor.phantom.keyboard;
import java.io.*;
import java.nio.*;
import java.util.Arrays;

public final class QuietProbe {
    private static void selfCheck() {
        short[] x=new short[160*135+51];
        Arrays.fill(x,(short)-2000);
        Arrays.fill(x,160*24,160*74,(short)0);
        Arrays.fill(x,160*84,160*120,(short)0);
        short[] before=x.clone(),y=QuietInterior.forRecognition(x);
        if (!Arrays.equals(x,before) || y.length!=x.length-160*32 ||
            y[24*160-1]!=-2000 || y[42*160-1]!=0 || y[42*160]!=-2000 || y[y.length-1]!=-2000)
            throw new IllegalStateException("guard bands / sample boundaries");
        for (int frames=36;frames<=52;frames++){
            short[] sample=new short[160*(52+frames)+17];
            Arrays.fill(sample,(short)2100);
            Arrays.fill(sample,160*24,160*(24+frames),(short)0);
            short[] out=QuietInterior.forRecognition(sample);
            int kept=out.length-52*160-17;
            if(kept<16*160 || kept>=24*160 || (sample.length-out.length)%1280!=0 ||
               out[24*160-1]!=2100 || out[24*160+kept-1]!=0 || out[24*160+kept]!=2100)
                throw new IllegalStateException("aligned transition");
        }
        Arrays.fill(x,160*39,160*59,(short)1);
        if (QuietInterior.forRecognition(x)!=x) throw new IllegalStateException("quiet syllable");
        Arrays.fill(x,(short)0);
        if (QuietInterior.forRecognition(x)!=x) throw new IllegalStateException("silence");
        Arrays.fill(x,160*48,160*85,Short.MIN_VALUE);
        if (QuietInterior.forRecognition(x)!=x) throw new IllegalStateException("edges");
    }
    public static void main(String[] args) throws Exception {
        selfCheck();
        DataInputStream in=new DataInputStream(new BufferedInputStream(System.in));
        DataOutputStream out=new DataOutputStream(new BufferedOutputStream(System.out));
        while (true) {
            int n=in.readInt();
            if(n==-1) break;
            if(n<=0 || n>16000*240 || n%2!=0) throw new IOException("invalid frame");
            byte[] data=new byte[n];
            in.readFully(data);
            short[] samples=new short[n/2];
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
            long start=System.nanoTime();
            short[] outPcm=QuietInterior.forRecognition(samples);
            long elapsed=System.nanoTime()-start;
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(outPcm);
            out.writeInt(outPcm.length*2);
            out.writeLong(elapsed);
            out.write(data,0,outPcm.length*2);
            out.flush();
        }
    }
}
