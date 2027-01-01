#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Assemble corresponding source in a PUBLIC GitHub-hosted runner, not on CONTROL."""
import argparse, pathlib, shutil, subprocess, re
P=pathlib.Path
PIN='0c60dffb03a4e2e7a37cb82210f5299f93c03979'
ROOT=P(__file__).resolve().parents[1]
def main():
 a=argparse.ArgumentParser()
 a.add_argument('--upstream',type=P,default=ROOT/'upstream/HeliBoard')
 a.add_argument('--output',type=P,required=True)
 z=a.parse_args();u=z.upstream.resolve();out=z.output.resolve()
 if subprocess.check_output(['git','-C',str(u),'rev-parse','HEAD'],text=True).strip()!=PIN:raise SystemExit('upstream pin mismatch')
 if out.exists():raise SystemExit('output must be new')
 shutil.copytree(u,out,ignore=shutil.ignore_patterns('.git','.gradle','.idea'))
 def edit(p,old,new,n=1):
  p=out/p;s=p.read_text()
  if s.count(old)!=n:raise SystemExit(f'anchor mismatch {p.name}: {old[:90]!r} has {s.count(old)}, expected {n}')
  p.write_text(s.replace(old,new))
 b='app/build.gradle.kts'
 edit(b,'compileSdk = 37','compileSdk { version = release(37) { minorApiLevel = 1 } }')
 edit(b,'applicationId = "helium314.keyboard"','applicationId = "pro.veor.phantom.keyboard.ime"')
 edit(b,'minSdk = 21','minSdk = 32')
 edit(b,'versionCode = 4201','versionCode = 10001')
 edit(b,'versionName = "4.2"','versionName = "1.0-candidate"')
 edit(b,'listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")','listOf("arm64-v8a", "x86_64")')
 edit(b,'create("nouserlib") { // same as release, but does not allow the user to provide a library\n            isMinifyEnabled = true\n            isShrinkResources = false\n            isDebuggable = false',
     'create("nouserlib") { // separate source candidate, no external glide library\n            isMinifyEnabled = false\n            isShrinkResources = false\n            isDebuggable = false')
 edit(b,'    packaging {','    androidResources {\n        noCompress += listOf("onnx", "txt")\n    }\n\n    packaging {')
 edit(b,'dependencies {\n    // androidx','dependencies {\n    implementation(files("libs/sherpa-onnx-2.0.3.aar"))\n    // androidx')
 manifest='app/src/main/AndroidManifest.xml'
 edit(manifest,'    <uses-permission android:name="android.permission.VIBRATE" />','    <uses-permission android:name="android.permission.VIBRATE" />\n    <uses-permission android:name="android.permission.RECORD_AUDIO" />')
 edit(manifest,'        <!-- Activities -->','        <!-- Activities -->\n        <activity android:name="helium314.keyboard.latin.voice.VoicePermissionActivity"\n            android:theme="@style/TransparentActivityTheme"\n            android:exported="false" android:excludeFromRecents="true" />')
 # Keep the existing provider resource reference. If it is a literal, retarget
 # the same resource for both manifest and clipboard code; generated ID stays untouched.
 for v in (out/'app/src/main/res').glob('values*/*.xml'):
  t=v.read_text()
  n=re.sub(r'(<string\s+name="clipboard_provider_authority"[^>]*>)[^<]*(</string>)',r'\g<1>pro.veor.phantom.keyboard.ime.clipboard\g<2>',t)
  if n!=t:v.write_text(n)
 edit('app/src/main/res/values/donottranslate.xml','<string name="english_ime_name" translatable="false">HeliBoard</string>','<string name="english_ime_name" translatable="false">Phantom Keyboard</string>')
 j='app/src/main/java/helium314/keyboard/latin/'
 # Preserve password, email, and explicit no-mic checks. Local voice needs no external voice IME.
 edit(j+'InputAttributes.java','|| hasNoMicrophoneKeyOption()\n                || !RichInputMethodManager.isInitialized() // avoid crash when only using spell checker\n                || !RichInputMethodManager.getInstance().isShortcutImeReady();','|| hasNoMicrophoneKeyOption();')
 p=j+'LatinIME.java'
 edit(p,'    private View mInputView;', '''    private View mInputView;
    private helium314.keyboard.latin.voice.LocalVoiceController localVoice;
    private helium314.keyboard.latin.voice.LocalVoiceController voiceController() {
        if (localVoice == null) localVoice = new helium314.keyboard.latin.voice.LocalVoiceController(this);
        return localVoice;
    }
    public void showLocalVoiceCorrections(final View anchor) {
        voiceController().showCorrections(anchor);
    }''')
 edit(p,'    public void onDestroy() {\n        mClipboardHistoryManager.onDestroy();','    public void onDestroy() {\n        if (localVoice != null) { localVoice.close(); localVoice = null; }\n        mClipboardHistoryManager.onDestroy();')
 edit(p,'    public void setInputView(final View view) {\n        super.setInputView(view);','    public void setInputView(final View view) {\n        if (localVoice != null) localVoice.cancel();\n        super.setInputView(view);')
 edit(p,'    public void onStartInput(final EditorInfo editorInfo, final boolean restarting) {\n        mHandler.onStartInput(editorInfo, restarting);','    public void onStartInput(final EditorInfo editorInfo, final boolean restarting) {\n        if (localVoice != null) localVoice.bind(false);\n        mHandler.onStartInput(editorInfo, restarting);')
 edit(p,'    public void onStartInputView(final EditorInfo editorInfo, final boolean restarting) {\n        mHandler.onStartInputView(editorInfo, restarting);\n        mStatsUtilsManager.onStartInputView();','    public void onStartInputView(final EditorInfo editorInfo, final boolean restarting) {\n        mHandler.onStartInputView(editorInfo, restarting);\n        mStatsUtilsManager.onStartInputView();\n        voiceController().bind(true);')
 edit(p,'    public void onFinishInputView(final boolean finishingInput) {\n        StatsUtils.onFinishInputView();','    public void onFinishInputView(final boolean finishingInput) {\n        if (localVoice != null) localVoice.visibility(false);\n        StatsUtils.onFinishInputView();')
 edit(p,'    public void onFinishInput() {\n        mHandler.onFinishInput();','    public void onFinishInput() {\n        if (localVoice != null) localVoice.bind(false);\n        mHandler.onFinishInput();')
 edit(p,'    public void onWindowHidden() {\n        super.onWindowHidden();','    public void onWindowHidden() {\n        if (localVoice != null) localVoice.visibility(false);\n        super.onWindowHidden();')
 edit(p,'                return;\n            mKeyboardSwitcher.updateShiftState(getCurrentAutoCapsState(), getCurrentRecapitalizeState());\n        }\n    }',
     '                { if (localVoice != null) localVoice.selection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, composingSpanStart, composingSpanEnd); return; }\n            mKeyboardSwitcher.updateShiftState(getCurrentAutoCapsState(), getCurrentRecapitalizeState());\n        }\n        if (localVoice != null) localVoice.selection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, composingSpanStart, composingSpanEnd);\n    }')
 edit(p,'''        if (KeyCode.VOICE_INPUT == event.getKeyCode()) {
            mRichImm.switchToShortcutIme(this);
        }
        final InputTransaction completeInputTransaction =''','''        if (KeyCode.VOICE_INPUT == event.getKeyCode()) {
            if (!voiceController().active()) mInputLogic.commitTyped(mSettings.getCurrent(), "");
            voiceController().toggle(mSuggestionStripView);
            return;
        }
        if (localVoice != null) localVoice.ordinaryKey();
        final InputTransaction completeInputTransaction =''')
 edit(p,'    public void onTextInput(@Nullable String rawText) {\n        if (rawText == null) return;','    public void onTextInput(@Nullable String rawText) {\n        if (rawText == null) return;\n        if (localVoice != null) localVoice.ordinaryKey();')
 p=j+'suggestions/SuggestionStripView.kt'
 edit(p,'    override fun onLongClick(view: View): Boolean {\n        if (view.tag is ToolbarKey) {','''    override fun onLongClick(view: View): Boolean {
        if (view.tag == ToolbarKey.VOICE && listener is helium314.keyboard.latin.LatinIME) {
            (listener as helium314.keyboard.latin.LatinIME).showLocalVoiceCorrections(view)
            return true
        }
        if (view.tag is ToolbarKey) {''')
 edit(j+'utils/ToolbarUtils.kt','val defaultPinnedToolbarPref = entries.filterNot { it == CLOSE_HISTORY }.joinToString(Separators.ENTRY) {\n    it.name + Separators.KV + false','val defaultPinnedToolbarPref = entries.filterNot { it == CLOSE_HISTORY }.joinToString(Separators.ENTRY) {\n    it.name + Separators.KV + (it == VOICE)')
 # Include only independently authored modules from the public repo. Preserve all upstream notices.
 modules=['FinalDeliveryAdapter','AndroidEditorBinding','OwnedFinalEditor','Finalization','DictatedTail','CaptureLifecycle','SingleFinalConfidence','ContextualCorrections','VoiceCorrections','CorrectionMemory','CorrectionScope','CorrectionStore','AutoRules']
 dst=out/'app/src/main/java/pro/veor/phantom/keyboard';dst.mkdir(parents=True,exist_ok=True)
 for name in modules:
  source=ROOT/'src/main/java/pro/veor/phantom/keyboard'/f'{name}.java'
  (dst/source.name).write_text('// SPDX-License-Identifier: GPL-3.0-only (combined HeliBoard derivative)\n'+source.read_text())
 for src in (ROOT/'native-ime/src').rglob('*.java'):
  d=out/'app/src/main/java'/src.relative_to(ROOT/'native-ime/src');d.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(src,d)
 # Candidate native upstream provenance and model notices will be included in the APK assets.
 dest=out/'app/src/main/assets/local_voice';dest.mkdir(parents=True,exist_ok=True)
 shutil.copyfile(ROOT/'native-ime/NOTICE.md',dest/'PHANTOM-NOTICE.md')
 for f in ['LICENSE','COPYING']:
  if (out/f).exists():shutil.copyfile(out/f,dest/('HeliBoard-'+f))
 print('PINNED_HELIBOARD_SOURCE_READY',PIN)
if __name__=='__main__':main()
