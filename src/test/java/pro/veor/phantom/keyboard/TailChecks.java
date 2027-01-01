package pro.veor.phantom.keyboard;
public final class TailChecks {
  static int n;
  static void eq(String want,String got){n++;if(!want.equals(got))throw new AssertionError(want+" != "+got);}
  static String[] put(String stable,String pending,String raw){
    String text=DictatedTail.words(raw),cmd=DictatedTail.command(text);
    if(text.isEmpty())return new String[]{stable,pending};
    return new String[]{stable+DictatedTail.addition(!stable.isEmpty(),pending,text,cmd),cmd.isEmpty()?DictatedTail.pending(raw):""};
  }
  static String preview(String stable,String pending,String raw){
    String text=DictatedTail.words(raw);
    return DictatedTail.noQuestions(stable+DictatedTail.addition(!stable.isEmpty(),pending,text,""));
  }
  public static void main(String[] args){
    eq("Сброс лимита",put("","","  Сброс лимита?!  ")[0]);eq("Заброс",put("","","Заброс.")[0]);
    eq("Вот ссылка",put("","","Вот ссылка…")[0]);eq("На сайте veor.pro",put("","","На сайте veor.pro.")[0]);
    eq("Раз, два. Три",put("","","Раз, два. Три?")[0]);eq("Если да, тогда 3,14",put("","","Если да, тогда 3,14!")[0]);
    eq("Он спросил «Как»",put("","","Он спросил «Как?».")[0]);
    eq("",put("","","?...")[0]);eq("",put("",""," ")[0]);
    String[] s=put("","","Понял?");eq("Понял",s[0]);eq("",s[1]);
    String[] empty=put(s[0],s[1],"");eq(s[0],empty[0]);eq(s[1],empty[1]);
    eq("Понял Хорошо",put(s[0],s[1],"Хорошо.")[0]);
    eq("Понял Хорошо",preview(s[0],s[1],"Хорошо?"));
    String[] cmd=put(s[0],s[1],"Поставь знак вопроса.");eq("Понял Поставь знак вопроса",cmd[0]);
    eq("Понял Поставь знак вопроса. Ещё",put(cmd[0],cmd[1],"Ещё!")[0]);
    eq("Это вопросительный знак",put("","","Это вопросительный знак.")[0]);
    eq("Запрос, заброс и сброс",put("","","Запрос, заброс и сброс.")[0]);
    eq("3.14",put("","","3.14")[0]);eq("Знак вопроса",put("","","Знак вопроса.")[0]);eq("Я я не знаю",put("","","Я я не знаю?")[0]);
    eq("Как Нет",put("","","Как?Нет?")[0]);eq("Как Нет",preview("","","Как?Нет?"));
    eq("Как Нет",put("","","Как？？Нет❓")[0]);
    String variants="?\u00bf\u037e\u055e\u061f\u1367\u1945\u203d\u2047\u2048\u2049\u2753\ufe0f\u2754\u2e18\u2e2e\u2e54\ua60f\ua6f7\ufe16\ufe56\uff1f"+new String(Character.toChars(0x1e95f));
    eq("Как Нет",DictatedTail.noQuestions("Как"+variants+"Нет"+variants));
    eq("",DictatedTail.noQuestions(variants));
    eq("Да!",DictatedTail.noQuestions("Да?!"));
    eq("Понял Хорошо",DictatedTail.addition(true,"?","Хорошо","").equals(" Хорошо")?"Понял Хорошо":"wrong");
    eq("Понял Точно",preview("Понял","❓","Точно?"));
    eq("Предыдущее. следующее",put("Предыдущее",".","следующее?")[0]);
    eq("Предыдущее!",put("Предыдущее","","поставь восклицательный знак")[0]);
    eq("❗Команда! Ага, 3.14.",DictatedTail.noQuestions("❗Команда! Ага, 3.14."));
    eq("русский, English, 3.14",DictatedTail.noQuestions("русский, English, 3.14"));
    eq("Понятно, продолжаем",DictatedTail.noQuestions("Понятно, продолжаем"));
    Object field=new Object(),conn=new Object();int nPositive=0;
    for(int mask=0;mask<32;mask++){
      boolean join=DictatedTail.continues(field,conn,6,1,7,
          (mask&1)==0?field:new Object(),(mask&2)==0?conn:new Object(),
          (mask&4)==0?6:7,(mask&8)==0?1:2,(mask&16)==0?7:9);
      if(join!=( (mask&31)==0)) throw new AssertionError("connection/position scope "+mask);
      if(join) ++nPositive;
    }
    if(nPositive!=1 || DictatedTail.continues(field,conn,6,1,7,field,conn,5,1,7)
        || DictatedTail.continues(field,conn,6,1,7,field,conn,-1,1,7)
        || DictatedTail.continues(field,conn,0,1,7,field,conn,0,1,7))
      throw new AssertionError("delete/selection/empty must not join");
    eq(" мир",DictatedTail.resumed(true,true,"мир"));
    eq(" мир ещё",DictatedTail.resumed(true,true,"мир ещё"));
    eq(" GitHub",DictatedTail.resumed(true,true,"GitHub"));
    eq("",DictatedTail.resumed(true,true,""));
    eq(".",DictatedTail.resumed(true,true,"."));
    eq("текст",DictatedTail.resumed(false,true,"текст"));
    eq(" текст",DictatedTail.resumed(true,false," текст"));
    eq(" «Слово»",DictatedTail.resumed(true,true,"«Слово»"));
    String stable="";String pending="";
    for(String raw:new String[]{"Ну?", "да？", "видишь؟", "я?не знаю.", "хорошо？!"}){
      String p=preview(stable,pending,raw);eq(p,DictatedTail.noQuestions(p));
      String[] x=put(stable,pending,raw);stable=x[0];pending=x[1];eq(stable,DictatedTail.noQuestions(stable));eq(pending,DictatedTail.noQuestions(pending));
    }
    eq("Привет мир",put("Привет",DictatedTail.pending("Привет!.."),"мир")[0]);
    eq("Поставь точку",preview("","","Поставь точку"));
    eq("Поставь точку на карте",put("","","Поставь точку на карте.")[0]);
    eq("Проверь API GitHub и Wi-Fi",put("","","Проверь API GitHub и Wi-Fi?")[0]);
    System.out.println("QA24 live/final/multi-fragment question exclusion; non-question punctuation retained: "+n+" checks");
  }
}
