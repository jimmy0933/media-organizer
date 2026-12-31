package tw.mediaorganizer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.util.*;

/**
 * 「復原上次移動」的紀錄。只保留最近一次移動操作（一次操作可能分成好幾批）。
 *
 * 移動每個檔案前先寫到 pending，確定真的移動了才併入 journal；
 * 所以中途被系統終止，或整次移動都失敗，都不會弄丟上一次的復原紀錄。
 */
final class MoveJournal {
 /** 查詢檔案目前的位置：{資料夾, 檔名}；檔案不存在時回傳 null。 */
 interface Locator {String[] locate(String uri);}
 static final class Record {
  final String uri,oldPath,oldName,newPath,newName,op;
  Record(String uri,String oldPath,String oldName,String newPath,String newName,String op){this.uri=uri;this.oldPath=oldPath;this.oldName=oldName;this.newPath=newPath;this.newName=newName;this.op=op;}
  private JSONObject json()throws JSONException{return new JSONObject().put("uri",uri).put("path",oldPath).put("name",oldName).put("newPath",newPath).put("newName",newName).put("op",op);}
  private static Record of(JSONObject o)throws JSONException{return new Record(o.getString("uri"),text(o,"path"),text(o,"name"),text(o,"newPath"),text(o,"newName"),o.optString("op",""));}
  private static String text(JSONObject o,String k){return o.isNull(k)?null:o.optString(k);}
 }

 private final File journal,pending;
 MoveJournal(File dir){
  journal=new File(dir,"move-journal.json");pending=new File(dir,"move-journal-pending.json");
  // 舊版會把未確認的紀錄改名備份；併回來才不會遺失
  File old=new File(dir,"move-journal-backup.json");
  if(old.exists()&&(pending.exists()||!old.renameTo(pending)))old.delete();
 }

 /** 移動檔案之前呼叫。op 是這次操作的識別碼，同一次操作的每一批都相同。 */
 synchronized void append(Record r)throws IOException{List<Record> a=read(pending);a.add(r);write(pending,a);}

 /** 確認 pending 裡哪些真的移動了；屬於新的一次操作時取代舊紀錄，同一次操作則接在後面。 */
 synchronized void promote(Locator where)throws IOException{
  List<Record> todo=read(pending);
  if(!todo.isEmpty()){
   List<Record> kept=read(journal);
   for(Record r:todo){
    if(!at(where,r,false))continue;
    if(!kept.isEmpty()&&!kept.get(0).op.equals(r.op))kept.clear();
    for(Iterator<Record> i=kept.iterator();i.hasNext();)if(i.next().uri.equals(r.uri))i.remove();
    kept.add(r);
   }
   write(journal,kept);
  }
  pending.delete();
 }

 /** 現在可以復原的紀錄：檔案仍在當時移入的位置。之後又被移走或刪除的不動。 */
 synchronized List<Record> undoable(Locator where)throws IOException{
  Map<String,Record> last=new LinkedHashMap<>();
  // 舊版紀錄會累積多次移動：同一個檔案以最後一次、且位置吻合的為準
  for(Record r:read(journal))if(r.oldPath!=null&&!r.oldPath.isEmpty()&&at(where,r,true)){last.remove(r.uri);last.put(r.uri,r);}
  return new ArrayList<>(last.values());
 }
 /** 舊版留下、分不出屬於哪一次移動的紀錄。 */
 synchronized boolean mixed()throws IOException{List<Record> a=read(journal);return a.size()>1&&a.get(0).op.isEmpty();}
 /** 已移回原處的檔案不再需要紀錄。每寫一次都是整份重寫，所以整批一起移除。 */
 synchronized void remove(Collection<String> uris)throws IOException{
  List<Record> a=read(journal);boolean hit=false;
  for(Iterator<Record> i=a.iterator();i.hasNext();)if(uris.contains(i.next().uri)){i.remove();hit=true;}
  if(hit)write(journal,a);
 }

 private static boolean at(Locator where,Record r,boolean legacyOk){
  if(r.newPath==null||r.newName==null)return legacyOk&&where.locate(r.uri)!=null;
  String[] p=where.locate(r.uri);
  return p!=null&&r.newPath.equals(p[0])&&r.newName.equals(p[1]);
 }
 private static List<Record> read(File f)throws IOException{
  List<Record> out=new ArrayList<>();if(!f.exists())return out;
  try{JSONArray a=new JSONArray(text(f));for(int i=0;i<a.length();i++)out.add(Record.of(a.getJSONObject(i)));}
  catch(JSONException e){throw new IOException("復原紀錄損毀",e);}
  return out;
 }
 private static void write(File f,List<Record> records)throws IOException{
  JSONArray a=new JSONArray();
  try{for(Record r:records)a.put(r.json());}catch(JSONException e){throw new IOException(e);}
  save(f,a.toString());
 }
 static String text(File f)throws IOException{
  try(InputStream in=new FileInputStream(f)){ByteArrayOutputStream o=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))>0)o.write(b,0,n);return o.toString("UTF-8");}
 }
 /** 先寫暫存檔再換名，中斷時不會留下寫到一半的檔案。 */
 static void save(File f,String s)throws IOException{
  File tmp=new File(f.getPath()+".tmp");
  try(FileOutputStream out=new FileOutputStream(tmp)){out.write(s.getBytes("UTF-8"));out.getFD().sync();}
  if(!tmp.renameTo(f))throw new IOException("紀錄儲存失敗");
 }
}
