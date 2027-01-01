package pro.veor.phantom.keyboard;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

public final class EditorProof extends Instrumentation {
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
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
        void manual(){
            fresh();
            String raw="укажи "+SOURCE+" на схеме";
            deliver(raw);
            int start=raw.indexOf(SOURCE),anchor=ANCHOR+start;
            InputConnection connection=p.connection;
            must(connection.setSelection(anchor,anchor+SOURCE.length())&&
                    SOURCE.equals(CorrectionScope.selected(connection,anchor)),"explicit source selection");
            CorrectionMemory initial=reload();
            must(CorrectionMemory.same(initial,CorrectionMemory.empty()),"isolated empty profile");
            CorrectionMemory manual=initial.toggle(true,true).save(SOURCE,TARGET,true);
            must(store.save(initial,manual)&&CorrectionMemory.same(manual,reload()),"durable explicit pair");
            voice=new VoiceCorrections(host,p.handler,()->p.field.isShown()&&p.field.hasFocus(),
                    p::idle,message->notice=message,()->{});
            must(voice.remembered(host.editor,connection,ANCHOR,raw),"reopened profile offers exact pair");
            BooleanSupplier current=()->p.connection==connection&&p.field.hasFocus();
            must(!CorrectionScope.apply(connection,anchor,SOURCE,TARGET,current,false)&&
                    SOURCE.equals(CorrectionScope.selected(connection,anchor)),"no unconfirmed correction");
            must(CorrectionScope.apply(connection,anchor,SOURCE,reload().suggestion(SOURCE),current,true),
                    "confirmed manual range replacement");
            check(raw.replace(SOURCE,TARGET),start+TARGET.length(),"actual manual text and cursor");
            must(!reload().autoEnabled(),"manual choice never implies auto consent");
            dictate(RAW,null);
            must(voice.hasAutomaticAction()&&voice.automaticTap()&&reload().autoEnabled(),"separate automatic opt-in");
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
                AutoRules.Change rule=reload().auto.apply(CARET);
                must(count<3?rule==null:rule!=null&&CORRECT.equals(rule.after),"three independent caret confirmations");
            }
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
            must(!CorrectionMemory.same(beforeEdit,reload()),"explicit completion must persist");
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
            must(openStore().save(after,revised)&&!store.save(after,after.toggleAuto(false,true)),
                    "independent profile update wins stale comparison");
            must(!voice.automaticTap()&&!voice.hasAutomaticAction(),"old undo cannot cross profile revisions");
            check(FIXED,FIXED.length(),"newer profile prevents editor mutation");
            must(CorrectionMemory.same(revised,reload()),"newer profile survives");
        }
        void undo(){
            dictate(RAW,FIXED);
            CorrectionMemory before=reload();
            File guard=new File(host.directory,CorrectionStore.NAME+".lock");
            notice=null;
            try(RandomAccessFile owner=new RandomAccessFile(guard,"rw");
                    FileLock held=owner.getChannel().lock()){
                must(held.isValid()&&!voice.automaticTap()&&voice.hasAutomaticAction()&&
                        notice!=null&&!notice.isEmpty(),"guard contention preserves a visible retry");
                check(FIXED,FIXED.length(),"no editor mutation while guard busy");
            }catch(IOException ex){throw new AssertionError(ex);}
            must(CorrectionMemory.same(before,reload()),"busy undo cannot touch profile");
            check(FIXED,FIXED.length(),"lock release never replays automatically");
            must(voice.automaticTap()&&!voice.hasAutomaticAction(),"explicit retry consumes one undo");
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
    private void correctedEditor(ProofActivity p){
        AtomicReference<Corrections> ref=new AtomicReference<>();
        ui(()->ref.set(new Corrections(p)));
        Corrections probe=ref.get();
        ui(probe::manual);
        ui(probe::checkLegacy);
        for(int i=-1;i<=3;i++){
            ui(probe::caretEdit);
            SystemClock.sleep(320L);
            final int count=i;
            ui(()->probe.confirmCaret(count));
        }
        ui(()->probe.dictate(Corrections.CARET,Corrections.CORRECT));
        ui(probe::checkLegacy);
        for(int i=1;i<=3;i++){
            ui(()->probe.edit(Corrections.RAW,"слово","словечко"));
            SystemClock.sleep(320L); // Instrumentation thread only. No UI-thread delay.
            final int count=i;
            ui(()->{
                probe.confirmEdit();
                AutoRules.Change found=probe.reload().auto.apply(Corrections.RAW);
                must(count<3?found==null:found!=null&&Corrections.FIXED.equals(found.after),
                        "three separate confirmed edits required");
            });
        }
        for(String target:new String[]{"гранит","графит"}){
            ui(()->probe.edit(Corrections.OTHER,"гранат",target));
            SystemClock.sleep(320L);
            ui(probe::confirmEdit);
        }
        ui(probe::conflicts);
        ui(probe::undo);
        ui(probe::checkLegacy);
        ui(probe::finish);
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        ProofActivity a=null;
        try{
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
            correctedEditor(p);
            result.putString("stream","\nCORRECTIONS_PROOF_PASS caret_confirmed=3 no_implicit_caret=1 legacy_dictionary_readable=1 actual_range_edit=1 private_profile_reopen=1 longer_word_learning=3 conflict_block=1 changed_context=1 changed_connection=1 changed_profile=1 busy_guard_retry=1 exact_undo=1 IME_route=synthetic microphone_recording=not_tested ASR=synthetic\n"+
                    "EDITOR_PROOF_PASS real_Android_field=1 actual_inserts=2 stable_anchors=1 exact_cursor=1 quick_preparation_cancel=1 actual_handler_timeout=1 resume_overdue=1 max_synthetic_owners=1 idle_restore=1 microphone_recording=not_tested ASR=synthetic\n");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable ex){
            result.putString("stream","\nEDITOR_PROOF_FAIL "+ex.toString()+"\n");
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
