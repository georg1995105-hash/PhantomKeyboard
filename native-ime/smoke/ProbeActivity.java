// SPDX-License-Identifier: GPL-3.0-only
package publicvoice.smoke;
import android.app.Activity;
import android.os.Bundle;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.File;
import android.os.SystemClock;
import android.media.AudioRecord;
import android.media.AudioFormat;
import android.media.MediaRecorder;
import android.widget.TextView;
import android.text.TextWatcher;
import android.text.Editable;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.util.Log;
/** Separate synthetic editor. Not included in the keyboard APK. */
public final class ProbeActivity extends Activity {
 public void onCreate(Bundle b){
  super.onCreate(b);
  if(getIntent().getBooleanExtra("calibrate",false)){
   TextView t=new TextView(this);t.setText("Public microphone calibration");setContentView(t);
   t.postDelayed(()->new Thread(this::calibrate,"public-mic-calibration").start(),400);
   return;
  }
  getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
  LinearLayout root=new LinearLayout(this);root.setPadding(24,60,24,24);root.setOrientation(1);
  EditText field=new EditText(this);field.setContentDescription("NATIVE_PROBE_EDITOR");field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
  field.setText("LEFT RIGHT");field.setSelection(5);
  field.addTextChangedListener(new TextWatcher(){
   public void beforeTextChanged(CharSequence s,int st,int c,int a){}
   public void onTextChanged(CharSequence s,int st,int before,int count){Log.i("NATIVE_PROBE","TEXT:"+s);}
   public void afterTextChanged(Editable e){}
  });
  root.addView(field,new LinearLayout.LayoutParams(-1,-2));setContentView(root);field.requestFocus();
  field.post(()->{field.setSelection(5);Log.i("NATIVE_PROBE","CURSOR:"+field.getSelectionStart()+":"+field.getSelectionEnd());});
  Log.i("NATIVE_PROBE","READY:LEFT RIGHT");
 }
 /** Platform transport check only: aggregate samples; no recording is retained. */
 private void calibrate(){
  AudioRecord r=null;long frames=0,nz=0;double peak=0;
  boolean retain=getIntent().getBooleanExtra("retainPublic",false);
  ByteArrayOutputStream publicPcm=retain?new ByteArrayOutputStream(220000):null;
  byte[] block=retain?new byte[1024]:null;
  try{
   android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
   int min=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
   r=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min*2,8192));
   if(r.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("AudioRecord init");
   r.startRecording();if(r.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IllegalStateException("AudioRecord start");
   Log.i("NATIVE_PROBE","CAL_READY");
   short[] data=new short[512];int filled=0;long nextConfig=0;long end=SystemClock.elapsedRealtime()+6500;
   while(SystemClock.elapsedRealtime()<end){
    long now=SystemClock.elapsedRealtime();
    if(now>=nextConfig){android.media.AudioRecordingConfiguration c=r.getActiveRecordingConfiguration();if(c!=null&&c.isClientSilenced())Log.i("NATIVE_PROBE","CAL_CLIENT_SILENCED");nextConfig=now+250;}
    int n=r.read(data,filled,data.length-filled,AudioRecord.READ_NON_BLOCKING);
    if(n<0)throw new IllegalStateException("AudioRecord read "+n);
    if(n==0){Thread.sleep(8);continue;}
    double sum=0;frames+=n;
    for(int i=0;i<n;i++){short v=data[filled+i];double x=v/32768.0;sum+=x*x;if(Math.abs(x)>.01)nz++;if(retain){block[2*i]=(byte)v;block[2*i+1]=(byte)(v>>>8);}}
    if(retain)publicPcm.write(block,0,n*2);
    filled+=n;if(filled==data.length)filled=0;
    peak=Math.max(peak,Math.sqrt(sum/n));
   }
  }catch(Exception e){Log.i("NATIVE_PROBE","CAL_ERROR:"+e.getClass().getSimpleName()+":"+e.getMessage());}
  finally{
   if(r!=null){try{r.stop();}catch(Exception ignored){}r.release();}
   if(retain){try(FileOutputStream file=new FileOutputStream(new File(getCacheDir(),"known-public.pcm"))){publicPcm.writeTo(file);}catch(Exception e){Log.i("NATIVE_PROBE","CAL_CACHE_ERROR");}}
   Log.i("NATIVE_PROBE","CAL_RESULT:"+frames+":"+nz+":"+peak);
  }
 }
}
