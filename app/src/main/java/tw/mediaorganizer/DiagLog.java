package tw.mediaorganizer;

import android.content.Context;
import android.os.Build;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * 診斷記錄：記下掃描各階段與每支影片的耗時、取樣方式、錯誤，
 * 讓使用者在設定裡複製後回報。只存在本程式的私有資料夾，不會自動上傳。
 */
final class DiagLog {
 private DiagLog(){}
 static final int MAX_LINES=800;
 private static final ArrayDeque<String> lines=new ArrayDeque<>();
 private static File file;
 private static int appended;
 private static final SimpleDateFormat TIME=new SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.US);

 static synchronized void init(Context c){
  if(file!=null)return;
  file=new File(c.getApplicationContext().getFilesDir(),"diag.log");
  if(!file.exists())return;
  try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(file),"UTF-8"))){
   String line;while((line=r.readLine())!=null){lines.add(line);if(lines.size()>MAX_LINES)lines.removeFirst();}
  }catch(IOException ignored){}
 }

 static synchronized void log(String message){
  String line=TIME.format(new Date())+" "+message.replace('\n',' ');
  lines.add(line);
  while(lines.size()>MAX_LINES)lines.removeFirst();
  android.util.Log.i("MediaOrganizer",message);
  if(file==null)return;
  try{
   // 平時只附加一行；累積太多時整份重寫成最近 MAX_LINES 行
   if(++appended>MAX_LINES/2){appended=0;rewrite();}
   else try(Writer w=new OutputStreamWriter(new FileOutputStream(file,true),"UTF-8")){w.write(line);w.write('\n');}
  }catch(IOException ignored){}
 }

 static void error(String where,Throwable e){
  StringBuilder s=new StringBuilder(where).append(" 錯誤 ").append(e.getClass().getName()).append(": ").append(e.getMessage());
  StackTraceElement[] st=e.getStackTrace();
  for(int i=0;i<Math.min(4,st.length);i++)s.append(" @ ").append(st[i].getClassName().replace("tw.mediaorganizer.","")).append('.').append(st[i].getMethodName()).append(':').append(st[i].getLineNumber());
  Throwable cause=e.getCause();
  if(cause!=null&&cause!=e)s.append(" 原因 ").append(cause.getClass().getSimpleName()).append(": ").append(cause.getMessage());
  log(s.toString());
 }

 private static void rewrite()throws IOException{
  try(Writer w=new OutputStreamWriter(new FileOutputStream(file,false),"UTF-8")){for(String l:lines){w.write(l);w.write('\n');}}
 }

 static synchronized int size(){return lines.size();}

 /** 複製用的完整內容：開頭附上程式版本與裝置資訊。 */
 static synchronized String dump(Context c){
  StringBuilder s=new StringBuilder();
  String ver="?";
  try{ver=c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName;}catch(Exception ignored){}
  s.append("相簿整理員 ").append(ver).append(" 診斷記錄\n");
  s.append("裝置 ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")");
  s.append(" · SoC ").append(Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:Build.HARDWARE).append(" · 記憶體上限 ").append(Runtime.getRuntime().maxMemory()/1048576).append("MB\n");
  s.append("共 ").append(lines.size()).append(" 行\n");
  for(String l:lines)s.append(l).append('\n');
  return s.toString();
 }

 static synchronized void clear(){
  lines.clear();appended=0;
  if(file!=null)file.delete();
 }
}
