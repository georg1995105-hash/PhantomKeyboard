package pro.veor.phantom.keyboard;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Final short utterances only. Never read a field or change a committed prefix. */
public final class ShortSpeechChoice {
    private ShortSpeechChoice() {}
    private static final Pattern PROTECT = Pattern.compile(
        "не|ни|нет|да|без|или|кроме|минус|плюс|нуль|ноль|полтора|об[ае]|кодекс|гитхаб|андроид|питон|фантом|гугл|гборд|сброс|заброс|запрос|"+
        "(?:нул|одн|один|перв|втор|трет|дву|две|два|тре|три|четыр|пят|шест|сем|вос|девят|десят|двадц|тридц|сорок|полт|ста|сто|сот|тысяч|милли|нельз|никог|никак|ниче|нескол).*");
    private static final Pattern RUSSIAN = Pattern.compile("[А-ЯЁа-яё]+(?: [а-яё]+){0,2}");
    private static final Pattern END = Pattern.compile("[.,!?…]+$");
    private static String words(String text) {
        if (text == null || text.length() > 64) return null;
        String s=END.matcher(text.trim()).replaceFirst("");
        if (!RUSSIAN.matcher(s).matches() || s.codePoints().filter(Character::isUpperCase).count()>1) return null;
        s=Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).replace('ё','е');
        for(String w:s.split(" ")) {
            if (PROTECT.matcher(w).matches() || w.endsWith("ович") || w.endsWith("евна") ||
                w.endsWith("овна") || w.endsWith("евич") || w.endsWith("енко")) return null;
        }
        return s;
    }
    private static boolean near(String a,String b) {
        if (a.length()<3 || Math.abs(a.length()-b.length())>2) return false;
        int[] row=new int[b.length()+1];
        for(int j=0;j<row.length;j++) row[j]=j;
        for(int i=1;i<=a.length();i++) {
            int diagonal=row[0];
            row[0]=i;
            for(int j=1;j<=b.length();j++) {
                int before=row[j];
                row[j]=Math.min(Math.min(row[j-1],before)+1,
                    diagonal+(a.charAt(i-1)==b.charAt(j-1)?0:1));
                diagonal=before;
            }
        }
        return row[b.length()]<=Math.min(2,Math.max(a.length(),b.length())/3);
    }
    public static boolean eligible(String base,int samples) {
        if (samples<=0 || samples>32000) return false;
        String checked=words(base);
        return checked!=null && checked.length()>=2;
    }
    public static String select(String base,String acoustic,int samples) {
        if(!eligible(base,samples)) return base;
        String a=words(base),b=words(acoustic);
        if(b==null || b.length()<2 || b.contains(" ") || b.equals(a)) return base;
        if(a.contains(" ") && !near(a.replace(" ",""),b)) return base;
        if(a.length()<2) return base;
        String out=END.matcher(acoustic.trim()).replaceFirst("");
        if (Character.isUpperCase(base.trim().charAt(0)))
            out=Character.toUpperCase(out.charAt(0))+out.substring(1);
        java.util.regex.Matcher m=END.matcher(base.trim());
        return out+(m.find()?m.group():"");
    }
}
