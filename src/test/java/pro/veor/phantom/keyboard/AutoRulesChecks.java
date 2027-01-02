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
    private static CorrectionMemory broadV2(String key,String target,int count)throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);
        d.writeUTF("PHANTOM-CORRECTIONS-2");d.writeBoolean(true);d.writeInt(1);
        d.writeUTF("гранат");d.writeUTF("гранит");d.writeByte(CorrectionMemory.AUTO_ON);
        d.writeInt(1);d.writeUTF(key);d.writeUTF(target);d.writeByte(count);d.flush();
        return CorrectionMemory.read(b.toByteArray());
    }
    private static void storageContention(CorrectionMemory profile,AutoRules.Change change)throws Exception{
        File guard=File.createTempFile("voice-guard-", ".lock");
        int[] writes={0};
        CorrectionMemory rejected=profile.rejectAuto(change.key);
        try{
            try(RandomAccessFile owner=new RandomAccessFile(guard,"rw");
                    java.nio.channels.FileLock held=owner.getChannel().lock()){
                yes(held.isValid(),"test holds the profile guard");
                CorrectionStore.Access read=CorrectionStore.Access.guarded(guard,g->profile);
                CorrectionStore.Access write=CorrectionStore.Access.guarded(guard,g->{writes[0]++;return rejected;});
                yes(read.busy&&read.memory==null&&write.busy&&write.memory==null&&writes[0]==0,
                        "busy read and rejection never run a guarded action");
            }
            yes(writes[0]==0&&profile.auto.apply(change.original)!=null,"unlock never retries implicitly");
            yes(AutoRules.pendingUndo(true,true,true,7,7,99,100),"same confirmed action can be retried");
            yes(!AutoRules.pendingUndo(false,true,true,7,7,99,100)&&
                    !AutoRules.pendingUndo(true,false,true,7,7,99,100)&&
                    !AutoRules.pendingUndo(true,true,false,7,7,99,100)&&
                    !AutoRules.pendingUndo(true,true,true,7,8,99,100)&&
                    !AutoRules.pendingUndo(true,true,true,7,7,100,100),
                    "changed action, owner, confirmation, profile or expired deadline invalidate retry");
            CorrectionStore.Access stale=CorrectionStore.Access.guarded(guard,g->null);
            yes(!stale.busy&&stale.memory==null,"invalid or changed profile is not lock contention");
            CorrectionStore.Access retry=CorrectionStore.Access.guarded(guard,g->{writes[0]++;return rejected;});
            yes(!retry.busy&&retry.memory==rejected&&writes[0]==1&&
                    CorrectionMemory.read(encode(retry.memory)).auto.apply(change.original)==null,
                    "one explicit retry persists the precise rejection");
        }finally{yes(guard.delete(),"remove synthetic guard");}
        System.out.println("UNDO_GUARD_CONTENTION_CHECKS_PASS");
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
        yes(AutoRules.atCaret(raw,start)==null&&AutoRules.atCaret(raw,start+6)!=null&&
                AutoRules.atCaret(raw,start+6).key.equals(s.key)&&AutoRules.atCaret("не "+raw,start+9)==null,
                "caret binds the exact safe interior word only");
        yes("гранит".equals(s.caretReplacement(fixed,start+6,start+6))&&
                "гранит".equals(s.caretReplacement(fixed,start+5,start+5))&&
                s.caretReplacement(raw,start+6,start+6)==null&&
                s.caretReplacement("отметь гранит на стене",start+6,start+6)==null&&
                s.caretReadAfter(start+6,raw.length()+1)<0&&
                s.caretReadAfter(start+6,Integer.MAX_VALUE)<0,
                "caret motion, changed suffix and out of range cursors decline");
        yes("словечко".equals(longSel.caretReplacement(owned,ls+5,lc))&&
                longSel.caretReadAfter(ls+5,lc)==le-lc,
                "longer caret correction stays inside original range");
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
        yes(m.auto.apply(dense+raw)==null,"a changed prefix needs its own confirmed exact context");
        AutoRules.Selection tail=AutoRules.select(dense+raw,dense.length()+start,dense.length()+start+6);
        CorrectionMemory denseProfile=m.learnAuto(tail,"гранит").learnAuto(tail,"гранит").learnAuto(tail,"гранит");
        AutoRules.Change last=denseProfile.auto.apply(dense+raw);
        yes(last!=null&&(dense+fixed).equals(last.after)&&AutoRules.eligibleOwnedText(dense+raw),
                "last eligible word in dense input");
        yes(!AutoRules.eligibleOwnedText("а ".repeat(AutoRules.MAX_TEXT/2))&&
                m.auto.apply("а ".repeat(AutoRules.MAX_TEXT/2))==null,"no eligible candidate at the bound");
        yes(m.auto.apply(raw+" 123")==null,"numeric/technical sentence denied");
        for(String bad:new String[]{"нет","неверно","пять","двадцать","минус","плюс","полтора","двоих","троих","Анна","Codex","42","пиздец","блять","ебать"})
            yes(!AutoRules.safeWord(bad),"protected token "+bad);
        ByteArrayOutputStream compat=new ByteArrayOutputStream();
        CorrectionMemory joined=old.withAutomatic(m.automaticOnly());
        joined.manualOnly().writeLegacy(new DataOutputStream(compat));
        yes(java.util.Arrays.equals(legacy(true),compat.toByteArray()),"old dictionary bytes stay exact");
        CorrectionMemory rulesOnly=CorrectionMemory.read(encode(m.automaticOnly()));
        yes(rulesOnly.size()==0&&!rulesOnly.enabled&&CorrectionMemory.same(joined,old.withAutomatic(rulesOnly))&&
                old.withAutomatic(joined)==null,"no manual pairs in the second file, prevent profile mix-ups");
        storageContention(m,c);
        for(String number:new String[]{"девяносто","девяноста","девяностому","четвёртый","четвертый","четвёртого",
                "четвертого","четвёртую","четвёрка","четвёрками","четверых","седьмой","седьмых","седьмого",
                "полтора","полторы","полтораста","полутора","полутораста","полуторный","полдюжины","тыщи",
                "квадриллион","миллиарда","трлн","вдвоём","втрое","вчетвером","впятеро","вшестером","процентов","целых"}){
            String from="отметь "+number+" на схеме",far=raw+" завтра "+number;
            int end=start+number.length();
            yes(!AutoRules.safeWord(number)&&s.replacement(from)==null&&m.learnAuto(s,number)==m,
                    "protected destination "+number);
            yes(AutoRules.select(from,start,end)==null&&!AutoRules.eligibleOwnedText(number+" потом "+raw)&&
                    AutoRules.select(far,start,start+6)==null&&!AutoRules.eligibleOwnedText(far),
                    "protected source and distant context "+number);
            // Simulate exact keys already saved before these exclusions existed.
            String sourceKey=new AutoRules.Selection(from,start,end,s.legacyKey).key;
            String farKey=new AutoRules.Selection(far,start,start+6,s.legacyKey).key;
            yes(broadV2(sourceKey,"гранит",3).auto.apply(from)==null&&broadV2(farKey,"гранит",3).auto.apply(far)==null,
                    "previous exact matches cannot bypass numeral guard "+number);
        }
        for(String prior:new String[]{"девяносто","четвёртого","седьмой","полутораста"}){
            CorrectionMemory saved=broadV2(s.key,prior,3);
            yes(saved!=null&&saved.auto.apply(raw)==null&&"гранит".equals(saved.suggestion("гранат"))&&
                    CorrectionMemory.same(saved,CorrectionMemory.read(encode(saved))),
                    "old protected destination stays readable without applying "+prior);
        }
        yes(AutoRules.safeWord("четверг")&&AutoRules.eligibleOwnedText(raw+" в четверг"),
                "ordinary adjacent spelling remains eligible");
        System.out.println("INFLECTED_NUMBER_GUARDS_PASS");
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
        // One cursor inside this generation's owned extent. Unrelated or ambiguous composition abstains.
        yes(AutoRules.voiceCursor(7,7,7,-1,-1)&&AutoRules.voiceCursor(7,12,12,7,12),"bounded voice cursor");
        yes(!AutoRules.voiceCursor(-1,7,7,-1,-1)&&!AutoRules.voiceCursor(7,6,6,-1,-1)&&
            !AutoRules.voiceCursor(7,7,8,-1,-1)&&!AutoRules.voiceCursor(7,12,12,6,12)&&
            !AutoRules.voiceCursor(7,12,12,8,13)&&!AutoRules.voiceCursor(7,12,12,8,-1)&&
            !AutoRules.voiceCursor(0,Integer.MAX_VALUE,Integer.MAX_VALUE,-1,-1),"stale or foreign callback");
        for(String bad:new String[]{"ноль","нолём","обе","обеим","дюжину","полсотни","триллион",
                "иван","ивану","анна","анну","алексей","сергей","пётр","алиса","иванович",
                "отменить","откажись","запрещено","выключи"}){
            yes(!AutoRules.safeWord(bad)&&m.learnAuto(s,bad)==m,"protected target "+bad);
            yes(!AutoRules.eligibleOwnedText(raw+" завтра "+bad),"distant protected token "+bad);
        }
        for(String text:new String[]{"не надо "+raw,raw+" но нельзя",raw+" и ноль",raw+" у Анны",
                raw+" у анны",raw+" номер договора",raw+" на завтра",raw+" позже","сегодня "+raw,
                "Отметь гранат на схеме","отметь? гранат на схеме","отметь гранат на чертеже",
                "отметь гранат на Схеме","отметь гранат на схеме!","отметь  гранат на схеме"})
            yes(m.auto.apply(text)==null,"exact utterance, case, punctuation and scope");
        yes(AutoRules.select(raw+" и "+raw,start,start+6)==null,"repeated target cannot teach");
        yes(AutoRules.select(raw+" у Петра",start,start+6)==null,"no teaching around names");
        yes(AutoRules.select(raw+" но не сегодня",start,start+6)==null,"distant negation cannot teach");
        yes(AutoRules.select(raw+" номер пять",start,start+6)==null,"distant number cannot teach");
        yes(!AutoRules.eligibleOwnedText("Сегодня Анна гуляет тихо"),"name protected even when not selected");
        yes(AutoRules.eligibleOwnedText("Отметь гранат на схеме"),"common sentence opener supported");
        CorrectionMemory oldRule=broadV2(s.legacyKey,"гранит",3);
        yes(oldRule.autoEnabled()&&oldRule.auto.apply(raw)==null&&"гранит".equals(oldRule.suggestion("гранат")),
            "legacy local pair and choice survive, old broad rule cannot fire");
        CorrectionMemory confirmed=oldRule.learnAuto(s,"гранит").learnAuto(s,"гранит");
        yes(confirmed.auto.apply(raw)==null,"broad matches cannot supply prior exact confirmations");
        confirmed=confirmed.learnAuto(s,"гранит");
        yes(confirmed.auto.apply(raw)!=null&&confirmed.auto.size()==1,"relearned exact rule replaces broad record");
        CorrectionMemory previouslyBlocked=broadV2(s.legacyKey,"",0);
        yes(previouslyBlocked.learnAuto(s,"гранит")==previouslyBlocked,"existing Undo block survives key upgrade");
        CorrectionMemory sensitive=broadV2(s.legacyKey,"анна",3);
        yes(sensitive.auto.apply(raw)==null&&"гранит".equals(sensitive.suggestion("гранат")),
            "new exclusions never invalidate old manual profile");
        CorrectionMemory rejected=CorrectionMemory.read(encode(confirmed.rejectAuto(s.key)));
        yes(rejected.auto.apply(raw)==null&&rejected.learnAuto(s,"гранит")==rejected,
            "persisted Undo block prevents immediate or learned reapplication");
        String stored=new String(encode(confirmed),java.nio.charset.StandardCharsets.UTF_8);
        yes(!stored.contains("отметь")&&!stored.contains("схеме"),"no plaintext context in storage");
        System.out.println("EXACT_OWNED_CONTEXT_CHECKS_PASS");
        System.out.println("AUTO_RULES_SOURCE_CHECKS_PASS");
    }
}
