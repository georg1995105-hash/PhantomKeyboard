package pro.veor.phantom.keyboard;

public final class FinalDeliveryAdapterChecks {
    private static int checks;
    private static void must(boolean condition,String name) {
        checks++;if(!condition)throw new AssertionError(name);
    }

    private static final class Doc implements OwnedFinalEditor.Operations {
        final String left,right="] после";
        final int anchor;
        String value,payload;int cursor,first=-1,last=-1,commits,batches,ends;
        int writeStart=-1,writeEnd=-1;
        boolean route=true,batch=true,finish=true,flipOnBegin,failAfterWrite;
        Doc(String owned){this("Перед [",owned);}
        Doc(String prefix,String owned){left=prefix;anchor=left.length();preview(owned);}
        void preview(String owned){value=left+owned+right;cursor=anchor+owned.length();}
        @Override public boolean sameRoute(){return route;}
        @Override public int cursorWithOwn(String text){
            return cursor>=text.length()&&cursor<=value.length()&&
                    value.substring(cursor-text.length(),cursor).equals(text)?cursor:-1;
        }
        @Override public boolean beginBatch(){batches++;if(flipOnBegin)route=false;return batch;}
        @Override public boolean finishComposition(){first=last=-1;return finish;}
        @Override public boolean composingRegion(int a,int b){first=a;last=b;return true;}
        @Override public boolean commit(String text){
            commits++;
            int a=first<0?cursor:first,b=last<0?cursor:last;
            writeStart=a;writeEnd=b;payload=text;
            value=value.substring(0,a)+text+value.substring(b);cursor=a+text.length();
            first=last=-1;
            return !failAfterWrite;
        }
        @Override public void endBatch(){ends++;}
        OwnedFinalEditor editor(String own,String stable){return new OwnedFinalEditor(this,anchor,own,stable);}
        boolean text(String owned){return value.equals(left+owned+right)&&cursor==anchor+owned.length();}
    }

    private static final class Clock implements FinalDeliveryAdapter.Scheduler {
        long now,due;Runnable pending;boolean reject;
        @Override public void checkOwner(){}
        @Override public long now(){return now;}
        @Override public boolean post(Runnable action,long delay){
            if(reject)return false;
            if(pending!=null)throw new AssertionError("Two pending watchdogs");
            pending=action;due=now+delay;return true;
        }
        @Override public void remove(Runnable action){if(pending==action)pending=null;}
        void advance(long next){now=next;if(pending!=null&&next>=due)fire();}
        void fire(){Runnable action=pending;pending=null;if(action==null)throw new AssertionError("No timer");action.run();}
    }

    private static final class Events implements FinalDeliveryAdapter.Hooks {
        int stops,cancels,renders,interruptions;
        long lastInterrupted;
        Finalization.Phase phase;Finalization.Outcome outcome;
        @Override public void stopAndFinish(long generation){stops++;}
        @Override public void cancelAndDrain(long generation){cancels++;}
        @Override public void interrupted(long generation){
            must(phase==Finalization.Phase.IDLE&&generation!=lastInterrupted,"one retirement after IDLE");
            lastInterrupted=generation;interruptions++;
        }
        @Override public void state(long id,Finalization.Phase p,Finalization.Outcome o,Finalization.Stage stage){
            renders++;phase=p;outcome=o;
        }
    }

    private static FinalDeliveryAdapter.Binding bind(Doc d) {
        return new FinalDeliveryAdapter.Binding() {
            @Override public boolean valid(){return d.route;}
            @Override public Finalization.Editor forResult(String own,String stable){return d.editor(own,stable);}
        };
    }

    private static void pauseAndResume() {
        Clock clock=new Clock();Events ui=new Events();FinalDeliveryAdapter a=new FinalDeliveryAdapter(clock,ui);
        Doc first=new Doc("");
        long id=a.startBinding(bind(first));
        must(id>0&&a.recording(id),"one active session");
        String raw="Сегодня тихо.",stable=DictatedTail.words(raw),pending=DictatedTail.pending(raw);
        first.preview(stable);
        clock.advance(6000);
        must(a.phase()==Finalization.Phase.RECORDING&&clock.pending==null&&ui.stops==0&&
                first.commits==0&&first.text(stable)&&a.startBinding(bind(first))==0,
                "time without Stop neither completes this session nor opens another");
        String preview=stable+DictatedTail.addition(true,pending,"Дует ветер","");
        String result=stable+DictatedTail.addition(true,pending,"Идёт мелкий дождь","");
        first.preview(preview);
        must(a.stop(id,1000)&&a.stage(id,Finalization.Stage.DECODE_FINAL),"one explicit Stop");
        must(a.complete(id,result,preview,stable)==Finalization.Outcome.DELIVERED&&
                first.text("Сегодня тихо. Идёт мелкий дождь")&&first.commits==1&&
                first.writeStart==first.anchor+stable.length()&&first.writeEnd==first.anchor+preview.length()&&
                ". Идёт мелкий дождь".equals(first.payload),"pending separator and draft only, settled text excluded");
        must(!a.canStart()&&a.backendReleased(id),"first session released before resume");

        Object field=new Object(),connection=new Object();
        Doc next=new Doc(first.left+result,"");
        boolean join=DictatedTail.continues(field,connection,first.cursor,1,7,field,connection,next.cursor,1,7);
        String resumed=DictatedTail.resumed(join,true,"Продолжаем");
        long second=a.startBinding(bind(next));
        must(second>id&&a.recording(second)&&a.stop(second,1000),"independent next generation");
        must(!a.cancel(id)&&!a.backendReleased(id)&&
                a.complete(id,"поздно",preview,stable)==Finalization.Outcome.NONE&&next.commits==0,
                "late events never reach the resumed editor");
        must(a.complete(second,resumed,"","")==Finalization.Outcome.DELIVERED&&next.text(" Продолжаем")&&
                next.writeStart==first.cursor&&next.writeEnd==first.cursor&&next.commits==1&&a.backendReleased(second),
                "one fresh insertion at the verified session boundary");
        System.out.println("PAUSE_AND_RESUME_BOUNDARY_CHECKS_PASS");
    }

    public static void main(String[] args) {
        pauseAndResume();
        Doc append=new Doc("утро");
        OwnedFinalEditor e=append.editor("утро","утро");
        must(e.insertVerified("утро сегодня")&&e.current()&&append.text("утро сегодня"),"append only unseen tail");
        must(append.commits==1&&append.batches==1&&append.ends==1&&!e.insertVerified("утро завтра"),"one batch/commit, no replay");
        Doc rewrite=new Doc("фраза черновик");
        must(rewrite.editor("фраза черновик","фраза ").insertVerified("фраза итог")&&rewrite.text("фраза итог"),"rewrite only owned preview");
        must(rewrite.commits==1&&rewrite.writeStart==rewrite.anchor+"фраза ".length()&&
                rewrite.writeEnd==rewrite.anchor+"фраза черновик".length()&&"итог".equals(rewrite.payload),
                "single shorter replacement never resubmits the settled prefix");
        Doc discard=new Doc("готово лишнее");
        must(discard.editor("готово лишнее","готово").insertVerified("готово")&&discard.text("готово")&&
                discard.writeStart==discard.anchor+"готово".length()&&"".equals(discard.payload),
                "silence after a preview discards only the tentative range");
        Doc all=new Doc("черновик");
        must(all.editor("черновик","").insertVerified("готово")&&all.text("готово")&&
                all.writeStart==all.anchor&&"готово".equals(all.payload),"fully provisional replacement");
        String symbol=new String(Character.toChars(0x1f332));
        Doc partial=new Doc(symbol+" лес");
        must(!partial.editor(symbol+" лес",symbol.substring(0,1)).insertVerified(symbol+" роща")&&
                partial.batches==0&&partial.commits==0,"broken UTF-16 boundary declined before any edit");
        Doc unclear=new Doc("утро ветер");unclear.failAfterWrite=true;
        OwnedFinalEditor uncertainTail=unclear.editor("утро ветер","утро");
        must(!uncertainTail.insertVerified("утро дождь")&&unclear.text("утро дождь")&&
                !uncertainTail.insertVerified("утро снег")&&unclear.commits==1&&" дождь".equals(unclear.payload),
                "unconfirmed tail write stays single even after a later final");
        Doc shorter=new Doc("уже готово черновик");
        must(shorter.editor("уже готово черновик","уже готово").insertVerified("уже готово")&&
                shorter.text("уже готово")&&shorter.commits==1&&shorter.payload.isEmpty(),
                "discard only the unconfirmed preview");
        Doc split=new Doc("😃 тест");
        must(!split.editor("😃 тест","😃".substring(0,1)).insertVerified("😄 итог")&&split.commits==0,
                "invalid UTF-16 boundary cannot split a character");
        Doc settled=new Doc("готово");
        must(settled.editor("готово","готово").insertVerified("готово")&&settled.commits==0,"identical visible final needs no commit");
        Doc mismatch=new Doc("имеется");
        must(!mismatch.editor("имеется","име").insertVerified("замена")&&mismatch.commits==0,"settled prefix never revised");
        mismatch.route=false;
        must(!mismatch.editor("имеется","").insertVerified("имеется ещё")&&mismatch.commits==0,"changed editor rejected");
        Doc moved=new Doc("начало");moved.cursor--;
        must(!moved.editor("начало","").insertVerified("начало конец")&&moved.commits==0,"moved cursor rejected");
        Doc unsupported=new Doc("");unsupported.batch=false;
        must(!unsupported.editor("","").insertVerified("новый текст")&&unsupported.commits==0&&unsupported.ends==0,"unsupported batch fails closed");
        Doc lost=new Doc("");lost.flipOnBegin=true;
        must(!lost.editor("","").insertVerified("новый текст")&&lost.commits==0&&lost.ends==1,"editor change inside batch");
        Doc noFinish=new Doc("");noFinish.finish=false;
        must(!noFinish.editor("","").insertVerified("новый текст")&&noFinish.commits==0,"unconfirmed composing finish");
        Doc uncertain=new Doc("");uncertain.failAfterWrite=true;
        e=uncertain.editor("","");
        must(!e.insertVerified("один")&&uncertain.text("один")&&uncertain.commits==1,"applied but unconfirmed write");
        must(!e.insertVerified("два")&&uncertain.commits==1,"never retry unknown write");

        Clock clock=new Clock();Events ui=new Events();FinalDeliveryAdapter a=new FinalDeliveryAdapter(clock,ui);
        Doc target=new Doc("");
        long first=a.startBinding(bind(target));
        must(first>0&&a.recording(first)&&a.stop(first,50)&&ui.stops==1&&clock.due==50,"normal stop schedules deadline once");
        must(!a.stop(first,60)&&ui.stops==1,"repeat stop ignored");
        int rendered=ui.renders;
        must(a.stage(first,Finalization.Stage.DECODE_FINAL)&&a.stage(first,Finalization.Stage.DECODE_FINAL)&&ui.renders==rendered,"progress does not redraw controls");
        must(a.complete(first,"нормальная речь","","")==Finalization.Outcome.DELIVERED&&target.text("нормальная речь")&&target.commits==1,"actual final write through adapter");
        must(clock.pending==null&&!a.canStart()&&ui.phase==Finalization.Phase.DRAINING,"finished timer removed; exclusive owner held");
        must(a.complete(first,"повтор","","")==Finalization.Outcome.NONE&&target.commits==1,"duplicate callback rejected");
        must(a.backendReleased(first)&&a.canStart()&&ui.phase==Finalization.Phase.IDLE,"idle after actual release");

        Doc delayed=new Doc("");long slow=a.startBinding(bind(delayed));
        must(a.recording(slow)&&a.stop(slow,100)&&ui.stops==2,"slow final starts");
        clock.advance(10);clock.fire();must(clock.due==100,"early timer does not extend deadline");
        clock.advance(99);must(ui.phase==Finalization.Phase.FINALIZING,"no premature timeout");
        clock.advance(100);must(a.outcome()==Finalization.Outcome.TIMED_OUT&&ui.cancels==1&&!a.canStart(),"deadline cancels once, no parallel owner");
        must(a.complete(slow,"поздно","","")==Finalization.Outcome.NONE&&delayed.commits==0,"late text not inserted");
        must(ui.interruptions==0,"timeout cannot retire a live worker");
        must(a.backendReleased(slow)&&a.canStart()&&ui.interruptions==1&&ui.lastInterrupted==slow,
                "timeout release restores idle and retires panel once");

        long cancelled=a.startBinding(bind(delayed));
        must(a.stop(cancelled,20)&&a.outcome()==Finalization.Outcome.PREPARATION_CANCELLED&&ui.cancels==2&&clock.pending==null,"Stop preparing cancels");
        must(!a.recording(cancelled)&&a.backendReleased(cancelled),"late recorder denied");
        long next=a.startBinding(bind(delayed));
        must(next!=cancelled&&!a.backendReleased(cancelled)&&a.recording(next),"stale release safe");
        must(a.stop(next,20)&&a.backendReleased(next),"worker released before UI result");
        clock.advance(120);
        must(a.canStart()&&a.outcome()==Finalization.Outcome.TIMED_OUT&&ui.cancels==2&&
                ui.interruptions==2&&ui.lastInterrupted==next,"lost UI callback retires panel; no spurious cancel");
        must(!a.backendReleased(next)&&!a.checkDeadline(next)&&ui.interruptions==2,
                "late events cannot retire the same panel twice");

        long rejected=a.startBinding(bind(delayed));must(a.recording(rejected),"prepare valid next owner");
        clock.reject=true;
        must(a.stop(rejected,20)&&a.outcome()==Finalization.Outcome.BACKEND_FAILED&&ui.cancels==3&&!a.canStart(),"scheduler rejection does not hang finalizing");
        must(a.backendReleased(rejected)&&a.canStart(),"rejected timer drains safely");
        clock.reject=false;
        long empty=a.startBinding(bind(delayed));must(a.recording(empty)&&a.stop(empty,30),"empty path");
        must(a.complete(empty,"","","")==Finalization.Outcome.EMPTY&&delayed.commits==0&&a.backendReleased(empty),"empty result truthful, no fake text");
        long stale=a.startBinding(bind(delayed));must(a.recording(stale)&&a.stop(stale,30),"route valid initially");
        delayed.route=false;
        must(a.complete(stale,"чужое поле","","")==Finalization.Outcome.STALE_EDITOR&&delayed.commits==0,"route invalidated before commit");
        must(a.backendReleased(stale)&&a.canStart(),"stale editor cleanup idempotent");
        Clock edge=new Clock();
        Events edgeEvents=new Events();
        FinalDeliveryAdapter finalizer=new FinalDeliveryAdapter(edge,edgeEvents);
        Doc last=new Doc("");
        long near=finalizer.startBinding(bind(last));
        must(finalizer.recording(near)&&finalizer.stop(near,30000)&&
                finalizer.hasTimeFor(near,ContextualCorrections.PROFILE_BUDGET_MS),"optional profile fits early");
        edge.advance(29990);
        must(!finalizer.hasTimeFor(near,ContextualCorrections.PROFILE_BUDGET_MS)&&
                finalizer.complete(near,"вовремя","","")==Finalization.Outcome.DELIVERED&&
                last.text("вовремя")&&last.commits==1,"use raw result before deadline without waiting");
        must(finalizer.backendReleased(near)&&finalizer.complete(near,"дубликат","","")==Finalization.Outcome.NONE&&
                last.commits==1,"no replay at deadline");
        Doc expired=new Doc("");
        long over=finalizer.startBinding(bind(expired));
        must(finalizer.recording(over)&&finalizer.stop(over,30000)&&finalizer.backendReleased(over),
                "expiration after worker release");
        edge.now=59990; // result reached the owner before the delayed watchdog callback
        must(!finalizer.hasTimeFor(over,ContextualCorrections.PROFILE_BUDGET_MS)&&
                finalizer.complete(over,"опоздал","","")==Finalization.Outcome.TIMED_OUT&&
                expired.commits==0&&edgeEvents.interruptions==1&&edgeEvents.lastInterrupted==over&&
                finalizer.canStart(),"expiry inside result retires released session once without writing");
        System.out.println("FINAL_DELIVERY_ADAPTER_CHECKS_PASS "+checks);
    }
}
