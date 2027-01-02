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
    // These are abstention rules for automatic changes. Explicit manual pairs are separate.
    private static final Pattern SENSITIVE=Pattern.compile(
        "^(?:нол.*|нуль.*|обе.*|однажды|единиц.*|дюжин.*|полсот.*|полтысяч.*|полтин.*|триллион.*|"+
        "девяност.*|четв[её]р(?:т|к|ок|оч|и[цн]|н).*|седьм.*|полутор.*|полдюжин.*|тыщ.*|тыс|млн|млрд|трлн|"+
        ".*иллион.*|.*иллиард.*|единожды|вдво[её].*|втро[её].*|в(?:четвер|пятер|шестер|семер|восьмер|девятер|десятер)ом?|"+
        "процент.*|дробь|дробн.*|цел(?:ая|ых|ой|ую)|"+
        "миллиард.*|пара|пары|пару|раз|раза|разов.*|стоп|отмен.*|запре[тщ].*|отказ.*|откаж.*|"+
        "против|кроме|исключ.*|выключ.*|отключ.*|логин.*|никнейм.*|парол.*|телефон.*|аккаунт.*|"+
        "имя|имен[иае].*|отчеств.*|зовут|фамил.*|адрес.*|почт[аыуеой]|верси.*|пин|код)$");
    // Lowercase speech may also be a name. Reject common ambiguous forms and patronymics.
    private static final Pattern NAME=Pattern.compile(
        "^(?:(?:анн|ан|иван|петр|пётр|мария|мари|серге|александр|алексе|андре|дмитри|никола|михаил|"+
        "максим|егор|павел|павл|саш|маш|наталь|елен|ир|ирин|ольг|светлан|антон|виктор|волод|"+
        "алён|ален|алин|олес|денис|дарь|роман|любовь|вер|надежд|кост|иль|юри|екатерин|кат|татьян|наст|"+
        "пет|васили|ван|вов|артём|артем|алис|борис|евгени|валер|григор|макс|дим|жен|софь|софи)"+
        "(?:а|у|е|я|ы|и|ю|й|ь|ом|ем|ой|ей|ём|ов|ова|ову|овым|овых|ев|ева|еву)?|"+
        ".*(?:ович|евич|овна|евна|овны|евны|овну|евну|овне|евне|овича|евича))$");
    // Only a narrow set of ordinary sentence openers can have automatic capitalization.
    private static final Pattern OPENER=Pattern.compile(
        "(?:Я|Мы|Как|Это|Вот|Мне|В|На|Для|Сегодня|Завтра|Сейчас|Пожалуйста|Отметь|Добавь|Скажи|Напиши|Запиши|Покажи|Давай)");
    private static final class Word {
        final String text; final int start,end;
        Word(Matcher m){text=m.group();start=m.start();end=m.end();}
    }
    static final class Selection {
        final String original,key,legacyKey; final int start,end;
        Selection(String t,int a,int b,String oldKey){
            original=t;start=a;end=b;legacyKey=oldKey;
            key=fingerprint("owned-context-v2\0"+a+"\0"+b+"\0"+t);
        }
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
        // Original caret and current caret delimit a local edit. The complete
        // text after the original caret must still match, up to the owned bound.
        int caretReadAfter(int tap,int cursor){
            if(tap<=start||tap>end||cursor<start||cursor>original.length())return -1;
            int newEnd=end+cursor-tap;
            if(newEnd-start<3||newEnd-start>MAX_WORD)return -1;
            if(newEnd>end&&!canProbeLonger(newEnd))return -1;
            return original.length()-Math.max(tap,cursor);
        }
        String caretReplacement(String owned,int tap,int cursor){
            int after=caretReadAfter(tap,cursor);
            if(after<0||owned==null||owned.length()!=cursor+after||
                    !owned.regionMatches(cursor,original,tap,after))return null;
            int newEnd=end+cursor-tap;
            String value=newEnd>end?boundedLongerReplacement(owned,newEnd):boundedReplacement(owned);
            return value!=null&&value.length()==newEnd-start?value:null;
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
    // The profile writes these rules in insertion order. Order matters for a
    // pending Undo, which records a position without copying a key or any text.
    boolean same(AutoRules other){
        return this==other||other!=null&&rules.equals(other.rules)&&
                new ArrayList<>(rules.keySet()).equals(new ArrayList<>(other.rules.keySet()));
    }
    int blockedSlot(AutoRules next){
        if(next==this)return -1;
        int slot=0;
        for(Map.Entry<String,Rule> entry:rules.entrySet()){
            Rule changed=next.rules.get(entry.getKey());
            if(entry.getValue().confirmations>0&&changed!=null&&changed.confirmations==0)return slot;
            slot++;
        }
        return -1;
    }
    String keyAt(int slot){
        return slot<0||slot>=size()?null:new ArrayList<>(rules.keySet()).get(slot);
    }
    /** A pause alone is never confirmation; elapsed clock is rechecked after editor IPC. */
    static boolean finalNumeric(int expected,int start,int end,boolean composing){
        return expected>=0&&start==expected&&end==expected&&!composing;
    }
    static boolean voiceCursor(int anchor,int start,int end,int composingStart,int composingEnd){
        return anchor>=0&&start>=anchor&&start==end&&start-anchor<=MAX_TEXT&&
            ((composingStart==-1&&composingEnd==-1)||
             (composingStart>=anchor&&composingStart<=composingEnd&&composingEnd<=start));
    }
    static boolean pendingUndo(boolean sameAction,boolean sameOwner,boolean confirmed,
                               long offeredRevision,long revision,long now,long deadline){
        return sameAction&&sameOwner&&confirmed&&revision==offeredRevision&&now>=0&&now<deadline;
    }
    static boolean learningBounds(int originalExtent,int before,int after){
        return originalExtent>=0&&originalExtent<=MAX_TEXT&&before>=0&&before<=originalExtent&&
                after>=0&&after<=originalExtent-before;
    }
    static boolean completionReady(long observed,long now,long deadline,boolean explicitTransition){
        return explicitTransition&&observed>0&&now>=observed&&now-observed>=250&&now<deadline;
    }
    // Older v2 profiles must remain readable, including their explicit pairs and opt-outs.
    private static boolean readableWord(String v){
        return v!=null&&RU.matcher(v).matches()&&!PROTECTED.matcher(v).matches()&&!PROFANE.matcher(v).matches();
    }
    static boolean safeWord(String v){
        return readableWord(v)&&!SENSITIVE.matcher(v).matches()&&!NAME.matcher(v).matches();
    }
    private static boolean safeContext(String v){
        return CONTEXT.matcher(v).matches()&&!PROTECTED.matcher(v).matches()&&!PROFANE.matcher(v).matches()&&
               !SENSITIVE.matcher(v).matches()&&!NAME.matcher(v).matches();
    }
    private static boolean safeText(String v){
        if(v==null||v.isEmpty()||v.length()>MAX_TEXT)return false;
        boolean terminal=false;
        for(int i=0;i<v.length();i++){
            char c=v.charAt(i);
            if(c==' ')continue;
            if(terminal)return false;
            if(c=='.'||c=='!'||c=='…'){terminal=true;continue;}
            if(c!=','&&!(c>='а'&&c<='я'||c>='А'&&c<='Я'||c=='ё'||c=='Ё'))return false;
        }
        // Check the whole utterance, not only the two closest tokens.
        Matcher m=WORD.matcher(v);boolean first=true;
        while(m.find()){
            String word=m.group();
            if(first&&OPENER.matcher(word).matches())word=word.toLowerCase(Locale.ROOT);
            if(!safeContext(word))return false;
            first=false;
        }
        return !first;
    }
    static boolean eligibleOwnedText(String text){
        if(!safeText(text))return false;
        List<Word> a=words(text);
        for(int i=1;i+1<a.size();i++)if(selectedWord(text,a,i)!=null)return true;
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
    private static String legacyKey(String left,String wrong,String right){
        return fingerprint(left.toLowerCase(Locale.ROOT)+"\0"+wrong+"\0"+right.toLowerCase(Locale.ROOT));
    }
    private static String fingerprint(String value){
        try {
            byte[] d=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder k=new StringBuilder(64);
            for(byte b:d){int x=b&255;k.append("0123456789abcdef".charAt(x>>>4)).append("0123456789abcdef".charAt(x&15));}
            return k.toString();
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    // Both adjacent spoken words must be present in the same sentence; not an isolated
    // valid-word pair even if the user has corrected it many times elsewhere.
    /** A caret only proposes one interior word. It never proves who made a change. */
    static Selection atCaret(String text,int cursor){
        if(!safeText(text)||cursor<=0||cursor>=text.length())return null;
        List<Word> all=words(text);
        for(int i=1;i+1<all.size();i++){
            Word w=all.get(i);
            if(w.start<cursor&&cursor<=w.end)return selectedWord(text,all,i);
        }
        return null;
    }
    static Selection select(String text,int start,int end){
        if(!safeText(text)||start<0||end>text.length()||start>=end)return null;
        List<Word> a=words(text);
        for(int i=1;i+1<a.size();i++){
            Word w=a.get(i);
            if(w.start==start&&w.end==end)return selectedWord(text,a,i);
        }
        return null;
    }
    private static Selection selectedWord(String text,List<Word> a,int i){
        Word l=a.get(i-1),w=a.get(i),r=a.get(i+1);
        if(!safeWord(w.text)||!spaces(text,l.end,w.start)||!spaces(text,w.end,r.start))return null;
        // Do not turn repeated occurrences into independent automatic targets.
        for(int j=1;j+1<a.size();j++)if(i!=j&&w.text.equals(a.get(j).text)&&
                l.text.equalsIgnoreCase(a.get(j-1).text)&&r.text.equalsIgnoreCase(a.get(j+1).text))return null;
        return new Selection(text,w.start,w.end,legacyKey(l.text,w.text,r.text));
    }
    AutoRules learn(Selection selected,String target){
        if(selected==null||!safeWord(target)||target.equals(selected.original.substring(selected.start,selected.end)))return this;
        Selection check=select(selected.original,selected.start,selected.end);
        if(check==null||!check.key.equals(selected.key)||!check.legacyKey.equals(selected.legacyKey))return this;
        // A broad old positive match never authorizes a new substitution. Relearn
        // in exact context and carry forward previous conflicts and Undo blocks.
        Rule prior=rules.get(selected.legacyKey);
        if(prior!=null&&prior.confirmations==0)return this;
        if(prior!=null&&!prior.target.equals(target))return reject(selected.legacyKey);
        Rule old=rules.get(selected.key);
        if(old!=null&&old.confirmations==0)return this;
        if(old==null&&prior==null&&rules.size()>=LIMIT)return this;
        Rule next=old==null?new Rule(target,1):!old.target.equals(target)?new Rule("",0):
                new Rule(target,Math.min(MIN_CONFIRM,old.confirmations+1));
        if(next.equals(old))return this;
        Map<String,Rule> m=new LinkedHashMap<>(rules);
        if(prior!=null)m.remove(selected.legacyKey);
        m.put(selected.key,next);return new AutoRules(m);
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
            Selection s=selectedWord(text,a,i);if(s==null)continue;
            Rule prior=rules.get(s.legacyKey);
            Rule r=rules.get(s.key);
            if(r==null||r.confirmations<MIN_CONFIRM||!safeWord(r.target)||
                    (prior!=null&&(prior.confirmations==0||!prior.target.equals(r.target))))continue;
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
                    (c==0?!v.isEmpty():!readableWord(v)))throw new IOException("Invalid auto rule");
            m.put(k,new Rule(v,c));
        }
        return new AutoRules(m);
    }
}
