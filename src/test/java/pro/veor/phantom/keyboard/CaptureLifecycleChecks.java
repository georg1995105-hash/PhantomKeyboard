package pro.veor.phantom.keyboard;
public final class CaptureLifecycleChecks {
    private static void must(boolean condition,String message) {
        if(!condition)throw new AssertionError(message);
    }
    private static void recorderOwnership() throws Exception {
        java.util.concurrent.atomic.AtomicLong ticks=new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicInteger signal=new java.util.concurrent.atomic.AtomicInteger();
        FinalDeliveryAdapter.CapturePermit p=new FinalDeliveryAdapter.CapturePermit(ticks::get,signal);
        java.util.concurrent.atomic.AtomicInteger releases=new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch closed=new java.util.concurrent.CountDownLatch(1);
        FinalDeliveryAdapter.RecorderGuard g=new FinalDeliveryAdapter.RecorderGuard(p,()->{
            releases.incrementAndGet();closed.countDown();
        });
        must(g.start(()->{}),"starts");
        short[] frame={0,0};
        must(g.read(x->{x[0]=17;return 1;},frame)==1&&frame[0]==17,"normal read");
        ticks.set(1200);
        must(closed.await(3,java.util.concurrent.TimeUnit.SECONDS)&&signal.get()==2,"lease ends without a producer or UI poll");
        must(g.read(x->{throw new AssertionError("late native read");},frame)==0&&frame[0]==0,"no post-expiry data");
        g.close();
        must(releases.get()==1,"only one release");
        FinalDeliveryAdapter.CapturePermit p2=new FinalDeliveryAdapter.CapturePermit(ticks::get,new java.util.concurrent.atomic.AtomicInteger());
        FinalDeliveryAdapter.RecorderGuard g2=new FinalDeliveryAdapter.RecorderGuard(p2,releases::incrementAndGet);
        p2.revoke();
        must(!g2.start(()->{throw new AssertionError("start after cancel");})&&releases.get()==2,"cancel while opening");
        FinalDeliveryAdapter.CapturePermit p3=new FinalDeliveryAdapter.CapturePermit(ticks::get,new java.util.concurrent.atomic.AtomicInteger());
        FinalDeliveryAdapter.RecorderGuard g3=new FinalDeliveryAdapter.RecorderGuard(p3,releases::incrementAndGet);
        java.util.concurrent.CountDownLatch entering=new java.util.concurrent.CountDownLatch(1),proceed=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean denied=new java.util.concurrent.atomic.AtomicBoolean();
        Thread startup=new Thread(()->denied.set(!g3.start(()->{
            entering.countDown();
            try{if(!proceed.await(3,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("UI blocked on start");}
            catch(InterruptedException ex){throw new AssertionError(ex);}
        })));
        startup.start();
        must(entering.await(3,java.util.concurrent.TimeUnit.SECONDS),"start entered");
        p3.revoke();
        proceed.countDown();startup.join(3000);
        must(denied.get()&&!startup.isAlive()&&releases.get()==3,"retire cancellation during start");
        FinalDeliveryAdapter.CapturePermit p4=new FinalDeliveryAdapter.CapturePermit(ticks::get,new java.util.concurrent.atomic.AtomicInteger());
        FinalDeliveryAdapter.RecorderGuard g4=new FinalDeliveryAdapter.RecorderGuard(p4,releases::incrementAndGet);
        must(g4.start(()->{}),"ordinary start");
        must(g4.read(x->{x[1]=27;must(p4.stopBeforeEditor(),"stop");return 2;},frame)==0,"stop overlaps read");
        must(p4.draining()&&frame[0]==0&&frame[1]==0&&!g4.active(),"old frames drain, straddling read erased");
        g4.close();
        must(releases.get()==4,"stop released");
        FinalDeliveryAdapter.CapturePermit p5=new FinalDeliveryAdapter.CapturePermit(ticks::get,new java.util.concurrent.atomic.AtomicInteger());
        FinalDeliveryAdapter.RecorderGuard g5=new FinalDeliveryAdapter.RecorderGuard(p5,releases::incrementAndGet);
        try{g5.start(()->{throw new IllegalStateException("no input");});throw new AssertionError("start exception lost");}
        catch(IllegalStateException expected){must(releases.get()==5,"release on exception");}
        must(!g5.start(()->{throw new AssertionError("second start");}),"no retry after failure");
        System.out.println("RECORDER_RETIREMENT_PASS");
    }
    private static void permissions(){
        java.util.concurrent.atomic.AtomicLong ticks=new java.util.concurrent.atomic.AtomicLong(11);
        java.util.concurrent.atomic.AtomicInteger stop=new java.util.concurrent.atomic.AtomicInteger();
        FinalDeliveryAdapter.CapturePermit opening=new FinalDeliveryAdapter.CapturePermit(ticks::get,stop);
        must(opening.mayRead(),"admitted at open");
        opening.revoke();
        must(!opening.mayRead()&&!opening.renew()&&stop.get()==2,"cancel after open before native start");
        stop=new java.util.concurrent.atomic.AtomicInteger();
        FinalDeliveryAdapter.CapturePermit hidden=new FinalDeliveryAdapter.CapturePermit(ticks::get,stop);
        must(hidden.mayRead(),"started");
        hidden.revoke();
        must(!hidden.retainInFlight()&&!hidden.mayRead(),"late audio discarded");
        stop=new java.util.concurrent.atomic.AtomicInteger();
        FinalDeliveryAdapter.CapturePermit stalled=new FinalDeliveryAdapter.CapturePermit(ticks::get,stop);
        ticks.addAndGet(1199);
        must(stalled.mayRead(),"still in time");
        ticks.incrementAndGet();
        must(!stalled.retainInFlight()&&!stalled.renew()&&!stalled.mayRead()&&stop.get()==2,
             "capture cannot refresh the UI deadline");
        stop=new java.util.concurrent.atomic.AtomicInteger();
        FinalDeliveryAdapter.CapturePermit ordinary=new FinalDeliveryAdapter.CapturePermit(ticks::get,stop);
        for(int i=0;i<80;i++){
            ticks.addAndGet(75);
            must(ordinary.renew()&&ordinary.mayRead(),"a normal pause is not a stop");
        }
        must(ordinary.stopBeforeEditor()&&stop.get()==1,"stop precedes cursor IPC");
        ticks.addAndGet(5000);
        must(ordinary.draining()&&!ordinary.mayRead()&&ordinary.retainInFlight(),"finish current samples");
        must(!ordinary.stopBeforeEditor()&&!ordinary.renew(),"no second stop or restart");
        ordinary.revoke();
        must(!ordinary.retainInFlight()&&!ordinary.draining(),"hide during stop suppresses late input");
        stop=new java.util.concurrent.atomic.AtomicInteger();
        FinalDeliveryAdapter.CapturePermit newer=new FinalDeliveryAdapter.CapturePermit(ticks::get,stop);
        hidden.revoke();
        must(newer.mayRead(),"old generation cannot cancel the next");
        java.util.concurrent.atomic.AtomicBoolean attempted=new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread other=new Thread(()->attempted.set(newer.renew()||newer.stopBeforeEditor()));
        other.start();
        try {other.join(2000);}catch(InterruptedException e){throw new AssertionError(e);}
        must(!other.isAlive()&&!attempted.get(),"capture worker cannot authorize itself");
        ticks.decrementAndGet();
        must(!newer.mayRead()&&stop.get()==2,"monotonic regression closes the owner");
        System.out.println("CAPTURE_PERMIT_PASS visibility_expiry stop_drain stale_reader blocked_renewal");
    }
    public static void main(String[] args) {
        try{recorderOwnership();}catch(Exception failed){throw new AssertionError(failed);}
        permissions();
        CaptureLifecycle.CaptureLaunch launch=new CaptureLifecycle.CaptureLaunch();
        must(launch.request()&&!launch.request(),"one posted capture launch");
        must(launch.abort()&&!launch.launch()&&!launch.request(),"aborted capture cannot start late");
        CaptureLifecycle.CaptureLaunch active=new CaptureLifecycle.CaptureLaunch();
        must(active.request()&&active.launch()&&!active.launch()&&!active.abort(),"one capture owner");
        CaptureLifecycle.StartupGate late=new CaptureLifecycle.StartupGate(20,50);
        must(late.pending(69)&&!late.readyAt(70)&&late.expired(70),"deadline and late recorder");
        CaptureLifecycle.StartupGate ready=new CaptureLifecycle.StartupGate(0,50);
        must(ready.readyAt(49)&&ready.recording()&&!ready.abandon(),"actual recorder wins once");
        CaptureLifecycle.ProcessingGate p=new CaptureLifecycle.ProcessingGate(100);
        must(!p.detectorReadyAt(20)&&p.modelReadyAt(20)&&p.detectorReadyAt(21)&&p.ready(),"strict model then detector");
        must(p.active(1000)&&!p.abandon(),"ready processing remains available to recorded stop");
        CaptureLifecycle.ProcessingGate expired=new CaptureLifecycle.ProcessingGate(100);
        must(expired.modelReadyAt(98)&&!expired.detectorReadyAt(100)&&!expired.modelReadyAt(101),"late model blocks detector");
        CaptureLifecycle.LateWarmPermit wp=new CaptureLifecycle.LateWarmPermit(100);
        wp.coldStarted(); must(wp.approveTimeout(100,true)&&wp.bindContext(),"warm retention authorized only for matching timed-out context");
        must(!wp.retainable(),"no reuse until actual return");
        wp.coldReturned(102); must(wp.retainable(),"returned healthy owner may be reused");wp.revoke();must(!wp.retainable(),"no stale context");
        must(VoiceGeometry.StartupUi.finishVisible(true,true)&&!VoiceGeometry.StartupUi.finishVisible(true,false)&&!VoiceGeometry.StartupUi.finishVisible(false,true),"Stop only for actual recording");
        System.out.println("CAPTURE_LIFECYCLE_CHECKS_PASS");
    }
}
