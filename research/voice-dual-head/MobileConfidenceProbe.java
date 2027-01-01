package pro.veor.phantom.keyboard;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
/** Exact existing confidence veto, not a second model or invented threshold. */
public final class MobileConfidenceProbe {
    private static String dec(String v) {
        return new String(Base64.getDecoder().decode(v), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        BufferedReader in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        String line;
        while((line=in.readLine())!=null) {
            try {
                String[] x=line.split("\\t",-1);
                int n=Integer.parseInt(x[1]);
                if(n<0||n>4096||x.length!=2+n*2)throw new IllegalStateException("wire shape");
                String[] t=new String[n];
                StringBuilder p=new StringBuilder("qa25-probs-v1:");
                for(int i=0;i<n;i++){
                    t[i]=dec(x[2+i]);
                    if(i>0)p.append(',');
                    p.append(x[2+n+i]);
                }
                boolean uncertain=SingleFinalConfidence.uncertain(dec(x[0]),t,p.toString());
                System.out.println(uncertain?"1":"0");
            } catch(RuntimeException ex) {
                System.out.println("E"); // Never write token or speech data to the log.
            }
            System.out.flush();
        }
    }
}
