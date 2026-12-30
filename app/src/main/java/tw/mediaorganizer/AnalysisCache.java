package tw.mediaorganizer;

import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/**
 * 跨次掃描保存的分析結果（純 Java，可在電腦上測試）。
 *
 * 可由多條執行緒同時存取，但同一筆 Entry 只能由一條執行緒修改。
 * 以「網址＋檔案大小＋修改時間」辨識檔案，沒變過的檔案重掃時直接沿用。
 * 檔案格式是逐筆附加的紀錄（長度、內容、CRC），所以掃到一半被中斷也不會白做；
 * 同一網址後面的紀錄蓋過前面的，完整掃描結束後再整理成一份。
 */
final class AnalysisCache implements Closeable {
 /** 指紋、簽名或人臉特徵的算法有變就要加一，舊資料會整份作廢。 */
 static final int VERSION=1;
 /** 照片簽名的算法版本；只有它改變時照片重算簽名，人臉和影片指紋照樣沿用。1 是 1.11.0 以前的取點算法。 */
 private static final int PHOTO_VERSION=2;
 private static final int MAGIC=0x4D4F4143,MAX_RECORD=64<<20;

 static final class Entry {
  String uri;long size,modified;
  /** 檔案雜湊；沒算過是 null。 */
  String sha;
  /** 縮圖檔路徑；沒有是 null。 */
  String thumb;
  /** 照片簽名：雜湊、紅、綠、藍、變異度、長寬比；沒分析過是 null。 */
  long photoHash;double[] photo;
  /** 人臉取樣時，相似度達到多少就視為同一人而略過；設定的門檻不高於它時可直接沿用。小於 0 代表沒做過。 */
  double faceThreshold=-1;
  List<float[]> faces=new ArrayList<>();List<String> faceThumbs=new ArrayList<>();
  long duration;
  /** 影片指紋；沒取樣過是 null。 */
  VideoPrint.Print print;
  /** 指紋不完整（解碼失敗、逾時）時已試過幾次；0 代表完整。 */
  int degradedTries;
 }

 private final File file;
 private final Map<String,Entry> entries=new HashMap<>();
 private FileOutputStream out;
 /** 開啟時沿用的筆數，供診斷記錄。 */
 final int loaded;

 AnalysisCache(File f){
  file=f;
  long good=load();
  loaded=entries.size();
  try{
   if(good<=0){
    entries.clear();
    out=new FileOutputStream(file);out.write(header());
   }else{
    // 上次寫到一半的尾巴切掉，才能繼續附加
    if(good<file.length())try(RandomAccessFile r=new RandomAccessFile(file,"rw")){r.setLength(good);}
    out=new FileOutputStream(file,true);
   }
  }catch(IOException e){closeQuietly();}
 }

 /** @return 沒變過的檔案的紀錄；檔案有改過或沒紀錄時回傳 null */
 synchronized Entry get(String uri,long size,long modified){
  Entry e=entries.get(uri);
  return e!=null&&e.size==size&&e.modified==modified?e:null;
 }
 /** 立即附加到檔案；空間不足等寫入錯誤只會讓快取停用，不影響掃描。 */
 synchronized void put(Entry e){
  entries.put(e.uri,e);
  if(out==null)return;
  try{out.write(record(e));}catch(IOException x){closeQuietly();}
 }

 /** 重寫成每個檔案一筆。keep 不是 null 時，只保留這些網址（完整掃描後清掉已刪除的檔案）。 */
 synchronized void compact(Set<String> keep)throws IOException{
  if(keep!=null)entries.keySet().retainAll(keep);
  closeQuietly();
  File tmp=new File(file.getPath()+".tmp");
  try(FileOutputStream f=new FileOutputStream(tmp)){
   BufferedOutputStream b=new BufferedOutputStream(f,1<<16);
   b.write(header());for(Entry e:entries.values())b.write(record(e));
   b.flush();f.getFD().sync();
  }catch(IOException e){tmp.delete();throw e;}
  if(!tmp.renameTo(file)){tmp.delete();throw new IOException("rename failed");}
 }

 /** 仍被引用的縮圖檔名。 */
 synchronized Set<String> thumbNames(){
  Set<String> s=new HashSet<>();
  for(Entry e:entries.values()){
   if(e.thumb!=null)s.add(new File(e.thumb).getName());
   for(String t:e.faceThumbs)if(t!=null)s.add(new File(t).getName());
  }
  return s;
 }
 synchronized int size(){return entries.size();}
 @Override public synchronized void close(){closeQuietly();}
 private void closeQuietly(){if(out!=null){try{out.close();}catch(IOException ignored){}out=null;}}

 private static byte[] header(){return new byte[]{(byte)(MAGIC>>>24),(byte)(MAGIC>>>16),(byte)(MAGIC>>>8),(byte)MAGIC,0,0,0,(byte)VERSION};}

 /** @return 最後一筆完整紀錄結束的位置；檔案不存在或版本不符時為 0 */
 private long load(){
  if(!file.exists())return 0;
  long good=0;
  try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file),1<<16))){
   if(in.readInt()!=MAGIC||in.readInt()!=VERSION)return 0;
   good=8;long left=file.length()-8;
   while(left>=8){
    int len=in.readInt();if(len<=0||len>MAX_RECORD||len>left-8)break;
    byte[] b=new byte[len];in.readFully(b);
    CRC32 crc=new CRC32();crc.update(b);
    if(in.readInt()!=(int)crc.getValue())break;
    Entry e=decode(b);entries.put(e.uri,e);
    good+=len+8L;left-=len+8L;
   }
  }catch(IOException|RuntimeException e){/* 後面的紀錄損毀：保留已讀到的 */}
  return good;
 }

 private static byte[] record(Entry e)throws IOException{
  byte[] b=encode(e);CRC32 crc=new CRC32();crc.update(b);
  ByteArrayOutputStream o=new ByteArrayOutputStream(b.length+8);DataOutputStream d=new DataOutputStream(o);
  d.writeInt(b.length);d.write(b);d.writeInt((int)crc.getValue());
  return o.toByteArray();
 }
 private static void text(DataOutputStream d,String s)throws IOException{d.writeBoolean(s!=null);if(s!=null)d.writeUTF(s);}
 private static String text(DataInputStream d)throws IOException{return d.readBoolean()?d.readUTF():null;}
 private static byte[] encode(Entry e)throws IOException{
  ByteArrayOutputStream o=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(o);
  d.writeUTF(e.uri);d.writeLong(e.size);d.writeLong(e.modified);text(d,e.sha);text(d,e.thumb);
  d.writeByte(e.photo!=null?PHOTO_VERSION:0);if(e.photo!=null){d.writeLong(e.photoHash);for(int i=0;i<5;i++)d.writeDouble(e.photo[i]);}
  d.writeDouble(e.faceThreshold);d.writeInt(e.faces.size());
  for(int i=0;i<e.faces.size();i++){float[] v=e.faces.get(i);d.writeInt(v.length);for(float x:v)d.writeFloat(x);text(d,e.faceThumbs.get(i));}
  d.writeLong(e.duration);d.writeInt(e.degradedTries);
  d.writeBoolean(e.print!=null);
  if(e.print!=null){d.writeInt(e.print.size());for(int i=0;i<e.print.size();i++){d.writeInt(e.print.timeMs[i]);d.writeLong(e.print.hash[i]);}}
  return o.toByteArray();
 }
 private static Entry decode(byte[] b)throws IOException{
  DataInputStream d=new DataInputStream(new ByteArrayInputStream(b));Entry e=new Entry();
  e.uri=d.readUTF();e.size=d.readLong();e.modified=d.readLong();e.sha=text(d);e.thumb=text(d);
  int photo=d.readByte();
  if(photo!=0){e.photoHash=d.readLong();e.photo=new double[5];for(int i=0;i<5;i++)e.photo[i]=d.readDouble();if(photo!=PHOTO_VERSION)e.photo=null;}
  e.faceThreshold=d.readDouble();int n=d.readInt();
  for(int i=0;i<n;i++){float[] v=new float[d.readInt()];for(int k=0;k<v.length;k++)v[k]=d.readFloat();e.faces.add(v);e.faceThumbs.add(text(d));}
  e.duration=d.readLong();e.degradedTries=d.readInt();
  if(d.readBoolean()){int c=d.readInt();int[] t=new int[c];long[] h=new long[c];for(int i=0;i<c;i++){t[i]=d.readInt();h[i]=d.readLong();}e.print=new VideoPrint.Print(t,h);}
  return e;
 }
}
