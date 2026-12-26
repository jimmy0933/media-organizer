package tw.mediaorganizer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.util.*;

/** 本程式移到系統垃圾桶的檔案，用來「還原最近刪除」。系統約 30 天後會自動清掉垃圾桶。 */
final class TrashLog {
 static final long KEEP_MS=30L*24*3600*1000;
 private final File file;
 TrashLog(File dir){file=new File(dir,"trash-log.json");}

 /** op 是這次刪除的識別碼；一次刪除可能分成好幾批授權。 */
 synchronized void add(Collection<String> uris,String op,long now)throws IOException{
  remove(uris,now); // 中斷後接續時同一檔案可能再記一次
  JSONArray a=read(now);
  try{for(String u:uris)a.put(new JSONObject().put("uri",u).put("op",op).put("time",now));}catch(JSONException e){throw new IOException(e);}
  MoveJournal.save(file,a.toString());
 }
 /** 最近一次刪除、還沒還原的檔案。 */
 synchronized List<String> latest(long now)throws IOException{
  JSONArray a=read(now);List<String> out=new ArrayList<>();
  if(a.length()==0)return out;
  String op=a.optJSONObject(a.length()-1).optString("op");
  for(int i=0;i<a.length();i++)if(op.equals(a.optJSONObject(i).optString("op")))out.add(a.optJSONObject(i).optString("uri"));
  return out;
 }
 synchronized void remove(Collection<String> uris,long now)throws IOException{
  JSONArray a=read(now),next=new JSONArray();
  for(int i=0;i<a.length();i++)if(!uris.contains(a.optJSONObject(i).optString("uri")))next.put(a.optJSONObject(i));
  MoveJournal.save(file,next.toString());
 }
 private JSONArray read(long now)throws IOException{
  JSONArray out=new JSONArray();if(!file.exists())return out;
  try{JSONArray a=new JSONArray(MoveJournal.text(file));for(int i=0;i<a.length();i++){JSONObject o=a.getJSONObject(i);if(now-o.optLong("time")<KEEP_MS)out.put(o);}}
  catch(JSONException e){return new JSONArray();}
  return out;
 }
}
