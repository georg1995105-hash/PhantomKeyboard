package pro.veor.phantom.keyboard;
import java.io.*;
/** Targeted pure source checks; actual IME/privacy/lifecycle acceptance is separate. */
public final class AutoRulesChecks {
    private static void yes(boolean v,String m){if(!v)throw new AssertionError(m);}
    private static byte[] encode(CorrectionMemory m)throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream();m.write(new DataOutputStream(b));return b.toByteArray();
    }
    private static byte[] legacy(boolean on)throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);
        d.writeUTF("PHANTOM-CORRECTIONS-1");d.writeBoolean(on);d.writeInt(1);
        d.writeUTF("гранат");d.writeUTF("гранит");d.flush();return b.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        yes(!AutoRules.completionReady(1000,3000,4000,false),"pause never teaches");
        yes(!AutoRules.completionReady(1000,1100,4000,true),"unsettled text never teaches");
        yes(!AutoRules.completionReady(1000,999,4000,true),"clock reversal");
        yes(!AutoRules.completionReady(1000,4000,4000,true),"expired confirmation");
        yes(AutoRules.completionReady(1000,1300,4000,true),"actual explicit completion after observed edit");
        String raw="отметь гранат на схеме",fixed="отметь гранит на схеме";
        int start=raw.indexOf("гранат");
        AutoRules.Selection s=AutoRules.select(raw,start,start+6);
        yes(s!=null&&"гранит".equals(s.replacement(fixed)),"exact selected owned word");
        yes(s.replacement("другой гранит на схеме")==null&&s.replacement(raw)==null,"prefix and literal mismatch");
        yes("гранит".equals(s.boundedReplacement(fixed)),"same-length proven edit remains learnable");
        yes("опалу".equals(s.boundedReplacement("отметь опалу на схеме")),"shorter edit within owned extent");
        yes(s.boundedReplacement("отметь граниты на схеме")==null,"longer edit cannot extend read scope");
        int extent=raw.length(),suffix=extent-s.end;
        yes(AutoRules.learningBounds(extent,s.end,suffix),"same-length request in original extent");
        yes(AutoRules.learningBounds(extent,s.end-1,suffix),"shorter request in original extent");
        yes(!AutoRules.learningBounds(extent,s.end+1,suffix),"reject speculative overread before IPC");
        yes(!AutoRules.learningBounds(extent,-1,suffix)&&!AutoRules.learningBounds(extent,s.end,-1)&&
                !AutoRules.learningBounds(extent,Integer.MAX_VALUE,100),"invalid/overflow bounds rejected");
        // Longer replacement must prove a single lexical mutation and complete
        // right context while reading EXACTLY the prior voice-owned extent.
        String longRaw="мы слушали слово очень спокойно";
        int ls=longRaw.indexOf("слово");
        AutoRules.Selection longSel=AutoRules.select(longRaw,ls,ls+5);
        String longFixed=longRaw.substring(0,ls)+"словечко"+longRaw.substring(ls+5);
        int lc=ls+"словечко".length(),le=longRaw.length();
        String owned=longFixed.substring(0,le);
        yes(longSel!=null&&longSel.canProbeLonger(lc)&&AutoRules.learningBounds(le,lc,le-lc),"longer read strictly original extent");
        yes("словечко".equals(longSel.boundedLongerReplacement(owned,lc)),"longer interior word mutation with complete right neighbor");
        yes(longSel.boundedLongerReplacement(longFixed,lc)==null&&longSel.boundedLongerReplacement(owned.substring(0,le-1),lc)==null,"overread and incomplete snapshots denied");
        yes(longSel.boundedLongerReplacement(longRaw,lc)==null&&longSel.boundedLongerReplacement(owned,lc-1)==null,"mere cursor movement or partial word denied");
        yes(longSel.boundedLongerReplacement("я"+owned.substring(1),lc)==null&&longSel.boundedLongerReplacement(owned.substring(0,lc)+" и"+owned.substring(lc+2),lc)==null,"changed prefix/right context denied");
        yes(!longSel.canProbeLonger(le+1)&&!longSel.canProbeLonger(longSel.end)&&!longSel.canProbeLonger(Integer.MAX_VALUE),"nonowned/cursor-only bounds denied before IPC");
        String edge="мы слушали слово очень.";
        int es=edge.indexOf("слово");
        AutoRules.Selection edgeSel=AutoRules.select(edge,es,es+5);
        yes(edgeSel!=null&&!edgeSel.canProbeLonger(es+6),"complete right-context delimiter must remain owned");
        String critical=longRaw.substring(0,ls)+"нельзя"+longRaw.substring(ls+5);
        yes(longSel.boundedLongerReplacement(critical.substring(0,le),ls+6)==null,"longer negation denied");
        String digits=longRaw.substring(0,ls)+"123456"+longRaw.substring(ls+5);
        yes(longSel.boundedLongerReplacement(digits.substring(0,le),ls+6)==null,"longer numeric token denied");
        CorrectionMemory longer=CorrectionMemory.empty();
        yes(longer.learnAuto(longSel,"словечко")==longer,"longer opt-in still required");
        longer=longer.toggleAuto(true,true).learnAuto(longSel,"словечко").learnAuto(longSel,"словечко");
        yes(longer.auto.apply(longRaw)==null,"longer two confirmations still insufficient");
        longer=longer.learnAuto(longSel,"словечко");
        AutoRules.Change longChange=longer.auto.apply(longRaw);
        yes(longChange!=null&&longFixed.equals(longChange.after)&&!longChange.openAfter(longRaw.substring(0,ls+1)),"longer rule exact context and no settled-word rewriting");
        yes(longer.auto.apply("мы слушали слово совсем спокойно")==null&&longer.auto.apply("слово")==null&&longer.auto.apply(longRaw+" и "+longRaw)==null,"longer stale/different/multiple contexts fail closed");
        yes(longer.rejectAuto(longChange.key).auto.apply(longRaw)==null,"longer undo blocks exact rule");
        yes(!AutoRules.completionReady(1000,1300,4000,false)&&!AutoRules.finalNumeric(lc,lc,lc,true),"no passive/unfinished longer confirmation");
        System.out.println("LONGER_OWNED_CONTEXT_CHECKS_PASS");
        yes(AutoRules.select("гранат",0,6)==null&&AutoRules.select("отметь. гранат на схеме",8,14)==null,"no isolated/cross sentence substitution");
        yes(AutoRules.select(raw,start+1,start+6)==null,"partial selection denied");
        yes(AutoRules.eligibleOwnedText(raw)&&!AutoRules.eligibleOwnedText("гранат")&&!AutoRules.eligibleOwnedText(raw+" user@example.test"),"retain only potentially eligible owned words");
        CorrectionMemory old=CorrectionMemory.read(legacy(true));
        yes(old.enabled&&!old.autoEnabled()&&old.autoChoice==CorrectionMemory.AUTO_UNSET&&old.auto.size()==0&&"гранит".equals(old.suggestion("гранат")),"legacy suggestions preserved, no automatic consent");
        yes(CorrectionMemory.read(legacy(false)).autoChoice==CorrectionMemory.AUTO_UNSET,"disabled legacy not opted in");
        CorrectionMemory m=CorrectionMemory.empty();
        yes(m.learnAuto(s,"гранит")==m,"no opt-in no learning");
        m=m.toggleAuto(true,true);
        m=m.learnAuto(s,"гранит").learnAuto(s,"гранит");
        yes(m.auto.apply(raw)==null,"two confirmations not enough");
        m=m.learnAuto(s,"гранит");
        AutoRules.Change c=m.auto.apply(raw);
        yes(c!=null&&fixed.equals(c.after)&&raw.equals(c.original),"three explicit learning events in exact context");
        yes(c.openAfter("отметь ")&&!c.openAfter("отметь г"),"same-prefix replacement cannot touch settled word");
        yes(AutoRules.finalNumeric(23,23,23,false)&&!AutoRules.finalNumeric(23,22,22,false)&&
                !AutoRules.finalNumeric(23,23,23,true)&&!AutoRules.finalNumeric(23,22,23,false),"undo waits exact final numeric cursor");
        StringBuilder pad=new StringBuilder();while(pad.length()<AutoRules.MAX_TEXT-raw.length())pad.append(' ');
        String max=raw+pad.toString();
        AutoRules.Selection maxSel=AutoRules.select(max,start,start+6);
        yes(maxSel!=null&&!new AutoRules.Change(maxSel,"граниты").openAfter(""),"no output exceeds undo extent");
        yes(m.auto.apply("отправь гранат на схеме")==null&&m.auto.apply("гранат")==null,"no global valid word substitution");
        yes(m.auto.apply(raw+" и "+raw)==null,"ambiguous multiple match denied");
        yes(m.auto.apply(raw+" 123")==null,"numeric/technical sentence denied");
        for(String bad:new String[]{"нет","неверно","пять","двадцать","минус","плюс","полтора","двоих","троих","Анна","Codex","42","пиздец","блять","ебать"})
            yes(!AutoRules.safeWord(bad),"protected token "+bad);
        yes(m.auto.learn(s,"нет")==m.auto,"protected replacement denied");
        CorrectionMemory conflict=m.learnAuto(s,"графит");
        yes(conflict.auto.apply(raw)==null&&conflict.learnAuto(s,"гранит").auto.apply(raw)==null,"conflict remains blocked");
        yes(m.rejectAuto(c.key).auto.apply(raw)==null,"undo blocks exact rule");
        yes(CorrectionMemory.same(m,CorrectionMemory.read(encode(m))),"v2 exact roundtrip");
        yes(!new String(encode(m),java.nio.charset.StandardCharsets.UTF_8).contains("отметь"),"raw context not persisted");
        yes(!m.toggleAuto(false,true).autoEnabled(),"explicit off");
        yes(m.reset(true).auto.size()==0,"delete all removes auto");
        System.out.println("AUTO_RULES_SOURCE_CHECKS_PASS");
    }
}
