package pro.veor.phantom.keyboard;
public final class NativeRouteChecks {
    private static int checks;
    private static void must(boolean x,String s){checks++;if(!x)throw new AssertionError(s);}
    public static void main(String[] args) {
        VoiceGeometry.IdlePlacement p=new VoiceGeometry.IdlePlacement();
        must(!p.showFallback(false,0),"first missing marker waits, not sticky fallback");
        must(p.waiting&&!p.fallback,"bounded settling state");
        must(!p.showFallback(false,749),"no fallback before real timeout");
        must(!p.showFallback(true,749)&&!p.fallback,"late verified toolbar stays the only mic");
        p.reset();
        must(!p.showFallback(false,100),"new opening waits");
        must(!p.showFallback(false,849),"still settling");
        must(p.showFallback(false,850),"fallback only after full 750ms");
        must(p.showFallback(true,900),"proved fallback stays stable without height jump");
        p.reset(); must(!p.showFallback(true,1000)&&!p.fallback,"new opening recovers toolbar");
        for (int mask=0;mask<32;mask++) {
            boolean f=(mask&1)!=0,m=(mask&2)!=0,r=(mask&4)!=0,u=(mask&8)!=0,t=(mask&16)!=0;
            must(VoiceGeometry.NativeMarkerStyle.canHide(f,m,r,u,t)==(mask==31),"only actual verified fallback hides marker "+mask);
        }
        VoiceGeometry.NativeMarkerStyle g=new VoiceGeometry.NativeMarkerStyle(.83f,1);
        must(g.targetAlpha(false)==.45f,"settling dims guard-owned original");
        must(g.targetAlpha(true)==0f,"measured reachable fallback hides original, not slot");
        must(!g.ownsAlpha(.45f),"do not restore an unowned property");
        g.assignedAlpha(.45f);must(g.ownsAlpha(.45f)&&!g.ownsAlpha(.71f),"restore only assigned dim alpha");
        // The native owner independently changed to the exact next hidden alpha.
        // Since apply performs no setter for that matching value, ownership must
        // stay on our previous dim assignment, not the native zero.
        VoiceGeometry.NativeMarkerStyle external=new VoiceGeometry.NativeMarkerStyle(.83f,1);
        external.assignedAlpha(external.targetAlpha(false));
        must(!external.ownsAlpha(external.targetAlpha(true)),"coincident external zero is not guard-owned");
        g.assignedAlpha(0f);g.assignedImportance();
        must(g.ownsAlpha(0f)&&g.ownsImportance(4,4),"verified fallback owns alpha and accessibility");
        must(!g.ownsAlpha(.11f)&&!g.ownsImportance(2,4),"respect native changes");
        must(g.originalAlpha==.83f&&g.originalImportance==1,"restore exact previous values");
        must(g.targetAlpha(false)==.45f,"stale/rejected geometry returns to dim");
        g.assignedAlpha(.45f);g.releaseImportance();
        must(g.ownsAlpha(.45f)&&!g.ownsImportance(4,4),"downgrade releases accessibility ownership");
        VoiceGeometry.NativeMarkerStyle dim=new VoiceGeometry.NativeMarkerStyle(.2f,2);
        must(dim.targetAlpha(false)==.2f,"never brighten native marker");
        // Pure geometry policy, not a substitute for the real Android bounds check.
        must(VoiceGeometry.HeaderRowGeometry.fits(1080,780,0,0,1080,120,528,96,216),"real header fully inside existing frame");
        must(VoiceGeometry.HeaderRowGeometry.fits(1080,780,4,0,1072,108,528,96,216),"smaller valid toolbar remains within measured frame");
        must(!VoiceGeometry.HeaderRowGeometry.fits(1080,780,0,0,1080,780,528,96,216),"never overlay entire keyboard holder");
        must(!VoiceGeometry.HeaderRowGeometry.fits(1080,780,-1,0,1080,120,528,96,216),"negative horizontal bound fails");
        must(!VoiceGeometry.HeaderRowGeometry.fits(1080,780,0,700,1080,120,528,96,216),"outside frame fails");
        must(!VoiceGeometry.HeaderRowGeometry.fits(Integer.MAX_VALUE,780,Integer.MAX_VALUE-2,0,1080,120,528,96,216),"no overflow wrap");
        must(!VoiceGeometry.HeaderRowGeometry.fits(1080,780,0,0,400,120,528,96,216),"too narrow for all live controls");
        must(!VoiceGeometry.HeaderRowGeometry.fits(1080,780,0,0,1080,95,528,96,216),"too short for minimum controls, idle fallback instead");
        must(VoiceGeometry.HeaderRowGeometry.controls(108,0,120,96)==108,"adapt controls within native header only");
        must(VoiceGeometry.HeaderRowGeometry.controls(160,0,120,96)==120,"normal controls never enlarge");
        must(VoiceGeometry.HeaderRowGeometry.controls(96,1,120,96)==0,"padding cannot clip a touch target");
        must(VoiceGeometry.HeaderRowGeometry.maySettle(100,300)&&!VoiceGeometry.HeaderRowGeometry.maySettle(100,301),"short same-editor geometry settle bounded");
        must(!VoiceGeometry.HeaderRowGeometry.maySettle(-1,100)&&!VoiceGeometry.HeaderRowGeometry.maySettle(100,99),"missing or reversed clock not allowed");
        for(int mask=0;mask<8;mask++){
            boolean shown=(mask&1)!=0,ordinary=(mask&2)!=0,connection=(mask&4)!=0;
            must(VoiceGeometry.HeaderRowGeometry.unavailableNativeSlot(shown,ordinary,connection)==(mask==7),
                    "lost unwind guards native slot only for actual visible ordinary editor "+mask);
        }
        System.out.println("Single local mic bounded placement and exact guard ownership: "+checks+" checks; source policy only, not Android event proof.");
    }
}
