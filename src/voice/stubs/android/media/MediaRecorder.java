package android.media;
public class MediaRecorder { public MediaRecorder(){}
  public interface OnInfoListener { void onInfo(MediaRecorder mr,int what,int extra); }
  public interface OnErrorListener { void onError(MediaRecorder mr,int what,int extra); }
  public void setAudioSource(int s){} public void setOutputFormat(int f){} public void setAudioEncoder(int e){}
  public void setAudioChannels(int n){} public void setAudioSamplingRate(int r){} public void setAudioEncodingBitRate(int b){}
  public void setMaxDuration(int ms){} public void setMaxFileSize(long b){} public void setOutputFile(String p){}
  public void setOnInfoListener(OnInfoListener l){} public void setOnErrorListener(OnErrorListener l){}
  public void prepare() throws java.io.IOException {} public void start(){} public void stop(){} public void reset(){} public void release(){}
  public int getMaxAmplitude(){return 0;} }
