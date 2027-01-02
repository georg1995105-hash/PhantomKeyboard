package pro.veor.phantom.keyboard;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.inputmethod.InputConnection;

/**
 * UI-thread adapter for ordinary local dictation. Backend notifications must be
 * posted to this same owner thread with their original generation. An explicit
 * Stop requests drain and a real Handler deadline; no path sends an editor action.
 */
public final class FinalDeliveryAdapter {
    public interface Route {
        Object currentToken();
        InputConnection currentConnection();
        boolean allowed();
    }

    public interface Hooks {
        /** Stop the recording normally and drain the final audio. */
        void stopAndFinish(long generation);
        /** Request cancellation/drain; do NOT release in-flight native resources. */
        void cancelAndDrain(long generation);
        /** Both owners ended before Stop, or a terminal callback missed its
         * deadline. Invoked at most once after actual release and IDLE. */
        default void interrupted(long generation){}
        /** Render the phase/outcome. Duplicate progress never causes repeated redraw. */
        void state(long generation,Finalization.Phase phase,Finalization.Outcome outcome,
                   Finalization.Stage terminalStage);
    }

    interface Binding {
        boolean valid();
        Finalization.Editor forResult(String own,String stable);
    }
    interface Scheduler {
        void checkOwner();
        long now();
        boolean post(Runnable action,long delay);
        void remove(Runnable action);
    }

    private final Finalization gate=new Finalization();
    private final Hooks hooks;
    private final Scheduler clock;
    private Binding binding;
    private long active,cancelRequested,deadline,lastRenderedId,lastInterrupted;
    private Finalization.Phase lastPhase;
    private Finalization.Outcome lastOutcome;
    private Runnable watchdog;

    public FinalDeliveryAdapter(Handler main,Hooks hooks) {
        this(androidScheduler(main),hooks);
    }

    private static Scheduler androidScheduler(Handler owner) {
        if(owner==null||owner.getLooper()!=Looper.getMainLooper())throw new IllegalArgumentException("Expected main Handler");
        return new Scheduler() {
            @Override public void checkOwner(){
                if(Looper.myLooper()!=owner.getLooper())throw new IllegalStateException("Wrong owner thread");
            }
            @Override public long now(){return SystemClock.elapsedRealtime();}
            @Override public boolean post(Runnable action,long delay){return owner.postDelayed(action,delay);}
            @Override public void remove(Runnable action){owner.removeCallbacks(action);}
        };
    }

    FinalDeliveryAdapter(Scheduler clock,Hooks hooks) {
        if(clock==null||hooks==null)throw new IllegalArgumentException("Missing owner");
        this.clock=clock;this.hooks=hooks;
    }

    public long start(Route route,int anchor) {
        clock.checkOwner();
        if(route==null||!gate.canStart())return 0;
        try{return startBinding(new AndroidEditorBinding(route,anchor));}
        catch(RuntimeException|LinkageError ex){return 0;}
    }

    long startBinding(Binding candidate) {
        clock.checkOwner();
        if(candidate==null||!gate.canStart()||!candidate.valid())return 0;
        long id=gate.start(clock.now());
        if(id<=0)return 0;
        active=id;binding=candidate;
        render();
        return id;
    }

    public Finalization.Phase phase(){clock.checkOwner();return gate.phase();}
    public Finalization.Outcome outcome(){clock.checkOwner();return gate.outcome();}
    public boolean canStart(){clock.checkOwner();return gate.canStart();}
    private boolean matches(long id){return id>0&&id==active&&!gate.canStart();}

    public boolean recording(long id) {
        clock.checkOwner();
        if(!matches(id)||!gate.recording(id))return false;
        render();return true;
    }

    public boolean stop(long id,long budgetMillis) {
        clock.checkOwner();
        if(!matches(id))return false;
        long now=clock.now();
        if(!gate.stop(id,now,budgetMillis))return false;
        if(gate.phase()==Finalization.Phase.FINALIZING) {
            deadline=now>Long.MAX_VALUE-budgetMillis?Long.MAX_VALUE:now+budgetMillis;
            if(arm(id,Math.max(1L,deadline-now))) {
                render();
                if(matches(id)&&gate.phase()==Finalization.Phase.FINALIZING)
                    try{hooks.stopAndFinish(id);}catch(RuntimeException ex){backendFailed(id);}
            }
        } else reconcile(id);
        return true;
    }

    private void disarm() {
        Runnable pending=watchdog;watchdog=null;
        if(pending!=null)clock.remove(pending);
    }

    private boolean arm(long id,long delay) {
        disarm();
        Runnable task=()->onDeadline(id);
        watchdog=task;
        try{if(clock.post(task,delay))return true;}catch(RuntimeException ignored){}
        watchdog=null;
        backendFailed(id);
        return false;
    }

    /** Optional work must fit within the existing deadline, never extend it. */
    public boolean hasTimeFor(long id,long budgetMillis) {
        clock.checkOwner();
        return budgetMillis>0&&matches(id)&&gate.phase()==Finalization.Phase.FINALIZING&&
                deadline-clock.now()>budgetMillis;
    }

    /** Recheck the same absolute deadline when the UI resumes or becomes visible. */
    public boolean checkDeadline(long id) {
        clock.checkOwner();
        if(!matches(id)||gate.phase()!=Finalization.Phase.FINALIZING)return false;
        if(!gate.expire(id,clock.now()))return false;
        reconcile(id);return true;
    }

    private void onDeadline(long id) {
        clock.checkOwner();
        if(!matches(id)||gate.phase()!=Finalization.Phase.FINALIZING)return;
        long now=clock.now();
        if(gate.expire(id,now))reconcile(id);
        else arm(id,Math.max(1L,deadline-now)); // Early scheduling does not extend the deadline.
    }

    /** Must be dispatched by the owner from actual backend events, not guesses. */
    public boolean stage(long id,Finalization.Stage stage) {
        clock.checkOwner();
        if(!matches(id))return false;
        boolean changed=gate.stage(id,stage,clock.now());
        if(gate.phase()!=Finalization.Phase.FINALIZING)reconcile(id);
        return changed;
    }

    public Finalization.Outcome complete(long id,String text,String verifiedOwn,String stableOwn) {
        clock.checkOwner();
        if(!matches(id)||gate.phase()!=Finalization.Phase.FINALIZING)return Finalization.Outcome.NONE;
        Finalization.Editor target=null;
        if(text!=null&&!text.isEmpty()&&binding!=null) {
            try{target=binding.forResult(verifiedOwn,stableOwn);}
            catch(RuntimeException|LinkageError ignored){}
        }
        Finalization.Outcome result=gate.result(id,text,clock.now(),target);
        reconcile(id);return result;
    }

    public boolean cancel(long id) {
        clock.checkOwner();
        if(!matches(id)||!gate.cancel(id))return false;
        reconcile(id);return true;
    }

    public boolean backendFailed(long id) {
        clock.checkOwner();
        if(!matches(id)||!gate.backendFailed(id))return false;
        reconcile(id);return true;
    }

    /** Only after both capture and serial decoder ownership have really ended. */
    public boolean backendReleased(long id) {
        clock.checkOwner();
        if(!matches(id))return false;
        boolean interrupted=gate.phase()==Finalization.Phase.PREPARING||gate.phase()==Finalization.Phase.RECORDING;
        if(!gate.backendReleased(id))return false;
        reconcile(id);
        if(interrupted)notifyInterrupted(id);
        return true;
    }

    private void notifyInterrupted(long id) {
        if(id!=active||!gate.canStart()||lastInterrupted==id)return;
        lastInterrupted=id;
        try{hooks.interrupted(id);}catch(RuntimeException ignored){}
    }

    private void reconcile(long id) {
        if(id!=active)return;
        if(gate.phase()!=Finalization.Phase.FINALIZING)disarm();
        if(gate.canStart())binding=null;
        if(gate.needsDrain()&&cancelRequested!=id&&
                gate.outcome()!=Finalization.Outcome.DELIVERED&&gate.outcome()!=Finalization.Outcome.EMPTY) {
            cancelRequested=id;
            try{hooks.cancelAndDrain(id);}catch(RuntimeException ignored){
                // Ownership is still DRAINING: never assume release after an error.
            }
        }
        boolean timedOut=gate.canStart()&&gate.outcome()==Finalization.Outcome.TIMED_OUT;
        render();
        // The worker can release before the watchdog fires or during drain.
        // Never retire a replacement generation started by a reentrant render.
        if(timedOut)notifyInterrupted(id);
    }

    private void render() {
        long id=active;Finalization.Phase phase=gate.phase();
        Finalization.Outcome outcome=gate.outcome();
        if(id==lastRenderedId&&phase==lastPhase&&outcome==lastOutcome)return;
        lastRenderedId=id;lastPhase=phase;lastOutcome=outcome;
        try{hooks.state(id,phase,outcome,gate.terminalStage());}catch(RuntimeException ignored){}
    }
}
