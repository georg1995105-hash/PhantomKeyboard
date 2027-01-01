package pro.veor.phantom.keyboard;
import java.io.*;
import java.util.Base64;
import java.nio.charset.StandardCharsets;

public final class ShortChoiceProbe {
    static String decode(String s) {
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        for (String line; (line=reader.readLine())!=null;) {
            String[] p=line.split("\t",-1);
            if(p.length!=2) throw new IllegalStateException();
            String result=ShortSpeechChoice.select(decode(p[0]),decode(p[1]),32000);
            System.out.println("="+Base64.getEncoder().encodeToString(result.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
