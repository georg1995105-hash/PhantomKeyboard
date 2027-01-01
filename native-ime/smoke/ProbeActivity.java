// SPDX-License-Identifier: GPL-3.0-only
package publicvoice.smoke;
import android.app.Activity;
import android.os.Bundle;
import android.text.TextWatcher;
import android.text.Editable;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.util.Log;
/** Separate synthetic editor. Not included in the keyboard APK. */
public final class ProbeActivity extends Activity {
 public void onCreate(Bundle b){
  super.onCreate(b);
  getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE|WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
  LinearLayout root=new LinearLayout(this);root.setPadding(24,60,24,24);root.setOrientation(1);
  EditText field=new EditText(this);field.setContentDescription("NATIVE_PROBE_EDITOR");field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
  field.setText("LEFT RIGHT");field.setSelection(5);
  field.addTextChangedListener(new TextWatcher(){
   public void beforeTextChanged(CharSequence s,int st,int c,int a){}
   public void onTextChanged(CharSequence s,int st,int before,int count){Log.i("NATIVE_PROBE","TEXT:"+s);}
   public void afterTextChanged(Editable e){}
  });
  root.addView(field,new LinearLayout.LayoutParams(-1,-2));setContentView(root);field.requestFocus();
  field.post(()->{field.setSelection(5);Log.i("NATIVE_PROBE","CURSOR:"+field.getSelectionStart()+":"+field.getSelectionEnd());});
  Log.i("NATIVE_PROBE","READY:LEFT RIGHT");
 }
}
