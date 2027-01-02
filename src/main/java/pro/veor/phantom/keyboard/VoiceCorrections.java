package pro.veor.phantom.keyboard;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Opt-in local suggestions and contextual correction of verified voice-owned finals.
 * Main thread only; no automatic reads outside a bounded owned insertion. */
final class VoiceCorrections {
    static final long TTL_MS=90000;
    private final InputMethodService ime;
    private final Handler main;
    private final BooleanSupplier shown,idle;
    private final Consumer<String> notice;
    private final Runnable changed;
    private static Shared canonical;
    private final Shared state;
    private final CorrectionStore.Async store;
    private boolean freshFinal;
    private Candidate candidate;
    private PopupMenu menu;
    private PopupWindow confirm;
    private Route activeRoute;
    private final Runnable expire=this::clearCandidate;
    VoiceCorrections(InputMethodService ime,Handler main,BooleanSupplier shown,BooleanSupplier idle,
                     Consumer<String> notice,Runnable changed){
        this.ime=ime;this.main=main;this.shown=shown;this.idle=idle;
        this.notice=notice;this.changed=changed;
        state=shared(ime);store=state.store;
    }
    // Canonical application-process state, no strong IME/editor/view reference.
    private static final class Shared {
        final CorrectionStore.Async store;
        CorrectionMemory memory;
        long revision;
        boolean writing;
        final CorrectionMemory.ChoiceGate choices=new CorrectionMemory.ChoiceGate();
        Shared(CorrectionStore.Async s){
            store=s;
            if(store!=null)store.load(now->{
                if(!writing&&revision==0){memory=now;revision++;}
            });
        }
    }
    private static synchronized Shared shared(InputMethodService ime){
        if(canonical==null){
            CorrectionStore.Async worker=null;
            try{worker=new CorrectionStore.Async(ime);}catch(RuntimeException|LinkageError ignored){}
            canonical=new Shared(worker);
        }
        return canonical;
    }
    private static boolean supported(){return android.os.Build.VERSION.SDK_INT>=34;}
    private boolean enabled(){return !state.writing&&state.choices.allowsPersonal(state.memory);}
    // Before any explicit action, check the durable profile. A stale menu/candidate
    // is invalidated even if another VoicePanel or process deleted/disabled state.memory.


    private static final long AUTO_TTL_MS=30000;
    private static final class Learning {
        final Candidate owner; final long deadline;
        AutoRules.Selection selected; String typed; long since;
        int lastStart,lastEnd; boolean complete;
        int caret=-1;
        Object offer;
        Learning(Candidate c,long now){
            owner=c;deadline=now+AUTO_TTL_MS;
            lastStart=lastEnd=c.anchor+c.exact.length();
        }
    }
    private static final class Undo {
        final Candidate owner; final AutoRules.Change change; final long deadline,syncDeadline;
        final int initialStart,initialEnd; final boolean initialComposing;
        boolean confirmed;
        Undo(Candidate c,AutoRules.Change x,long now,int start,int end,boolean composing){
            owner=c;change=x;deadline=now+AUTO_TTL_MS;syncDeadline=now+1500;
            initialStart=start;initialEnd=end;initialComposing=composing;
            confirmed=AutoRules.finalNumeric(c.anchor+c.exact.length(),start,end,composing);
        }
    }
    private Learning learning;
    private Undo undo;
    // Keep only an identity token between selection and verified delivery.
    private WeakReference<AutoRules.Change> prepared=new WeakReference<>(null);
    private Candidate preparedOwner;
    private Candidate autoConsent;
    private boolean offeredAutoConsent;
    // Only the actual native onUpdateSelection callback may establish these numeric
    // bounds. No selection text probe is used to discover them.
    private WeakReference<EditorInfo> numericEditor=new WeakReference<>(null);
    private WeakReference<InputConnection> numericConnection=new WeakReference<>(null);
    private int numericStart=-1,numericEnd=-1;
    private boolean numericComposing;
    private int numericType,numericField,numericOptions,numericCompositionStart,numericCompositionEnd;
    private String numericPackage;
    private boolean numericReady(EditorInfo e,InputConnection ic){
        return e!=null&&ic!=null&&numericEditor.get()==e&&numericConnection.get()==ic&&
            numericStart>=0&&numericEnd>=numericStart&&CorrectionScope.allowed(e)&&
            e.inputType==numericType&&e.fieldId==numericField&&e.imeOptions==numericOptions&&
            java.util.Objects.equals(e.packageName,numericPackage);
    }
    private boolean currentVoiceCursor(EditorInfo e,InputConnection ic,int anchor){
        return numericReady(e,ic)&&AutoRules.voiceCursor(anchor,numericStart,numericEnd,
                numericCompositionStart,numericCompositionEnd);
    }
    private void clearNumeric(){
        numericEditor.clear();numericConnection.clear();numericPackage=null;
        numericStart=numericEnd=numericCompositionStart=numericCompositionEnd=-1;numericComposing=false;
    }
    private android.widget.PopupWindow autoPopup;
    private WeakReference<View> autoChipAnchor=new WeakReference<>(null);
    private Runnable autoChipAfterAction;
    private void dismissAutoPopup(){if(autoPopup!=null){android.widget.PopupWindow p=autoPopup;autoPopup=null;try{p.dismiss();}catch(RuntimeException ignored){}}}
    private void clearAutoChip(){dismissAutoPopup();autoChipAnchor.clear();autoChipAfterAction=null;}
    private final Runnable expireAutomatic=this::closeAutomatic;
    private void closeAutomatic(){
        main.removeCallbacks(expireAutomatic);
        prepared.clear();preparedOwner=null;learning=null;undo=null;autoConsent=null;clearAutoChip();
    }
    private void expireAfter(long ttl){
        if(!main.postDelayed(expireAutomatic,ttl))closeAutomatic();
    }
    private int autoDp(int x){return Math.round(x*ime.getResources().getDisplayMetrics().density);}
    /** A single unobtrusive direct action, anchored to the existing mic, no new row. */
    void showAutomaticChip(View anchor,Runnable afterAction){
        if(!hasAutomaticAction())return;
        autoChipAnchor=new WeakReference<>(anchor);autoChipAfterAction=afterAction;
        renderAutomaticChip();
    }
    private void renderAutomaticChip(){
        dismissAutoPopup();String label=automaticActionLabel();View anchor=autoChipAnchor.get();
        Runnable afterAction=autoChipAfterAction;
        if(label.isEmpty()||anchor==null||!anchor.isAttachedToWindow()||!anchor.isShown()||!CorrectionScope.sameNow(idle))return;
        try{
            android.widget.TextView action=new android.widget.TextView(ime);
            action.setText(label);action.setTextSize(13);action.setTextColor(0xfff1f3f5);
            action.setPadding(autoDp(12),autoDp(8),autoDp(12),autoDp(8));action.setSaveEnabled(false);
            android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xff34383e);bg.setCornerRadius(autoDp(14));action.setBackground(bg);
            android.widget.PopupWindow p=new android.widget.PopupWindow(action,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,android.view.ViewGroup.LayoutParams.WRAP_CONTENT,false);
            p.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            p.setOutsideTouchable(true);p.setTouchable(true);p.setElevation(autoDp(4));autoPopup=p;
            p.setOnDismissListener(()->{if(autoPopup==p)autoPopup=null;});
            Undo offered=undo;Candidate consent=autoConsent;
            action.setOnClickListener(v->{
                if(autoPopup!=p||offered!=undo||consent!=autoConsent)return;
                automaticTap(afterAction);
            });
            int[] xy=new int[2];anchor.getLocationOnScreen(xy);
            p.showAtLocation(anchor,android.view.Gravity.TOP|android.view.Gravity.LEFT,
                Math.max(autoDp(4),xy[0]-autoDp(150)),Math.max(autoDp(4),xy[1]-autoDp(44)));
        }catch(RuntimeException|LinkageError ex){dismissAutoPopup();}
    }
    private boolean sameAutomatic(Candidate c,EditorInfo e,InputConnection ic,long now){
        return c!=null&&sameAutomatic(c,e,ic,now,c.revision);
    }
    private boolean sameAutomatic(Candidate c,EditorInfo e,InputConnection ic,long now,long revision){
        try{return c!=null&&numericReady(e,ic)&&revision==state.revision&&c.same(e,ic,now)&&
            CorrectionScope.sameNow(shown)&&e==ime.getCurrentInputEditorInfo()&&ic==ime.getCurrentInputConnection();}
        catch(RuntimeException|LinkageError ex){return false;}
    }
    private boolean automaticEnabled(){return supported()&&!state.writing&&state.choices.allowsAutomatic(state.memory);}
    AutoRules.Change automaticFinal(EditorInfo e,InputConnection ic,int anchor,String raw,String settled){
        prepared.clear();preparedOwner=null;
        if(!freshFinal||!automaticEnabled()||!currentVoiceCursor(e,ic,anchor)||!CorrectionScope.allowed(e)||
                raw==null||settled==null||anchor<0||anchor>Integer.MAX_VALUE-raw.length()||
                !CorrectionScope.sameNow(shown))return null;
        try{
            if(!automaticEnabled()||!currentVoiceCursor(e,ic,anchor)||!CorrectionScope.sameNow(shown)||
                    e!=ime.getCurrentInputEditorInfo()||ic!=ime.getCurrentInputConnection())return null;
            AutoRules.Change c=state.memory.auto.apply(raw);
            if(c==null||!c.openAfter(settled)||anchor>Integer.MAX_VALUE-c.after.length())return null;
            preparedOwner=new Candidate(e,ic,anchor,"",SystemClock.elapsedRealtime(),state.revision);
            prepared=new WeakReference<>(c);
            return c;
        }catch(RuntimeException|LinkageError ex){return null;}
    }
    /** Only the existing verified complete normal Stop calls this; no capture/partial text.
     * With no verified native numeric callback the whole automatic mode stays inert. */
    void automaticRemembered(EditorInfo e,InputConnection ic,int anchor,String exact,AutoRules.Change change){
        Candidate proof=change!=null&&change==prepared.get()?preparedOwner:null;
        closeAutomatic();
        if(!freshFinal||!supported()||state.writing||state.memory==null||!numericReady(e,ic)||!CorrectionScope.allowed(e)||exact==null||exact.isEmpty()||
                anchor<0||anchor>Integer.MAX_VALUE-exact.length()||!CorrectionScope.sameNow(shown))return;
        try{
            // The final callback already holds its one bounded profile read.
            long now=SystemClock.elapsedRealtime();
            if(change!=null&&(proof==null||proof.anchor!=anchor||!sameAutomatic(proof,e,ic,now)))return;
            if(state.memory.autoChoice==CorrectionMemory.AUTO_UNSET&&!offeredAutoConsent){
                Candidate c=new Candidate(e,ic,anchor,"",now,state.revision);
                if(sameAutomatic(c,e,ic,now)){autoConsent=c;offeredAutoConsent=true;expireAfter(TTL_MS);}
                return; // No field content retained until separate affirmative choice.
            }
            if(!automaticEnabled()||exact.length()>AutoRules.MAX_TEXT)return;
            Candidate c=new Candidate(e,ic,anchor,exact,now,state.revision);
            if(!sameAutomatic(c,e,ic,now))return;
            if(change!=null&&exact.equals(change.after)){undo=new Undo(c,change,now,numericStart,numericEnd,numericComposing);expireAfter(AUTO_TTL_MS);return;}
            if(change==null&&AutoRules.eligibleOwnedText(exact)){learning=new Learning(c,now);expireAfter(AUTO_TTL_MS);}
        }catch(RuntimeException|LinkageError ex){closeAutomatic();}
    }
    /** Native numeric callback only. Any stale/unknown/non-owned bounds decline.
     * After the numeric range is established, and ONLY within that owned insertion,
     * a bounded InputConnection read proves exact original/typed content. */
    void nativeSelection(EditorInfo e,InputConnection ic,int oldStart,int oldEnd,
                         int start,int end,int composingStart,int composingEnd){
        long now=SystemClock.elapsedRealtime();
        if(!supported()||!CorrectionScope.allowed(e)||ic==null||start<0||end<start||
                (composingStart==-1)!=(composingEnd==-1)||
                composingStart<-1||composingEnd<composingStart||
                !CorrectionScope.sameNow(shown)){
            clearNumeric();closeAutomatic();return;
        }
        try{
            if(e!=ime.getCurrentInputEditorInfo()||ic!=ime.getCurrentInputConnection()){clearNumeric();closeAutomatic();return;}
            if(!numericReady(e,ic)){
                closeAutomatic();numericEditor=new WeakReference<>(e);numericConnection=new WeakReference<>(ic);
                numericType=e.inputType;numericField=e.fieldId;numericOptions=e.imeOptions;numericPackage=e.packageName;
            }
            numericStart=start;numericEnd=end;numericComposing=composingStart>=0;
            numericCompositionStart=composingStart;numericCompositionEnd=composingEnd;
            Undo u=undo;
            if(u!=null){
                boolean endConfirmed=AutoRules.finalNumeric(u.owner.anchor+u.owner.exact.length(),start,end,numericComposing);
                if(now>=u.deadline||!sameAutomatic(u.owner,e,ic,now)||!CorrectionScope.sameNow(idle))undo=null;
                else if(!u.confirmed){
                    if(now>=u.syncDeadline)undo=null;
                    else if(endConfirmed){
                        u.confirmed=true;
                        // Original final callback completed; render after it, not
                        // during the framework selection update.
                        main.post(()->{if(undo==u&&u.confirmed)renderAutomaticChip();});
                    }else if(start!=u.initialStart||end!=u.initialEnd||numericComposing!=u.initialComposing)undo=null;
                }else if(!endConfirmed)undo=null;
            }
            if(autoConsent==null&&undo==null)clearAutoChip();
            Learning l=learning;
            if(l==null)return;
            if(!automaticEnabled()||now>=l.deadline||!sameAutomatic(l.owner,e,ic,now)||!CorrectionScope.sameNow(idle)){learning=null;return;}
            int initialEnd=l.owner.anchor+l.owner.exact.length();
            // The final insertion callback may be queued when ownership is armed.
            // Ignore only a non-composing synchronization exactly at the verified end.
            if(l.selected==null&&start==initialEnd&&end==initialEnd&&!numericComposing){
                l.lastStart=start;l.lastEnd=end;return;
            }
            if(oldStart!=l.lastStart||oldEnd!=l.lastEnd){learning=null;return;}
            l.lastStart=start;l.lastEnd=end;
            if(start!=end){
                // A later selection starts its own proof. Never reinterpret a
                // previously modified caret candidate as a selected edit.
                if(l.caret>=0){
                    if(l.typed!=null){learning=null;return;}
                    l.selected=null;l.offer=null;l.caret=-1;
                }
                int a=start-l.owner.anchor,n=end-start;
                if(numericComposing||a<0||n>AutoRules.MAX_WORD||a>l.owner.exact.length()-n){learning=null;return;}
                AutoRules.Selection pick=AutoRules.select(l.owner.exact,a,a+n);
                if(pick==null){learning=null;return;}
                // Selection query occurs ONLY after actual native numeric ownership.
                android.view.inputmethod.SurroundingText selected=ic.getSurroundingText(0,0,0);
                if(selected==null||selected.getOffset()!=start||selected.getSelectionStart()!=0||
                        selected.getSelectionEnd()!=n||selected.getText()==null||selected.getText().length()!=n||
                        !l.owner.exact.substring(a,a+n).contentEquals(selected.getText())||
                        !sameAutomatic(l.owner,e,ic,SystemClock.elapsedRealtime())){learning=null;return;}
                if(l.selected==null||!l.selected.key.equals(pick.key)||l.selected.start!=pick.start){
                    l.selected=pick;l.typed=null;l.since=0;l.complete=false;
                }
                return;
            }
            if(l.selected==null){
                // Arm only at a real tap within an unchanged verified insertion.
                // Neither a tap nor an editor's own correction proves authorship.
                if(!exactOwnedAtCursor(l.owner,ic,start,l.owner.exact)||
                        !sameAutomatic(l.owner,e,ic,SystemClock.elapsedRealtime())||
                        learning!=l||numericStart!=start||numericEnd!=start){learning=null;return;}
                int offset=start-l.owner.anchor;
                AutoRules.Selection pick=AutoRules.atCaret(l.owner.exact,offset);
                if(pick!=null&&(!numericComposing||
                        (composingStart>=l.owner.anchor+pick.start&&composingEnd<=l.owner.anchor+pick.end))){
                    l.caret=offset;l.selected=pick;
                }else if(numericComposing)learning=null;
                return;
            }
            if(l.caret>=0){
                l.typed=null;l.offer=null;l.since=0;l.complete=false;
                int offset=start-l.owner.anchor;
                if(offset<l.selected.start||offset>l.owner.exact.length()||
                        offset-l.selected.start>AutoRules.MAX_WORD){learning=null;return;}
                if(numericComposing){
                    if(composingStart<l.owner.anchor+l.selected.start||
                            composingEnd-l.owner.anchor>l.owner.exact.length()||
                            composingEnd-composingStart>AutoRules.MAX_WORD)learning=null;
                    return;
                }
                String target=readCaretEdit(l,ic,start);
                long fresh=SystemClock.elapsedRealtime();
                if(fresh>=l.deadline||!sameAutomatic(l.owner,e,ic,fresh)||learning!=l||
                        numericStart!=start||numericEnd!=end||numericComposing){learning=null;return;}
                if(target!=null){l.typed=target;l.since=fresh;l.offer=new Object();}
                return;
            }
            if(numericComposing){l.complete=false;return;} // Never learn an unfinished composition.
            AutoRules.Selection sel=l.selected;int before=start-l.owner.anchor;
            if(before<sel.start||before>l.owner.exact.length()){learning=null;return;}
            String result=null;boolean explicitEnd=false;
            int suffix=l.owner.exact.length()-sel.end;
            // A whole-phrase end read is permitted only after an exact previously
            // observed typed word. Never probe a speculative larger editor range.
            if(l.typed!=null&&before==editedText(l).length()&&
                    before!=sel.start+l.typed.length()){
                if(exactEditedAtCursor(l,ic,start)){result=l.typed;explicitEnd=true;}
                else {learning=null;return;}
            }
            if(result==null&&before<=sel.end){
                // Collapsed numeric selection alone is not a proven length change.
                // Bound the request to the original verified voice-owned extent.
                String whole=ownedLearningSnapshot(l.owner,ic,start,suffix);
                result=sel.boundedReplacement(whole);
                if(result!=null&&before!=sel.start+result.length())result=null;
            }else if(result==null&&sel.canProbeLonger(before)){
                // Continuous native selection ownership, exact prefix and full
                // readable right context prove this local word mutation without
                // requesting even one char beyond the original insertion.
                String owned=ownedLearningSnapshot(l.owner,ic,start,l.owner.exact.length()-before);
                result=sel.boundedLongerReplacement(owned,before);
            }
            long fresh=SystemClock.elapsedRealtime();
            if(fresh>=l.deadline||!sameAutomatic(l.owner,e,ic,fresh)||numericStart!=start||numericEnd!=end){learning=null;return;}
            if(result==null){l.typed=null;l.since=0;l.complete=false;return;}
            if(!result.equals(l.typed)){l.typed=result;l.since=fresh;}
            l.complete=explicitEnd;
            // Defer confirmation to a separate fresh read after the explicit event.
            // Merely pausing during ordinary typing never persists a rule.
        }catch(RuntimeException|LinkageError ex){clearNumeric();closeAutomatic();}
    }
    private static String readCaretEdit(Learning l,InputConnection ic,int cursor){
        int offset=cursor-l.owner.anchor;
        int after=l.selected.caretReadAfter(l.caret,offset);
        if(after<0)return null;
        String snapshot=ownedLearningSnapshot(l.owner,ic,cursor,after);
        return l.selected.caretReplacement(snapshot,l.caret,offset);
    }
    /** A second deliberate action in the personal-corrections menu is the
     * only way to teach a caret edit. A delayed or reused menu cannot learn. */
    Object pendingCaretEdit(EditorInfo e,InputConnection ic){
        Learning l=learning;long now=SystemClock.elapsedRealtime();
        if(l==null||l.caret<0||l.offer==null||l.typed==null||numericComposing||
                numericStart!=numericEnd||!automaticEnabled()||!sameAutomatic(l.owner,e,ic,now)||
                !CorrectionScope.sameNow(idle)||!AutoRules.completionReady(l.since,now,l.deadline,true))
            return null;
        return l.offer;
    }
    boolean confirmCaretEdit(Object offer,EditorInfo e,InputConnection ic){
        if(offer==null||offer!=pendingCaretEdit(e,ic))return false;
        Learning l=learning;
        try{
            int cursor=numericStart;
            if(offer!=pendingCaretEdit(e,ic)||learning!=l)return false;
            String checked=readCaretEdit(l,ic,cursor);
            if(learning!=l||offer!=pendingCaretEdit(e,ic)||numericStart!=cursor||
                    checked==null||!checked.equals(l.typed))return false;
            return persistConfirmed(l,e,ic);
        }catch(RuntimeException|LinkageError failure){return false;}
        finally{if(learning==l)learning=null;}
    }
    private static String editedText(Learning l){
        return l.owner.exact.substring(0,l.selected.start)+l.typed+l.owner.exact.substring(l.selected.end);
    }
    /** Metadata is checked before inspecting the returned bounded text; caller
     * has an actual numeric collapsed cursor within the exact owned range. */
    private static String ownedSnapshot(Candidate c,InputConnection ic,int cursor,int after){
        int before=cursor-c.anchor;
        if(before<0||after<0||before>AutoRules.MAX_TEXT||after>AutoRules.MAX_TEXT-before)return null;
        android.view.inputmethod.SurroundingText x=ic.getSurroundingText(before,after,0);
        if(x==null||x.getOffset()!=c.anchor||x.getSelectionStart()!=before||x.getSelectionEnd()!=before||
                x.getText()==null||x.getText().length()!=before+after)return null;
        return x.getText().toString();
    }
    private static String ownedLearningSnapshot(Candidate c,InputConnection ic,int cursor,int after){
        int before=cursor-c.anchor;
        // Never use an ambiguous cursor movement as permission to read additional
        // text beyond the original verified insertion.
        return AutoRules.learningBounds(c.exact.length(),before,after)?ownedSnapshot(c,ic,cursor,after):null;
    }
    private static boolean exactOwnedAtCursor(Candidate c,InputConnection ic,int cursor,String exact){
        int before=cursor-c.anchor,after=exact.length()-before;
        return before>=0&&after>=0&&exact.equals(ownedSnapshot(c,ic,cursor,after));
    }
    private boolean exactEditedAtCursor(Learning l,InputConnection ic,int cursor){
        if(l.selected==null||l.typed==null||ic==null)return false;
        String edited=editedText(l);int before=cursor-l.owner.anchor;
        if(edited.length()>l.owner.exact.length()){
            // Explicit next-voice confirmation is permitted only at the end of
            // this observed word, still inside the original owned extent. Never
            // read the newly extended phrase or infer its length from a cursor.
            if(before!=l.selected.start+l.typed.length()||!l.selected.canProbeLonger(before))return false;
            String owned=ownedLearningSnapshot(l.owner,ic,cursor,l.owner.exact.length()-before);
            return l.typed.equals(l.selected.boundedLongerReplacement(owned,before));
        }
        return (before==edited.length()||before==l.selected.start+l.typed.length())&&
                exactOwnedAtCursor(l.owner,ic,cursor,edited);
    }
    private void observeAutomatic(EditorInfo e,InputConnection ic){
        long now=SystemClock.elapsedRealtime();
        if(!numericReady(e,ic)){clearNumeric();closeAutomatic();return;}
        if(autoConsent!=null&&(!sameAutomatic(autoConsent,e,ic,now)||!CorrectionScope.sameNow(idle)))autoConsent=null;
        Undo u=undo;
        if(u!=null&&((!state.writing&&!automaticEnabled())||now>=u.deadline||!sameAutomatic(u.owner,e,ic,now)||
                !CorrectionScope.sameNow(idle)||
                (!u.confirmed?now>=u.syncDeadline:
                    !AutoRules.finalNumeric(u.owner.anchor+u.owner.exact.length(),numericStart,numericEnd,numericComposing))))undo=null;
        if(autoConsent==null&&undo==null)clearAutoChip();
        Learning l=learning;
        if(l==null)return;
        if(!automaticEnabled()||now>=l.deadline||!sameAutomatic(l.owner,e,ic,now)||!CorrectionScope.sameNow(idle)){learning=null;return;}
        // No passive selection/surrounding probes. Only the prior actual numeric
        // completion event can authorize this independent bounded readback.
        if(l.caret>=0||!l.complete||l.selected==null||l.typed==null||numericComposing||numericStart!=numericEnd||
                !AutoRules.completionReady(l.since,now,l.deadline,true))return;
        try{
            int cursor=numericStart;
            if(cursor==l.owner.anchor+editedText(l).length()&&exactEditedAtCursor(l,ic,cursor)&&
                    numericStart==cursor&&numericEnd==cursor&&sameAutomatic(l.owner,e,ic,SystemClock.elapsedRealtime()))
                persistConfirmed(l,e,ic);
            else learning=null;
        }catch(RuntimeException|LinkageError ex){learning=null;}
    }
    /** Next genuine ordinary mic action: no composing or unknown bounds; same exact
     * native selection generation and a fresh bounded editor readback are mandatory. */
    void confirmBeforeNextVoice(EditorInfo e,InputConnection ic){
        try{confirmPendingLearning(e,ic);}
        finally{
            clearCandidate();closeAutomatic();
            if(!numericReady(e,ic)||!CorrectionScope.sameNow(shown)||!CorrectionScope.sameNow(idle))clearNumeric();
        }
    }
    private void confirmPendingLearning(EditorInfo e,InputConnection ic){
        Learning l=learning;
        if(l==null)return;
        try{
            long now=SystemClock.elapsedRealtime();
            if(l.caret>=0||l.selected==null||l.typed==null||!automaticEnabled()||!sameAutomatic(l.owner,e,ic,now)||
                    !CorrectionScope.sameNow(idle)||numericComposing||numericStart!=numericEnd||
                    !AutoRules.completionReady(l.since,now,l.deadline,true))return;
            int cursor=numericStart;
            if(exactEditedAtCursor(l,ic,cursor)&&numericStart==cursor&&numericEnd==cursor&&
                    sameAutomatic(l.owner,e,ic,SystemClock.elapsedRealtime()))persistConfirmed(l,e,ic);
        }catch(RuntimeException|LinkageError ex){/* uncertain, never learn */}
        finally{learning=null;}
    }
    private boolean persistConfirmed(Learning l,EditorInfo e,InputConnection ic){
        long fresh=SystemClock.elapsedRealtime();
        if(learning!=l||l.selected==null||l.typed==null||numericComposing||
                !AutoRules.completionReady(l.since,fresh,l.deadline,true)||!automaticEnabled()||
                !sameAutomatic(l.owner,e,ic,fresh)||!CorrectionScope.sameNow(idle)){learning=null;return false;}
        learning=null;CorrectionMemory expected=state.memory,next=expected.learnAuto(l.selected,l.typed);
        if(next==expected)return false;
        boolean caret=l.caret>=0;
        persist(next,false,saved->{
            if(caret)report(saved?"Правка подтверждена":"Правка не сохранена. Проверьте слово и поле.");
        });
        return true;
    }
    boolean hasAutomaticAction(){return (undo!=null&&undo.confirmed)||autoConsent!=null;}
    String automaticActionLabel(){
        if(undo!=null&&undo.confirmed)return "Исправлено · Отменить";
        if(autoConsent!=null)return "Включить автоисправления";
        return "";
    }
    private void enableAutomatic(String success){
        CorrectionMemory expected=state.memory;
        if(expected==null||store==null){state.choices.failed();closeAutomatic();notice.accept("Автоисправления не включены: профиль недоступен");return;}
        CorrectionMemory next=expected;
        saveChoice(next.toggleAuto(true,true),false,success);
    }
    private void saveChoice(CorrectionMemory next,boolean personalOff,String success){
        persist(next,false,ok->{
            state.choices.automaticSaved(ok);
            if(personalOff)state.choices.personalSaved(ok);
            report(ok?success:personalOff?"Не удалось сохранить выбор. Личные и автоматические исправления временно отключены.":
                    "Не удалось сохранить выбор. Автоисправления временно отключены.");
        });
    }
    /** Exact whole owned postimage checked first; then replace ONLY the changed open
     * word, never settled phrase bytes. Preserve cursor at the final phrase end. */
    boolean automaticTap(){return automaticTap(null);}
    private boolean automaticTap(Runnable afterAction){
        if(state.writing||store==null||(autoConsent==null&&undo==null))return false;
        try{
            EditorInfo e=ime.getCurrentInputEditorInfo();InputConnection ic=ime.getCurrentInputConnection();
            long now=SystemClock.elapsedRealtime();
            if(!CorrectionScope.sameNow(idle))return false;
            if(autoConsent!=null){
                Candidate c=autoConsent;autoConsent=null;clearAutoChip();
                if(state.memory!=null&&state.memory.autoChoice==CorrectionMemory.AUTO_UNSET&&sameAutomatic(c,e,ic,now)){
                    enableAutomatic("Автоисправления включены. Запоминаются ваши точные исправления в одинаковом контексте.");
                    if(afterAction!=null)afterAction.run();
                    return true;
                }
                return false;
            }
            Undo u=undo;
            if(!pendingUndo(u,e,ic,now)){
                discardUndo(u);report("Отмена больше недоступна в этом поле.");return false;
            }
            CorrectionMemory expected=state.memory,next=expected.rejectAuto(u.change.key);
            if(next==expected){discardUndo(u);return false;}
            // Keep the text owned by the expiring chip, never by a stalled worker.
            WeakReference<Undo> pending=new WeakReference<>(u);
            state.writing=true;
            store.saveUndo(expected,next,saved->{
                state.writing=false;
                try{
                    finishUndo(pending.get(),expected,next,saved);
                    if(afterAction!=null)afterAction.run();
                }catch(RuntimeException|LinkageError failure){
                    closeAutomatic();report("Отмена текста не подтверждена. Проверьте поле.");
                }
            },()->{
                state.writing=false;
                if(pending.get()!=null&&pending.get()==undo)busyNotice();
            },newer->{
                state.writing=false;
                if(state.memory==expected)install(newer);
                discardUndo(pending.get());
                report("Профиль изменился. Действие отменено.");
            });
            return true;
        }catch(RuntimeException|LinkageError ex){
            state.writing=false;state.choices.failed();closeAutomatic();
            report("Отмена не подтверждена. Автоисправления временно отключены.");return false;
        }
    }
    private void finishUndo(Undo u,CorrectionMemory expected,CorrectionMemory next,CorrectionMemory saved){
        boolean current=state.memory==expected;
        if(!current||!CorrectionMemory.sameProfile(saved,next)){
            state.choices.failed();discardUndo(u);
            // The store replays a verified pending rule only against the same
            // profile. A stale UI key cannot veto a replacement profile.
            report("Отмена не подтверждена. Текст не изменён. Автоисправления временно отключены.");
            return;
        }
        EditorInfo e=u==null?null:u.owner.editor.get();
        InputConnection ic=u==null?null:u.owner.connection.get();
        boolean owned=pendingUndo(u,e,ic,SystemClock.elapsedRealtime());
        state.memory=saved;long revision=++state.revision;
        if(u==null||undo!=u||!owned){
            discardUndo(u);clearCandidate();report("Текст изменился. Правило отключено.");return;
        }
        discardUndo(u);clearCandidate();
        String after=u.change.after,original=u.change.original;
        boolean restored=false;
        int cursor=u.owner.anchor+after.length(),suffix=original.length()-u.change.end;
        int afterEnd=after.length()-suffix;
        if(owned&&state.memory==saved&&numericStart==cursor&&numericEnd==cursor&&!numericComposing&&
                afterEnd>u.change.start&&u.change.end>u.change.start&&
                SystemClock.elapsedRealtime()<u.deadline&&sameAutomatic(u.owner,e,ic,SystemClock.elapsedRealtime(),revision)&&
                exactOwnedAtCursor(u.owner,ic,cursor,after)){
            long fresh=SystemClock.elapsedRealtime();
            if(fresh<u.deadline&&sameAutomatic(u.owner,e,ic,fresh,revision)&&CorrectionScope.sameNow(idle)&&
                    numericStart==cursor&&numericEnd==cursor&&!numericComposing){
                boolean sent=ic.replaceText(u.owner.anchor+u.change.start,u.owner.anchor+afterEnd,
                        original.substring(u.change.start,u.change.end),suffix+1,null);
                restored=sent&&sameAutomatic(u.owner,e,ic,SystemClock.elapsedRealtime(),revision)&&
                        exactOwnedAtCursor(u.owner,ic,u.owner.anchor+original.length(),original)&&
                        sameAutomatic(u.owner,e,ic,SystemClock.elapsedRealtime(),revision);
            }
        }
        report(restored?"Автоисправление отменено":"Отмена текста не подтверждена. Правило отключено.");
    }
    private boolean pendingUndo(Undo u,EditorInfo e,InputConnection ic,long now){
        return u!=null&&automaticEnabled()&&CorrectionScope.sameNow(idle)&&
                AutoRules.pendingUndo(undo==u&&autoConsent==null,sameAutomatic(u.owner,e,ic,now),u.confirmed,
                        u.owner.revision,state.revision,now,u.deadline)&&
                AutoRules.finalNumeric(u.owner.anchor+u.owner.exact.length(),numericStart,numericEnd,numericComposing);
    }
    private void discardUndo(Undo u){
        if(u!=null&&undo==u){undo=null;if(autoConsent==null)clearAutoChip();}
    }
    private void busyNotice(){
        Undo u=undo;
        if(u!=null&&u.confirmed){
            if(!pendingUndo(u,ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection(),SystemClock.elapsedRealtime())){
                discardUndo(u);notice.accept("Отмена больше недоступна в этом поле.");return;
            }
            notice.accept("Профиль занят. Отмену можно повторить в этом же поле.");return;
        }
        notice.accept("Профиль занят. Повторите действие.");
    }
    private void install(CorrectionMemory now){
        if(!CorrectionMemory.same(now,state.memory)){
            state.memory=now;state.revision++;
            clearCandidate();closeAutomatic();
        }
    }
    private void report(String message){
        if(CorrectionScope.sameNow(shown)&&CorrectionScope.sameNow(idle))notice.accept(message);
    }
    private final CorrectionStore.Async.MenuRequest menuRequest=new CorrectionStore.Async.MenuRequest();
    private void refresh(Runnable action){
        if(store==null)return;
        menuRequest.read(store,now->{
            if(state.writing){close();return;} // A later CAS is already in flight.
            try{install(now);action.run();}
            catch(RuntimeException|LinkageError ex){close();report("Не удалось открыть личные исправления");}
        },this::busyNotice);
    }
    private void persist(CorrectionMemory next,boolean reset,Consumer<Boolean> done){
        if(store==null||state.writing||next==null){state.choices.failed();done.accept(false);return;}
        state.writing=true;
        Consumer<CorrectionMemory> saved=now->{
            state.writing=false;
            if(now==null)state.choices.failed();
            state.memory=now;state.revision++;
            clearCandidate();closeAutomatic();
            done.accept(now!=null);
        };
        // The worker compares the original immutable snapshot under the file lock.
        if(reset)store.reset(state.memory,saved);
        else store.save(state.memory,next,saved);
    }

    // One read for one ordinary Stop. A slow or unavailable profile cannot
    // postpone delivery indefinitely, replay a callback, or enable stale rules.
    void withFreshProfile(Runnable action){
        if(!supported()||store==null){action.run();return;}
        store.loadForFinal(ContextualCorrections.PROFILE_BUDGET_MS,now->{
            boolean previous=freshFinal;
            freshFinal=false;
            try{
                if(!state.writing&&now!=null){install(now);freshFinal=true;}
            }catch(RuntimeException|LinkageError ignored){freshFinal=false;}
            try{action.run();}finally{freshFinal=previous;}
        });
    }
    private final class Route {
        final WeakReference<View> anchor;
        final WeakReference<EditorInfo> editor;
        final WeakReference<InputConnection> connection;
        final int type,field,options;final String packageName;final long revision;
        Route(View v,EditorInfo e,InputConnection ic){
            anchor=new WeakReference<>(v);editor=new WeakReference<>(e);connection=new WeakReference<>(ic);
            type=e.inputType;field=e.fieldId;options=e.imeOptions;packageName=e.packageName;revision=state.revision;
        }
        boolean valid(){return revision==state.revision&&sameField();}
        boolean sameField(){
            try{
                View v=anchor.get();EditorInfo e=editor.get();
                return !state.writing&&v!=null&&v.isAttachedToWindow()&&v.isShown()&&
                    CorrectionScope.sameNow(shown)&&CorrectionScope.sameNow(idle)&&
                    e!=null&&CorrectionScope.allowed(e)&&e.inputType==type&&e.fieldId==field&&e.imeOptions==options&&java.util.Objects.equals(e.packageName,packageName)&&
                    e==ime.getCurrentInputEditorInfo()&&connection.get()!=null&&connection.get()==ime.getCurrentInputConnection();
            }catch(RuntimeException|LinkageError ex){return false;}
        }
    }
    private static final class Candidate{
        final WeakReference<EditorInfo> editor;
        final WeakReference<InputConnection> connection;
        final String exact;
        final int anchor,type,field,options;final String packageName;
        final long expires,revision;
        Candidate(EditorInfo e,InputConnection ic,int a,String s,long now,long revision){
            editor=new WeakReference<>(e);connection=new WeakReference<>(ic);
            anchor=a;exact=s;type=e.inputType;field=e.fieldId;options=e.imeOptions;packageName=e.packageName;expires=now+TTL_MS;this.revision=revision;
        }
        boolean same(EditorInfo e,InputConnection ic,long now){
            return now>=expires-TTL_MS&&now<expires&&e!=null&&ic!=null&&
                e==editor.get()&&ic==connection.get()&&CorrectionScope.allowed(e)&&
                e.inputType==type&&e.fieldId==field&&e.imeOptions==options&&java.util.Objects.equals(e.packageName,packageName);
        }
    }
    /** Called only for a successfully verified normal Stop. Never retains audio,
     * uncertain/diagnostic/blank outputs, or any surrounding field contents. */
    boolean remembered(EditorInfo e,InputConnection ic,int anchor,String exact){
        clearCandidate();
        // No passive editor read. The existing final insertion proof is the
        // prerequisite, and the feature is default-off. Recheck durable opt-in.
        if(!freshFinal||!supported()||!enabled()||!CorrectionScope.allowed(e)||exact==null||anchor<0||
                anchor>Integer.MAX_VALUE-exact.length()||!CorrectionScope.sameNow(shown))return false;
        CorrectionMemory.Hit hit=state.choices.candidate(state.memory,exact);
        if(hit==null)return false;
        // Keep only the exact short segment, never its longer enclosing transcript.
        String key=hit.key;
        int contentAnchor=anchor+hit.offset;
        Candidate c=new Candidate(e,ic,contentAnchor,key,SystemClock.elapsedRealtime(),state.revision);
        try{
            if(!c.same(ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection(),SystemClock.elapsedRealtime()))return false;
        }catch(RuntimeException|LinkageError ex){return false;}
        candidate=c;
        if(!main.postDelayed(expire,TTL_MS)){candidate=null;return false;}
        return state.memory.suggestion(key)!=null;
    }
    void observe(boolean visible,EditorInfo e,InputConnection ic){
        Candidate c=candidate;
        if(!visible||(activeRoute!=null&&!activeRoute.valid())){clearNumeric();close();return;}
        observeAutomatic(e,ic);
        if(c!=null&&(!enabled()||c.revision!=state.revision||!c.same(e,ic,SystemClock.elapsedRealtime())))clearCandidate();
    }
    void clearCandidate(){
        candidate=null;main.removeCallbacks(expire);activeRoute=null;
        if(confirm!=null){PopupWindow x=confirm;confirm=null;try{x.dismiss();}catch(RuntimeException ignored){}}
        if(menu!=null){PopupMenu x=menu;menu=null;try{x.dismiss();}catch(RuntimeException ignored){}}
    }
    void close(){menuRequest.close();clearNumeric();clearCandidate();closeAutomatic();}
    private boolean current(Route route,Candidate c){
        return route.valid()&&enabled()&&c!=null&&candidate==c&&c.revision==state.revision&&
            c.same(route.editor.get(),route.connection.get(),SystemClock.elapsedRealtime());
    }
    boolean menuAllowed(){
        try{return store!=null&&(supported()||state.memory==null||state.memory.enabled||state.memory.size()>0)&&CorrectionScope.allowed(ime.getCurrentInputEditorInfo());}
        catch(RuntimeException|LinkageError ex){return false;}
    }
    void show(View tapped){
        try{
            if(!menuAllowed()||!CorrectionScope.sameNow(shown)||!CorrectionScope.sameNow(idle))return;
            Route initial=new Route(tapped,ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection());
            refresh(()->{if(initial.sameField())showLoaded(tapped);});
        }catch(RuntimeException|LinkageError ex){notice.accept("Не удалось открыть личные исправления");}
    }
    private void showLoaded(View tapped){
        try{
            Route route=new Route(tapped,ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection());
            if(!route.valid())return;
            PopupMenu p=new PopupMenu(ime,tapped);
            final Undo offeredUndo=undo;
            final Object edit=pendingCaretEdit(route.editor.get(),route.connection.get());
            if(state.memory==null)p.getMenu().add(0,1,0,"Сбросить недоступные исправления");
            else{
                // Use the stored setting for the button and its action. A failed
                // opt-out pauses use but must still let the user retry disabling.
                if(supported()||state.memory.enabled)p.getMenu().add(0,2,0,state.memory.enabled?"Выключить личные исправления":"Включить личные исправления");
                if(supported())p.getMenu().add(0,8,1,state.memory.autoEnabled()?"Выключить автоисправления":"Включить автоисправления");
                if(undo!=null&&undo.confirmed)p.getMenu().add(0,9,1,"Отменить автоисправление");
                if(edit!=null){
                    AutoRules.Selection word=learning.selected;
                    String from=word.original.substring(word.start,word.end);
                    p.getMenu().add(0,10,1,"Подтвердить правку «"+from+"» → «"+learning.typed+"»");
                }
                if(supported()&&enabled()&&current(route,candidate)){
                    if(state.memory.suggestion(candidate.exact)!=null)
                        p.getMenu().add(0,3,1,"Исправление для «"+candidate.exact+"»");
                    p.getMenu().add(0,4,2,"Запомнить выделенное исправление");
                }
                if(state.memory.size()>0||state.memory.auto.size()>0){
                    if(state.memory.size()>0)p.getMenu().add(0,5,3,"Удалить исправление");
                    p.getMenu().add(0,6,4,"Удалить все ("+(state.memory.size()+state.memory.auto.size())+")");
                }
            }
            p.getMenu().add(0,7,5,"Отмена");
            p.setOnMenuItemClickListener(item->{
                int id=item.getItemId();
                if(id==2||id==8){
                    if(!route.valid())return true;
                    // Do not refresh away an explicit opt-out. The route pins the
                    // displayed revision and save() checks it again on disk.
                    CorrectionMemory off=state.choices.disable(state.memory,id==2,null);
                    if(off!=null){
                        menuRequest.close();closeAutomatic();
                        if(id==2)clearCandidate();
                        saveChoice(off,id==2,id==2?"Личные исправления выключены":"Автоисправления выключены");
                        return true;
                    }
                }
                refresh(()->{
                    try {
                    if(!route.valid())return;
                    if(id==1)confirm(route,"Удалить недоступный профиль?","Будут удалены только личные исправления. Другие данные клавиатуры не изменятся.","Удалить",()->{
                        if(!route.valid())return;
                        persist(CorrectionMemory.empty(),true,ok->{
                            if(ok)state.choices.resetSaved();
                            report(ok?"Профиль исправлений удалён":"Не удалось удалить профиль");
                        });
                    });
                    else if(id==2&&state.memory!=null&&!state.memory.enabled){
                        confirm(route,"Личные исправления","Сохраняются только исправления, которые вы сами подтвердили. Подсказка по одному точному совпадению; замена только после подтверждения. Последняя фраза хранится до 90 с, пары — на устройстве. Аудио не сохраняется. Не сохраняйте пароли и личные данные.","Включить",true,()->{
                            if(route.valid()&&state.memory!=null&&!state.memory.enabled){
                                persist(state.memory.toggle(true,true),false,ok->{
                                    state.choices.personalSaved(ok);
                                    report(ok?"Личные исправления включены":"Не удалось подтвердить сохранение");
                                });
                            }else notice.accept("Не удалось включить личные исправления. Откройте меню снова.");
                        });
                    } else if(id==8&&state.memory!=null&&!state.memory.autoEnabled()){
                        closeAutomatic();enableAutomatic("Автоисправления включены");
                    } else if(id==9){
                        if(offeredUndo==null||offeredUndo!=undo||!offeredUndo.confirmed||autoConsent!=null){
                            report("Это автоисправление уже нельзя отменить.");return;
                        }
                        automaticTap(changed);
                    }
                    else if(id==10){
                        if(!confirmCaretEdit(edit,route.editor.get(),route.connection.get()))
                            report("Правка не сохранена. Проверьте слово и поле.");
                    }
                    else if(id==3)offer(route);
                    else if(id==4)learn(route);
                    else if(id==5)chooseDelete(route);
                    else if(id==6)confirm(route,"Удалить все исправления?","Сохранённые пары будут удалены с этого устройства.","Удалить",()->{
                        if(route.valid()&&state.memory!=null){closeAutomatic();clearCandidate();write(state.memory.reset(true),"Исправления удалены");}
                    });
                    } catch(RuntimeException|LinkageError ex){close();notice.accept("Не удалось открыть личные исправления");}
                });
                return true;
            });
            openMenu(p,route);
        }catch(RuntimeException|LinkageError ex){notice.accept("Не удалось открыть личные исправления");}
    }
    private void openMenu(PopupMenu p,Route route){
        if(menu!=null)menu.dismiss();
        activeRoute=route;menu=p;p.setOnDismissListener(x->{if(menu==p){menu=null;if(confirm==null)activeRoute=null;}});p.show();
    }
    private void chooseDelete(Route route){
        if(!route.valid()||state.memory==null)return;
        View anchor=route.anchor.get();if(anchor==null)return;
        PopupMenu p=new PopupMenu(ime,anchor);
        final String[] keys=state.memory.entries().keySet().toArray(new String[0]);
        for(int i=0;i<keys.length;i++)p.getMenu().add(0,i+1,i,keys[i]+" → "+state.memory.entries().get(keys[i]));
        p.getMenu().add(0,999,keys.length,"Отмена");
        p.setOnMenuItemClickListener(item->{
            int id=item.getItemId();if(id<1||id>keys.length)return true;
            String k=keys[id-1];
            refresh(()->{
                if(!route.valid()||state.memory==null)return;
                String v=state.memory.entries().get(k);if(v==null)return;
                confirm(route,"Удалить исправление?",pair(k,v),"Удалить",()->{
                    if(route.valid()&&state.memory!=null&&v.equals(state.memory.entries().get(k))){
                        clearCandidate();write(state.memory.remove(k,true),"Исправление удалено");
                    }
                });
            });return true;
        });openMenu(p,route);
    }
    private void learn(Route route){
        Candidate c=candidate;
        if(!current(route,c))return;
        // The user explicitly chose to read their selection. No automatic reading on menu open.
        String raw=CorrectionScope.selected(route.connection.get(),c.anchor);
        String dst=CorrectionMemory.phrase(raw),src=CorrectionMemory.phrase(c.exact);
        if(!current(route,c)||dst==null||src==null||dst.equals(src)){
            notice.accept("Выделите только исправленную фразу на месте последней диктовки");return;
        }
        CorrectionMemory next=state.memory.save(src,dst,true);
        if(next==null){notice.accept("Не удалось сохранить: максимум "+CorrectionMemory.LIMIT+" коротких исправлений");return;}
        confirm(route,"Запомнить исправление?",pair(src,dst)+"\n\nТолько на этом устройстве. Не сохраняйте личные данные.","Сохранить",()->{
            if(!current(route,c))return;
            String actual=CorrectionScope.selected(route.connection.get(),c.anchor);
            if(!raw.equals(actual)||!current(route,c)){notice.accept("Выделение изменилось; исправление не сохранено");return;}
            CorrectionMemory proposed=state.memory.save(src,dst,true);
            clearCandidate();write(proposed,"Исправление сохранено");
        });
    }
    private void offer(Route route){
        Candidate c=candidate;
        if(!current(route,c))return;
        String dst=state.memory.suggestion(c.exact);
        if(dst==null)return;
        // Explicit user selection, zero surrounding context. No cursor-relative
        // suffix read and no mutation unless selected text matches exact source.
        if(!c.exact.equals(CorrectionScope.selected(route.connection.get(),c.anchor))||!current(route,c)){
            notice.accept("Выделите точно распознанный фрагмент на прежнем месте и снова откройте предложение");return;
        }
        confirm(route,"Применить исправление?",pair(c.exact,dst),"Применить",()->{
            if(!current(route,c)||!dst.equals(state.memory.suggestion(c.exact)))return;
            boolean ok=CorrectionScope.apply(route.connection.get(),c.anchor,c.exact,dst,()->current(route,c),true);
            clearCandidate();changed.run();
            notice.accept(ok?"Запрос на замену отправлен; проверьте текст":"Замена не подтверждена; проверьте текст");
        });
    }
    private String pair(String a,String b){return "Распознано:\n"+a+"\n\nИсправлено:\n"+b;}
    private void write(CorrectionMemory next,String success){
        persist(next,false,ok->report(ok?success:"Не удалось подтвердить сохранение"));
    }
    private int dp(int n){return Math.round(n*ime.getResources().getDisplayMetrics().density);}
    /** A non-editable anchored confirmation. No new settings Activity, no keyboard
     * focus switch, no input fields, and full pair displayed with no clipping/ellipsis. */
    private void confirm(Route route,String title,String body,String action,Runnable positive){
        confirm(route,title,body,action,false,positive);
    }
    private void styleConsentButton(Button b,int color){
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setMinWidth(0);b.setMinimumWidth(0);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(10));
        b.setBackgroundTintList(null);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),shape,null));
        b.setPadding(dp(8),dp(8),dp(8),dp(8));
    }
    private void confirm(Route route,String title,String body,String action,boolean enableConsent,Runnable positive){
        if(!route.valid()){
            if(enableConsent)notice.accept("Поле изменилось. Откройте личные исправления снова.");
            return;
        }
        View anchor=route.anchor.get();if(anchor==null){
            if(enableConsent)notice.accept("Поле изменилось. Откройте личные исправления снова.");
            return;
        }
        try{
            if(confirm!=null)confirm.dismiss();
            LinearLayout col=new LinearLayout(ime);col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(16),dp(12),dp(16),dp(10));
            GradientDrawable bg=new GradientDrawable();bg.setColor(0xff25272b);bg.setCornerRadius(dp(14));
            TextView heading=new TextView(ime);heading.setText(title);heading.setTextColor(Color.WHITE);heading.setTextSize(17);
            TextView text=new TextView(ime);text.setText(body);text.setTextColor(0xffeeeeee);text.setTextSize(15);
            // Scroll if the system font scale or landscape viewport requires it.
            ScrollView scroll=new ScrollView(ime);scroll.setFillViewport(false);scroll.addView(text);
            col.addView(heading);col.addView(scroll,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(enableConsent?124:180)));
            LinearLayout row=new LinearLayout(ime);Button no=new Button(ime),yes=new Button(ime);
            no.setText("Отмена");yes.setText(action);
            LinearLayout.LayoutParams noParams=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1);
            LinearLayout.LayoutParams yesParams=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1);
            if(enableConsent){
                styleConsentButton(no,0xff484b51);styleConsentButton(yes,0xff1a5fc3);
                noParams.setMarginEnd(dp(6));yesParams.setMarginStart(dp(6));
            }
            row.addView(no,noParams);
            row.addView(yes,yesParams);
            col.addView(row,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
            int width=Math.min(dp(330),ime.getResources().getDisplayMetrics().widthPixels-dp(20));
            if(width<dp(180))return;
            final PopupWindow w=new PopupWindow(col,width,ViewGroup.LayoutParams.WRAP_CONTENT,false);
            w.setBackgroundDrawable(bg);w.setOutsideTouchable(true);w.setTouchable(true);
            w.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            activeRoute=route;confirm=w;
            no.setOnClickListener(v->w.dismiss());
            yes.setOnClickListener(v->{
                if(confirm!=w||!route.valid()){w.dismiss();return;}
                yes.setEnabled(false);
                refresh(()->{
                    try{
                        if(confirm!=w||!route.valid()){
                            if(enableConsent)report("Профиль или поле изменились. Личные исправления не включены.");
                            return;
                        }
                        if(!enableConsent)w.dismiss();
                        if(route.valid())positive.run();
                    }finally{if(confirm==w)w.dismiss();}
                });
            });
            w.setOnDismissListener(()->{
                if(confirm==w){confirm=null;if(menu==null)activeRoute=null;}
                yes.setOnClickListener(null);no.setOnClickListener(null);
                heading.setText("");text.setText("");
            });
            w.showAsDropDown(anchor);
            if(!w.isShowing()||!route.valid()){
                w.dismiss();
                if(enableConsent)notice.accept("Не удалось открыть подтверждение; личные исправления не включены.");
            }
        }catch(RuntimeException|LinkageError ex){close();notice.accept("Не удалось показать подтверждение; ничего не изменено");}
    }
}
