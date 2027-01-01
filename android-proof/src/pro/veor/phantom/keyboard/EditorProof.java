package pro.veor.phantom.keyboard;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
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
            result.putString("stream","\nEDITOR_PROOF_PASS real_Android_field=1 actual_inserts=2 stable_anchors=1 exact_cursor=1 quick_preparation_cancel=1 actual_handler_timeout=1 resume_overdue=1 max_synthetic_owners=1 idle_restore=1 microphone_recording=not_tested ASR=synthetic\n");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable ex){
            result.putString("stream","\nEDITOR_PROOF_FAIL "+ex.toString()+"\n");
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
