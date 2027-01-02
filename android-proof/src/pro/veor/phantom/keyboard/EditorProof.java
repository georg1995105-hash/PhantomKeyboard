package pro.veor.phantom.keyboard;

import android.inputmethodservice.InputMethodService;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.text.TextWatcher;
import android.view.inputmethod.InputConnectionWrapper;
import android.text.Editable;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import android.os.Bundle;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

public final class EditorProof extends Instrumentation {
    private String restart;
    @Override public void onCreate(Bundle args){
        super.onCreate(args);restart=args==null?null:args.getString("restart");start();
    }
    private static void must(boolean v,String m){if(!v)throw new AssertionError(m);}
    private void ui(Runnable r){
        AtomicReference<Throwable> error=new AtomicReference<>();
        runOnMainSync(()->{try{r.run();}catch(Throwable ex){error.set(ex);}});
        if(error.get()!=null)throw new AssertionError(error.get());
    }
    private void await(BooleanSupplier predicate,String phase){
        long end=SystemClock.elapsedRealtime()+5000L;
        do{
            AtomicReference<Boolean> ok=new AtomicReference<>(false);
            ui(()->ok.set(predicate.getAsBoolean()));
            if(ok.get())return;
            SystemClock.sleep(20L);
        }while(SystemClock.elapsedRealtime()<end);
        throw new AssertionError("Timeout "+phase);
    }
    // Real EditText, framework connection and private AtomicFile. The host only
    // supplies the current route. No service is installed as the user's IME.
    private static final class TestHost extends InputMethodService {
        final ProofActivity activity;
        final File directory;
        EditorInfo editor;
        TestHost(ProofActivity activity){
            this.activity=activity;
            directory=new File(activity.getNoBackupFilesDir(),"editor-proof-"+SystemClock.elapsedRealtimeNanos());
            must(directory.mkdir(),"isolated private profile");
        }
        @Override public Context getApplicationContext(){return this;}
        @Override public File getNoBackupFilesDir(){return directory;}
        @Override public EditorInfo getCurrentInputEditorInfo(){return editor;}
        @Override public InputConnection getCurrentInputConnection(){return activity.connection;}
    }
    private static final class Corrections {
        static final String RAW="мы слушали слово очень спокойно",FIXED="мы слушали словечко очень спокойно";
        static final String OTHER="отметь гранат на схеме",SOURCE="камен",TARGET="камень";
        static final int ANCHOR=ProofActivity.LEFT.length();
        final ProofActivity p;
        final TestHost host;
        final CorrectionStore store;
        VoiceCorrections voice;
        int previousStart,previousEnd;
        String notice;
        CorrectionMemory beforeEdit;
        Corrections(ProofActivity activity){
            p=activity;host=new TestHost(activity);store=openStore();
        }
        CorrectionStore openStore(){
            try{return new CorrectionStore(host);}
            catch(IOException ex){throw new AssertionError(ex);}
        }
        CorrectionMemory reload(){
            CorrectionMemory snapshot=openStore().load();
            must(snapshot!=null,"profile must reopen");
            return snapshot;
        }
        void bind(){
            EditorInfo info=new EditorInfo();
            p.token=new Object();p.connection=p.field.onCreateInputConnection(info);
            info.packageName=p.getPackageName();host.editor=info;
            must(p.connection!=null&&p.connection.getClass().getName().contains("EditableInputConnection")&&
                    CorrectionScope.allowed(info)&&p.field.hasFocus(),"allowed real field route");
            previousStart=previousEnd=-1;
        }
        void fresh(){
            if(voice!=null)voice.close();
            must(p.idle(),"proof starts with no backend owner");
            p.field.setText(ProofActivity.LEFT+ProofActivity.RIGHT);
            p.field.requestFocus();p.field.setSelection(ANCHOR);bind();
            check("",0,"empty owned span");
        }
        void check(String text,int cursor,String stage){
            int position=ANCHOR+cursor;
            must((ProofActivity.LEFT+text+ProofActivity.RIGHT).contentEquals(p.field.getText())&&
                    p.field.getSelectionStart()==position&&p.field.getSelectionEnd()==position,stage);
        }
        // Supply exactly the current framework selection and composition bounds
        // synchronously. This is a test bridge, not an installed IME callback.
        void selection(){
            int start=p.field.getSelectionStart(),end=p.field.getSelectionEnd();
            voice.nativeSelection(host.editor,p.connection,previousStart,previousEnd,start,end,
                    BaseInputConnection.getComposingSpanStart(p.field.getText()),
                    BaseInputConnection.getComposingSpanEnd(p.field.getText()));
            previousStart=start;previousEnd=end;
        }
        void deliver(String text){
            AndroidEditorBinding binding=new AndroidEditorBinding(p.route,ANCHOR);
            must(binding.valid()&&binding.forResult("","").insertVerified(text),"owned final delivery");
            check(text,text.length(),"exact insertion and anchored cursor");
        }
        void seedManual(){
            CorrectionMemory initial=reload();
            must(CorrectionMemory.same(initial,CorrectionMemory.empty()),"isolated empty profile");
            CorrectionMemory manual=initial.toggle(true,true).save(SOURCE,TARGET,true);
            must(CorrectionMemory.same(store.save(initial,manual),manual)&&CorrectionMemory.same(manual,reload()),"durable explicit pair");
        }
        void connect(){
            voice=new VoiceCorrections(host,p.handler,()->p.field.isShown()&&p.field.hasFocus(),
                    p::idle,message->notice=message,()->{});
        }
        void manual(){
            fresh();
            String raw="укажи "+SOURCE+" на схеме";
            deliver(raw);
            int start=raw.indexOf(SOURCE),anchor=ANCHOR+start;
            InputConnection connection=p.connection;
            must(connection.setSelection(anchor,anchor+SOURCE.length())&&
                    SOURCE.equals(CorrectionScope.selected(connection,anchor)),"explicit source selection");
            must(voice.remembered(host.editor,connection,ANCHOR,raw),"reopened profile offers exact pair");
            BooleanSupplier current=()->p.connection==connection&&p.field.hasFocus();
            must(!CorrectionScope.apply(connection,anchor,SOURCE,TARGET,current,false)&&
                    SOURCE.equals(CorrectionScope.selected(connection,anchor)),"no unconfirmed correction");
            must(CorrectionScope.apply(connection,anchor,SOURCE,reload().suggestion(SOURCE),current,true),
                    "confirmed manual range replacement");
            check(raw.replace(SOURCE,TARGET),start+TARGET.length(),"actual manual text and cursor");
            must(!reload().autoEnabled(),"manual choice never implies auto consent");
            dictate(RAW,null);
            must(voice.hasAutomaticAction()&&voice.automaticTap(),"separate automatic opt-in requested");
            check(RAW,RAW.length(),"consent cannot rewrite an existing insertion");
        }
        void dictate(String raw,String corrected){
            fresh();selection();
            AutoRules.Change change=voice.automaticFinal(host.editor,p.connection,ANCHOR,raw,"");
            must(corrected==null?change==null:change!=null&&corrected.equals(change.after),"exact context decision");
            String delivered=change==null?raw:change.after;
            deliver(delivered);
            voice.automaticRemembered(host.editor,p.connection,ANCHOR,delivered,change);
            if(change!=null)must(!voice.hasAutomaticAction(),"wait for actual final selection");
            selection();
            if(change!=null)must(voice.hasAutomaticAction(),"confirmed undo offered");
        }
        void edit(String raw,String word,String replacement){
            dictate(raw,null);
            beforeEdit=reload();
            int start=raw.indexOf(word);
            must(start>=0&&p.connection.setSelection(ANCHOR+start,ANCHOR+start+word.length()),"select exact word");
            selection();
            must(word.equals(CorrectionScope.selected(p.connection,ANCHOR+start))&&
                    p.connection.commitText(replacement,1),"edit actual selected word");
            selection();check(raw.replace(word,replacement),start+replacement.length(),"confirmed editor mutation");
        }
        static final String CARET="покажи район города сегодня",CORRECT="покажи районы города сегодня";
        void caretEdit(){
            dictate(CARET,null);
            beforeEdit=reload();
            int pos=CARET.indexOf("район")+5;
            must(p.connection.setSelection(ANCHOR+pos,ANCHOR+pos),"tap word end without selection");
            selection();
            must(p.connection.deleteSurroundingText(1,0),"ordinary backspace");
            selection();
            must(p.connection.setComposingText("ны",1),"ordinary text composition");
            selection();
            must(voice.pendingCaretEdit(host.editor,p.connection)==null,"no unfinished composition");
            must(p.connection.finishComposingText(),"finish composing");
            selection();
            check(CORRECT,pos+1,"real caret edit without a selection");
        }
        void confirmCaret(int count){
            voice.observe(true,host.editor,p.connection);
            must(CorrectionMemory.same(beforeEdit,reload()),"caret edit never learns on a pause");
            Object offer=voice.pendingCaretEdit(host.editor,p.connection);
            must(offer!=null,"edited pair is available for deliberate confirmation");
            if(count==-1){
                voice.confirmBeforeNextVoice(host.editor,p.connection);
                must(!voice.confirmCaretEdit(offer,host.editor,p.connection)&&
                        CorrectionMemory.same(beforeEdit,reload()),"an editor change and next mic cannot teach");
            }else if(count==0){
                bind();
                must(!voice.confirmCaretEdit(offer,host.editor,p.connection)&&
                        CorrectionMemory.same(beforeEdit,reload()),"foreign connection cannot confirm a caret edit");
            }else{
                must(voice.confirmCaretEdit(offer,host.editor,p.connection)&&
                        !voice.confirmCaretEdit(offer,host.editor,p.connection),"one explicit confirmation only");
            }
        }
        void checkCaret(int count){
                AutoRules.Change rule=reload().auto.apply(CARET);
                must(count<3?rule==null:rule!=null&&CORRECT.equals(rule.after),"three independent caret confirmations");
        }
        void checkLegacy(){
            try(java.io.DataInputStream in=new java.io.DataInputStream(
                    new java.io.FileInputStream(new File(host.directory,CorrectionStore.NAME)))){
                must("PHANTOM-CORRECTIONS-1".equals(in.readUTF())&&in.readBoolean(),"previous reader header");
                int n=in.readInt();boolean pairSeen=false;
                for(int i=0;i<n;i++){
                    String a=in.readUTF(),b=in.readUTF();
                    if(a.equals(SOURCE)&&b.equals(TARGET))pairSeen=true;
                }
                must(pairSeen&&in.read()==-1,"previous reader sees intact manual pair and exact EOF");
                must(reload().autoEnabled(),"context rules can reopen independently");
            }catch(IOException ex){throw new AssertionError(ex);}
        }
        void confirmEdit(){
            voice.observe(true,host.editor,p.connection);
            must(CorrectionMemory.same(beforeEdit,reload()),"pause alone cannot teach");
            voice.confirmBeforeNextVoice(host.editor,p.connection);
        }
        void conflicts(){
            CorrectionMemory after=reload();
            int start=OTHER.indexOf("гранат");
            AutoRules.Selection selected=AutoRules.select(OTHER,start,start+6);
            must(selected!=null&&after.learnAuto(selected,"гранит")==after&&after.auto.apply(OTHER)==null,
                    "conflicting confirmed edits block the rule");
            dictate(OTHER,null);
            dictate(RAW+" завтра",null);
            dictate(RAW+" девяносто",null);
            dictate(RAW,FIXED);
            InputConnection old=p.connection;
            bind();
            must(old!=p.connection&&!voice.automaticTap(),"stale undo cannot cross connections");
            check(FIXED,FIXED.length(),"foreign route untouched");
            must(CorrectionMemory.same(after,reload()),"foreign route cannot reject the original rule");

            dictate(RAW,FIXED);
            CorrectionMemory revised=after.save("луч","свет",true);
            must(CorrectionMemory.same(openStore().save(after,revised),revised)&&
                    store.save(after,after.toggleAuto(false,true))==null,
                    "independent profile update wins stale comparison");
            beforeEdit=revised;
            must(voice.automaticTap()&&!voice.automaticTap(),"exactly one asynchronous Undo request");
        }
        void staleProof(){
            must(!voice.hasAutomaticAction(),"old undo cannot cross profile revisions");
            check(FIXED,FIXED.length(),"newer profile prevents editor mutation");
            must(CorrectionMemory.same(beforeEdit,reload()),"newer profile survives");
        }
        void undoResult(){
            check(RAW,RAW.length(),"undo restores exact original, anchors and cursor");
            must(!voice.automaticTap(),"no replay after successful undo");
            CorrectionMemory after=reload();
            must(after.auto.apply(RAW)==null&&after.autoEnabled()&&
                    TARGET.equals(after.suggestion(SOURCE))&&"свет".equals(after.suggestion("луч")),
                    "reopened rejection and independent manual pairs");
            dictate(RAW,null);
            check(RAW,RAW.length(),"rejected substitution cannot return");
        }
        void finish(){
            if(voice!=null)voice.close();
            must(store.reset(reload())&&CorrectionMemory.same(CorrectionMemory.empty(),reload()),
                    "test profile reset");
            File guard=new File(host.directory,CorrectionStore.NAME+".lock");
            must(guard.delete()&&host.directory.delete(),"clean isolated test folder");
            p.seed();must(p.idle()&&p.exactEmpty(),"restore idle field");
        }
    }

    private void afterWrites(Corrections probe){
        boolean[] drained={false};
        ui(()->new CorrectionStore.Async(probe.host).load(m->drained[0]=true));
        await(()->drained[0],"ordered profile receipt");
    }
    private void freshProfile(Corrections probe,Runnable action){
        AtomicReference<Throwable> error=new AtomicReference<>();
        boolean[] done={false};
        ui(()->probe.voice.withFreshProfile(()->{
            try{action.run();}catch(Throwable ex){error.set(ex);}finally{done[0]=true;}
        }));
        await(()->done[0],"bounded final profile");
        if(error.get()!=null)throw new AssertionError(error.get());
        afterWrites(probe);
    }
    private void correctedEditor(ProofActivity p){
        AtomicReference<Corrections> ref=new AtomicReference<>();
        ui(()->ref.set(new Corrections(p)));
        Corrections probe=ref.get();
        probe.seedManual();
        ui(probe::connect);
        afterWrites(probe);
        freshProfile(probe,probe::manual);
        probe.checkLegacy();
        for(int i=-1;i<=3;i++){
            freshProfile(probe,probe::caretEdit);
            SystemClock.sleep(320L);
            final int count=i;
            ui(()->probe.confirmCaret(count));
            afterWrites(probe);
            if(count>0)probe.checkCaret(count);
        }
        freshProfile(probe,()->probe.dictate(Corrections.CARET,Corrections.CORRECT));
        probe.checkLegacy();
        for(int i=1;i<=3;i++){
            freshProfile(probe,()->probe.edit(Corrections.RAW,"слово","словечко"));
            SystemClock.sleep(320L);
            ui(probe::confirmEdit);
            afterWrites(probe);
            must(!CorrectionMemory.same(probe.beforeEdit,probe.reload()),"explicit completion must persist");
            AutoRules.Change found=probe.reload().auto.apply(Corrections.RAW);
            must(i<3?found==null:found!=null&&Corrections.FIXED.equals(found.after),
                    "three separate confirmed edits required");
        }
        for(String target:new String[]{"гранит","графит"}){
            freshProfile(probe,()->probe.edit(Corrections.OTHER,"гранат",target));
            SystemClock.sleep(320L);
            ui(probe::confirmEdit);
            afterWrites(probe);
            must(!CorrectionMemory.same(probe.beforeEdit,probe.reload()),"persist confirmed conflict");
        }
        freshProfile(probe,probe::conflicts);
        ui(probe::staleProof);
        freshProfile(probe,()->probe.dictate(Corrections.RAW,Corrections.FIXED));
        CorrectionMemory before=probe.reload();
        File guard=new File(probe.host.directory,CorrectionStore.NAME+".lock");
        try(RandomAccessFile owner=new RandomAccessFile(guard,"rw");FileLock held=owner.getChannel().lock()){
            must(held.isValid(),"test lock");
            ui(()->{probe.notice=null;must(probe.voice.automaticTap(),"request Undo under contention");});
            afterWrites(probe);
            ui(()->{
                must(probe.voice.hasAutomaticAction()&&probe.notice!=null&&probe.notice.contains("занят"),
                        "busy profile retains the explicit retry");
                probe.check(Corrections.FIXED,Corrections.FIXED.length(),"no editor mutation while busy");
            });
        }catch(IOException ex){throw new AssertionError(ex);}
        must(CorrectionMemory.same(before,probe.reload()),"busy Undo cannot touch profile");
        ui(()->{
            probe.check(Corrections.FIXED,Corrections.FIXED.length(),"release must not replay");
            must(probe.voice.automaticTap()&&!probe.voice.automaticTap(),"one explicit retry only");
        });
        afterWrites(probe);
        freshProfile(probe,probe::undoResult);
        probe.checkLegacy();
        ui(probe::finish);
    }

    private void missingCompletionProof(ProofActivity p){
        long[] released={0};
        ui(()->{
            must(p.interruptions==2,"two earlier watchdogs retired only after drain");
            p.seed();p.stall=true;p.mic.performClick();released[0]=p.id;
        });
        await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"lost callback recording");
        ui(()->{
            p.stop.performClick();
            p.endUnexpectedly();
            must(p.delivery.phase()==Finalization.Phase.FINALIZING&&p.panelSession==released[0]&&
                    p.owner==0&&p.interruptions==2,"release before deadline preserves queued result");
        });
        await(p::idle,"watchdog detaches panel after prior worker release");
        ui(()->must(p.delivery.outcome()==Finalization.Outcome.TIMED_OUT&&p.exactEmpty()&&
                p.interruptions==3&&p.cancels==3&&
                p.delivery.complete(released[0],"лишнее","","")==Finalization.Outcome.NONE&&p.exactEmpty(),
                "missing callback retires exactly once without an extra cancellation"));
    }

    private void recoveryProof(ProofActivity p){
        long[] lost=new long[2];
        ui(()->{
            p.stall=false;p.seed();p.mic.performClick();lost[0]=p.id;
            p.endUnexpectedly();
            must(p.idle()&&p.delivery.outcome()==Finalization.Outcome.BACKEND_FAILED&&
                    !p.delivery.recording(lost[0])&&p.exactEmpty(),"lost during preparation");
            p.mic.performClick();
        });
        await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"recover preparation");
        ui(()->{
            lost[1]=p.id;p.endUnexpectedly();
            must(p.idle()&&p.delivery.outcome()==Finalization.Outcome.BACKEND_FAILED&&
                    p.exactEmpty()&&!p.delivery.stop(lost[1],100),"lost recording before Stop");
            p.mic.performClick();
        });
        await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"recover recording");
        int[] writes={0,-1};
        ui(()->{
            p.settled="обычная ";p.preview=p.settled+"проба";
            must(p.connection.commitText(p.preview,1),"seed composing preview");
            p.field.addTextChangedListener(new TextWatcher(){
                @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                @Override public void afterTextChanged(Editable s){}
                @Override public void onTextChanged(CharSequence s,int start,int before,int count){
                    writes[0]++;writes[1]=start;
                }
            });
            p.stop.performClick();
            must(!p.delivery.backendReleased(lost[1])&&
                    p.delivery.complete(lost[1],"лишнее","","")==Finalization.Outcome.NONE,"late owner ignored");
        });
        await(p::idle,"recovered final idle");
        ui(()->must(p.exactFinal()&&p.deliveries==3&&p.maxOwners==1&&p.interruptions==5&&writes[0]==1&&
                writes[1]==ProofActivity.LEFT.length()+p.settled.length(),"rewrite open preview exactly once"));
    }

    private void deadlineProof(ProofActivity p){
        ui(()->{
            p.seed();
            int[] sends={0};
            p.connection=new InputConnectionWrapper(p.connection,false){
                @Override public boolean performEditorAction(int actionCode){sends[0]++;return false;}
            };
            // Inject only the monotonic clock. Writes still use the real field.
            long[] now={0};
            FinalDeliveryAdapter clocked=new FinalDeliveryAdapter(new FinalDeliveryAdapter.Scheduler(){
                @Override public void checkOwner(){must(Looper.myLooper()==Looper.getMainLooper(),"owner");}
                @Override public long now(){return now[0];}
                @Override public boolean post(Runnable action,long delay){return true;}
                @Override public void remove(Runnable action){}
            },new FinalDeliveryAdapter.Hooks(){
                @Override public void stopAndFinish(long id){}
                @Override public void cancelAndDrain(long id){}
                @Override public void state(long id,Finalization.Phase phase,Finalization.Outcome o,Finalization.Stage stage){}
            });
            long near=clocked.start(p.route,p.field.getSelectionStart());
            must(clocked.recording(near)&&clocked.stop(near,30000),"late start");
            now[0]=29990;
            must(!clocked.hasTimeFor(near,ContextualCorrections.PROFILE_BUDGET_MS)&&
                    clocked.complete(near,ProofActivity.WORDS,"","")==Finalization.Outcome.DELIVERED&&
                    clocked.backendReleased(near)&&p.exactFinal(),"late raw result entered once");
            long expired=clocked.start(p.route,p.field.getSelectionStart());
            must(clocked.recording(expired)&&clocked.stop(expired,30000),"expired start");
            now[0]=59990;
            must(!clocked.hasTimeFor(expired,ContextualCorrections.PROFILE_BUDGET_MS)&&
                    clocked.complete(expired,"поздно","","")==Finalization.Outcome.TIMED_OUT&&
                    clocked.backendReleased(expired)&&p.exactFinal()&&sends[0]==0,"no late write or send");
        });
    }

    // Only the proof APK's synthetic profile. Block a real read of the base
    // file, then a real AtomicFile write while the base stays readable.
    private void optOutProof(CorrectionStore.Async io,File root,CorrectionMemory saved,String raw,
                             boolean failRead,boolean personal,boolean leavePending){
        File base=new File(root,CorrectionStore.NAME),backup=new File(root,CorrectionStore.NAME+".fixture");
        File blocked=failRead?base:new File(root,CorrectionStore.AUTO_NAME+".new");
        File child=new File(blocked,"keep");
        CorrectionMemory.ChoiceGate choices=new CorrectionMemory.ChoiceGate();
        StringBuilder seen=new StringBuilder();
        if(failRead)must(base.renameTo(backup),"save synthetic profile");
        try{
            must(blocked.mkdir(),"prepare unavailable path");
            try{
                must(child.mkdir(),"prevent orphan cleanup");
                ui(()->{
                    CorrectionMemory off=choices.disable(saved,personal,null);
                    must(off!=null&&!off.autoEnabled()&&off.enabled!=personal&&!choices.allowsAutomatic(saved)&&
                            choices.allowsPersonal(saved)!=personal,
                            "disable before worker");
                    io.load(m->seen.append((failRead?m==null:CorrectionMemory.same(m,saved))?"P":"!"));
                    io.save(saved,off,m->{
                        choices.automaticSaved(m!=null);
                        if(personal)choices.personalSaved(m!=null);
                        seen.append(m==null?"X":"!");
                    });
                });
                await(()->seen.length()>=2,"failed profile access");
            }finally{
                if(child.exists())must(child.delete(),"release fixture");
                must(blocked.delete(),"unblock synthetic profile");
            }
        }finally{
            if(failRead)must(backup.renameTo(base),"restore synthetic profile");
        }
        ui(()->io.loadForFinal(4000,m->{
            AutoRules.Change edit=choices.allowsAutomatic(m)?m.auto.apply(raw):null;
            CorrectionMemory.Hit pair=choices.candidate(m,raw);
            CorrectionMemory.Hit phrase=choices.candidate(m,"новая фраза");
            boolean correctManual=personal?pair==null&&phrase==null:
                    pair!=null&&pair.offset==raw.indexOf("гранат")&&"гранит".equals(m.suggestion(pair.key))&&phrase!=null;
            seen.append(CorrectionMemory.sameProfile(m,saved)&&raw.equals(edit==null?raw:edit.after)&&
                    correctManual&&choices.disable(m,personal,null)!=null?"R":"!");
        }));
        await(()->seen.length()>=3,"reread after failed disable");
        ui(()->must("PXR".contentEquals(seen),"opt-out recovery read="+failRead+" personal="+personal+" "+seen));
        if(!leavePending)verifyPending(io,saved,raw,personal);
    }

    private static CorrectionMemory fixture(String raw){
        return learned(CorrectionMemory.empty().toggle(true,true).save("гранат","гранит",true)
                .toggleAuto(true,true),raw);
    }
    private static CorrectionMemory learned(CorrectionMemory base,String raw){
        int start=raw.indexOf("гранат");
        AutoRules.Selection selected=AutoRules.select(raw,start,start+6);
        return base.learnAuto(selected,"гранит").learnAuto(selected,"гранит").learnAuto(selected,"гранит");
    }

    // Use a fresh gate. The original process, its memory and its rejected
    // callbacks cannot be relied on after Android stops the IME.
    private void verifyPending(CorrectionStore.Async io,CorrectionMemory saved,String raw,boolean personal){
        CorrectionMemory.ChoiceGate fresh=new CorrectionMemory.ChoiceGate();
        CorrectionMemory pending=saved.withPending(personal?CorrectionMemory.HOLD_BOTH:CorrectionMemory.HOLD_AUTO);
        CorrectionMemory disabled=personal?saved.toggle(false,true):saved.toggleAuto(false,true);
        StringBuilder check=new StringBuilder();
        ui(()->{
            io.loadForFinal(4000,m->{
                boolean manual=fresh.candidate(m,raw)!=null&&fresh.candidate(m,"новая фраза")!=null;
                check.append(CorrectionMemory.same(m,pending)&&!fresh.allowsAutomatic(m)&&manual!=personal&&
                        fresh.allowsPersonal(m)!=personal?"H":"!");
            });
            // A stale panel has the same pairs but missed the intervening refusal.
            io.save(saved,saved.reset(true),m->check.append(m==null?"C":"!"));
            io.reset(saved,m->check.append(m==null?"D":"!"));
            io.save(pending,pending.remove("гранат",true),m->check.append(m!=null&&m.pending==pending.pending&&
                    !fresh.allowsAutomatic(m)&&fresh.allowsPersonal(m)!=personal?"M":"!"));
            io.save(pending.remove("гранат",true).withPending(pending.pending),saved,
                    m->check.append(CorrectionMemory.same(m,pending)?"P":"!"));
            io.save(pending,new CorrectionMemory.ChoiceGate().disable(pending,personal,null),m->check.append(CorrectionMemory.same(m,disabled)?"R":"!"));
            io.load(m->check.append(CorrectionMemory.same(m,disabled)&&m.size()==1?"O":"!"));
            io.save(disabled,saved,m->check.append(CorrectionMemory.same(m,saved)?"S":"!"));
            io.load(m->{
                CorrectionMemory.ChoiceGate next=new CorrectionMemory.ChoiceGate();
                check.append(CorrectionMemory.same(m,saved)&&next.allowsAutomatic(m)&&next.candidate(m,raw)!=null?"E":"!");
            });
        });
        await(()->check.length()>=9,"persistent opt-out, stale CAS and explicit retry");
        ui(()->must("HCDMPROSE".contentEquals(check),"persistent opt-out personal="+personal+" "+check));
    }

    private static final String REJECTED="отправь гранат на схеме";
    // Make only the main profile unreadable. The private lock and its existing
    // pending choice remain available, as in a failed provider/file read.
    private CorrectionMemory failedReadThenReload(CorrectionStore.Async io,CorrectionMemory expected,CorrectionMemory next){
        File root=getTargetContext().getNoBackupFilesDir();
        File base=new File(root,CorrectionStore.NAME),backup=new File(root,CorrectionStore.NAME+".fixture");
        StringBuilder check=new StringBuilder();
        must(base.renameTo(backup),"save replacement profile");
        try{
            must(base.mkdir(),"block replacement profile read");
            try{
                ui(()->io.save(expected,next,m->check.append(m==null?"X":"!")));
                await(()->check.length()==1,"stale Undo with unreadable profile");
            }finally{must(base.delete(),"unblock replacement profile");}
        }finally{must(backup.renameTo(base),"return replacement profile");}
        AtomicReference<CorrectionMemory> reloaded=new AtomicReference<>();
        ui(()->io.load(m->{reloaded.set(m);check.append(m!=null?"R":"!");}));
        await(()->check.length()==2,"read replacement after failure");
        ui(()->must("XR".contentEquals(check),"read recovery "+check));
        return reloaded.get();
    }

    private void replacedBeforeUndo(CorrectionStore.Async io,CorrectionMemory old,CorrectionMemory rejected,
                                    CorrectionMemory replacement,String raw){
        StringBuilder check=new StringBuilder();
        CorrectionMemory empty=CorrectionMemory.empty();
        ui(()->{
            io.reset(old,m->check.append(CorrectionMemory.same(m,empty)?"D":"!"));
            io.save(empty,replacement,m->check.append(CorrectionMemory.same(m,replacement)?"S":"!"));
        });
        await(()->check.length()==2,"profile reset and replacement");
        ui(()->must("DS".contentEquals(check),"replacement "+check));
        CorrectionMemory paused=failedReadThenReload(io,old,rejected);
        CorrectionMemory.ChoiceGate fresh=new CorrectionMemory.ChoiceGate();
        must(CorrectionMemory.same(paused,replacement.withPending(CorrectionMemory.HOLD_AUTO))&&
                !fresh.allowsAutomatic(paused)&&fresh.candidate(paused,raw)!=null,
                "only suspend automatic mode, no position from the old profile");
        CorrectionMemory off=replacement.toggleAuto(false,true);
        ui(()->{
            io.save(paused,paused.toggleAuto(false,true),m->check.append(CorrectionMemory.same(m,off)?"O":"!"));
            io.save(off,off.toggleAuto(true,true),m->check.append(CorrectionMemory.same(m,replacement)?"E":"!"));
            io.load(m->check.append(CorrectionMemory.same(m,replacement)&&fresh.allowsAutomatic(m)&&
                    m.auto.apply(raw)!=null&&"гранит".equals(m.suggestion("гранат"))?"R":"!"));
            io.reset(replacement,m->check.append(CorrectionMemory.same(m,empty)?"D":"!"));
            io.save(empty,old,m->check.append(CorrectionMemory.same(m,old)?"S":"!"));
        });
        await(()->check.length()==7,"re-enable without blocking a replacement rule");
        ui(()->must("DSOERDS".contentEquals(check),"unrelated rule or manual pair changed "+check));
    }

    private void prepareFailedUndo(CorrectionStore.Async io,CorrectionMemory saved,String raw){
        CorrectionMemory both=learned(saved,REJECTED);
        AutoRules.Change change=both.auto.apply(REJECTED);
        must(change!=null&&both.auto.apply(raw)!=null,"two active fixture rules");
        CorrectionMemory rejected=both.rejectAuto(change.key);
        StringBuilder check=new StringBuilder();
        ui(()->{
            io.save(saved,both,m->check.append(CorrectionMemory.same(m,both)?"S":"!"));
            io.save(both,rejected,m->check.append(CorrectionMemory.same(m,rejected)&&
                    new CorrectionMemory.ChoiceGate().allowsAutomatic(m)&&m.auto.apply(raw)!=null&&
                    m.auto.apply(REJECTED)==null?"U":"!"));
            io.reset(rejected,m->check.append(CorrectionMemory.same(m,CorrectionMemory.empty())?"D":"!"));
            io.save(CorrectionMemory.empty(),both,m->check.append(CorrectionMemory.same(m,both)?"S":"!"));
        });
        await(()->check.length()==4,"successful Undo and new profile");
        ui(()->must("SUDS".contentEquals(check),"ordinary Undo "+check));
        // Slot 1 now belongs to the neighbouring rule, then does not exist.
        replacedBeforeUndo(io,both,rejected,learned(fixture(REJECTED),raw),raw);
        replacedBeforeUndo(io,both,rejected,saved.save("камень","камни",true),raw);
        File blocked=new File(getTargetContext().getNoBackupFilesDir(),CorrectionStore.AUTO_NAME+".new");
        File child=new File(blocked,"keep");
        must(blocked.mkdir(),"prepare failed Undo");
        try{
            must(child.mkdir(),"keep failed Undo fixture");
            ui(()->io.save(both,rejected,m->check.append(m==null?"X":"!")));
            await(()->check.length()==5,"Undo write refusal");
            ui(()->must(check.charAt(4)=='X',"Undo write must fail"));
        }finally{
            if(child.exists())must(child.delete(),"release Undo fixture");
            must(blocked.delete(),"unblock Undo fixture");
        }
    }

    private void verifyUndoRestart(){
        CorrectionStore.Async io=new CorrectionStore.Async(getTargetContext());
        String raw="отметь гранат на схеме";
        CorrectionMemory both=learned(fixture(raw),REJECTED);
        CorrectionMemory blocked=both.rejectAuto(both.auto.apply(REJECTED).key);
        CorrectionMemory off=blocked.toggleAuto(false,true);
        CorrectionMemory.ChoiceGate fresh=new CorrectionMemory.ChoiceGate();
        AtomicReference<CorrectionMemory> recovered=new AtomicReference<>();
        StringBuilder check=new StringBuilder();
        ui(()->io.loadForFinal(4000,m->{
            recovered.set(m);
            check.append(CorrectionMemory.sameProfile(m,both)&&!fresh.allowsAutomatic(m)&&
                    fresh.candidate(m,REJECTED)!=null&&fresh.candidate(m,"новая фраза")!=null?"H":"!");
        }));
        await(()->check.length()==1,"Undo after force-stop");
        ui(()->must(check.charAt(0)=='H',"Undo must stay paused with manual suggestions"));
        CorrectionMemory pending=recovered.get();
        must(CorrectionMemory.same(pending,failedReadThenReload(io,pending,pending.toggleAuto(false,true))),
                "later read failure must preserve a previously verified pending rule");
        ui(()->{
            CorrectionMemory current=recovered.get();
            io.save(both,both.reset(true),m->check.append(m==null?"C":"!"));
            io.save(current,current.toggleAuto(false,true),m->check.append(CorrectionMemory.same(m,off)?"D":"!"));
            io.save(off,off.toggleAuto(true,true),m->check.append(CorrectionMemory.same(m,blocked)?"E":"!"));
            io.loadForFinal(4000,m->check.append(CorrectionMemory.same(m,blocked)&&fresh.allowsAutomatic(m)&&
                    m.auto.apply(REJECTED)==null&&m.auto.apply(raw)!=null&&
                    "гранит".equals(m.suggestion("гранат"))?"R":"!"));
            io.reset(blocked,m->check.append(CorrectionMemory.same(m,CorrectionMemory.empty())?"Y":"!"));
        });
        await(()->check.length()==6,"retry must keep just the rejected rule blocked");
        ui(()->must("HCDERY".contentEquals(check),"Undo recovery "+check));
    }

    private void restartProof(boolean personal){
        CorrectionStore.Async io=new CorrectionStore.Async(getTargetContext());
        String raw="отметь гранат на схеме";
        CorrectionMemory saved=fixture(raw);
        verifyPending(io,saved,raw,personal);
        if(personal){
            optOutProof(io,getTargetContext().getNoBackupFilesDir(),saved,raw,false,false,true);
        }else prepareFailedUndo(io,saved,raw);
    }

    // Exercise the previous dual-file format and the combined pre-release
    // format without using the current store to seed either profile.
    private void oldProfiles(File root,CorrectionMemory saved,String raw){
        File dir=new File(root,"old-profiles");
        must(dir.mkdir(),"isolated upgrade directory");
        Context scoped=new ContextWrapper(getTargetContext()){
            @Override public File getNoBackupFilesDir(){return dir;}
        };
        File manual=new File(dir,CorrectionStore.NAME),rules=new File(dir,CorrectionStore.AUTO_NAME);
        CorrectionMemory denied=saved.rejectAuto(saved.auto.apply(raw).key).toggleAuto(false,true);
        CorrectionMemory resumed=denied.toggleAuto(true,true);
        try{
            try(java.io.DataOutputStream out=new java.io.DataOutputStream(new java.io.FileOutputStream(manual))){
                denied.writeLegacy(out);
            }
            try(java.io.DataOutputStream out=new java.io.DataOutputStream(new java.io.FileOutputStream(rules))){
                denied.automaticOnly().write(out);
            }
            CorrectionStore store=new CorrectionStore(scoped);
            must(CorrectionMemory.same(store.load(),denied)&&!denied.autoEnabled(),"restore existing separate opt-out");
            must(CorrectionMemory.same(store.save(denied,resumed),resumed),"explicitly resume automatic mode");
            CorrectionMemory current=new CorrectionStore(scoped).load();
            must(CorrectionMemory.same(current,resumed)&&current.auto.apply(raw)==null&&
                    "гранит".equals(current.suggestion("гранат")),"preserve rejected rule and manual dictionary");
            must(store.reset(current),"reset isolated previous profile");
            try(java.io.DataOutputStream out=new java.io.DataOutputStream(new java.io.FileOutputStream(manual))){
                saved.write(out);
            }
            must(CorrectionMemory.same(store.load(),saved)&&CorrectionMemory.same(store.save(saved,denied),denied)&&
                    rules.isFile()&&CorrectionMemory.same(new CorrectionStore(scoped).load(),denied),
                    "combined profile migrates without losing opt-out");
            try(java.io.DataInputStream in=new java.io.DataInputStream(new java.io.FileInputStream(manual))){
                must("PHANTOM-CORRECTIONS-1".equals(in.readUTF())&&in.readBoolean()&&in.readInt()==1&&
                        "гранат".equals(in.readUTF())&&"гранит".equals(in.readUTF())&&in.read()==-1,
                        "manual dictionary remains readable on rollback");
            }
            must(store.reset(denied)&&new File(dir,CorrectionStore.NAME+".lock").delete()&&dir.delete(),
                    "clean isolated upgrade directory");
        }catch(IOException ex){throw new AssertionError(ex);}
    }

    private void interruptedSplitWrite(CorrectionStore.Async io,File root,CorrectionMemory saved,String raw){
        File blocked=new File(root,CorrectionStore.NAME+".new"),child=new File(blocked,"keep");
        CorrectionMemory partial=saved.toggleAuto(false,true).withPending(CorrectionMemory.HOLD_BOTH);
        CorrectionMemory off=saved.toggle(false,true);
        StringBuilder proof=new StringBuilder();
        must(blocked.mkdir(),"prepare failed second write");
        try{
            must(child.mkdir(),"keep failed manual path");
            ui(()->io.save(saved,off,m->proof.append(m==null?"X":"!")));
            await(()->proof.length()==1,"interrupted second write");
        }finally{
            if(child.exists())must(child.delete(),"release manual path");
            must(blocked.delete(),"unblock manual path");
        }
        ui(()->{
            io.load(m->{
                CorrectionMemory.ChoiceGate restarted=new CorrectionMemory.ChoiceGate();
                proof.append(CorrectionMemory.same(m,partial)&&!restarted.allowsAutomatic(m)&&
                        restarted.candidate(m,raw)==null&&"гранит".equals(m.suggestion("гранат"))?"H":"!");
            });
            io.save(partial,partial.toggle(false,true),m->proof.append(CorrectionMemory.same(m,off)?"D":"!"));
            io.save(off,saved,m->proof.append(CorrectionMemory.same(m,saved)?"R":"!"));
        });
        await(()->proof.length()>=4,"recover partial profile write");
        ui(()->must("XHDR".contentEquals(proof),"partial opt-out and manual retry "+proof));
    }

    private void profileProof(ProofActivity p){
        // Artificial delay inside the proof app's private directory lookup.
        // The real Android main Looper must return the raw result first.
        CountDownLatch gate=new CountDownLatch(1),entered=new CountDownLatch(1);
        Context scoped=new ContextWrapper(p.getApplicationContext()){
            @Override public Context getApplicationContext(){return this;}
            @Override public File getNoBackupFilesDir(){
                must(Looper.myLooper()!=Looper.getMainLooper(),"file access on UI");
                entered.countDown();
                try{must(gate.await(8,TimeUnit.SECONDS),"worker not released");}
                catch(InterruptedException ex){throw new AssertionError(ex);}
                return super.getNoBackupFilesDir();
            }
        };
        CorrectionStore.Async[] io=new CorrectionStore.Async[1];
        int[] calls={0};
        StringBuilder results=new StringBuilder();
        try{
            ui(()->{
                io[0]=new CorrectionStore.Async(scoped);
                io[0].loadForFinal(60,m->{calls[0]++;results.append(m==null?"T":"!");});
                CorrectionStore.Async.MenuRequest menu=new CorrectionStore.Async.MenuRequest();
                menu.read(io[0],m->results.append("!"));
                menu.close();
            });
            await(()->entered.getCount()==0&&calls[0]==1,"nonblocking profile timeout");
        }finally{gate.countDown();}
        CorrectionMemory empty=CorrectionMemory.empty();
        String raw="отметь гранат на схеме";
        CorrectionMemory saved=fixture(raw);
        CorrectionMemory.ChoiceGate choices=new CorrectionMemory.ChoiceGate();
        must(choices.allowsAutomatic(saved)&&saved.auto.apply(raw)!=null,"active rule before failed disable");
        ui(()->io[0].save(empty,saved,m->results.append(CorrectionMemory.same(m,saved)?"S":"!")));
        await(()->results.length()>=2,"save synthetic profile");
        File root=p.getApplicationContext().getNoBackupFilesDir();
        oldProfiles(root,saved,raw);
        interruptedSplitWrite(io[0],root,saved,raw);
        for(boolean personal:new boolean[]{true,false}){
            optOutProof(io[0],root,saved,raw,true,personal,false);
            optOutProof(io[0],root,saved,raw,false,personal,false);
        }
        ui(()->{
            io[0].save(empty,saved.toggle(false,true),m->{
                if(m==null)choices.failed();
                results.append(m==null?"C":"!");
            });
            io[0].reset(empty,m->results.append(m==null?"R":"!"));
            io[0].loadForFinal(4000,m->{
                AutoRules.Change edit=choices.allowsAutomatic(m)?m.auto.apply(raw):null;
                results.append(CorrectionMemory.same(m,saved)&&edit==null?"L":"!");
            });
            io[0].reset(saved,m->results.append(CorrectionMemory.same(m,empty)?"D":"!"));
            io[0].load(m->results.append(CorrectionMemory.same(m,empty)?"E":"!"));
        });
        await(()->results.length()>=7,"durable profile callbacks");
        ui(()->must(calls[0]==1&&"TSCRLDE".contentEquals(results),"late profile, CAS, reset: "+results));
        ui(()->io[0].save(empty,saved,m->results.append(CorrectionMemory.same(m,saved)?"S":"!")));
        await(()->results.length()==8,"prepare fresh process case");
        ui(()->must(results.charAt(7)=='S',"new synthetic profile"));
        // An unknown nonempty record must not reopen either mode.
        try(java.io.FileOutputStream damaged=new java.io.FileOutputStream(new File(root,CorrectionStore.NAME+".lock"))){
            damaged.write(127);
        }catch(java.io.IOException ex){throw new AssertionError(ex);}
        verifyPending(io[0],saved,raw,true);
        optOutProof(io[0],root,saved,raw,true,true,true);
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        ProofActivity a=null;
        try{
            if(restart!=null){
                if("undo".equals(restart))verifyUndoRestart();
                else{
                    must("personal".equals(restart)||"automatic".equals(restart),"unknown restart stage");
                    restartProof("personal".equals(restart));
                }
                result.putString("stream","\nRESTART_PROOF_PASS mode="+restart+" stale_rejected=1 retry=1 pairs_preserved=1\n");
                finish(Activity.RESULT_OK,result);return;
            }
            Intent i=new Intent(getTargetContext(),ProofActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a=(ProofActivity)startActivitySync(i);final ProofActivity p=a;
            await(()->p.field.hasWindowFocus()&&p.field.hasFocus(),"window-focus");
            ui(()->{
                must(p.idle()&&p.exactEmpty(),"initial editor");
                must(p.connection.getClass().getName().contains("EditableInputConnection"),"real framework connection");
                p.mic.performClick();
            });
            await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"first recording");
            ui(()->p.stop.performClick());
            await(p::idle,"ordinary final idle");
            ui(()->must(p.exactFinal()&&p.deliveries==1&&p.stops==1&&p.maxOwners==1,"one actual insertion between anchors"));

            final long[] cancelledId=new long[1];
            ui(()->{
                p.seed();p.mic.performClick();cancelledId[0]=p.id;
                must(p.delivery.phase()==Finalization.Phase.PREPARING,"quick stop preparing");
                p.stop.performClick();
                must(!p.delivery.canStart()&&p.delivery.outcome()==Finalization.Outcome.PREPARATION_CANCELLED,"preparation cancel outcome");
                p.begin();
                must(p.owner==cancelledId[0]&&p.owners==1,"second owner rejected while draining");
            });
            await(p::idle,"quick stop release");
            ui(()->{
                must(p.exactEmpty()&&p.recordings==1&&p.deliveries==1&&p.cancels==1,"no recording or write after quick cancel");
                p.mic.performClick();
                must(p.id!=cancelledId[0]&&p.owners==1&&p.maxOwners==1,"new generation after released work");
            });
            await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"next recording");
            ui(()->p.stop.performClick());
            await(p::idle,"next final idle");
            ui(()->must(p.exactFinal()&&p.deliveries==2&&p.stops==2&&p.recordings==2,"second actual editor insertion"));

            final long[] timeoutId=new long[1];
            ui(()->{p.seed();p.stall=true;p.mic.performClick();timeoutId[0]=p.id;});
            await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"stalled backend recorder");
            ui(()->p.stop.performClick());
            await(p::idle,"actual Handler deadline");
            ui(()->{
                must(p.delivery.outcome()==Finalization.Outcome.TIMED_OUT&&p.exactEmpty()&&p.cancels==2&&p.maxOwners==1,"actual timeout and idle controls");
                must(p.delivery.complete(timeoutId[0],"late","","")==Finalization.Outcome.NONE&&p.exactEmpty(),"late final cannot write");
            });
            ui(()->{p.seed();p.stall=true;p.mic.performClick();});
            await(()->p.delivery.phase()==Finalization.Phase.RECORDING,"resume deadline input");
            ui(()->{
                p.stop.performClick();
                // Simulate a delayed owner queue; elapsedRealtime already crossed deadline.
                SystemClock.sleep(180L);
                must(p.delivery.checkDeadline(p.id),"resume checks overdue absolute watchdog");
            });
            await(p::idle,"resume deadline release");
            ui(()->must(p.exactEmpty()&&p.cancels==3&&p.maxOwners==1,"overdue watchdog removed exactly once"));
            missingCompletionProof(p);
            recoveryProof(p);
            deadlineProof(p);
            correctedEditor(p);
            profileProof(p);
            result.putString("stream","\nSPLIT_PROFILE_PROOF_PASS separate_opt_out=1 prior_block=1 combined_migration=1 rollback_dictionary=1 interrupted_write=1 manual_retry=1\nCORRECTIONS_PROOF_PASS caret_confirmed=3 no_implicit_caret=1 legacy_dictionary_readable=1 actual_range_edit=1 private_profile_reopen=1 longer_word_learning=3 conflict_block=1 changed_context=1 changed_connection=1 changed_profile=1 busy_guard_retry=1 exact_undo=1 IME_route=synthetic microphone_recording=not_tested ASR=synthetic\nRECOVERY_PROOF_PASS lost_preparation=1 lost_recording=1 exact_preview_rewrite=1 stale_result_rejected=1 async_profile=1 deadline_once=1 stale_save_rejected=1 stale_reset_rejected=1 lost_panel_owner=1 late_raw_once=1 late_sends=0 closed_menu=1 failed_disable_raw=1 lost_completion_after_release=1 failed_read_raw=1 failed_write_raw=1 personal_opt_out_no_candidate=1 auto_opt_out_manual_pair=1\nEDITOR_PROOF_PASS real_Android_field=1 actual_inserts=2 stable_anchors=1 exact_cursor=1 quick_preparation_cancel=1 actual_handler_timeout=1 resume_overdue=1 max_synthetic_owners=1 idle_restore=1 microphone_recording=not_tested ASR=synthetic\n");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable ex){
            result.putString("stream","\nEDITOR_PROOF_FAIL "+ex.toString()+"\n");
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
