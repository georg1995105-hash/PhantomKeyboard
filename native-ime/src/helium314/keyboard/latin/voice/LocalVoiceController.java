// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.SurroundingText;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;
import pro.veor.phantom.keyboard.ContextualCorrections;
import pro.veor.phantom.keyboard.FinalDeliveryAdapter;
import pro.veor.phantom.keyboard.Finalization;

/** The real LatinIME binding: one microphone owner and one exact editor insertion. */
public final class LocalVoiceController implements AutoCloseable, LocalVoiceBackend.Listener {
    private final InputMethodService ime;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocalVoiceBackend backend;
    private final FinalDeliveryAdapter delivery;
    private final ContextualCorrections correction;
    private Object editorToken = new Object();
    private Object capturedToken;
    private InputConnection capturedConnection;
    private EditorInfo capturedEditor;
    private RelativeLayout strip;
    private LinearLayout overlay;
    private TextView status, stop;
    private Wave wave;
    private long generation;
    private int anchor;
    private boolean closed;
    private boolean shown;
    private boolean finishingWrite;
    private String deliveredExact;
    private ContextualCorrections.Change deliveredChange;

    public LocalVoiceController(InputMethodService service) {
        ime=service;
        backend=new LocalVoiceBackend(ime,main);
        delivery=new FinalDeliveryAdapter(main,new FinalDeliveryAdapter.Hooks(){
            @Override public void stopAndFinish(long id){
                if(!backend.stop(id)){
                    delivery.backendFailed(id);
                    if(!backend.busy()) delivery.backendReleased(id);
                } else delivery.stage(id,Finalization.Stage.DRAIN_AUDIO);
            }
            @Override public void cancelAndDrain(long id){
                backend.cancel(id);
            }
            @Override public void state(long id,Finalization.Phase phase,Finalization.Outcome result,
                                       Finalization.Stage stage){
                render(phase,result);
            }
        });
        correction=new ContextualCorrections(ime,main,()->shown&&ime.isInputViewShown(),
                ()->!active()&&delivery.canStart(),this::notice,()->{});
    }

    public boolean active(){
        return delivery.phase()!=Finalization.Phase.IDLE;
    }
    private boolean sameRoute(){
        return !closed && shown && ime.isInputViewShown() && capturedToken==editorToken
                && capturedConnection!=null && capturedConnection==ime.getCurrentInputConnection()
                && capturedEditor==ime.getCurrentInputEditorInfo() && allowed(capturedEditor);
    }
    public static boolean allowed(EditorInfo e) {
        if(e==null || (e.inputType&InputType.TYPE_MASK_CLASS)!=InputType.TYPE_CLASS_TEXT) return false;
        int variation=e.inputType&InputType.TYPE_MASK_VARIATION;
        return variation!=InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation!=InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && variation!=InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                && variation!=InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                && variation!=InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
    }
    public void bind(boolean visible){
        cancel();
        editorToken=new Object();
        shown=visible;
        correction.observe(visible,ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection());
        checkDeadline();
    }
    public void visibility(boolean visible){
        shown=visible;
        if(!visible){editorToken=new Object();cancel();}
        correction.observe(visible,ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection());
        checkDeadline();
    }
    public void cancel(){
        deliveredExact=null;deliveredChange=null;
        if(generation!=0&&active()) delivery.cancel(generation);
        hideOverlay();
        correction.close();
    }
    public void ordinaryKey(){
        if(active()) cancel();
        correction.observe(shown,ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection());
    }
    public void checkDeadline(){
        if(generation!=0) delivery.checkDeadline(generation);
    }
    public void showCorrections(View anchorView){
        if(!closed&&!active()&&anchorView!=null&&correction.menuAllowed()) correction.show(anchorView);
    }
    public void selection(int os,int oe,int ns,int ne,int cs,int ce) {
        correction.nativeSelection(ime.getCurrentInputEditorInfo(),ime.getCurrentInputConnection(),os,oe,ns,ne,cs,ce);
        if(active()&&!finishingWrite&&delivery.phase()!=Finalization.Phase.DRAINING&&(ns!=anchor||ne!=anchor)) cancel();
        checkDeadline();
    }
    private static int cursor(InputConnection ic) {
        if(ic==null)return -1;
        try {
            SurroundingText s=ic.getSurroundingText(0,0,0);
            if(s!=null&&s.getOffset()>=0&&s.getSelectionStart()==s.getSelectionEnd())
                return s.getOffset()+s.getSelectionStart();
            ExtractedTextRequest r=new ExtractedTextRequest(); r.hintMaxChars=1; r.hintMaxLines=1;
            ExtractedText e=ic.getExtractedText(r,0);
            if(e!=null&&e.startOffset>=0&&e.selectionStart>=0&&e.selectionStart==e.selectionEnd)
                return e.startOffset+e.selectionStart;
        }catch(RuntimeException ignored){}
        return -1;
    }
    public void toggle(View toolbar) {
        if(closed)return;
        checkDeadline();
        if(active()){
            if(delivery.phase()!=Finalization.Phase.PREPARING&&delivery.phase()!=Finalization.Phase.RECORDING)return;
            delivery.stop(generation,30000);
            return;
        }
        if(!delivery.canStart()||backend.busy()){notice("Завершается предыдущая запись");return;}
        if(!allowed(ime.getCurrentInputEditorInfo())){notice("В этом поле диктовка недоступна");return;}
        if(ime.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            Intent i=new Intent(ime,VoicePermissionActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try{ime.startActivity(i);}catch(RuntimeException ex){notice("Разреши доступ к микрофону в настройках");}
            return;
        }
        if(!(toolbar instanceof RelativeLayout)||!toolbar.isShown()||toolbar.getHeight()==0){
            notice("Открой панель клавиатуры для диктовки");return;
        }
        capturedEditor=ime.getCurrentInputEditorInfo();
        capturedConnection=ime.getCurrentInputConnection();
        capturedToken=editorToken;
        if(!sameRoute())return;
        correction.confirmBeforeNextVoice(capturedEditor,capturedConnection);
        correction.close();
        try{if(!capturedConnection.finishComposingText())return;}catch(RuntimeException e){return;}
        anchor=cursor(capturedConnection);
        if(anchor<0||!sameRoute()){notice("Поставь курсор в поле текста");return;}
        strip=(RelativeLayout)toolbar;
        generation=delivery.start(new FinalDeliveryAdapter.Route(){
            @Override public Object currentToken(){return editorToken;}
            @Override public InputConnection currentConnection(){return ime.getCurrentInputConnection();}
            @Override public boolean allowed(){return sameRoute();}
        },anchor);
        if(generation==0){hideOverlay();return;}
        if(!backend.start(generation,this)){
            delivery.backendFailed(generation);
            if(!backend.busy())delivery.backendReleased(generation);
        }
    }
    private void notice(String text){
        if(!closed&&shown&&text!=null&&!text.isEmpty())Toast.makeText(ime,text,Toast.LENGTH_SHORT).show();
    }
    private boolean current(long id){return !closed&&id==generation;}
    @Override public void onReady(long id){if(current(id))delivery.recording(id);}
    @Override public void onStage(long id,LocalVoiceBackend.Stage stage){
        if(!current(id))return;
        if(stage==LocalVoiceBackend.Stage.FINALIZING)delivery.stage(id,Finalization.Stage.DECODE_FINAL);
        checkDeadline();
    }
    @Override public void onLevel(long id,float rms){if(current(id)&&wave!=null)wave.level(rms);}
    @Override public void onPreview(long id,String text){
        if(current(id)&&status!=null&&active()&&text!=null&&!text.isEmpty())
            status.setText(text);
    }
    private String withBoundary(String raw) {
        if(raw.isEmpty()||!Character.isLetterOrDigit(raw.codePointAt(0)))return raw;
        try{
            CharSequence previous=capturedConnection.getTextBeforeCursor(2,0);
            if(previous!=null&&previous.length()>0&&Character.isLetterOrDigit(Character.codePointBefore(previous,previous.length())))
                return " "+raw;
        }catch(RuntimeException ignored){}
        return raw;
    }
    @Override public void onResult(long id,String text){
        if(!current(id)||delivery.phase()!=Finalization.Phase.FINALIZING)return;
        delivery.stage(id,Finalization.Stage.POST_UI);
        if(!sameRoute()){delivery.cancel(id);return;}
        String raw=text==null?"":withBoundary(text.trim());
        ContextualCorrections.Change change=raw.isEmpty()?null:correction.automaticFinal(capturedEditor,capturedConnection,anchor,raw,"");
        String exact=change==null?raw:change.after();
        finishingWrite=true;
        Finalization.Outcome outcome;
        try{outcome=delivery.complete(id,exact,"","");}
        finally{finishingWrite=false;}
        if(outcome==Finalization.Outcome.DELIVERED&&sameRoute()){
            deliveredExact=exact; deliveredChange=change;
            afterDelivery();
        }
    }
    @Override public void onError(long id,String reason){
        if(current(id)){delivery.backendFailed(id);notice("Диктовка не завершена. Повтори попытку.");}
    }
    @Override public void onReleased(long id){
        if(current(id)){delivery.backendReleased(id);afterDelivery();}
    }
    private void afterDelivery(){
        if(deliveredExact==null||!delivery.canStart())return;
        String exact=deliveredExact; ContextualCorrections.Change change=deliveredChange;
        deliveredExact=null;deliveredChange=null;
        if(!sameRoute()||cursor(capturedConnection)!=anchor+exact.length())return;
        correction.remembered(capturedEditor,capturedConnection,anchor,exact);
        correction.automaticRemembered(capturedEditor,capturedConnection,anchor,exact,change);
    }
    public void trimMemory(){backend.trimMemory();}
    @Override public void close(){
        if(closed)return;
        cancel();closed=true;shown=false;editorToken=new Object();backend.close();
    }

    private int dp(float v){return Math.round(v*ime.getResources().getDisplayMetrics().density);}
    private int themeColor(int attr,int fallback){
        TypedValue t=new TypedValue();
        if(ime.getTheme().resolveAttribute(attr,t,true)){
            if(t.resourceId!=0)try{return ime.getColor(t.resourceId);}catch(RuntimeException ignored){}
            if(t.type>=TypedValue.TYPE_FIRST_COLOR_INT&&t.type<=TypedValue.TYPE_LAST_COLOR_INT)return t.data;
        }
        return fallback;
    }
    private TextView control(String glyph,String description,Runnable click,int fg){
        TextView v=new TextView(ime);v.setText(glyph);v.setTextColor(fg);v.setTextSize(25);v.setGravity(Gravity.CENTER);
        v.setContentDescription(description);v.setClickable(true);v.setFocusable(false);
        v.setOnClickListener(x->click.run());return v;
    }
    private void showOverlay(){
        if(strip==null||overlay!=null||strip.getHeight()<=0)return;
        overlay=new LinearLayout(ime);overlay.setOrientation(LinearLayout.HORIZONTAL);overlay.setGravity(Gravity.CENTER_VERTICAL);
        overlay.setBackgroundColor(themeColor(android.R.attr.colorBackground,0xff18191e));
        overlay.setElevation(dp(6));overlay.setClickable(true);overlay.setFocusable(false);
        int fg=themeColor(android.R.attr.textColorPrimary,Color.WHITE);
        TextView cancel=control("×","Отменить диктовку",this::cancel,fg);
        overlay.addView(cancel,new LinearLayout.LayoutParams(dp(46),-1));
        wave=new Wave();overlay.addView(wave,new LinearLayout.LayoutParams(dp(42),-1));
        status=new TextView(ime);status.setTextSize(14);status.setTextColor(fg);status.setSingleLine(true);status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.CENTER_VERTICAL);overlay.addView(status,new LinearLayout.LayoutParams(0,-1,1));
        stop=control("■","Остановить и вставить текст",()->{if(generation!=0)delivery.stop(generation,30000);},fg);
        overlay.addView(stop,new LinearLayout.LayoutParams(dp(48),-1));
        RelativeLayout.LayoutParams p=new RelativeLayout.LayoutParams(-1,strip.getHeight());
        p.addRule(RelativeLayout.ALIGN_PARENT_TOP);strip.addView(overlay,p);overlay.bringToFront();
        overlay.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View v){}
            @Override public void onViewDetachedFromWindow(View v){
                if(overlay==v){overlay=null;status=null;stop=null;wave=null;if(!closed&&active())delivery.cancel(generation);}
            }
        });
    }
    private void hideOverlay(){
        LinearLayout old=overlay;overlay=null;status=null;stop=null;wave=null;
        if(old!=null&&old.getParent() instanceof RelativeLayout)((RelativeLayout)old.getParent()).removeView(old);
        strip=null;
    }
    private void render(Finalization.Phase phase,Finalization.Outcome result){
        if(phase==Finalization.Phase.IDLE){
            hideOverlay();
            if(result==Finalization.Outcome.EMPTY)notice("Речь не распознана");
            if(result==Finalization.Outcome.TIMED_OUT)notice("Распознавание заняло слишком много времени");
            return;
        }
        showOverlay();if(status==null)return;
        if(phase==Finalization.Phase.PREPARING)status.setText("Подготовка…");
        else if(phase==Finalization.Phase.RECORDING)status.setText("Говори…");
        else if(phase==Finalization.Phase.FINALIZING||phase==Finalization.Phase.DELIVERING){status.setText("Распознавание…");stop.setEnabled(false);stop.setAlpha(.35f);}
        else if(phase==Finalization.Phase.DRAINING){status.setText("Завершение…");stop.setEnabled(false);stop.setAlpha(.35f);}
    }
    private final class Wave extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] values=new float[9];
        Wave(){super(ime);p.setColor(0xff56bdeb);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeWidth(dp(2));}
        void level(float rms){
            System.arraycopy(values,1,values,0,values.length-1);
            values[values.length-1]=Math.min(1f,(float)Math.sqrt(Math.max(0f,rms))*2f);invalidate();
        }
        @Override protected void onDraw(Canvas c){
            float y=getHeight()/2f,step=getWidth()/(float)(values.length+1);
            for(int i=0;i<values.length;i++){
                float h=dp(2)+values[i]*Math.min(dp(14),getHeight()*.32f);
                c.drawLine(step*(i+1),y-h,step*(i+1),y+h,p);
            }
        }
    }
}
