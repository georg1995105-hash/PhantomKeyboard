package pro.veor.phantom.keyboard;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Personal, contextual learning from explicit edits of voice-owned text only.
 * No general dictionary, acoustic claim, raw context persistence, or global substitution. */
final class AutoRules {
    static final int LIMIT=32, MAX_TEXT=256, MAX_WORD=24, MIN_CONFIRM=3;
    private static final Pattern WORD=Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern RU=Pattern.compile("[а-яё]{3,24}");
    private static final Pattern CONTEXT=Pattern.compile("[а-яё]{1,24}");
    private static final Pattern KEY=Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PROTECTED=Pattern.compile(
        "^(?:не(?:.*)?|ни(?:.*)?|без.*|бес.*|нет|нельзя|да|нул.*|од[нии].*|дв[аеу].*|тр[иеё].*|четыр.*|пят.*|шест.*|сем.*|восем.*|восьм.*|девят.*|десят.*|двадц.*|тридц.*|сорок.*|ст[оа]|сот.*|тысяч.*|миллион.*|миллиард.*|минус.*|плюс.*|полтор.*|дво.*|тро.*|четвер[оы].*|обо.*|оба|половин.*|числ.*|номер.*|перв.*|втор.*|трет.*|четверт.*|полож.*|отриц.*)$");
    private static final Pattern PROFANE=Pattern.compile(".*(?:хуй|ху[еяёи]|пизд|ёб|еба[тнл]|бля|мудак|мудил|говн|пидор|педик|дроч|сучк|сука|срат|сран).*");
    private static final class Word {
        final String text; final int start,end;
        Word(Matcher m){text=m.group();start=m.start();end=m.end();}
    }
    static final class Selection {
        final String original,key; final int start,end;
        Selection(String t,int a,int b,String k){original=t;start=a;end=b;key=k;}
        String replacement(String actual){
            if(actual==null||actual.length()>MAX_TEXT)return null;
            String before=original.substring(0,start),after=original.substring(end);
            if(!actual.startsWith(before)||!actual.endsWith(after)||actual.length()<before.length()+after.length())return null;
            String v=actual.substring(start,actual.length()-after.length());
            return safeWord(v)&&!v.equals(original.substring(start,end))?v:null;
        }
        // Numeric cursor movement is not independent proof of added editor length.
        String boundedReplacement(String actual){
            return actual!=null&&actual.length()<=original.length()?replacement(actual):null;
        }
        // A longer interior word can be inspected only while its cursor and its
        // complete original right neighbor AND following delimiter still fit
        // inside the original voice-owned extent. Decide before any editor I/O.
        boolean canProbeLonger(int cursor){
            if(original==null||original.length()>MAX_TEXT||start<0||end<=start||
                    end>=original.length()||original.charAt(end)!=' '||
                    cursor<=end||cursor>original.length()||cursor-start>MAX_WORD||
                    original.length()+cursor-end>MAX_TEXT)return false;
            Matcher right=WORD.matcher(original);right.region(end,original.length());
            if(!right.find()||!spaces(original,end,right.start())||!safeContext(right.group()))return false;
            return right.end()-end < original.length()-cursor;
        }
        // Never ask for the longer edited phrase. The complete supplied snapshot
        // is exactly the prior owned extent, including every still-readable
        // original suffix byte. A longer single lexical word replacing an
        // originally space-separated span is content mutation, not cursor motion.
        String boundedLongerReplacement(String owned,int cursor){
            if(!canProbeLonger(cursor)||owned==null||owned.length()!=original.length()||
                    !owned.startsWith(original.substring(0,start)))return null;
            String target=owned.substring(start,cursor);
            if(!safeWord(target)||target.length()<=end-start)return null;
            int available=original.length()-cursor;
            return owned.regionMatches(cursor,original,end,available)?target:null;
        }
    }
    static final class Change {
        final String original,after,key; final int start,end;
        Change(Selection s,String target){original=s.original;start=s.start;end=s.end;key=s.key;
            after=original.substring(0,start)+target+original.substring(end);}
        boolean openAfter(String settled){
            // Exact altered word begins outside settled text, even if the new
            // word happens to share a literal prefix with the old one.
            return settled!=null&&start>=settled.length()&&after.length()<=MAX_TEXT&&after.startsWith(settled);
        }
    }
    private static final class Rule {
        final String target; final int confirmations; // 0 is permanent conflict/undo block.
        Rule(String target,int n){this.target=target;confirmations=n;}
        @Override public boolean equals(Object o){return o instanceof Rule&&target.equals(((Rule)o).target)&&confirmations==((Rule)o).confirmations;}
        @Override public int hashCode(){return 31*target.hashCode()+confirmations;}
    }
    private final Map<String,Rule> rules;
    private AutoRules(Map<String,Rule> v){rules=Collections.unmodifiableMap(new LinkedHashMap<>(v));}
    static AutoRules empty(){return new AutoRules(Collections.emptyMap());}
    int size(){return rules.size();}
    boolean same(AutoRules other){return other!=null&&rules.equals(other.rules);}
    /** A pause alone is never confirmation; elapsed clock is rechecked after editor IPC. */
    static boolean finalNumeric(int expected,int start,int end,boolean composing){
        return expected>=0&&start==expected&&end==expected&&!composing;
    }
    static boolean learningBounds(int originalExtent,int before,int after){
        return originalExtent>=0&&originalExtent<=MAX_TEXT&&before>=0&&before<=originalExtent&&
                after>=0&&after<=originalExtent-before;
    }
    static boolean completionReady(long observed,long now,long deadline,boolean explicitTransition){
        return explicitTransition&&observed>0&&now>=observed&&now-observed>=250&&now<deadline;
    }
    static boolean safeWord(String v){
        return v!=null&&RU.matcher(v).matches()&&!PROTECTED.matcher(v).matches()&&!PROFANE.matcher(v).matches();
    }
    private static boolean safeContext(String v){
        v=v.toLowerCase(Locale.ROOT);
        return CONTEXT.matcher(v).matches()&&!PROTECTED.matcher(v).matches()&&!PROFANE.matcher(v).matches();
    }
    private static boolean safeText(String v){
        if(v==null||v.isEmpty()||v.length()>MAX_TEXT)return false;
        for(int i=0;i<v.length();i++){
            char c=v.charAt(i);
            if(Character.isISOControl(c)||Character.getType(c)==Character.FORMAT||
                    Character.isDigit(c)||"@/\\_#:=+[]{}<>".indexOf(c)>=0||
                    (Character.isLetter(c)&&!(c>='а'&&c<='я'||c>='А'&&c<='Я'||c=='ё'||c=='Ё')))return false;
        }
        return true;
    }
    static boolean eligibleOwnedText(String text){
        if(!safeText(text))return false;
        for(Word w:words(text))if(select(text,w.start,w.end)!=null)return true;
        return false;
    }
    private static boolean spaces(String s,int a,int b){
        if(a>=b)return false;
        for(int i=a;i<b;i++)if(s.charAt(i)!=' ')return false;
        return true;
    }
    private static List<Word> words(String v){
        List<Word> out=new ArrayList<>();Matcher m=WORD.matcher(v);
        while(m.find())out.add(new Word(m));return out;
    }
    private static String key(String left,String wrong,String right){
        try {
            byte[] d=MessageDigest.getInstance("SHA-256").digest(
                    (left.toLowerCase(Locale.ROOT)+"\0"+wrong+"\0"+right.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
            StringBuilder k=new StringBuilder(64);
            for(byte b:d){int x=b&255;k.append("0123456789abcdef".charAt(x>>>4)).append("0123456789abcdef".charAt(x&15));}
            return k.toString();
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    // Both adjacent spoken words must be present in the same sentence; not an isolated
    // valid-word pair even if the user has corrected it many times elsewhere.
    static Selection select(String text,int start,int end){
        if(!safeText(text)||start<0||end>text.length()||start>=end)return null;
        List<Word> a=words(text);
        for(int i=1;i+1<a.size();i++){
            Word l=a.get(i-1),w=a.get(i),r=a.get(i+1);
            if(w.start!=start||w.end!=end)continue;
            if(!safeWord(w.text)||!safeContext(l.text)||!safeContext(r.text)||
                    !spaces(text,l.end,w.start)||!spaces(text,w.end,r.start))return null;
            return new Selection(text,start,end,key(l.text,w.text,r.text));
        }
        return null;
    }
    AutoRules learn(Selection selected,String target){
        if(selected==null||!safeWord(target)||target.equals(selected.original.substring(selected.start,selected.end)))return this;
        Selection check=select(selected.original,selected.start,selected.end);
        if(check==null||!check.key.equals(selected.key))return this;
        Rule old=rules.get(selected.key);
        if(old!=null&&old.confirmations==0)return this;
        if(old==null&&rules.size()>=LIMIT)return this;
        Rule next=old==null?new Rule(target,1):!old.target.equals(target)?new Rule("",0):
                new Rule(target,Math.min(MIN_CONFIRM,old.confirmations+1));
        if(next.equals(old))return this;
        Map<String,Rule> m=new LinkedHashMap<>(rules);m.put(selected.key,next);return new AutoRules(m);
    }
    AutoRules reject(String key){
        if(!rules.containsKey(key)||rules.get(key).confirmations==0)return this;
        Map<String,Rule> m=new LinkedHashMap<>(rules);m.put(key,new Rule("",0));return new AutoRules(m);
    }
    Change apply(String text){
        if(rules.isEmpty()||!safeText(text))return null;
        Change found=null;
        List<Word> a=words(text);
        for(int i=1;i+1<a.size();i++){
            Word w=a.get(i);Selection s=select(text,w.start,w.end);if(s==null)continue;
            Rule r=rules.get(s.key);if(r==null||r.confirmations<MIN_CONFIRM)continue;
            if(found!=null)return null; // No multiple/ambiguous automatic replacement.
            found=new Change(s,r.target);
        }
        return found;
    }
    void write(DataOutputStream out)throws IOException{
        out.writeInt(rules.size());
        for(Map.Entry<String,Rule> e:rules.entrySet()){
            out.writeUTF(e.getKey());out.writeUTF(e.getValue().target);out.writeByte(e.getValue().confirmations);
        }
    }
    static AutoRules read(DataInputStream in)throws IOException{
        int n=in.readInt();if(n<0||n>LIMIT)throw new IOException("Auto count");
        Map<String,Rule> m=new LinkedHashMap<>();
        for(int i=0;i<n;i++){
            String k=in.readUTF(),v=in.readUTF();int c=in.readUnsignedByte();
            if(!KEY.matcher(k).matches()||m.containsKey(k)||c>MIN_CONFIRM||
                    (c==0?!v.isEmpty():!safeWord(v)))throw new IOException("Invalid auto rule");
            m.put(k,new Rule(v,c));
        }
        return new AutoRules(m);
    }
}
