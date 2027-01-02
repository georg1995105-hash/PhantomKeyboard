package pro.veor.phantom.keyboard;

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
        File blocked=failRead?base:new File(root,CorrectionStore.NAME+".new");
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
        File blocked=new File(getTargetContext().getNoBackupFilesDir(),CorrectionStore.NAME+".new");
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
        ui(()->{
            must(check.charAt(0)=='H',"Undo must stay paused with manual suggestions");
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
            profileProof(p);
            result.putString("stream","\nRECOVERY_PROOF_PASS lost_preparation=1 lost_recording=1 exact_preview_rewrite=1 stale_result_rejected=1 async_profile=1 deadline_once=1 stale_save_rejected=1 stale_reset_rejected=1 lost_panel_owner=1 late_raw_once=1 late_sends=0 closed_menu=1 failed_disable_raw=1 lost_completion_after_release=1 failed_read_raw=1 failed_write_raw=1 personal_opt_out_no_candidate=1 auto_opt_out_manual_pair=1\nEDITOR_PROOF_PASS real_Android_field=1 actual_inserts=2 stable_anchors=1 exact_cursor=1 quick_preparation_cancel=1 actual_handler_timeout=1 resume_overdue=1 max_synthetic_owners=1 idle_restore=1 microphone_recording=not_tested ASR=synthetic\n");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable ex){
            result.putString("stream","\nEDITOR_PROOF_FAIL "+ex.toString()+"\n");
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
