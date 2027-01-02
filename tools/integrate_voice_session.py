#!/usr/bin/env python3
"""Bind a compatible owner-authored dictation screen to the public Android delivery helper.

No app binary, private path, proprietary implementation or credentials are read by
default. Supply the two editable source files explicitly. All anchors must match
uniquely before either output is written; output is never written over the input.
"""
from pathlib import Path
import argparse
import hashlib

def replace_once(text, old, new, name):
    if text.count(old) != 1:
        raise ValueError(f"{name}: expected exactly one matching source anchor")
    return text.replace(old, new, 1)

def replace_count(text, old, new, count, name):
    if text.count(old) != count:
        raise ValueError(f"{name}: expected {count} matching source anchors")
    return text.replace(old, new)

def part(text, left, right, func, name):
    if text.count(left) != 1 or text.count(right) != 1:
        raise ValueError(f"{name}: ambiguous source boundary")
    a=text.index(left)
    b=text.index(right,a+len(left))
    return text[:a]+func(text[a:b])+text[b:]

PANEL_BINDING = r'''
    // Ordinary dictation only. A UI result never proves serial/capture release.
    private static final long FINAL_DELIVERY_BUDGET_MS=30_000L;
    private FinalDeliveryAdapter finalDelivery;
    private Session deliveryOwner;

    private boolean deliveryBusy() {
        return finalDelivery!=null&&!finalDelivery.canStart();
    }

    private FinalDeliveryAdapter delivery() {
        if(finalDelivery==null)finalDelivery=new FinalDeliveryAdapter(main,new FinalDeliveryAdapter.Hooks(){
            @Override public void stopAndFinish(long id) {
                Session s=deliveryOwner;
                if(s==null||s.deliveryId!=id)return;
                if(s.take.stop.compareAndSet(0,1)){
                    s.wake.signal();
                    s.dropDraft();
                    if(s.deliveryDecodingFinal)finalDelivery.stage(id,Finalization.Stage.DECODE_FINAL);
                }else finalDelivery.backendFailed(id);
            }
            @Override public void cancelAndDrain(long id) {
                Session s=deliveryOwner;
                if(s==null||s.deliveryId!=id)return;
                if(finalDelivery.outcome()==Finalization.Outcome.TIMED_OUT)s.deliveryTimedOut=true;
                // The original explicit cancel/lost/failed paths still own their
                // cancellation and exact composition cleanup; do not invoke twice.
                if(s.lost||s.cancelled||s.failed||s.finished||s.take.stop.get()==2)return;
                s.cancelled=true;
                s.sendRequested=false;
                if(s.abandonStartup(null))return;
                s.take.stop.set(2);
                s.wake.signal();
                s.dropDraft();
                s.pendingLive.set(null);
            }
            @Override public void interrupted(long id) {
                Session s=VoicePanel.this.session;
                if(s!=null&&s.deliveryId==id)s.retireInterrupted(id);
            }
            @Override public void state(long id,Finalization.Phase phase,Finalization.Outcome outcome,
                                        Finalization.Stage stage) {
                Session s=deliveryOwner;
                if(s==null||s.deliveryId!=id)return;
                if(outcome==Finalization.Outcome.TIMED_OUT){
                    s.deliveryTimedOut=true;
                    LocalSpeech.startupStage("delivery-timeout-"+stage.name());
                    hint="Не удалось вовремя завершить распознавание";
                    main.post(VoicePanel.this::refresh);
                }
                if(phase==Finalization.Phase.IDLE){
                    deliveryOwner=null;
                    main.post(VoicePanel.this::refresh);
                }
            }
        });
        return finalDelivery;
    }

    private boolean bindDelivery(Session s) {
        if(deliveryBusy())return false;
        deliveryOwner=s;
        long id=delivery().start(new FinalDeliveryAdapter.Route(){
            @Override public Object currentToken(){return VoicePanel.this.session==s&&current(s)?s:null;}
            @Override public InputConnection currentConnection(){return VoicePanel.this.session==s&&current(s)?s.connection:null;}
            @Override public boolean allowed(){return VoicePanel.this.session==s&&!s.lost&&!s.cancelled&&microphoneGranted()&&present()&&current(s);}
        },s.anchor);
        if(id<=0){deliveryOwner=null;return false;}
        s.deliveryId=id;
        return true;
    }
'''

SESSION_BINDING = r'''
        private long deliveryId;
        private volatile boolean deliveryDecodingFinal,deliverySerialReleased;
        private boolean deliveryTimedOut,deliveryInterrupted,deliveryCompleting;
        private final java.util.concurrent.atomic.AtomicBoolean deliveryReleasePosted =
                new java.util.concurrent.atomic.AtomicBoolean();

        void retireInterrupted(long id) {
            if(id!=deliveryId||deliveryInterrupted||VoicePanel.this.session!=this)return;
            deliveryInterrupted=true;
            sendRequested=false;
            cancelled=true;
            // checkDeadline() may synchronously expire from inside completed().
            // Let that callback finish its existing cleanup without re-entering it.
            if(deliveryCompleting)return;
            try{
                pendingLive.set(null);
                dropDraft();
                // Use the ordinary cancellation cleanup; a late worker callback
                // for this generation is now permanently ineligible.
                finishOwnedCallback("",null);
            }finally{detachInterrupted();}
        }

        private void detachInterrupted() {
            if(deliveryOwner==this)deliveryOwner=null;
            if(VoicePanel.this.session==this)VoicePanel.this.session=null;
            if(VoicePanel.this.session==null){
                hint=deliveryTimedOut?"Не удалось вовремя завершить распознавание":
                        "Распознавание прервалось. Начните диктовку снова";
                VoicePanel.this.refresh();
            }
        }

        void deliveryCancel() {
            if(deliveryId!=0&&finalDelivery!=null)finalDelivery.cancel(deliveryId);
        }

        void deliveryUnsubmitted() {
            // No accepted serial task and no capture lease for this generation.
            if(deliveryId!=0&&finalDelivery!=null){
                finalDelivery.backendFailed(deliveryId);
                finalDelivery.backendReleased(deliveryId);
            }
        }

        void onDeliverySerialReleased() {
            deliverySerialReleased=true;
            maybeDeliveryReleased();
        }

        void maybeDeliveryReleased() {
            long id=deliveryId;
            if(id==0||!captureDone||!deliverySerialReleased||
                    !deliveryReleasePosted.compareAndSet(false,true))return;
            if(!main.post(()->{if(finalDelivery!=null)finalDelivery.backendReleased(id);}))deliveryReleasePosted.set(false);
        }

        void deliveryStage(Finalization.Stage stage) {
            long id=deliveryId;
            if(id==0||take.stop.get()!=1)return;
            main.post(()->{if(finalDelivery!=null)finalDelivery.stage(id,stage);});
        }

        String deliveryError(Finalization.Outcome result) {
            if(deliveryTimedOut||result==Finalization.Outcome.TIMED_OUT)
                return "Не удалось вовремя завершить распознавание";
            if(result==Finalization.Outcome.STALE_EDITOR||result==Finalization.Outcome.NONE)
                return "Не удалось безопасно завершить диктовку; проверьте поле";
            return "Вставка не подтверждена; проверьте поле";
        }

        String insertDelivered(String text) {
            Finalization.Outcome delivered=finalDelivery.complete(deliveryId,text,own,stableOwn);
            if(delivered!=Finalization.Outcome.DELIVERED)return deliveryError(delivered);
            // Preserve only the prior explicit arrow, after verified insertion.
            // Ordinary Stop never requests a Send editor action.
            if(sendRequested){
                String exact=DictatedTail.noQuestions(text);
                if(!canSend(editor)||!current(this)||anchor>Integer.MAX_VALUE-exact.length()||
                        cursorWithOwn(connection,exact)!=anchor+exact.length()||!current(this))
                    return "Текст вставлен; отправьте вручную";
                try{
                    if(!connection.performEditorAction(EditorInfo.IME_ACTION_SEND))
                        return "Текст вставлен; отправьте вручную";
                }catch(RuntimeException|LinkageError ex){return "Текст вставлен; отправьте вручную";}
            }
            return "";
        }
'''

def integrate(panel, speech):
    if "FINAL_DELIVERY_BUDGET_MS" in panel or "Runnable released" in speech:
        raise ValueError("Source already contains a delivery integration")
    p=panel
    p=replace_once(p,"import java.util.concurrent.ArrayBlockingQueue;\n",
        "import java.util.concurrent.ArrayBlockingQueue;\nimport pro.veor.phantom.keyboard.FinalDeliveryAdapter;\nimport pro.veor.phantom.keyboard.Finalization;\n","imports")
    p=replace_once(p,"    private Session session;\n","    private Session session;\n"+PANEL_BINDING,"panel owner")
    p=replace_once(p,"        next.start();\n",
        """        if(!diagnostic&&!bindDelivery(next)){
            session=null;
            hint="Поле изменилось; повторите диктовку";
            refresh();
            return;
        }
        next.start();
""","start generation")
    # Keep the existing routing/geometry decisions untouched. Only prevent a
    # second generation while an actual prior backend is still unwinding.
    anchor='        if (s != null) { if(!diagnostic)finishTap(tapped,false,fromNative);else diagnosticRejected(null,null,-1,21); return; }\n'
    p=replace_once(p,anchor,anchor+'''        if(deliveryBusy()){
            if(diagnostic)diagnosticRejected(null,null,-1,21);
            else {hint="Предыдущая диктовка ещё завершается";refresh();}
            return;
        }
''',"one owner")
    p=replace_once(p,"        if (!s.ownsCursor()) { s.lose(); refresh(); return; }\n",
        """        // Reject repeat taps before a recorder stop or any cursor IPC.
        if(s.deliveryId!=0&&(deliveryOwner!=s||
                (finalDelivery.phase()!=Finalization.Phase.PREPARING&&
                 finalDelivery.phase()!=Finalization.Phase.RECORDING)))return;
        if (!s.ownsCursor()) { s.lose(); refresh(); return; }
        if(s.deliveryId!=0){
            s.sendRequested=arrow&&canSend(s.editor);
            if(s.take.startup.recording())finalDelivery.recording(s.deliveryId);
            if(finalDelivery.stop(s.deliveryId,FINAL_DELIVERY_BUDGET_MS)){
                tapped.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                refresh();
            }
            return;
        }
""","ordinary Stop")
    # Preserve the old cancel/erase path. Adapter hook sees the already-cancelled flag.
    p=replace_once(p,"            s.cancelled = true;\n",
        "            s.cancelled = true;\n            s.deliveryCancel();\n","explicit cancel")
    p=replace_once(p,"            s.lost = true;\n            s.abandonStartup(null);\n",
        "            s.lost = true;\n            s.deliveryCancel();\n            s.abandonStartup(null);\n","visibility/route cancel")
    p=replace_once(p,"            lost = true;\n            if(abandonStartup(null))return;\n",
        "            lost = true;\n            deliveryCancel();\n            if(abandonStartup(null))return;\n","cursor loss")
    p=replace_once(p,"    private void refresh() {\n        if (bar == null) return;\n",
        "    private void refresh() {\n        if (bar == null) return;\n        if(deliveryOwner!=null&&deliveryOwner.deliveryId!=0){finalDelivery.checkDeadline(deliveryOwner.deliveryId);if(deliveryOwner!=null)deliveryOwner.maybeDeliveryReleased();}\n","deadline resume")
    p=replace_once(p,"        private static final int MAX_LIVE_CHARS = 8192;\n",
        SESSION_BINDING+"        private static final int MAX_LIVE_CHARS = 8192;\n","session callbacks")
    def start_block(b):
        b=replace_once(b,"if (!LocalSpeech.Serial.submit(this::decode)) {",
                "if (!LocalSpeech.Serial.submit(this::decode,this::onDeliverySerialReleased)) {","serial owner")
        b=replace_count(b,'                completed("");\n                return;\n',
                '                deliveryUnsubmitted();\n                completed("");\n                return;\n',2,"no accepted owner")
        return b
    p=part(p,"        void start() {\n","        final LocalSpeech.CaptureLaunch captureLaunch=",start_block,"session startup")
    p=replace_once(p,"            LocalSpeech.Serial.abandonStartup();\n",
        """            if(deliveryId!=0&&finalDelivery!=null){
                if(failed)finalDelivery.backendFailed(deliveryId);else finalDelivery.cancel(deliveryId);
            }
            LocalSpeech.Serial.abandonStartup();
""","early startup failure/cancel")
    p=replace_count(p,"captureDone = true; wake.signal();","captureDone = true; wake.signal(); maybeDeliveryReleased();",4,"capture stopped")
    p=replace_once(p,"captureDone=true; wake.signal();","captureDone=true; wake.signal(); maybeDeliveryReleased();","pending capture abort")
    p=replace_once(p,"                            if (VoicePanel.this.session == Session.this) {\n                                if(take.diagnostic!=null&&!diagnosticStartedNotice",
        "                            if (VoicePanel.this.session == Session.this) {\n                                if(deliveryId!=0&&current(Session.this)&&recordingReady)finalDelivery.recording(deliveryId);\n                                if(take.diagnostic!=null&&!diagnosticStartedNotice","actual recorder readiness")
    p=replace_once(p,"                        LocalSpeech.FinalDecode decision = local.decodeFinal(piece.wave);\n",
        """                        LocalSpeech.FinalDecode decision;
                        deliveryDecodingFinal=true;
                        deliveryStage(Finalization.Stage.DECODE_FINAL);
                        try{decision=local.decodeFinal(piece.wave);}
                        finally{deliveryDecodingFinal=false;deliveryStage(Finalization.Stage.DRAIN_AUDIO);}
""","actual native final stage")
    p=replace_once(p,"            try { posted=main.post(() -> completed(output,retry)); }\n",
        "            deliveryStage(Finalization.Stage.POST_UI);\n            try { posted=main.post(() -> completed(output,retry)); }\n","final UI post")
    head="        void completed(String text,LocalSpeech.EmptyRetry retry) {\n"
    if p.count(head)!=1:raise ValueError("final owner callback: expected one")
    i=p.index(head);a=p[:i];b=p[i:]
    b=replace_once(b,head,head+'''            if(deliveryId==0){finishOwnedCallback(text,retry);return;}
            if(deliveryInterrupted||deliveryCompleting)return;
            deliveryCompleting=true;
            try{finishOwnedCallback(text,retry);}
            finally{
                deliveryCompleting=false;
                if(deliveryInterrupted)detachInterrupted();
            }
        }

        private void finishOwnedCallback(String text,LocalSpeech.EmptyRetry retry) {
''',"retire interrupted callback once")
    b=replace_once(b,'            String outcome = "";\n',
        '''            if(deliveryId!=0&&finalDelivery!=null){
                finalDelivery.checkDeadline(deliveryId);
                if(lost||cancelled)finalDelivery.cancel(deliveryId);
                else if(failed)finalDelivery.backendFailed(deliveryId);
            }
            String outcome = deliveryTimedOut?"Не удалось вовремя завершить распознавание":"";
''',"terminal failure context")
    b=replace_once(b,"            else if (cancelled) { sendRequested = false; }\n",
        "            else if (cancelled || deliveryTimedOut) { sendRequested = false; }\n","no late partial writer")
    b=replace_once(b,"                if (text.isEmpty()) {\n                    if (!stableOwn.isEmpty()) {\n",
        """                if (text.isEmpty()) {
                    Finalization.Outcome empty=deliveryId==0?Finalization.Outcome.EMPTY:
                            finalDelivery.complete(deliveryId,"",own,stableOwn);
                    if(empty!=Finalization.Outcome.EMPTY)outcome=deliveryError(empty);
                    else if (!stableOwn.isEmpty()) {
""","empty completion")
    start='            else if (take.stop.get() == 1) {\n'
    if b.count(start)!=1:raise ValueError("ordinary final branch missing")
    j=b.index(start);c=b[:j];d=b[j:]
    d=replace_once(d,"                    outcome = insertFinal(text);\n",
        "                    outcome = deliveryId==0?insertFinal(text):insertDelivered(text);\n","one final writer")
    b=c+d
    b=replace_once(b,'            own = "";\n            stableOwn = "";\n',
        '''            if(deliveryId!=0&&finalDelivery!=null&&
                    finalDelivery.phase()!=Finalization.Phase.IDLE&&
                    finalDelivery.phase()!=Finalization.Phase.DRAINING){
                if(finalDelivery.backendFailed(deliveryId)&&outcome.isEmpty())
                    outcome="Не удалось завершить распознавание";
            }
            own = "";
            stableOwn = "";
''',"unexpected terminal convergence")
    p=a+b
    s=replace_once(speech,"        static boolean submit(Runnable task) {\n",
        "        static boolean submit(Runnable task) {return submit(task,null);}\n        static boolean submit(Runnable task,Runnable released) {\n","serial release callback")
    s=replace_once(s,"                    finally { jobs.decrementAndGet(); }\n",
        "                    finally { jobs.decrementAndGet(); if(released!=null)released.run(); }\n","release only after real serial task return")
    return p,s

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--panel",required=True,type=Path)
    parser.add_argument("--speech",required=True,type=Path)
    parser.add_argument("--output",type=Path)
    args=parser.parse_args()
    outputs=integrate(args.panel.read_text(encoding="utf-8"),args.speech.read_text(encoding="utf-8"))
    for name,value in zip(("VoicePanel.java","LocalSpeech.java"),outputs):
        print(name,hashlib.sha256(value.encode()).hexdigest())
    if args.output is not None:
        args.output.mkdir(parents=False,exist_ok=False)
        for name,value in zip(("VoicePanel.java","LocalSpeech.java"),outputs):
            (args.output/name).write_text(value,encoding="utf-8")

if __name__=="__main__":
    main()
