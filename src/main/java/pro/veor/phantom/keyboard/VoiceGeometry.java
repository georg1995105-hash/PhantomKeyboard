package pro.veor.phantom.keyboard;

final class VoiceGeometry {
    static final class IdlePlacement {
        static final long SETTLE_MS = 750L;
        boolean fallback, waiting;
        long since = -1L;
        boolean showFallback(boolean substituted, long now) {
            if (fallback) { waiting = false; return true; }
            if (substituted) { since = -1L; waiting = false; return false; }
            if (since < 0L) since = now;
            waiting = now - since < SETTLE_MS;
            if (waiting) return false;
            fallback = true;
            return true;
        }
        void active() { waiting = false; since = -1L; }
        void reset() { fallback = waiting = false; since = -1L; }
    }
    static final class NativeMarkerStyle {
        final float originalAlpha, dimmedAlpha;
        final int originalImportance;
        private float assignedAlpha;
        private boolean alphaOwned, importanceOwned;
        NativeMarkerStyle(float alpha, int importance) {
            originalAlpha=alpha; dimmedAlpha=Math.min(alpha,.45f);
            originalImportance=importance;
        }
        static boolean canHide(boolean fallback, boolean measured, boolean sameRects,
                               boolean usable, boolean touchable) {
            return fallback && measured && sameRects && usable && touchable;
        }
        float targetAlpha(boolean hide) { return hide ? 0f : dimmedAlpha; }
        void assignedAlpha(float value) { assignedAlpha=value; alphaOwned=true; }
        boolean ownsAlpha(float current) { return alphaOwned && current==assignedAlpha; }
        void assignedImportance() { importanceOwned=true; }
        boolean ownsImportance(int current,int hidden) { return importanceOwned && current==hidden; }
        void releaseImportance() { importanceOwned=false; }
    }
    static final class HeaderRowGeometry {
        static boolean fits(int fw,int fh,int left,int top,int width,int height,int minWidth,int minHeight,int maxHeight) {
            return fw>0&&fh>0&&left>=0&&top>=0&&width>=minWidth&&height>=minHeight&&height<=maxHeight&&
                    minWidth>0&&minHeight>0&&(long)left+width<=fw&&(long)top+height<=fh;
        }
        static int controls(int height,int padding,int normal,int minimum) {
            long room=(long)height-padding;
            return height>0&&padding>=0&&room>=minimum&&minimum>0&&normal>=minimum?(int)Math.min(normal,room):0;
        }
        static boolean maySettle(long since,long now) {
            return since>=0&&now>=since&&now-since<=200L;
        }
        static boolean unavailableNativeSlot(boolean shown,boolean ordinary,boolean connection) {
            return shown&&ordinary&&connection;
        }
    }
    static final class StartupUi {
        static boolean finishVisible(boolean live,boolean recordingReady){return live&&recordingReady;}
        static String stopDescription(boolean active,boolean recordingReady,boolean toolbar){
            if(!active)return "Локальный голосовой ввод GigaAM; удержите для локального теста";
            if(!recordingReady)return "Отменить подготовку";
            return toolbar?"Остановить локальную диктовку":"Остановить и вставить текст";
        }
    }
}
