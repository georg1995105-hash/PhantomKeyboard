package pro.veor.phantom.keyboard;
public final class CaptureLifecycleChecks {
    private static void must(boolean condition,String message) {
        if(!condition)throw new AssertionError(message);
    }
    public static void main(String[] args) {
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
