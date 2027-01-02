package pro.veor.phantom.keyboard;

import java.io.*;
import java.util.*;

/** Explicit correction suggestions and separately opted-in contextual rules. Not a speech model. */
final class CorrectionMemory {
    static final int LIMIT=32, CHARS=64, BYTES=18000;
    private static final String LEGACY="PHANTOM-CORRECTIONS-1", VERSION="PHANTOM-CORRECTIONS-2";
    static final int AUTO_UNSET=0,AUTO_OFF=1,AUTO_ON=2;
    // Only the private lock records these pending opt-outs. The profile format
    // stays unchanged, including old explicitly enabled manual-only profiles.
    static final int HOLD_PERSONAL=1,HOLD_AUTO=2,HOLD_BOTH=HOLD_PERSONAL|HOLD_AUTO;
    final int pending;
    final int autoChoice;
    final AutoRules auto;
    final boolean enabled;
    private final Map<String,String> pairs;
    private CorrectionMemory(boolean enabled,Map<String,String> pairs){this(enabled,pairs,AUTO_UNSET,AutoRules.empty());}
    private CorrectionMemory(boolean enabled,Map<String,String> pairs,int autoChoice,AutoRules auto){
        this.enabled=enabled;this.pairs=Collections.unmodifiableMap(new LinkedHashMap<>(pairs));
        this.autoChoice=autoChoice;this.auto=auto;this.pending=0;
    }
    private CorrectionMemory(CorrectionMemory source,int pending){
        enabled=source.enabled;pairs=source.pairs;autoChoice=source.autoChoice;auto=source.auto;
        this.pending=pending;
    }
    CorrectionMemory withPending(int mask){
        return pending==mask?this:new CorrectionMemory(this,mask);
    }
    boolean autoEnabled(){return autoChoice==AUTO_ON;}

    // Process-wide fail-closed gate, independent of the last readable snapshot.
    // A successful reread or an unrelated manual save is not fresh consent.
    static final class ChoiceGate {
        private boolean automaticHold,personalHold;
        // Suspend at the tap, before any storage access can fail or be cancelled.
        // The worker still compares the displayed snapshot under its file lock.
        CorrectionMemory disable(CorrectionMemory displayed,boolean personal,String rejectedKey){
            if(displayed==null||!(personal?displayed.enabled:displayed.autoEnabled()))return null;
            automaticHold=true;
            if(personal)personalHold=true;
            CorrectionMemory next=rejectedKey==null?displayed:displayed.rejectAuto(rejectedKey);
            return personal?next.toggle(false,true):next.toggleAuto(false,true);
        }
        void failed(){automaticHold=true;}
        void automaticSaved(boolean saved){automaticHold=!saved;}
        void personalSaved(boolean saved){if(saved)personalHold=false;}
        void resetSaved(){automaticHold=personalHold=false;}
        boolean allowsAutomatic(CorrectionMemory memory){return !automaticHold&&memory!=null&&(memory.pending&HOLD_AUTO)==0&&memory.autoEnabled();}
        boolean allowsPersonal(CorrectionMemory memory){return !personalHold&&memory!=null&&(memory.pending&HOLD_PERSONAL)==0&&memory.enabled;}

        // Both existing suggestions and new learning candidates must obey the
        // live choice, even if a reread brought back an older enabled profile.
        Hit candidate(CorrectionMemory memory,String exact){
            if(!allowsPersonal(memory)||exact==null)return null;
            Hit hit=memory.matchingTerm(exact);
            if(hit!=null)return hit;
            String key=phrase(exact);
            if(key==null||memory.suggestion(key)!=null||(!exact.equals(key)&&!exact.equals(" "+key)))return null;
            return new Hit(key,exact.length()-key.length());
        }
    }
    static CorrectionMemory empty(){return new CorrectionMemory(false,Collections.emptyMap());}
    static boolean same(CorrectionMemory a,CorrectionMemory b){
        return a==b||(a!=null&&b!=null&&a.pending==b.pending&&sameProfile(a,b));
    }
    static boolean sameProfile(CorrectionMemory a,CorrectionMemory b){
        return a==b||(a!=null&&b!=null&&a.enabled==b.enabled&&a.pairs.equals(b.pairs)&&a.autoChoice==b.autoChoice&&a.auto.same(b.auto));
    }
    int size(){return pairs.size();}
    Map<String,String> entries(){return pairs;}
    /** Exact case/punctuation. Trim only ASCII spaces around the dictated phrase.
     * Reject likely secrets/structured data, control chars, multiline text and long values.
     * This is not a guarantee of detecting every sensitive phrase; user confirms the pair. */
    static String phrase(String s){
        if(s==null||s.length()>CHARS+2)return null;
        int a=0,b=s.length();while(a<b&&s.charAt(a)==' ')a++;while(b>a&&s.charAt(b-1)==' ')b--;
        if(a==b||b-a>CHARS)return null;
        String t=s.substring(a,b);
        if(t.contains("://")||t.matches(".*[0-9]{7,}.*")||
           t.matches(".*[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}.*")||
           t.toLowerCase(Locale.ROOT).startsWith("www."))return null;
        boolean letter=false;int digits=0;
        for(int i=0;i<t.length();){
            int c=t.codePointAt(i);i+=Character.charCount(c);
            if(Character.isLetter(c)){letter=true;continue;}
            if(Character.isDigit(c)){if(++digits>6)return null;continue;}
            if(Character.getType(c)==Character.NON_SPACING_MARK)continue;
            if(" .,!?'’\"«»()-–—…:".indexOf(c)>=0)continue;
            return null;
        }
        return letter?t:null;
    }
    static String replacement(String exact,String target){
        if(phrase(exact)==null||target==null||!target.equals(phrase(target)))return null;
        // The only non-content prefix intentionally produced by QA27 is a join space.
        if(!exact.equals(exact.trim())&&!exact.equals(" "+exact.trim()))return null;
        return exact.startsWith(" ")?" "+target:target;
    }
    /** Match a single, exact saved term inside OUR final transcript. No editor reads.
     * Indices are UTF-16 for InputConnection. Never store the enclosing utterance.
     * Ambiguous repeats/overlaps, code/addresses and identifier substrings abstain. */
    static final class Hit {
        final String key; final int offset;
        Hit(String key,int offset){this.key=key;this.offset=offset;}
    }
    private static boolean boundary(String s,int i,boolean left){
        if(left&&i==0||!left&&i==s.length())return true;
        int cp=left?s.codePointBefore(i):s.codePointAt(i);
        if(Character.isWhitespace(cp)||Character.isSpaceChar(cp))return true;
        if(cp=='.'){
            int other=left?i-1:i+1;
            return left?other==0||Character.isWhitespace(s.codePointBefore(other)):
                        other==s.length()||Character.isWhitespace(s.codePointAt(other));
        }
        // Hyphens and apostrophes belong to words; punctuation in URLs/paths
        // does not delimit terms. A colon/comma must be followed by whitespace
        // or the end, not by a version, port, time or another identifier.
        if(cp==','||cp==':'||cp==';'){
            int j=left?i:i+1;
            return j==s.length()||Character.isWhitespace(s.codePointAt(j));
        }
        return "«»“”()!?…".indexOf(cp)>=0;
    }
    Hit matchingTerm(String s){
        if(!enabled||s==null||s.isEmpty()||s.length()>1024||pairs.isEmpty())return null;
        if(s.indexOf('@')>=0||s.indexOf('/')>=0||s.indexOf('\\')>=0||s.indexOf('_')>=0||s.indexOf('#')>=0)return null;
        for(int i=0;i<s.length();){
            int cp=s.codePointAt(i);i+=Character.charCount(cp);
            if(Character.isISOControl(cp)||Character.getType(cp)==Character.FORMAT)return null;
        }
        Hit hit=null;
        for(String key:pairs.keySet()){
            int pos=0,at;
            while((at=s.indexOf(key,pos))>=0){
                pos=at+1;
                if(!boundary(s,at,true)||!boundary(s,at+key.length(),false))continue;
                if(hit!=null)return null;
                hit=new Hit(key,at);
            }
        }
        return hit;
    }
    String suggestion(String exact){
        String k=phrase(exact);
        return enabled&&k!=null ? pairs.get(k) : null;
    }
    CorrectionMemory toggle(boolean on,boolean confirmed){
        return confirmed&&on!=enabled?new CorrectionMemory(on,pairs,on?autoChoice:AUTO_OFF,auto):this;
    }
    CorrectionMemory save(String src,String dst,boolean confirmed){
        if(!confirmed||!enabled)return this;
        String a=phrase(src),b=phrase(dst);
        if(a==null||b==null||a.equals(b))return null;
        if(!pairs.containsKey(a)&&pairs.size()>=LIMIT)return null;
        Map<String,String> p=new LinkedHashMap<>(pairs);p.put(a,b);
        return new CorrectionMemory(true,p,autoChoice,auto);
    }
    CorrectionMemory remove(String src,boolean confirmed){
        if(!confirmed||!pairs.containsKey(src))return this;
        Map<String,String> p=new LinkedHashMap<>(pairs);p.remove(src);
        return new CorrectionMemory(enabled,p,autoChoice,auto);
    }
    CorrectionMemory reset(boolean confirmed){return confirmed?new CorrectionMemory(enabled,Collections.emptyMap(),autoChoice,AutoRules.empty()):this;}
    CorrectionMemory toggleAuto(boolean on,boolean confirmed){
        int choice=on?AUTO_ON:AUTO_OFF;
        return confirmed&&choice!=autoChoice?new CorrectionMemory(enabled,pairs,choice,auto):this;
    }
    CorrectionMemory learnAuto(AutoRules.Selection selected,String replacement){
        if(!autoEnabled())return this;
        AutoRules next=auto.learn(selected,replacement);
        return next==auto?this:new CorrectionMemory(enabled,pairs,autoChoice,next);
    }
    CorrectionMemory rejectAuto(String key){
        AutoRules next=auto.reject(key);
        return next==auto?this:new CorrectionMemory(enabled,pairs,autoChoice,next);
    }
    CorrectionMemory manualOnly(){return new CorrectionMemory(enabled,pairs);}
    CorrectionMemory automaticOnly(){return new CorrectionMemory(false,Collections.emptyMap(),autoChoice,auto);}
    CorrectionMemory withAutomatic(CorrectionMemory other){
        if(other==null||other.enabled||other.size()!=0)return null;
        return new CorrectionMemory(enabled,pairs,other.autoChoice,other.auto);
    }
    private void writePairs(DataOutputStream out,String header)throws IOException{
        out.writeUTF(header);out.writeBoolean(enabled);out.writeInt(pairs.size());
        for(Map.Entry<String,String> e:pairs.entrySet()){out.writeUTF(e.getKey());out.writeUTF(e.getValue());}
    }
    void writeLegacy(DataOutputStream out)throws IOException{writePairs(out,LEGACY);}
    void write(DataOutputStream out)throws IOException{
        writePairs(out,VERSION);out.writeByte(autoChoice);auto.write(out);
    }
    static CorrectionMemory read(byte[] raw)throws IOException{
        if(raw==null||raw.length>BYTES)throw new IOException("Bound");
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw));
        String version=in.readUTF();
        if(!VERSION.equals(version)&&!LEGACY.equals(version))throw new IOException("Version");
        boolean enabled=in.readBoolean();int n=in.readInt();
        if(n<0||n>LIMIT)throw new IOException("Count");
        Map<String,String> p=new LinkedHashMap<>();
        for(int i=0;i<n;i++){
            String a=in.readUTF(),b=in.readUTF();
            if(!a.equals(phrase(a))||!b.equals(phrase(b))||a.equals(b)||p.containsKey(a))
                throw new IOException("Invalid pair");
            p.put(a,b);
        }
        // V1 explicitly promised suggestions only; not automatic consent.
        // Preserve manual pairs/settings, require one separate purposeful opt-in.
        int choice=LEGACY.equals(version)?AUTO_UNSET:in.readUnsignedByte();
        AutoRules auto=LEGACY.equals(version)?AutoRules.empty():AutoRules.read(in);
        if(choice>AUTO_ON||(choice==AUTO_UNSET&&auto.size()!=0))throw new IOException("Auto choice");
        if(in.read()!=-1)throw new IOException("Trailing data");
        return new CorrectionMemory(enabled,p,choice,auto);
    }
}
