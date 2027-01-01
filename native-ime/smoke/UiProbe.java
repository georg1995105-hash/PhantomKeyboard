// SPDX-License-Identifier: GPL-3.0-only
package publicvoice.observer;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Separate synthetic test observer. No application/editor modifications. */
public final class UiProbe extends Instrumentation {
    private String clickLabel;
    private static String text(CharSequence x){return x==null?"":x.toString();}
    private static String bounds(Rect r){return "["+r.left+","+r.top+"]["+r.right+","+r.bottom+"]";}
    private static void collect(AccessibilityNodeInfo n,JSONArray out,int depth)throws Exception{
        if(n==null||depth>32||out.length()>1600)return;
        try{
            Rect r=new Rect();n.getBoundsInScreen(r);
            if(n.isVisibleToUser()&&!r.isEmpty()){
                JSONObject j=new JSONObject();
                j.put("text",text(n.getText()));j.put("content-desc",text(n.getContentDescription()));
                j.put("resource-id",text(n.getViewIdResourceName()));j.put("class",text(n.getClassName()));
                j.put("clickable",Boolean.toString(n.isClickable()));j.put("bounds",bounds(r));out.put(j);
            }
            for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null)collect(c,out,depth+1);}
        }finally{n.recycle();}
    }
    private static boolean click(AccessibilityNodeInfo n,String label,int depth){
        if(n==null||depth>32)return false;
        try{
            if(n.isVisibleToUser()&&(label.equalsIgnoreCase(text(n.getText()))||label.equalsIgnoreCase(text(n.getContentDescription())))&&
                n.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
            for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo c=n.getChild(i);if(c!=null&&click(c,label,depth+1))return true;}
            return false;
        }finally{n.recycle();}
    }
    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        String encoded=args==null?null:args.getString("click64");
        if(encoded!=null)clickLabel=new String(Base64.decode(encoded,Base64.DEFAULT),StandardCharsets.UTF_8);
        start();
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            UiAutomation a=getUiAutomation();
            AccessibilityServiceInfo info=a.getServiceInfo();
            info.flags|=AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS|AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS|AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            a.setServiceInfo(info);
            JSONArray out=new JSONArray();
            java.util.List<AccessibilityWindowInfo> windows=a.getWindows();
            for(int i=0;i<5&&windows.isEmpty();i++){Thread.sleep(150);windows=a.getWindows();}
            if(clickLabel!=null){
                boolean done=false;
                for(AccessibilityWindowInfo w:windows)if(w.getType()==AccessibilityWindowInfo.TYPE_INPUT_METHOD&&click(w.getRoot(),clickLabel,0)){done=true;break;}
                result.putString("clicked",Boolean.toString(done));finish(android.app.Activity.RESULT_OK,result);return;
            }
            for(AccessibilityWindowInfo w:windows){
                if(w.getType()==AccessibilityWindowInfo.TYPE_INPUT_METHOD){
                    Rect r=new Rect();w.getBoundsInScreen(r);
                    JSONObject j=new JSONObject();j.put("class","IME_WINDOW");j.put("bounds",bounds(r));j.put("text","");j.put("content-desc","");out.put(j);
                }
                collect(w.getRoot(),out,0);
            }
            if(out.length()==0)collect(a.getRootInActiveWindow(),out,0);
            result.putString("nodes64",Base64.encodeToString(out.toString().getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP));
            finish(android.app.Activity.RESULT_OK,result);
        }catch(Exception e){result.putString("error",e.getClass().getName()+":"+e.getMessage());finish(android.app.Activity.RESULT_CANCELED,result);}
    }
}
