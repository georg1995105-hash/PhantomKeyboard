package pro.veor.phantom.keyboard;
import java.io.*;
import java.util.Base64;
import java.nio.charset.StandardCharsets;

public final class ShortChoiceProbe {
    static String decode(String s) {
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        for(String word:new String[]{"ГИТ","ВПН","АБв","1.28","без","да","один","пять","Двадцать","ни","не","Windows","не знаю",""}) {
            if(!word.equals(ShortSpeechChoice.select(word,"весна",16000)) ||
               !"весна".equals(ShortSpeechChoice.select("весна",word,16000))) throw new AssertionError("protected term");
        }
        if (ShortSpeechChoice.eligible("",32000) || ShortSpeechChoice.eligible("Не удаляй",20000)
                || ShortSpeechChoice.eligible("пять",8000) || ShortSpeechChoice.eligible("слово",32001)
                || !ShortSpeechChoice.eligible("слово",12000)) throw new AssertionError("early rejection");
        if(args.length==1 && "check".equals(args[0])) return;
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        for (String line; (line=reader.readLine())!=null;) {
            String[] p=line.split("\t",-1);
            if (p.length==3 && p[0].equals("?")) {
                System.out.println(ShortSpeechChoice.eligible(decode(p[1]),Integer.parseInt(p[2]))?"1":"0");
                continue;
            }
            if(p.length!=2) throw new IllegalStateException();
            String result=ShortSpeechChoice.select(decode(p[0]),decode(p[1]),32000);
            System.out.println("="+Base64.getEncoder().encodeToString(result.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
