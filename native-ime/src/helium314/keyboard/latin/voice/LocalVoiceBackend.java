// SPDX-License-Identifier: GPL-3.0-or-later
package helium314.keyboard.latin.voice;

import android.Manifest;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Completely local, stock Sherpa-ONNX voice owner. No editor, cloud, disk audio,
 * recording restart, auto-Send, or private native confidence extension.
 * A fresh caller-owned generation is required; all UI callbacks carry it.
 */
public final class LocalVoiceBackend implements AutoCloseable {
    public enum Stage { PREPARING, RECORDING, FINALIZING, CANCELLING }

    public interface Listener {
        default void onStage(long generation, Stage stage) {}
        /** Actual recorder started; Android silencing is checked when configuration is available. */
        default void onReady(long generation) {}
        /** Local recognizer and VAD loaded successfully. */
        default void onModelReady(long generation) {}
        /** Total actual recorded sample count, never raw samples. */
        default void onPcm(long generation, long samples) {}
        /** Real short-time microphone RMS, for the existing UI only. */
        default void onLevel(long generation, float rms) {}
        /** Optional stable finalized prefix for a voice overlay; do not write/send it. */
        default void onPreview(long generation, String stableText) {}
        /** One final callback only after an explicit Stop, successful complete drain. */
        void onResult(long generation, String text);
        void onError(long generation, String reason);
        /** Capture ended and serial native work has returned. A warm idle model may exist. */
        void onReleased(long generation);
    }

    private static final int RATE=16000, FRAME=512;
    private static final int MAX_SEGMENT=27*RATE;
    // 32.768s of bounded, volatile PCM during model loading or native decoding.
    private static final int QUEUE_FRAMES=1024;
    private static final long SESSION_SAMPLES=20L*60L*RATE;
    private static final int MAX_TEXT=262144;
    private static final long WARM_MS=40_000L;
    private static final String VAD="local_voice/silero_vad.onnx";
    private static final String ENCODER="local_voice/rnnt/encoder.int8.onnx";
    private static final String DECODER="local_voice/rnnt/decoder.onnx";
    private static final String JOINER="local_voice/rnnt/joiner.onnx";
    private static final String TOKENS="local_voice/rnnt/tokens.txt";

    private final Context app;
    private final Handler main;
    private final ScheduledThreadPoolExecutor worker;
    private final AtomicReference<Session> active=new AtomicReference<>();
    private final AtomicBoolean closed=new AtomicBoolean();
    private OfflineRecognizer engine; // serial worker only
    private long warmEpoch;            // serial worker only

    public LocalVoiceBackend(Context context,Handler owner) {
        if(context==null||owner==null||owner.getLooper()!=Looper.getMainLooper())
            throw new IllegalArgumentException("Expected Android main Handler");
        app=context.getApplicationContext();
        main=owner;
        worker=new ScheduledThreadPoolExecutor(1,r->{
            Thread t=new Thread(r,"LocalVoiceSerial");
            return t;
        });
        worker.setRemoveOnCancelPolicy(true);
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    private static final class Frame {
        final float[] wave;
        final int samples;
        Frame(float[] wave,int samples){this.wave=wave;this.samples=samples;}
        void clear(){Arrays.fill(wave,0f);}
    }

    private final class Session {
        final long id;
        final Listener listener;
        final AtomicInteger stop=new AtomicInteger(); // 0 capture, 1 explicit final, 2 cancel/failure
        final AtomicReference<String> failure=new AtomicReference<>();
        final AtomicBoolean errorPosted=new AtomicBoolean();
        final AtomicBoolean levelPosted=new AtomicBoolean();
        volatile float latestLevel;volatile long latestCount;
        final CountDownLatch captureDone=new CountDownLatch(1);
        final ArrayBlockingQueue<Frame> queue=new ArrayBlockingQueue<>(QUEUE_FRAMES);
        volatile boolean recording;
        volatile long samples;
        Session(long id,Listener listener){this.id=id;this.listener=listener;}
        boolean live(){return active.get()==this&&!closed.get();}
        void fail(String reason){
            if(stop.get()==2&&failure.get()==null)return; // explicit Cancel is not an error
            failure.compareAndSet(null,reason);
            stop.set(2);
        }
        void wipeQueue(){
            Frame f;while((f=queue.poll())!=null)f.clear();
        }
    }

    public boolean busy(){return active.get()!=null;}
    /** Stock Android AAR does not expose the prior custom per-token score transport. */
    public boolean tokenConfidenceAvailable(){return false;}

    public boolean start(long id, Listener listener){
        if(Looper.myLooper()!=main.getLooper()||id<=0||listener==null||closed.get())return false;
        Session s=new Session(id,listener);
        if(!active.compareAndSet(null,s))return false;
        if(!callback(s,()->listener.onStage(id,Stage.PREPARING))){
            active.compareAndSet(s,null);return false;
        }
        try{worker.execute(()->run(s));return true;}
        catch(RejectedExecutionException ex){
            active.compareAndSet(s,null);
            return false;
        }
    }

    public boolean stop(long id){
        Session s=active.get();
        if(s==null||s.id!=id)return false;
        // A Stop before actual recorder activation is explicit cancellation, not fabricated final text.
        if(!s.recording){
            if(!s.stop.compareAndSet(0,2))return false;
            callback(s,()->s.listener.onStage(id,Stage.CANCELLING));
            return true;
        }
        if(!s.stop.compareAndSet(0,1))return false;
        callback(s,()->s.listener.onStage(id,Stage.FINALIZING));
        return true;
    }

    public boolean cancel(long id){
        Session s=active.get();
        if(s==null||s.id!=id)return false;
        int previous=s.stop.getAndSet(2);
        if(previous==2)return false;
        callback(s,()->s.listener.onStage(id,Stage.CANCELLING));
        return true;
    }

    private boolean callback(Session s,Runnable action){
        try {
            return main.post(()-> {
                if(!s.live())return;
                try{action.run();}catch(RuntimeException ignored){}
            });
        }catch(RuntimeException ex){return false;}
    }

    private static float rms(float[] f,int n){
        double sum=0;for(int i=0;i<n;i++)sum+=(double)f[i]*f[i];
        return n>0?(float)Math.sqrt(sum/n):0f;
    }

    private boolean offer(Session s,Frame f) throws InterruptedException {
        if(s.stop.get()==2){f.clear();return false;}
        try{
            if(!s.queue.offer(f,100,TimeUnit.MILLISECONDS)){
                f.clear();s.fail("Не удалось вовремя обработать запись");return false;
            }
            return true;
        }catch(InterruptedException ex){f.clear();throw ex;}
    }

    private void capture(Session s){
        AudioRecord record=null;
        short[] in=new short[FRAME];
        int filled=0;long lastLevel=0,lastSilenceCheck=0;
        try{
            try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);}
            catch(RuntimeException ignored){}
            if(s.stop.get()!=0)return;
            if(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
                s.fail("Нет разрешения на микрофон");return;
            }
            int min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0){s.fail("Микрофон не поддерживает локальную запись");return;}
            record=new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min*2,8192)).build();
            if(record.getState()!=AudioRecord.STATE_INITIALIZED||record.getSampleRate()!=RATE||
                    record.getChannelCount()!=1||record.getAudioFormat()!=AudioFormat.ENCODING_PCM_16BIT){
                s.fail("Не удалось открыть микрофон");return;
            }
            if(s.stop.get()!=0)return;
            record.startRecording();
            if(record.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING){
                s.fail("Микрофон не начал запись");return;
            }
            AudioRecordingConfiguration config=record.getActiveRecordingConfiguration();
            if(config!=null&&config.isClientSilenced()){s.fail("Android отключил запись микрофона");return;}
            if(s.stop.get()!=0)return;
            s.recording=true;
            callback(s,()->{
                if(s.stop.get()==0){
                    s.listener.onReady(s.id);
                    s.listener.onStage(s.id,Stage.RECORDING);
                }
            });
            while(s.stop.get()==0){
                int n=record.read(in,filled,FRAME-filled,AudioRecord.READ_NON_BLOCKING);
                if(n<0){s.fail("Ошибка чтения микрофона");break;}
                if(n==0){SystemClock.sleep(8L);continue;}
                filled+=n;
                if(filled<FRAME)continue;
                float[] f=new float[FRAME];
                for(int i=0;i<FRAME;i++)f[i]=in[i]/32768f;
                s.samples+=FRAME;
                long now=SystemClock.elapsedRealtime();
                if(now-lastSilenceCheck>=250L){
                    lastSilenceCheck=now;
                    if(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
                        Arrays.fill(f,0f);s.fail("Разрешение микрофона отозвано");break;
                    }
                    AudioRecordingConfiguration c=record.getActiveRecordingConfiguration();
                    if(c!=null&&c.isClientSilenced()){
                        Arrays.fill(f,0f);s.fail("Android отключил запись микрофона");break;
                    }
                }
                if(now-lastLevel>=100L){
                    lastLevel=now;s.latestLevel=rms(f,FRAME);s.latestCount=s.samples;
                    if(s.levelPosted.compareAndSet(false,true)){
                        if(!callback(s,()->{
                            s.levelPosted.set(false);
                            if(s.stop.get()==0){s.listener.onLevel(s.id,s.latestLevel);s.listener.onPcm(s.id,s.latestCount);}
                        }))s.levelPosted.set(false);
                    }
                }
                filled=0;
                if(s.samples>SESSION_SAMPLES){
                    Arrays.fill(f,0f);s.fail("Превышено безопасное время диктовки");break;
                }
                if(!offer(s,new Frame(f,FRAME)))break;
            }
            // Preserve a partial final read. Zero padding is only for the VAD window.
            if(s.stop.get()==1&&filled>0){
                float[] f=new float[FRAME];
                for(int i=0;i<filled;i++)f[i]=in[i]/32768f;
                s.samples+=filled;
                offer(s,new Frame(f,filled));
            }
        }catch(InterruptedException ex){
            Thread.currentThread().interrupt();s.fail("Запись прервана");
        }catch(SecurityException ex){s.fail("Не удалось получить доступ к микрофону");
        }catch(RuntimeException|LinkageError|OutOfMemoryError ex){
            s.fail("Не удалось записать голос");
        }finally{
            s.recording=false;
            if(record!=null){
                try{if(record.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)record.stop();}
                catch(RuntimeException ignored){}
                try{record.release();}catch(RuntimeException ignored){}
            }
            Arrays.fill(in,(short)0);
            s.captureDone.countDown();
        }
    }

    private void checkedAsset(String path,long bytes)throws IOException{
        // Public CI stores the pinned model assets uncompressed and verifies SHA-256.
        // Fail closed on missing/wrong-size contents instead of invoking a native loader.
        try(AssetFileDescriptor a=app.getAssets().openFd(path)){
            if(a.getLength()!=bytes)throw new IOException("model asset length");
        }
    }

    private void modelAssets()throws IOException{
        checkedAsset(ENCODER,240077125L);
        checkedAsset(DECODER,4600143L);
        checkedAsset(JOINER,2712927L);
        checkedAsset(TOKENS,9982L);
        checkedAsset(VAD,643854L);
    }

    private void ensureEngine()throws IOException{
        if(engine!=null)return;
        ActivityManager am=(ActivityManager)app.getSystemService(Context.ACTIVITY_SERVICE);
        if(am==null)throw new IOException("memory unavailable");
        ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        if(info.lowMemory||info.availMem<=info.threshold+192L*1024L*1024L)
            throw new IOException("insufficient memory");
        OfflineRecognizerConfig c=new OfflineRecognizerConfig();
        c.getFeatConfig().setSampleRate(RATE);
        c.getFeatConfig().setFeatureDim(64);
        OfflineModelConfig m=c.getModelConfig();
        m.getTransducer().setEncoder(ENCODER);
        m.getTransducer().setDecoder(DECODER);
        m.getTransducer().setJoiner(JOINER);
        m.setTokens(TOKENS);
        m.setModelType("nemo_transducer");
        m.setNumThreads(Math.max(1,Math.min(3,Runtime.getRuntime().availableProcessors()-1)));
        m.setProvider("cpu");m.setDebug(false);
        c.setDecodingMethod("greedy_search");
        engine=new OfflineRecognizer(app.getAssets(),c);
    }

    private Vad createVad(){
        VadModelConfig c=new VadModelConfig();
        c.setSampleRate(RATE);c.setNumThreads(1);c.setProvider("cpu");c.setDebug(false);
        c.getSileroVadModelConfig().setModel(VAD);
        c.getSileroVadModelConfig().setWindowSize(FRAME);
        c.getSileroVadModelConfig().setThreshold(.5f);
        c.getSileroVadModelConfig().setMinSpeechDuration(.25f);
        // Keep recording through ordinary pauses; only close the recognized phrase.
        c.getSileroVadModelConfig().setMinSilenceDuration(2.0f);
        c.getSileroVadModelConfig().setMaxSpeechDuration(26.0f);
        return new Vad(app.getAssets(),c);
    }

    private static boolean digitalSilence(float[] samples){
        float peak=0f;
        for(float f:samples){
            if(!Float.isFinite(f))throw new IllegalStateException("non-finite sample");
            peak=Math.max(peak,Math.abs(f));
        }
        return peak<=1f/32768f;
    }

    private long drainVad(Session s,Vad vad,StringBuilder text,long lastEnd){
        while(!vad.empty()){
            SpeechSegment segment=vad.front();
            float[] wave=segment.getSamples();
            long start=segment.getStart();
            try{
                if(s.stop.get()==2)continue;
                if(wave==null||wave.length==0)continue;
                if(start<0||start>Long.MAX_VALUE-wave.length||start<lastEnd||
                        wave.length>MAX_SEGMENT)
                    throw new IllegalStateException("unexpected speech segment bounds");
                lastEnd=start+wave.length;
                // Only real VAD-admitted, non-digital-silent speech reaches RNNT.
                if(digitalSilence(wave))continue;
                OfflineStream stream=engine.createStream();
                String recognized;
                try{
                    stream.acceptWaveform(wave,RATE);
                    engine.decode(stream);
                    OfflineRecognizerResult r=engine.getResult(stream);
                    recognized=r==null?"":r.getText().trim();
                }finally{stream.release();}
                if(s.stop.get()==2)continue;
                if(!recognized.isEmpty()){
                    if(text.length()>MAX_TEXT-recognized.length()-1)
                        throw new IllegalStateException("dictation buffer exhausted");
                    if(text.length()>0)text.append(' ');
                    text.append(recognized);
                    // Overlay only: never commit partials or call Send.
                    if(s.stop.get()==0&&text.length()<=4096){
                        String stable=text.toString();
                        callback(s,()->{if(s.stop.get()==0)s.listener.onPreview(s.id,stable);});
                    }
                }
            }finally{
                if(wave!=null)Arrays.fill(wave,0f);
                vad.pop();
            }
        }
        return lastEnd;
    }

    private void run(Session s){
        ++warmEpoch;
        Vad vad=null;
        StringBuilder text=new StringBuilder();
        Thread capturer=null;
        boolean actualStart=false;
        boolean modelFailure=false;
        try{
            if(s.stop.get()==2||closed.get())return;
            modelAssets();
            capturer=new Thread(()->capture(s),"LocalVoiceCapture");
            capturer.start();actualStart=true;
            if(s.stop.get()==2)return;
            vad=createVad();
            if(s.stop.get()==2)return;
            ensureEngine();
            if(s.stop.get()==2)return;
            callback(s,()->{if(s.stop.get()!=2)s.listener.onModelReady(s.id);});
            long end=-1L;
            while(s.stop.get()!=2){
                Frame f=s.queue.poll(40,TimeUnit.MILLISECONDS);
                if(f==null){
                    if(s.captureDone.getCount()==0&&s.queue.isEmpty())break;
                    continue;
                }
                try{
                    // Raw mic samples remain unchanged for RNNT. VAD returns speech segments.
                    vad.acceptWaveform(f.wave);
                    end=drainVad(s,vad,text,end);
                }finally{f.clear();}
            }
            if(s.stop.get()==1&&s.failure.get()==null){
                vad.flush();
                drainVad(s,vad,text,end);
            }
        }catch(IOException ex){
            modelFailure=true;s.fail("Локальная модель недоступна или недостаточно памяти");
        }catch(InterruptedException ex){
            Thread.currentThread().interrupt();s.fail("Распознавание прервано");
        }catch(RuntimeException|LinkageError|OutOfMemoryError ex){
            modelFailure=true;s.fail("Не удалось обработать голос локально");
        }finally{
            if(!actualStart)s.captureDone.countDown();
            if(s.stop.get()==0)s.fail("Запись завершилась неожиданно");
            if(s.failure.get()!=null||closed.get())s.stop.set(2);
            // Do not release another thread's recorder. Wait for its actual cleanup.
            boolean interrupted=false;
            // A driver or native call cannot be killed safely; surface the bounded wait
            // failure without opening a second recorder or falsely reporting release.
            for(;;){
                try{
                    if(s.captureDone.await(5L,TimeUnit.SECONDS))break;
                    s.stop.set(2);
                    if(s.failure.compareAndSet(null,"Микрофон не завершился вовремя")&&s.errorPosted.compareAndSet(false,true)){
                        if(!callback(s,()->s.listener.onError(s.id,s.failure.get())))s.errorPosted.set(false);
                    }
                }catch(InterruptedException ex){interrupted=true;s.stop.set(2);}
            }
            if(vad!=null){try{vad.release();}catch(RuntimeException|LinkageError ignored){}}
            s.wipeQueue();
            final String result=s.stop.get()==1&&s.failure.get()==null?text.toString():"";
            for(int i=0;i<text.length();i++)text.setCharAt(i,(char)0);
            text.setLength(0);
            if(modelFailure||closed.get())releaseEngine();else scheduleWarmRelease();
            if(interrupted)Thread.currentThread().interrupt();
            finish(s,result);
        }
    }

    private void finish(Session s,String result){
        Runnable done=()->{
            try{
                if(!closed.get()&&active.get()==s){
                    String error=s.failure.get();
                    if(error!=null){if(s.errorPosted.compareAndSet(false,true))s.listener.onError(s.id,error);}
                    else if(s.stop.get()==1)s.listener.onResult(s.id,result);
                    // Cancel never inserts, previews or sends a late result.
                }
            }catch(RuntimeException ignored){}
            finally{
                active.compareAndSet(s,null);
                try{s.listener.onReleased(s.id);}catch(RuntimeException ignored){}
            }
        };
        try{if(main.post(done))return;}catch(RuntimeException ignored){}
        active.compareAndSet(s,null);
    }

    private void scheduleWarmRelease(){
        final long ticket=++warmEpoch;
        try{worker.schedule(()->{if(ticket==warmEpoch)releaseEngine();},WARM_MS,TimeUnit.MILLISECONDS);}
        catch(RejectedExecutionException ex){releaseEngine();}
    }

    private void releaseEngine(){
        if(engine!=null){
            try{engine.release();}catch(RuntimeException|LinkageError ignored){}
            engine=null;
        }
    }

    /** Release the optional idle model in serial order; never free native work in flight. */
    public void trimMemory(){
        if(closed.get())return;
        try{worker.execute(()->{++warmEpoch;releaseEngine();});}
        catch(RejectedExecutionException ignored){}
    }

    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        Session s=active.get();
        if(s!=null)s.stop.set(2);
        try{worker.execute(()->{++warmEpoch;releaseEngine();});}
        catch(RejectedExecutionException ignored){}
        worker.shutdown(); // no shutdownNow/native interruption
    }
}
