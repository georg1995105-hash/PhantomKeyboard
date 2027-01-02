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
        String dense="а ".repeat((AutoRules.MAX_TEXT-raw.length())/2);
        AutoRules.Change last=m.auto.apply(dense+raw);
        yes(last!=null&&(dense+fixed).equals(last.after)&&AutoRules.eligibleOwnedText(dense+raw),
                "last eligible word in dense input");
        yes(!AutoRules.eligibleOwnedText("а ".repeat(AutoRules.MAX_TEXT/2))&&
                m.auto.apply("а ".repeat(AutoRules.MAX_TEXT/2))==null,"no eligible candidate at the bound");
        yes(m.auto.apply(raw+" 123")==null,"numeric/technical sentence denied");
        for(String bad:new String[]{"нет","неверно","пять","двадцать","минус","плюс","полтора","двоих","троих","Анна","Codex","42","пиздец","блять","ебать"})
            yes(!AutoRules.safeWord(bad),"protected token "+bad);
        yes(m.auto.learn(s,"нет")==m.auto,"protected replacement denied");
        CorrectionMemory conflict=m.learnAuto(s,"графит");
        yes(conflict.auto.apply(raw)==null&&conflict.learnAuto(s,"гранит").auto.apply(raw)==null,"conflict remains blocked");
        yes(m.rejectAuto(c.key).auto.apply(raw)==null,"undo blocks exact rule");
        String neighbor="отправь гранат на схеме";
        int pos=neighbor.indexOf("гранат");
        AutoRules.Selection nearby=AutoRules.select(neighbor,pos,pos+6);
        CorrectionMemory two=m.learnAuto(nearby,"гранит").learnAuto(nearby,"гранит").learnAuto(nearby,"гранит");
        CorrectionMemory undone=two.rejectAuto(nearby.key);
        yes(two.auto.apply(neighbor)!=null&&two.auto.blockedSlot(undone.auto)==1&&
                two.auto.blockedSlot(two.rejectAuto(c.key).auto)==0&&two.auto.blockedSlot(two.auto)==-1,
                "Undo selects one rule without switching the overall mode");
        CorrectionMemory roundTrip=CorrectionMemory.read(encode(two));
        yes(CorrectionMemory.same(two,roundTrip)&&nearby.key.equals(roundTrip.auto.keyAt(1))&&
                roundTrip.auto.keyAt(-1)==null&&roundTrip.auto.keyAt(2)==null&&
                CorrectionMemory.same(undone,roundTrip.rejectAuto(roundTrip.auto.keyAt(1)))&&
                undone.auto.apply(neighbor)==null&&undone.auto.apply(raw)!=null,"only the rejected rule stays blocked");
        yes(CorrectionMemory.same(m,CorrectionMemory.read(encode(m))),"v2 exact roundtrip");
        yes(!new String(encode(m),java.nio.charset.StandardCharsets.UTF_8).contains("отметь"),"raw context not persisted");
        yes(!m.toggleAuto(false,true).autoEnabled(),"explicit off");
        CorrectionMemory durable=m.toggle(true,true).save("гранат","гранит",true);
        CorrectionMemory.ChoiceGate gate=new CorrectionMemory.ChoiceGate();
        yes(gate.allowsAutomatic(durable)&&durable.auto.apply(raw)!=null,"active rule before failed disable");
        CorrectionMemory afterRestart=durable.withPending(CorrectionMemory.HOLD_BOTH);
        yes(CorrectionMemory.sameProfile(durable,afterRestart)&&!CorrectionMemory.same(durable,afterRestart)&&
                java.util.Arrays.equals(encode(durable),encode(afterRestart)),"hold is separate from unchanged profile bytes");
        yes(!gate.allowsAutomatic(afterRestart)&&!gate.allowsPersonal(afterRestart)&&
                gate.candidate(afterRestart,raw)==null&&gate.candidate(afterRestart,"новая фраза")==null,
                "fresh process honours a refused personal choice");
        CorrectionMemory onlyAuto=durable.withPending(CorrectionMemory.HOLD_AUTO);
        yes(!gate.allowsAutomatic(onlyAuto)&&gate.allowsPersonal(onlyAuto)&&gate.candidate(onlyAuto,raw)!=null&&
                gate.candidate(onlyAuto,"новая фраза")!=null,"fresh process respects manual mode after auto refusal");
        CorrectionMemory onlyManual=durable.withPending(CorrectionMemory.HOLD_PERSONAL);
        yes(gate.allowsAutomatic(onlyManual)&&!gate.allowsPersonal(onlyManual),
                "explicit automatic consent remains separate from refused manual mode");
        CorrectionMemory.Hit existing=gate.candidate(durable,raw);
        yes(existing!=null&&existing.offset==start&&"гранит".equals(durable.suggestion(existing.key))&&
                gate.candidate(durable,"новая фраза")!=null,"matching and new phrase before opt-out");
        CorrectionMemory off=gate.disable(durable,true,null);
        yes(!off.enabled&&!off.autoEnabled()&&!gate.allowsAutomatic(durable)&&!gate.allowsPersonal(durable),
                "manual off takes effect before storage");
        CorrectionMemory reread=CorrectionMemory.read(encode(durable));
        yes(!gate.allowsAutomatic(reread)&&gate.candidate(reread,raw)==null&&gate.candidate(reread,"новая фраза")==null,
                "failed read cannot reactivate suggestions or retain a new phrase");
        gate.personalSaved(false);
        gate.automaticSaved(true);
        yes(gate.allowsAutomatic(reread)&&!gate.allowsPersonal(reread)&&gate.candidate(reread,raw)==null,
                "separate automatic choice cannot restore manual mode");
        yes(reread.enabled&&CorrectionMemory.same(gate.disable(reread,true,null),off),
                "persisted enabled flag still permits retrying manual opt-out");
        gate.automaticSaved(true);
        gate.personalSaved(true);
        yes(gate.candidate(off,raw)==null&&gate.disable(off,true,null)==null,
                "successful off keeps the next action on the explicit enable path");
        yes(gate.candidate(off.toggle(true,true),raw)!=null,"confirmed manual opt-in restores suggestions");
        CorrectionMemory autoOff=gate.disable(durable,false,c.key);
        yes(autoOff.enabled&&!autoOff.autoEnabled()&&autoOff.auto.apply(raw)==null&&!gate.allowsAutomatic(durable),
                "auto off preserves manual mode and pending rejection");
        gate.failed();
        AutoRules.Change denied=gate.allowsAutomatic(reread)?reread.auto.apply(raw):null;
        yes(raw.equals(denied==null?raw:denied.after),"failed disable then successful reread keeps raw text");
        gate.automaticSaved(false);
        CorrectionMemory.Hit manual=gate.candidate(reread,raw);
        yes(!gate.allowsAutomatic(reread)&&manual!=null&&"гранит".equals(reread.suggestion(manual.key))&&
                gate.candidate(reread,"новая фраза")!=null,"only automatic corrections blocked after auto opt-out");
        gate.automaticSaved(true);
        yes(gate.allowsAutomatic(reread),"only confirmed user choice resumes automatic rules");
        yes(gate.disable(autoOff,false,null)==null&&gate.allowsAutomatic(reread),"enable follows existing consent path");
        gate.disable(reread,true,null);
        gate.resetSaved();
        yes(!gate.allowsPersonal(CorrectionMemory.empty())&&gate.candidate(durable,raw)!=null,
                "profile reset clears the hold without enabling an empty profile");
        yes(m.reset(true).auto.size()==0,"delete all removes auto");
        System.out.println("AUTO_RULES_SOURCE_CHECKS_PASS");
    }
}
