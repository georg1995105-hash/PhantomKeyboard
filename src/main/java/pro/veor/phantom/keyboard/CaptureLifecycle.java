package pro.veor.phantom.keyboard;

import java.util.concurrent.atomic.AtomicInteger;

final class CaptureLifecycle {
    static final int RATE=16000;
    private static final int MAX_UTTERANCE=RATE*27;
    static final class DraftBudget {
        static final long PREDICTED_LIMIT_MS = 750L;
        static final long DISABLE_ABOVE_MS = 1500L;
        static final int FIRST_MAX_SAMPLES = RATE * 8;
        private int previousSamples, olderSamples;
        private long previousMillis, olderMillis, nextAt;
        private boolean disabled, hardDisabled, retryUsed, retryInFlight;
        private int slowSeq=-1, retrySeq=-1, latestFinalSeq=-1;

        synchronized boolean allows(int samples, long now) {
            if (disabled || retryInFlight || samples <= 0 || samples >= MAX_UTTERANCE || now < nextAt ||
                    (retrySeq>=0 && samples>RATE*2)) return false;
            int n = previousSamples;
            long ms = previousMillis;
            if (n <= 0 || ms <= 0L) return samples <= FIRST_MAX_SAMPLES;
            if (samples > n && samples - n > RATE * 4 && samples > n * 2) return false;
            // The first short prefix includes fixed native overhead. Permit a
            // modestly tighter margin only after two stable incremental measurements;
            // otherwise preserve the QA18 conservative estimate, especially on slow phones.
            int older=olderSamples;
            long oldCost=olderMillis;
            boolean calibrated=n>=RATE*2 && older>0 && older<n && samples>n &&
                    samples-n<=RATE*2 && ms<=600L && oldCost>0L && oldCost<=600L &&
                    ms*older*100L<=oldCost*(long)n*125L;
            long margin=calibrated?110L:125L;
            long predicted=(ms*(long)samples*margin+100L*n-1L)/(100L*n);
            if (samples >= n) predicted = Math.max(predicted, ms);
            return predicted <= PREDICTED_LIMIT_MS;
        }

        // This is advisory on the producer; only the decoder owner consumes a retry.
        synchronized boolean begin(int seq,int samples,long now){
            if(retrySeq<0)return !disabled&&!retryInFlight;
            if(seq!=retrySeq||!allows(samples,now)){disable();return false;}
            retrySeq=-1;retryInFlight=true;return true;
        }

        // A final winning the queue before the cautious retry permanently abandons it.
        synchronized void finalAnnounced(int seq){
            latestFinalSeq=Math.max(latestFinalSeq,seq);
            if(retrySeq>=0&&seq>=retrySeq)disable();
        }

        synchronized void rejected(int seq){
            if(retrySeq>=0&&seq>=retrySeq)disable();
        }

        // Only a successful, measured final on the same warm recognizer and the
        // exact slow preview's utterance may re-open a single short next-utterance
        // preview. No second rearm, after decode failure, or under queue pressure.
        synchronized void finalObserved(int seq,int samples,long elapsed,long finishedAt,boolean eligible){
            if(!disabled||hardDisabled||slowSeq<0)return;
            if(!eligible||seq!=slowSeq||latestFinalSeq!=seq||elapsed<0L||elapsed>500L||samples<=0||seq==Integer.MAX_VALUE){
                disable();return;
            }
            previousSamples=samples;previousMillis=Math.max(1L,elapsed);
            olderSamples=0;olderMillis=0L;
            nextAt=finishedAt+Math.max(250L,previousMillis*2L);
            slowSeq=-1;retrySeq=seq+1;retryUsed=true;disabled=false;
        }

        void observed(int samples,long elapsed,long finishedAt){
            observed(samples,elapsed,finishedAt,-1,true);
        }

        synchronized void observed(int samples,long elapsed,long finishedAt,int seq,boolean useful){
            long cost = Math.max(1L, Math.min(60000L, elapsed));
            if(samples>previousSamples && previousSamples>0){olderSamples=previousSamples;olderMillis=previousMillis;}
            else {olderSamples=0;olderMillis=0L;}
            previousSamples = samples;
            previousMillis = cost;
            // A measured cheap preview may update sooner. Heavier inference keeps
            // the prior throttling and the unchanged hard admission limits.
            long multiplier=cost<=500L?2L:3L;
            nextAt = finishedAt + Math.max(250L, Math.min(5000L, cost * multiplier));
            if(retryInFlight){
                retryInFlight=false;
                if(cost>PREDICTED_LIMIT_MS||!useful||elapsed<0L||latestFinalSeq>=seq)disable();
            }else if(cost>DISABLE_ABOVE_MS){
                disabled=true;
                if(retryUsed||seq<0)disable();
                else slowSeq=seq;
            }
        }

        synchronized void disable(){
            disabled=true;hardDisabled=true;slowSeq=-1;retrySeq=-1;retryInFlight=false;
        }
    }
    static final class CaptureLaunch {
        private final AtomicInteger state=new AtomicInteger(); // 0 pending, 1 launched, 2 aborted
        private final java.util.concurrent.atomic.AtomicBoolean posted=new java.util.concurrent.atomic.AtomicBoolean();
        boolean pending(){return state.get()==0;}
        boolean request(){return pending()&&posted.compareAndSet(false,true);}
        boolean launch(){return state.compareAndSet(0,1);}
        boolean abort(){return state.compareAndSet(0,2);}
    }
    static final class DecoderWake {
        private final java.util.concurrent.ArrayBlockingQueue<Boolean> token =
                new java.util.concurrent.ArrayBlockingQueue<>(1);
        void signal(){ token.offer(Boolean.TRUE); }
        boolean awaitEvent(){
            try { token.poll(250L,java.util.concurrent.TimeUnit.MILLISECONDS);return true;}
            catch(InterruptedException ex){return false;}
        }
    }
    static final class StartupGate {
        final long deadline;
        private final AtomicInteger state=new AtomicInteger(); // 0 pending, 1 recording, 2 abandoned
        StartupGate(long now,long budget){deadline=now+budget;}
        boolean pending(long now) {
            if(now>=deadline) state.compareAndSet(0,2);
            return state.get()==0;
        }
        boolean readyAt(long now){return pending(now)&&state.compareAndSet(0,1);}
        boolean recording(){return state.get()==1;}
        boolean expired(long now){return now>=deadline&&!recording()&&!pending(now);}
        boolean abandon(){state.compareAndSet(0,2);return !recording();}
    }
    static final class ProcessingGate {
        final long deadline;
        private final AtomicInteger state=new AtomicInteger(); // 0 wait ASR, 1 ASR, 2 VAD, 3 abandoned
        ProcessingGate(long deadline){this.deadline=deadline;}
        boolean active(long now) {
            for(;;){
                int n=state.get();
                if(n==3)return false;
                if(n==2||now<deadline)return true;
                if(state.compareAndSet(n,3))return false;
            }
        }
        boolean modelReadyAt(long now){return active(now)&&state.compareAndSet(0,1);}
        boolean detectorReadyAt(long now){return active(now)&&state.compareAndSet(1,2);}
        boolean modelReady(){int n=state.get();return n==1||n==2;}
        boolean ready(){return state.get()==2;}
        boolean abandon(){
            for(;;){
                int n=state.get();
                if(n==2)return false;
                if(n==3||state.compareAndSet(n,3))return true;
            }
        }
    }
    static final class LateWarmPermit {
        final long deadline;
        private boolean cold,returned,approved,contextBound,revoked;
        private long returnedAt;
        LateWarmPermit(long deadline){this.deadline=deadline;}
        synchronized void coldStarted(){if(!revoked&&!cold)cold=true;}
        synchronized void coldReturned(long now){
            if(!revoked&&cold&&!returned){returned=true;returnedAt=now;}
        }
        synchronized boolean approveTimeout(long now,boolean exactContext){
            if(revoked||!cold||!exactContext||now<deadline||(returned&&returnedAt<deadline)){
                revoked=true;approved=false;return false;
            }
            approved=true;return true;
        }
        synchronized boolean approved(){return approved&&!revoked;}
        // Require the UI's exact still-current weak route binding before the
        // serial owner may retain. Delayed/unknown main-thread state fails closed.
        synchronized boolean bindContext(){
            if(!approved||revoked)return false;
            contextBound=true;return true;
        }
        synchronized boolean retainable(){return approved&&contextBound&&!revoked&&returned&&returnedAt>=deadline;}
        synchronized void revoke(){revoked=true;approved=false;contextBound=false;}
    }
}
