package pro.veor.phantom.keyboard;

public final class FinalizationChecks {
    private static int checks;
    private static void must(boolean condition, String name) {
        checks++;
        if (!condition) throw new AssertionError(name);
    }
    private static class Editor implements Finalization.Editor {
        private final String left = "До [", right = "] после.";
        String value = left + right;
        int cursor = left.length(), writes;
        boolean active = true;
        boolean uncertain, throwsAfter;
        Runnable inside;
        public boolean current() {
            return active && value.startsWith(left) && value.endsWith(right) &&
                    cursor == value.length() - right.length();
        }
        public boolean insertVerified(String text) {
            writes++;
            value = value.substring(0,cursor) + text + value.substring(cursor);
            cursor += text.length();
            if (inside != null) inside.run();
            if (throwsAfter) throw new IllegalStateException("unknown write");
            return !uncertain && current();
        }
    }
    private static long record(Finalization f, long now) {
        long id = f.start(now);
        must(id>0 && f.phase()==Finalization.Phase.PREPARING, "preparing");
        must(f.recording(id) && f.phase()==Finalization.Phase.RECORDING, "recording");
        return id;
    }
    public static void main(String[] args) {
        Finalization f = new Finalization();
        Editor e = new Editor();
        long first = f.start(0);
        must(f.stop(first,1,100), "stop preparing");
        must(f.outcome()==Finalization.Outcome.PREPARATION_CANCELLED && f.needsDrain(),"no empty send during preparation");
        must(!f.recording(first)&&f.start(2)==0, "late recorder rejected; no parallel owner");
        must(f.backendReleased(first)&&f.canStart(),"drained to idle");
        must(f.result(first,"старый текст",3,e)==Finalization.Outcome.NONE&&e.writes==0,"late result discarded");

        long normal = record(f,4);
        must(f.stop(normal,5,100)&&!f.stop(normal,6,100),"one Stop");
        must(f.stage(normal,Finalization.Stage.DECODE_FINAL,6),"decode stage");
        must(f.stage(normal,Finalization.Stage.DRAIN_AUDIO,7),"final pieces drain");
        must(f.stage(normal,Finalization.Stage.POST_UI,8),"queued callback");
        must(!f.stage(normal,Finalization.Stage.DECODE_FINAL,9),"late progress cannot rewind");
        e.inside=()->must(f.result(normal,"лишнее",10,e)==Finalization.Outcome.NONE,"reentrant commit forbidden");
        must(f.result(normal,"обычная речь",10,e)==Finalization.Outcome.DELIVERED,"normal final delivered");
        must(e.writes==1 && "До [обычная речь] после.".equals(e.value),"anchors and once");
        must(f.result(normal,"дубликат",11,e)==Finalization.Outcome.NONE&&e.writes==1,"duplicate ignored");
        must(f.start(12)==0,"drain prevents second engine");
        must(f.backendReleased(normal)&&f.canStart(),"idle after release");

        long empty = record(f,13);
        must(f.stop(empty,14,100)&&f.backendReleased(empty),"worker release before callback");
        must(f.result(empty,"",15,e)==Finalization.Outcome.EMPTY&&f.canStart()&&e.writes==1,"empty is truthful no-write and idle");

        long slow = record(f,16);
        must(f.stop(slow,17,100)&&f.stage(slow,Finalization.Stage.DECODE_FINAL,18),"slow decode starts");
        must(!f.expire(slow,116),"not prematurely cancelled");
        must(f.expire(slow,117)&&f.outcome()==Finalization.Outcome.TIMED_OUT && f.needsDrain(),"bounded timeout");
        must(f.terminalStage()==Finalization.Stage.DECODE_FINAL,"stage at timeout");
        must(f.result(slow,"поздно",118,e)==Finalization.Outcome.NONE&&f.start(119)==0,"no late insert or second owner");
        must(f.backendReleased(slow)&&f.canStart(),"old engine really released");

        long next = record(f,120);
        must(!f.backendReleased(slow),"late release not new generation");
        must(f.stop(next,121,100)&&f.cancel(next),"explicit Cancel during finalization");
        must(f.result(next,"лишнее",122,e)==Finalization.Outcome.NONE&&e.writes==1,"cancelled output denied");
        must(f.backendReleased(next)&&f.canStart(),"cancel returns idle");

        long wrongEditor = record(f,123); e.active=false;
        must(f.stop(wrongEditor,124,100)&&f.backendReleased(wrongEditor),"owner release");
        must(f.result(wrongEditor,"не туда",125,e)==Finalization.Outcome.STALE_EDITOR&&e.writes==1&&f.canStart(),"changed editor never written");

        long unconfirmed = record(f,126);
        Editor bad = new Editor(); bad.throwsAfter=true;
        must(f.stop(unconfirmed,127,100),"stop unknown write");
        must(f.result(unconfirmed,"раз",128,bad)==Finalization.Outcome.WRITE_UNCONFIRMED&&bad.writes==1,"no replay on exception");
        must(f.result(unconfirmed,"два",129,bad)==Finalization.Outcome.NONE&&bad.writes==1,"no duplicate after uncertain commit");
        must(f.backendReleased(unconfirmed)&&f.canStart(),"release after uncertain commit");

        long delayedUi = record(f,130);
        must(f.stop(delayedUi,131,100)&&f.stage(delayedUi,Finalization.Stage.POST_UI,135),"queued final callback");
        must(f.backendReleased(delayedUi),"decoder done but UI pending");
        must(f.expire(delayedUi,231)&&f.canStart()&&f.terminalStage()==Finalization.Stage.POST_UI,"bounded lost callback with resources released");
        long later=record(f,232);
        must(f.result(delayedUi,"старое",233,e)==Finalization.Outcome.NONE, "stale output cannot target new editor");
        must(f.cancel(later)&&f.backendReleased(later),"last owner drains");
        long broken=record(f,240);
        must(f.stop(broken,241,100)&&f.backendFailed(broken),"explicit backend exception");
        must(f.outcome()==Finalization.Outcome.BACKEND_FAILED&&f.needsDrain(),"failed is not successful empty");
        must(f.backendReleased(broken)&&f.canStart(),"failed owner really released");
        long noStart=f.start(245);
        must(f.backendReleased(noStart)&&f.canStart()&&f.outcome()==Finalization.Outcome.BACKEND_FAILED,
                "released without recorder-ready returns idle without Stop");
        must(!f.recording(noStart)&&!f.stop(noStart,246,100),"late ready or Stop rejected");
        long disappeared=record(f,247);
        must(f.backendReleased(disappeared)&&f.canStart()&&f.outcome()==Finalization.Outcome.BACKEND_FAILED,
                "lost worker before Stop cannot strand the session");
        long recovered=record(f,248);
        must(!f.backendReleased(disappeared)&&f.result(disappeared,"лишнее",249,e)==Finalization.Outcome.NONE,
                "dead owner cannot release or write into recovered generation");
        must(f.stop(recovered,250,10)&&f.backendReleased(recovered)&&!f.canStart(),
                "after Stop release must keep queued result pending");
        Editor clean=new Editor();
        must(f.result(recovered,"снова",251,clean)==Finalization.Outcome.DELIVERED&&clean.writes==1&&f.canStart(),
                "new owner writes once after recovery");
        System.out.println("FINALIZATION_CHECKS_PASS " + checks);
    }
}
