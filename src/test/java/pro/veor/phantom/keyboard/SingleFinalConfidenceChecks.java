package pro.veor.phantom.keyboard;
public final class SingleFinalConfidenceChecks {
  static int checks;
  static void must(boolean v,String s){checks++;if(!v)throw new AssertionError(s);}
  static String scores(double...p){StringBuilder b=new StringBuilder("qa25-probs-v1:");for(double q:p){if(b.length()>"qa25-probs-v1:".length())b.append(',');b.append(Math.log(q));}return b.toString();}
  static void test(String text,String[] tok,boolean want,double...p){must(SingleFinalConfidence.uncertain(text,tok,scores(p))==want,text);}
  static void invalid(String w,String[] tok,String v){boolean ok=false;try{SingleFinalConfidence.uncertain(w,tok,v);}catch(IllegalStateException e){ok=true;}must(ok,"invalid transport rejected");}
  public static void main(String[] args) {
    // Syntax-only tests of exact decision/state wiring; separate hosted evidence uses real PCM.
    test("Okay",new String[]{"▁Okay"},true,.213492);
    test("ага",new String[]{"▁а","га"},true,.11,.11);
    test("ettonio",new String[]{"▁ettonio"},true,.195534);
    test("ай",new String[]{"▁ай"},true,.18588);
    test("да",new String[]{"▁да"},false,.45);
    test("нет",new String[]{"▁нет"},false,.83);
    test("Okay",new String[]{"▁Okay"},false,.69);
    test("GPT",new String[]{"▁G","PT"},false,.89,.73);
    test("GitHub",new String[]{"▁Git","Hub"},false,.92,.78);
    test("да?",new String[]{"▁да","?"},false,.8,.02);
    test("да",new String[]{"▁да"},true,.449);
    must(!SingleFinalConfidence.uncertain("Проверь Wi-Fi",null,null),"multiword unchanged");
    must(!SingleFinalConfidence.uncertain("Wi-Fi",null,null),"hyphenated two lexical words unchanged");
    must(!SingleFinalConfidence.uncertain("veor.pro",null,null),"qualified domains unchanged");
    must(!SingleFinalConfidence.uncertain("покажи GPT",null,null),"English in Russian unchanged");
    must(!SingleFinalConfidence.uncertain("",null,null),"empty is no score decision");
    must(!SingleFinalConfidence.uncertain("?",null,null),"punctuation is not a word");
    invalid("да",new String[]{"▁да"},null);
    invalid("да",new String[]{"▁да","?"},"qa25-probs-v1:-0.2");
    invalid("да",new String[]{"▁да"},"qa25-probs-v1:NaN");
    invalid("да",new String[]{"▁да"},"qa25-probs-v1:Infinity");
    invalid("да",new String[]{"▁да"},"qa25-probs-v1:0.9");
    System.out.println("Fixed single-final confidence/source contracts: "+checks+" checks; no fake ASR evidence.");
  }
}
