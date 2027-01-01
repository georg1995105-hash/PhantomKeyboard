// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice;
import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/** Runtime permission requested only after the user taps the microphone. */
public final class VoicePermissionActivity extends Activity {
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){finish();return;}
        if(b==null)requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},10);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==10&&results.length==1&&results[0]==PackageManager.PERMISSION_GRANTED)
            Toast.makeText(this,"Микрофон разрешён. Нажми его в клавиатуре.",Toast.LENGTH_SHORT).show();
        finish();
    }
}
