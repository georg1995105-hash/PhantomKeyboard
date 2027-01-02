package pro.veor.phantom.keyboard;

/** The original owned-suffix final write, separated from the screen and decoder. */
final class OwnedFinalEditor implements Finalization.Editor {
    interface Operations {
        boolean sameRoute();
        int cursorWithOwn(String text);
        boolean beginBatch();
        boolean finishComposition();
        boolean composingRegion(int start,int end);
        boolean commit(String text);
        void endBatch();
    }

    private final Operations editor;
    private final int anchor;
    private final String stable;
    private String own;
    private boolean attempted;

    OwnedFinalEditor(Operations editor,int anchor,String own,String stable) {
        this.editor=editor;this.anchor=anchor;
        this.own=own==null?"":own;
        this.stable=stable==null?"":stable;
    }

    private boolean exact(String text) {
        return anchor>=0 && anchor<=Integer.MAX_VALUE-text.length() &&
                editor.sameRoute() && editor.cursorWithOwn(text)==anchor+text.length() &&
                editor.sameRoute();
    }

    @Override public boolean current() {
        return own.startsWith(stable) && exact(own);
    }

    private static boolean splitsPair(String text,int at) {
        return at>0&&at<text.length()&&Character.isSurrogatePair(text.charAt(at-1),text.charAt(at));
    }

    @Override public boolean insertVerified(String raw) {
        if(attempted)return false;
        attempted=true;
        if(raw==null)return false;
        String text=DictatedTail.noQuestions(raw);
        if(!current() || text.isEmpty() || !text.startsWith(stable) ||
                anchor>Integer.MAX_VALUE-text.length())return false;
        boolean rewrite=!text.startsWith(own);
        // A pause may leave settled words followed by a tentative phrase. Do
        // not include settled words in a composing range or send them again.
        int keep=rewrite?stable.length():own.length();
        if(splitsPair(own,keep)||splitsPair(text,keep)||keep>0&&Character.isHighSurrogate(text.charAt(keep-1)))return false;
        String tail=text.substring(keep);
        boolean began=false,written=false;
        try {
            began=editor.beginBatch();
            if(!began||!current())return false;
            if(rewrite) {
                if(keep>=own.length()||!editor.composingRegion(anchor+keep,anchor+own.length())||!current())return false;
                // Empty tail explicitly removes only a discarded tentative phrase.
                written=editor.commit(tail);
            } else {
                if(!editor.finishComposition()||!current())return false;
                written=tail.isEmpty()||editor.commit(tail);
            }
        } catch(RuntimeException|LinkageError ex) {
            return false; // May already be applied; never replay.
        } finally {
            if(began)try{editor.endBatch();}catch(RuntimeException ignored){}
        }
        if(!written||!exact(text))return false;
        own=text;
        return true;
    }
}
