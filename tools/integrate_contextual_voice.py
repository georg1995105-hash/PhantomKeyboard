#!/usr/bin/env python3
"""Voice-only contextual correction binding for an existing signed-screen donor.

Requires the already reviewed delivery integration and independently owned
correction helper. No layout or waveform is changed. Inputs are explicit and
the generated files are written only into a new output directory.
"""
from pathlib import Path
import argparse
import hashlib
from integrate_voice_session import integrate as bind_delivery,replace_once,part

SELECTION_RECEIVER = r'''
    /** Own numeric receiver for the existing input service's processed selection
     * callback. The protected packager must verify its one exact call site.
     * This receiver does not request surrounding text. */
    public static void nativeSelectionChanged(InputMethodService service,int oldStart,int oldEnd,
            int newStart,int newEnd,int composingStart,int composingEnd) {
        if(service==null||Looper.myLooper()!=Looper.getMainLooper())return;
        try{
            VoicePanel match=null;
            for(java.util.Map.Entry<View,Discovery> entry:DISCOVERIES.entrySet()){
                View root=entry.getKey();Discovery d=entry.getValue();
                if(root==null||d==null||d.ime.get()!=service||d.root.get()!=root||!root.isAttachedToWindow())continue;
                View holder=root.findViewById(HOLDER_ID),frame=root.findViewById(NATIVE_FRAME_ID);
                if(holder==null||frame==null||!HOLDER_CLASS.equals(holder.getClass().getName())||
                        holder.findViewById(HEADER_ID)==null||!(holder.getParent() instanceof LinearLayout))continue;
                LinearLayout host=(LinearLayout)holder.getParent();
                if(host.getParent()!=frame||host.getOrientation()!=LinearLayout.VERTICAL)continue;
                for(int i=0;i<host.getChildCount();i++){
                    View child=host.getChildAt(i);
                    if(!(child instanceof VoicePanel))continue;
                    VoicePanel panel=(VoicePanel)child;
                    if(panel.ime!=service||panel.nativeFrame!=frame||!panel.present())continue;
                    if(match!=null&&match!=panel)return;
                    match=panel;
                }
            }
            if(match==null)return;
            EditorInfo e=service.getCurrentInputEditorInfo();
            InputConnection ic=service.getCurrentInputConnection();
            if(e!=null&&ic!=null&&match.ime==service&&match.present())
                match.corrections.nativeSelection(e,ic,oldStart,oldEnd,newStart,newEnd,composingStart,composingEnd);
        }catch(RuntimeException|LinkageError|OutOfMemoryError ignored){
            // Optional local learning must never fail the original native callback.
        }
    }
'''

def integrate(panel,speech):
    if "nativeSelectionChanged(" in panel or "ContextualCorrections" in panel:
        raise ValueError("Already contextual, or source is not the unchanged signed-screen donor")
    p,s=bind_delivery(panel,speech)
    p=replace_once(p,"import pro.veor.phantom.keyboard.Finalization;\n",
        "import pro.veor.phantom.keyboard.Finalization;\nimport pro.veor.phantom.keyboard.ContextualCorrections;\n","context public API")
    p=replace_once(p,"    private final VoiceCorrections corrections;\n",
        "    private final ContextualCorrections corrections;\n","single correction owner")
    p=replace_once(p,"        corrections = new VoiceCorrections(ime, main, this::present, () -> session==null,\n",
        "        corrections = new ContextualCorrections(ime, main, this::present, () -> session==null,\n","context owner creation")
    anchor="    private static final WeakHashMap<View, Discovery> DISCOVERIES = new WeakHashMap<>();\n"
    p=replace_once(p,anchor,anchor+SELECTION_RECEIVER,"one numeric receiver")
    def next_voice(b):
        b=replace_once(b,"        closeDiagnosticPopup();corrections.close();\n",
            "        closeDiagnosticPopup();\n","retain candidate until valid next voice")
        b=replace_once(b,"        if (!(fromNative ? nativeTargetPresent(tapped) : tapped == mic && geometryReady && touchableNow(mic))) {\n",
            "        if (!(fromNative ? nativeTargetPresent(tapped) : tapped == mic && geometryReady && touchableNow(mic))) {\n            corrections.close();\n","invalid route clears candidate")
        old="        if (!allowed(e) || ic == null || (diagnostic&&!CorrectionScope.allowed(e))) { if(diagnostic)diagnosticRejected(e,ic,-1,10);refresh(); return; }\n"
        new="""        if (!allowed(e) || ic == null || (diagnostic&&!CorrectionScope.allowed(e))) { corrections.close();if(diagnostic)diagnosticRejected(e,ic,-1,10);refresh(); return; }
        if(!diagnostic)corrections.confirmBeforeNextVoice(e,ic);
        corrections.close();
"""
        return replace_once(b,old,new,"confirm only on valid next normal voice")
    p=part(p,"    private void micTap(View tapped, boolean fromNative, boolean diagnostic,boolean reference) {\n",
        "    private static boolean canSend(EditorInfo e) {",next_voice,"normal microphone")
    # Read the durable profile once off the UI thread, bounded by the delivery
    # watchdog. No optional I/O on diagnostic, empty, failed or Send paths.
    p=replace_once(p,"            try { posted=main.post(() -> completed(output,retry)); }\n",
        """            try { posted=main.post(()->{
                if(deliveryId!=0&&deliveryOwner==Session.this&&take.stop.get()==1&&
                        finalDelivery.hasTimeFor(deliveryId,ContextualCorrections.PROFILE_BUDGET_MS)&&
                        !lost&&!failed&&!cancelled&&!sendRequested&&!output.isEmpty()){
                    corrections.withFreshProfile(()->completed(output,retry));
                }else completed(output,retry);
            }); }
""","bounded profile read for ordinary final")
    head="        void completed(String text,LocalSpeech.EmptyRetry retry) {\n"
    if p.count(head)!=1:raise ValueError("terminal callback must be unique")
    i=p.index(head);a=p[:i];b=p[i:]
    outcome='            String outcome = deliveryTimedOut?"Не удалось вовремя завершить распознавание":"";\n'
    b=replace_once(b,outcome,"            ContextualCorrections.Change automaticChange=null;\n"+outcome,"local candidate")
    writer="                    outcome = deliveryId==0?insertFinal(text):insertDelivered(text);\n"
    b=replace_once(b,writer,'''                    // Only the already opted-in, exact contextual rule may
                    // refine the not-yet-settled word before the one verified writer.
                    if(deliveryId!=0&&!deliveryTimedOut&&finalDelivery.phase()==Finalization.Phase.FINALIZING&&
                            !wasSendRequested&&!uncertainFinal&&!lost&&!cancelled&&current(this)){
                        String raw=DictatedTail.noQuestions(text);
                        automaticChange=corrections.automaticFinal(editor,connection,anchor,raw,stableOwn);
                        if(automaticChange!=null)text=automaticChange.after();
                    }
'''+writer,"one final contextual candidate, no second writer")
    old="""            // Optional exact-match suggestion only AFTER verified normal Stop. Never
            // change what the recognizer writes, send automatically or retain blank/partial.
            if(outcome.isEmpty()&&!lost&&!failed&&!cancelled&&!sendRequested&&!uncertainFinal&&
                    take.stop.get()==1&&take.diagnostic==null&&!text.isEmpty()&&current(this)&&
                    corrections.remembered(editor,connection,anchor,DictatedTail.noQuestions(text)))
                outcome="Есть личное исправление. Выделите распознанный текст и удержите микрофон.";
"""
    new="""            // Retain a learning/Undo candidate only after verified ordinary
            // delivery. Keep the existing personal-corrections menu and status.
            if(outcome.isEmpty()&&!lost&&!failed&&!cancelled&&!sendRequested&&!uncertainFinal&&
                    deliveryId!=0&&!deliveryTimedOut&&finalDelivery.outcome()==Finalization.Outcome.DELIVERED&&
                    take.stop.get()==1&&take.diagnostic==null&&!text.isEmpty()&&current(this)){
                String exact=DictatedTail.noQuestions(text);
                corrections.automaticRemembered(editor,connection,anchor,exact,automaticChange);
                if(automaticChange!=null)
                    outcome=corrections.hasAutomaticAction()?"Автоисправление применено · отмена в личных исправлениях":"Автоисправление применено";
                else if(corrections.remembered(editor,connection,anchor,exact))
                    outcome="Есть личное исправление. Выделите распознанный текст и удержите микрофон.";
            }
"""
    b=replace_once(b,old,new,"verified learning and undo in existing menu")
    return a+b,s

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
