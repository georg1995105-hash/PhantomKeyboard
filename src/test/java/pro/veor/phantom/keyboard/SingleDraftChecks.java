package pro.veor.phantom.keyboard;
public final class SingleDraftChecks {
  static int checks;
  static void preview(String s,boolean want){ checks++;if(DictatedTail.hasMultiwordDraft(DictatedTail.words(s))!=want)throw new AssertionError(s); }
  static void finalSame(String s){checks++;String core=DictatedTail.words(s);if(!s.equals(DictatedTail.addition(false,"",core,DictatedTail.command(core))))throw new AssertionError(s);}
  static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);}
  static CaptureLifecycle.DraftBudget slow(){
    CaptureLifecycle.DraftBudget b=new CaptureLifecycle.DraftBudget();
    check(b.begin(3,16000,1),"ordinary first preview");
    b.observed(16000,1601,2000,3,true);
    b.finalAnnounced(3);
    check(!b.allows(16000,10000),"slow preview waits for matching final");
    return b;
  }
  static void rearm(){
    CaptureLifecycle.DraftBudget b=slow();
    b.finalAnnounced(3);
    b.finalObserved(3,48000,400,3000,true);
    check(!b.allows(16000,3799)&&b.allows(16000,3800),"measured warm throttle");
    check(!b.allows(32001,3800),"bounded two-second prefix");
    check(b.begin(4,16000,3800),"one exact next-sequence retry");
    check(!b.begin(4,16000,3800),"no second concurrent retry");
    b.observed(16000,300,4100,4,true);
    check(b.allows(16000,4700),"cheap retry restores ordinary adaptive policy");
    check(b.begin(4,16000,4700),"ordinary policy after retry");
    b.observed(16000,1601,7000,4,true);
    b.finalObserved(4,48000,100,8000,true);
    check(!b.allows(16000,10000),"no second rearm");
    b=slow();b.disable();b.finalObserved(3,48000,100,3000,true);
    check(!b.allows(16000,9999),"native exception hard disabled");
    b=slow();b.finalObserved(3,48000,100,3000,false);
    check(!b.allows(16000,9999),"stop/pressure/uncertain final not eligible");
    b=slow();b.finalObserved(3,48000,501,3000,true);
    check(!b.allows(16000,9999),"slow final not eligible");
    b=slow();b.finalObserved(4,48000,100,3000,true);
    check(!b.allows(16000,9999),"wrong final sequence hard disabled");
    b=slow();b.finalObserved(3,48000,100,3000,true);b.finalAnnounced(4);
    check(!b.begin(4,16000,9999),"next final wins over retry");
    b=slow();b.finalObserved(3,48000,100,3000,true);b.rejected(4);
    check(!b.begin(4,16000,9999),"queued retry rejected under pressure");
    b=slow();b.finalObserved(3,48000,100,3000,true);
    check(!b.begin(5,16000,9999)&&!b.allows(16000,9999),"stale/mismatched sequence never retries");
    b=slow();b.finalObserved(3,48000,100,3000,true);
    check(b.begin(4,16000,9999),"second scenario consumes retry");
    b.observed(16000,751,12000,4,true);
    check(!b.allows(16000,99999),"slow retry hard disables");
    b=slow();b.finalObserved(3,48000,100,3000,true);
    check(b.begin(4,16000,9999),"unpublishable preview scenario");b.observed(16000,100,12000,4,false);
    check(!b.allows(16000,99999),"unpublishable retry hard disables");
    b=slow();b.finalObserved(3,48000,100,3000,true);
    check(b.begin(4,16000,9999),"in-flight retry scenario");b.finalAnnounced(4);
    b.observed(16000,100,12000,4,true);
    check(!b.allows(16000,99999),"final arriving during retry must hard disable");
    System.out.println("WARM_DRAFT_REARM_CHECKS PASS");
  }
  public static void main(String[] args) {
    rearm();
    for(String s:new String[]{"","?","..."," Okay. ","да","окей","нет","Wi-Fi","GitHub","veor.pro"," GPT "," ; ! ", "хм", "3,14"}) preview(s,false);
    for(String s:new String[]{"Да нет","Зайди в GitHub","мой Wi-Fi","это\u00a0работает","Уже дома","Что делать?"}) preview(s,true);
    for(String s:new String[]{"Okay","да","окей","нет","GitHub","Wi-Fi","Factory","мат","Позвони завтра"})finalSame(s);
    System.out.println("Single tentative token never published; no lexical blacklist; genuine one-word finals preserved: "+checks+" checks.");
  }
}