package android.media; public class AudioManager { public void dispatchMediaKeyEvent(android.view.KeyEvent e){} public void adjustStreamVolume(int s,int d,int f){}
  public interface OnAudioFocusChangeListener { void onAudioFocusChange(int f); }
  public int requestAudioFocus(OnAudioFocusChangeListener l,int stream,int hint){return 1;} public int abandonAudioFocus(OnAudioFocusChangeListener l){return 1;} }
