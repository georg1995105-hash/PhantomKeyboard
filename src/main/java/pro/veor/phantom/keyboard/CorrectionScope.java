package pro.veor.phantom.keyboard;

import android.os.Build;
import android.text.InputType;
import android.view.inputmethod.*;
import java.util.function.BooleanSupplier;

/** Explicit selection only. No getSurroundingText(n>0,...), passive editor reads,
 * getExtractedText/getSelectedText fallback, or composing-region writes. */
final class CorrectionScope {
    static boolean allowed(EditorInfo e){
        if(e==null||(e.inputType&InputType.TYPE_MASK_CLASS)!=InputType.TYPE_CLASS_TEXT||
                (e.imeOptions&EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0||
                (e.inputType&InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)!=0)return false;
        int v=e.inputType&InputType.TYPE_MASK_VARIATION;
        return v==InputType.TYPE_TEXT_VARIATION_NORMAL||
               v==InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE||
               v==InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE;
    }
    /** Called only after user selects the complete intended phrase and chooses
     * learn/apply. Request zero characters outside selection. If returned
     * metadata is invalid or overbroad, do not inspect the text. */
    static String selected(InputConnection ic,int anchor){
        if(ic==null||anchor<0)return null;
        try{
            SurroundingText s=ic.getSurroundingText(0,0,0);
            if(s==null||s.getOffset()!=anchor||s.getSelectionStart()!=0||s.getText()==null||
                    s.getSelectionEnd()!=s.getText().length()||
                    s.getSelectionEnd()<1||s.getSelectionEnd()>CorrectionMemory.CHARS+2)return null;
            String raw=s.getText().toString();
            return CorrectionMemory.phrase(raw)==null?null:raw;
        }catch(RuntimeException|LinkageError ex){return null;}
    }
    /** Post-write cursor metadata only. Never fetch the text before cursor. */
    static boolean cursorAt(InputConnection ic,int expected){
        try{
            SurroundingText s=ic.getSurroundingText(0,0,0);
            return s!=null&&s.getOffset()==expected&&s.getSelectionStart()==0&&s.getSelectionEnd()==0&&
                    s.getText()!=null&&s.getText().length()==0;
        }catch(RuntimeException|LinkageError ex){return false;}
    }
    static boolean sameNow(BooleanSupplier current){
        try{return current.getAsBoolean();}catch(RuntimeException|LinkageError ex){return false;}
    }
    /** One explicit API34+ range replacement, only for the already-selected
     * exact old content. No composing span, cursor relocation, fallback or
     * automatic Send. Android return true means request delivered, not text
     * proven changed; adjacent IPC changes cannot be an atomic CAS. We do not
     * read back surrounding context or claim proof of actual replacement. */
    static boolean apply(InputConnection ic,int anchor,String exact,String replacement,BooleanSupplier current,boolean confirmed){
        if(!confirmed||Build.VERSION.SDK_INT<34||CorrectionMemory.phrase(exact)==null||
                !exact.equals(CorrectionMemory.phrase(exact))||CorrectionMemory.phrase(replacement)==null||
                anchor<0||anchor>Integer.MAX_VALUE-Math.max(exact.length(),replacement.length())||
                !sameNow(current)||!exact.equals(selected(ic,anchor))||!sameNow(current))return false;
        try{
            boolean sent=ic.replaceText(anchor,anchor+exact.length(),replacement,1,null);
            // Metadata confirmation does not certify the text. Never retry.
            return sent&&sameNow(current)&&cursorAt(ic,anchor+replacement.length())&&sameNow(current);
        }catch(RuntimeException|LinkageError ex){return false;}
    }
}
