package pro.veor.phantom.keyboard;

import android.os.Build;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.SurroundingText;

/**
 * Bound to the exact editor token and connection captured at Start. The owner
 * supplies a fresh token on every input binding, even if an EditorInfo is reused.
 * Never retains surrounding text, sends editor actions or requests permissions.
 */
final class AndroidEditorBinding implements FinalDeliveryAdapter.Binding {
    private final FinalDeliveryAdapter.Route route;
    private final Object token;
    private final InputConnection connection;
    private final int anchor;

    AndroidEditorBinding(FinalDeliveryAdapter.Route route,int anchor) {
        this.route=route;this.anchor=anchor;
        token=route.currentToken();connection=route.currentConnection();
    }

    private boolean same() {
        return token!=null&&connection!=null&&route.allowed()&&
                route.currentToken()==token&&route.currentConnection()==connection;
    }

    @Override public boolean valid() {
        return anchor>=0&&same()&&cursorWithOwn(connection,"")==anchor&&same();
    }

    @Override public Finalization.Editor forResult(String own,String stable) {
        return new OwnedFinalEditor(new OwnedFinalEditor.Operations() {
            @Override public boolean sameRoute(){return same();}
            @Override public int cursorWithOwn(String text){
                return AndroidEditorBinding.cursorWithOwn(connection,text);
            }
            @Override public boolean beginBatch(){return connection.beginBatchEdit();}
            @Override public boolean finishComposition(){return connection.finishComposingText();}
            @Override public boolean composingRegion(int first,int last){return connection.setComposingRegion(first,last);}
            @Override public boolean commit(String text){return connection.commitText(text,1);}
            @Override public void endBatch(){connection.endBatchEdit();}
        },anchor,own,stable);
    }

    // Same exact, bounded cursor/suffix inspection used by the original owner.
    // Avoid even asking for more surrounding text than the verified owned suffix.
    private static int cursorWithOwn(InputConnection ic,String own) {
        int n=own.length();
        try {
            SurroundingText near=null;
            if(Build.VERSION.SDK_INT>=31)near=ic.getSurroundingText(n,0,0);
            if(near!=null){
                int a=near.getSelectionStart(),b=near.getSelectionEnd();
                if(a<0||a!=b||near.getText()==null||a>near.getText().length())return -1;
                if(!matchesOwn(near.getText(),a,own.substring(Math.max(0,n-a))))return -1;
                if(a>=n&&near.getOffset()>=0&&near.getOffset()<=Integer.MAX_VALUE-a)
                    return near.getOffset()+a;
            }
            // Some editors omit the absolute surrounding-text offset. Use the
            // smallest extracted snapshot hint, inspecting only the selection
            // and existing owned suffix. The editor may return a larger snapshot.
            ExtractedTextRequest request=new ExtractedTextRequest();
            request.hintMaxChars=Math.max(1,n);request.hintMaxLines=1;
            ExtractedText state=ic.getExtractedText(request,0);
            if(state==null||state.partialStartOffset>=0||state.startOffset<0||
                    state.selectionStart<0||state.selectionStart!=state.selectionEnd||
                    state.startOffset>Integer.MAX_VALUE-state.selectionStart||
                    (n>0&&!matchesOwn(state.text,state.selectionStart,own)))return -1;
            int cursor=state.startOffset+state.selectionStart;
            if(near!=null&&near.getOffset()>=0&&
                    (long)near.getOffset()+near.getSelectionStart()!=cursor)return -1;
            return cursor;
        }catch(RuntimeException|LinkageError ex){return -1;}
    }
    private static boolean matchesOwn(CharSequence text,int cursor,String own) {
        if(cursor<own.length())return false;
        if(own.isEmpty())return true;
        if(text==null||cursor>text.length())return false;
        int start=cursor-own.length();
        for(int i=0;i<own.length();i++)if(text.charAt(start+i)!=own.charAt(i))return false;
        return true;
    }
}
