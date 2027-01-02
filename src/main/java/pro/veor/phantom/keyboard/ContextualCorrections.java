package pro.veor.phantom.keyboard;

import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Public boundary for an existing keyboard screen to use the independently
 * owned contextual correction implementation. The existing screen keeps its
 * personal-corrections menu, controls and layout. No microphone or Send action
 * is performed here. The underlying implementation remains owner-thread only.
 */
public final class ContextualCorrections {
    public static final long PROFILE_BUDGET_MS=100;
    private final VoiceCorrections delegate;

    public ContextualCorrections(InputMethodService ime,Handler main,
                                 BooleanSupplier shown,BooleanSupplier idle,
                                 Consumer<String> notice,Runnable changed) {
        delegate=new VoiceCorrections(ime,main,shown,idle,notice,changed);
    }

    /** Holds one bounded, already matched local candidate until final delivery. */
    public static final class Change {
        private final AutoRules.Change value;
        private Change(AutoRules.Change value){this.value=value;}
        public String after(){return value.after;}
    }

    /** Enclose one ordinary final callback. Resolves on the main thread once
     * with the current profile, or with corrections disabled if unavailable. */
    public void withFreshProfile(Runnable complete){delegate.withFreshProfile(complete);}

    public boolean menuAllowed(){return delegate.menuAllowed();}
    public void show(View existingAnchor){delegate.show(existingAnchor);}
    public void close(){delegate.close();}
    public void observe(boolean visible,EditorInfo editor,InputConnection connection){
        delegate.observe(visible,editor,connection);
    }
    public boolean remembered(EditorInfo editor,InputConnection connection,int anchor,String exact){
        return delegate.remembered(editor,connection,anchor,exact);
    }
    public void confirmBeforeNextVoice(EditorInfo editor,InputConnection connection){
        delegate.confirmBeforeNextVoice(editor,connection);
    }

    public Change automaticFinal(EditorInfo editor,InputConnection connection,int anchor,
                                 String raw,String settled) {
        AutoRules.Change found=delegate.automaticFinal(editor,connection,anchor,raw,settled);
        return found==null?null:new Change(found);
    }

    /** Call only after verified ordinary final insertion; not after failures or Send. */
    public void automaticRemembered(EditorInfo editor,InputConnection connection,int anchor,
                                    String exact,Change change){
        delegate.automaticRemembered(editor,connection,anchor,exact,change==null?null:change.value);
    }

    /** The action remains in the existing personal-corrections menu, not a row. */
    public boolean hasAutomaticAction(){return delegate.hasAutomaticAction();}

    /** Forward only the processed numeric callback of the existing input service. */
    public void nativeSelection(EditorInfo editor,InputConnection connection,
                                int oldStart,int oldEnd,int newStart,int newEnd,
                                int composingStart,int composingEnd) {
        delegate.nativeSelection(editor,connection,oldStart,oldEnd,newStart,newEnd,composingStart,composingEnd);
    }
}
