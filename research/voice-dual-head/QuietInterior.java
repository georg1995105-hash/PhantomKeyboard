package pro.veor.phantom.keyboard;

/**
 * Feasibility study, mono 16 kHz signed 16-bit. No recorder, editor, I/O,
 * re-decoding or recognition-dependent decisions. Caller retains the original.
 */
final class QuietInterior {
    private static final int FRAME=160, KEEP=8, MIN=36, MAX=220;
    static short[] forRecognition(short[] in) {
        if (in==null || in.length < 80*FRAME || in.length > 12000*FRAME) return in;
        int n=in.length/FRAME;
        boolean[] quiet=new boolean[n];
        int[] speech=new int[n+1];
        for (int i=0;i<n;i++) {
            int peak=0;
            long energy=0;
            for (int k=i*FRAME;k<(i+1)*FRAME;k++) {
                int x=in[k];
                peak=Math.max(peak,Math.abs(x));
                energy+=(long)x*x;
            }
            quiet[i]=peak==0;
            speech[i+1]=speech[i]+(energy>=FRAME*420*420 ? 1:0);
        }
        int[] skip=new int[n];
        int removed=0;
        for (int i=0;i<n;) {
            if (!quiet[i]) { i++;continue; }
            int start=i;
            while (i<n && quiet[i]) i++;
            int length=i-start;
            if (start<20 || n-i<20 || length<MIN || length>MAX) continue;
            if (speech[start]-speech[Math.max(0,start-60)]<6 ||
                speech[Math.min(n,i+60)]-speech[i]<6) continue;
            // Remove only a multiple of 1280 samples (80 ms). This
            // keeps the following samples on their original 10, 20, 40
            // and 80 ms frame boundaries. Retain the remainder as silence.
            skip[start+KEEP]=((length-2*KEEP)/8)*8;
            removed+=skip[start+KEEP];
        }
        if (removed==0) return in;
        short[] out=new short[in.length-removed*FRAME];
        int prev=0,written=0;
        for (int i=0;i<n;i++) if (skip[i]!=0) {
            int len=i*FRAME-prev;
            System.arraycopy(in,prev,out,written,len);
            written+=len;
            prev=(i+skip[i])*FRAME;
        }
        System.arraycopy(in,prev,out,written,in.length-prev);
        return out;
    }
}
