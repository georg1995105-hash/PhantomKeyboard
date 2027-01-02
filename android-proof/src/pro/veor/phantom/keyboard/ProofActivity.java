package pro.veor.phantom.keyboard;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Actual Android EditText and InputConnection; only the recognizer is synthetic. */
public final class ProofActivity extends Activity {
    static final String LEFT="До [", RIGHT="] после.", WORDS="обычная речь";
    final Handler handler=new Handler(Looper.getMainLooper());
    EditText field;
    Button mic,stop,cancel;
    TextView status;
    FinalDeliveryAdapter delivery;
    Object token;
    InputConnection connection;
    long id,owner,panelSession;
    int interruptions;
    int maxOwners,owners,recordings,stops,cancels,deliveries;
    boolean stall;
    String preview="",settled="";
    Runnable pending;
    final FinalDeliveryAdapter.Route route=new FinalDeliveryAdapter.Route(){
        @Override public Object currentToken(){return token;}
        @Override public InputConnection currentConnection(){return connection;}
        @Override public boolean allowed(){return field!=null&&field.hasFocus()&&connection!=null;}
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        field=new EditText(this);field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setShowSoftInputOnFocus(false);
        mic=new Button(this);mic.setText("Микрофон");
        stop=new Button(this);stop.setText("Стоп");
        cancel=new Button(this);cancel.setText("Отмена");
        status=new TextView(this);
        layout.addView(field);layout.addView(mic);layout.addView(stop);layout.addView(cancel);layout.addView(status);
        setContentView(layout);
        delivery=new FinalDeliveryAdapter(handler,new FinalDeliveryAdapter.Hooks(){
            @Override public void stopAndFinish(long generation){ finishBackend(generation); }
            @Override public void cancelAndDrain(long generation){ cancelBackend(generation); }
            @Override public void interrupted(long generation){
                if(panelSession==generation){panelSession=0;interruptions++;}
            }
            @Override public void state(long generation,Finalization.Phase p,Finalization.Outcome o,Finalization.Stage stage){
                render(p,o);
            }
        });
        mic.setOnClickListener(v->begin());
        stop.setOnClickListener(v->{delivery.stop(id,stall?150:1200);});
        cancel.setOnClickListener(v->{delivery.cancel(id);});
        seed();render(Finalization.Phase.IDLE,Finalization.Outcome.NONE);
    }
    @Override public void onResume(){
        super.onResume();if(delivery!=null)delivery.checkDeadline(id);
    }
    void seed() {
        if(owner!=0||!delivery.canStart())throw new AssertionError("Owner still active");
        preview=settled="";
        field.setText(LEFT+RIGHT);field.requestFocus();field.setSelection(LEFT.length());
        token=new Object();
        connection=field.onCreateInputConnection(new EditorInfo());
        if(connection==null)throw new AssertionError("Framework input connection unavailable");
    }
    void begin() {
        if(panelSession!=0)return;
        long next=delivery.start(route,field.getSelectionStart());
        if(next==0)return;
        if(owner!=0||owners!=0)throw new AssertionError("Duplicate backend owner");
        panelSession=id=owner=next;owners++;maxOwners=Math.max(owners,maxOwners);
        pending=()->{
            pending=null;
            if(owner==next&&delivery.recording(next))recordings++;
        };
        handler.postDelayed(pending,100);
    }
    private void finishBackend(long generation) {
        if(owner!=generation)throw new AssertionError("Wrong Stop owner");
        stops++;
        delivery.stage(generation,Finalization.Stage.DECODE_FINAL);
        if(stall)return;
        pending=()->{
            pending=null;
            delivery.stage(generation,Finalization.Stage.POST_UI);
            release(generation);
            if(delivery.complete(generation,WORDS,preview,settled)==Finalization.Outcome.DELIVERED)deliveries++;
            if(delivery.complete(generation,"duplicate","","")!=Finalization.Outcome.NONE)
                throw new AssertionError("Duplicate completion accepted");
            if(panelSession==generation)panelSession=0;
        };
        handler.postDelayed(pending,30);
    }
    private void cancelBackend(long generation) {
        if(owner!=generation)throw new AssertionError("Wrong Cancel owner");
        cancels++;
        if(pending!=null){handler.removeCallbacks(pending);pending=null;}
        // This backend deliberately owns no hardware or native engine. Its
        // actual posted work is cancelled before acknowledging lease release.
        handler.postDelayed(()->{
            release(generation);
            // A missing completion cannot clear the panel. Timeout must retire
            // it through the adapter's interruption callback after release.
            if(panelSession==generation&&delivery.outcome()!=Finalization.Outcome.TIMED_OUT)panelSession=0;
        },35);
    }
    void endUnexpectedly(){
        if(pending!=null){handler.removeCallbacks(pending);pending=null;}
        release(owner);
    }
    private void release(long generation) {
        if(owner!=generation||owners!=1)throw new AssertionError("Wrong lease release");
        owner=0;owners--;
        if(!delivery.backendReleased(generation))throw new AssertionError("Release not accepted");
    }
    private void render(Finalization.Phase phase,Finalization.Outcome outcome) {
        boolean idle=phase==Finalization.Phase.IDLE;
        boolean listening=phase==Finalization.Phase.PREPARING||phase==Finalization.Phase.RECORDING;
        mic.setVisibility(idle?View.VISIBLE:View.GONE);mic.setEnabled(idle);
        stop.setVisibility(listening?View.VISIBLE:View.GONE);stop.setEnabled(listening);
        cancel.setVisibility(listening||phase==Finalization.Phase.FINALIZING?View.VISIBLE:View.GONE);
        status.setText(phase.name()+" "+outcome.name());
    }
    boolean idle() {
        return delivery.canStart()&&owner==0&&owners==0&&panelSession==0&&
                mic.getVisibility()==View.VISIBLE&&stop.getVisibility()==View.GONE&&cancel.getVisibility()==View.GONE;
    }
    boolean exactEmpty(){return field.getText().toString().equals(LEFT+RIGHT)&&field.getSelectionStart()==LEFT.length()&&field.getSelectionEnd()==LEFT.length();}
    boolean exactFinal(){return field.getText().toString().equals(LEFT+WORDS+RIGHT)&&field.getSelectionStart()==LEFT.length()+WORDS.length()&&field.getSelectionEnd()==field.getSelectionStart();}
}
