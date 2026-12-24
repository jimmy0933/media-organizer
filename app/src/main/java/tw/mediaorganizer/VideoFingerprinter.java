package tw.mediaorganizer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.*;
import android.net.Uri;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * 從影片取出畫面指紋（VideoPrint.Print）。
 *
 * 用 MediaExtractor + MediaCodec，整支影片只建立一次解碼器：
 * 關鍵影格夠密（平均 2 秒內一張）時只解碼關鍵影格，最快；
 * 關鍵影格稀疏時改為逐格解碼、每秒取一張，讓不同編碼的副本取樣時間對得上。
 * 解碼器不支援或出錯時，退回 MediaMetadataRetriever 取樣。
 */
final class VideoFingerprinter {
 interface Check {void check()throws InterruptedException;}
 /** 單支影片的取樣進度（0–100）。 */
 interface Progress {void update(String stage,int percent);}

 static final int MAX_FRAMES=3600;
 /** 列出關鍵影格最多花多久；超過就先用已列出的部分。 */
 static final long INDEX_MAX_MS=10_000;
 /** 逐格解碼最多花多久；超過就把剩下的部分改成只解碼關鍵影格。 */
 static final long SEQUENTIAL_MAX_MS=60_000;
 /** 備援方式（MediaMetadataRetriever）最多花多久、取幾張。 */
 static final long RETRIEVER_MAX_MS=30_000;static final int RETRIEVER_MAX_FRAMES=150;
 private static final long TIMEOUT_US=10_000;
 /** 這麼久沒有任何進度，或只收資料卻不吐畫面，就視為解碼器卡住。 */
 private static final long STALL_MS=8_000,NO_OUTPUT_MS=20_000;

 private final Context context;
 private final Check check;
 private final Progress progress;
 private long lastReport;
 private int rotation;
 private VideoPrint.Builder out;
 /** 解碼器已經處理到的時間；之後的部分交給備援方式補。 */
 private long reachedUs;
 /** 最後一次使用的取樣方式，供除錯與測試記錄。 */
 String lastMode="";
 /** 系統解碼器失敗、改用備援方式時的錯誤摘要。 */
 String lastError="";
 /** 解碼器失敗或沒處理完、改由備援方式補的指紋；下次掃描值得再試一次。 */
 boolean degraded;

 VideoFingerprinter(Context c,Check k,Progress p){context=c;check=k;progress=p;}

 /** 取樣間隔：5 分鐘內每秒一張，30 分鐘內每 2 秒一張，更長的影片最多約 1200 張。 */
 static long gapUs(long durationUs){
  if(durationUs<=5*60_000_000L)return 1_000_000L;
  if(durationUs<=30*60_000_000L)return 2_000_000L;
  return Math.max(3_000_000L,durationUs/1200);
 }
 /** 只解關鍵影格的階段最多花多久；快用完時會自動放大間隔，讓整支影片都有取到。 */
 static long keyframeBudgetMs(long durationUs){return Math.min(120_000,20_000+durationUs/1000/30);}

 private void report(String stage,long posUs,long durationUs){
  if(progress==null||durationUs<=0)return;
  long now=System.currentTimeMillis();
  if(now-lastReport<500)return;
  lastReport=now;
  progress.update(stage,(int)Math.max(0,Math.min(99,posUs*100/durationUs)));
 }

 VideoPrint.Print extract(Uri uri,long durationMs)throws InterruptedException{
  out=new VideoPrint.Builder();reachedUs=0;boolean complete=false;
  try{
   complete=extractWithCodec(uri,durationMs);
   if(out.size()==0)lastError="解碼器沒有輸出可用畫面 ("+lastMode+")";
  }catch(InterruptedException e){throw e;}
  catch(Exception|LinkageError e){lastError=e.getClass().getSimpleName()+": "+e.getMessage()+" ("+lastMode+")";}
  if(complete&&out.size()>0)return out.buildSorted();
  // 已取得的畫面保留，只用備援方式補後面沒取到的部分
  degraded=true;
  try{extractWithRetriever(uri,durationMs,out.size()==0?0:reachedUs/1000);}
  catch(InterruptedException e){throw e;}
  catch(Exception|LinkageError e){lastError+=" 備援 "+e.getClass().getSimpleName();}
  return out.size()==0?null:out.buildSorted();
 }

 /** @return 整支影片都處理完時為 true */
 private boolean extractWithCodec(Uri uri,long durationMs)throws Exception{
  MediaExtractor ex=new MediaExtractor();
  MediaCodec codec=null;
  try{
   ex.setDataSource(context,uri,null);
   int track=-1;MediaFormat format=null;
   for(int i=0;i<ex.getTrackCount();i++){
    MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);
    if(mime!=null&&mime.startsWith("video/")){track=i;format=f;break;}
   }
   if(track<0)return false;
   ex.selectTrack(track);
   rotation=format.containsKey(MediaFormat.KEY_ROTATION)?format.getInteger(MediaFormat.KEY_ROTATION):0;
   long durationUs=format.containsKey(MediaFormat.KEY_DURATION)?format.getLong(MediaFormat.KEY_DURATION):durationMs*1000L;
   if(durationUs<=0)durationUs=durationMs*1000L;
   long stepUs=gapUs(durationUs);

   // 1. 列出關鍵影格（間隔至少 stepUs），判斷關鍵影格密度
   long t0=System.currentTimeMillis();
   List<Long> keys=new ArrayList<>();
   boolean allKeys=listKeyframes(ex,keys,stepUs,durationUs);
   lastMode="index keys="+keys.size()+(allKeys?"":" (逾時)")+" "+(System.currentTimeMillis()-t0)+"ms";
   if(keys.isEmpty())return false;
   long lastKey=keys.get(keys.size()-1);
   double spanSec=(allKeys?Math.max(durationUs,lastKey):lastKey)/1e6;
   boolean keyOnly=keys.size()>1&&spanSec/keys.size()<=stepUs/1e6+1.0;

   String mime=format.getString(MediaFormat.KEY_MIME);
   codec=MediaCodec.createDecoderByType(mime);
   format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
   format.setInteger(MediaFormat.KEY_PRIORITY,1);
   format.setInteger(MediaFormat.KEY_OPERATING_RATE,Short.MAX_VALUE);
   try{codec.configure(format,null,null,0);}
   catch(Exception e){
    // 部分解碼器不接受加速參數：拿掉後重試
    codec.reset();format.removeKey(MediaFormat.KEY_PRIORITY);format.removeKey(MediaFormat.KEY_OPERATING_RATE);
    codec.configure(format,null,null,0);
   }
   codec.start();
   lastMode=(keyOnly?"keyframes":"sequential")+" "+lastMode+" step="+stepUs/1000+"ms rot="+rotation+" "+mime+" "+(format.containsKey(MediaFormat.KEY_WIDTH)?format.getInteger(MediaFormat.KEY_WIDTH)+"x"+format.getInteger(MediaFormat.KEY_HEIGHT):"")+" "+codec.getName();
   if(keyOnly){decodeKeyframes(ex,codec,keys,durationUs);return allKeys;}
   // 逐格解碼有時間上限；超過就把剩下的部分改成只解碼關鍵影格
   long budgetMs=Math.min(SEQUENTIAL_MAX_MS,15_000+durationUs/1000/40);
   if(decodeSequential(ex,codec,stepUs,System.currentTimeMillis()+budgetMs,durationUs))return true;
   codec.flush();
   List<Long> rest=new ArrayList<>();for(long k:keys)if(k>reachedUs)rest.add(k);
   lastMode+=" +keyframes-from="+reachedUs/1000+"ms";
   if(!rest.isEmpty())decodeKeyframes(ex,codec,rest,durationUs);
   return allKeys;
  }finally{
   if(codec!=null){try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}
   ex.release();
  }
 }

 /** @return 全部列完時為 true；逾時為 false */
 private boolean listKeyframes(MediaExtractor ex,List<Long> keys,long stepUs,long durationUs)throws InterruptedException{
  long deadline=System.currentTimeMillis()+INDEX_MAX_MS,want=0,prev=-1;
  // 部分機型的解析器把 NEXT_SYNC 當成 PREVIOUS_SYNC：改成從頭往後走一遍，不再跳轉（每次跳回去會重走整段）
  boolean linear=false;
  while(keys.size()<MAX_FRAMES){
   check.check();
   if(System.currentTimeMillis()>deadline)return false;
   report("讀取索引",want,durationUs);
   if(!linear)ex.seekTo(want,MediaExtractor.SEEK_TO_NEXT_SYNC);
   long s=ex.getSampleTime();
   if(s>=0&&(s<want||(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)==0)){
    linear=true;int n=0;
    while(s>=0&&(s<want||(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)==0)){
     if(!ex.advance()){s=-1;break;}
     s=ex.getSampleTime();
     if((++n&127)==0){check.check();if(System.currentTimeMillis()>deadline)return false;report("讀取索引",s,durationUs);}
    }
   }
   if(s<0||s<=prev)break;
   keys.add(s);prev=s;want=s+stepUs;
   if(durationUs>0&&want>durationUs)break;
  }
  return true;
 }

 /** 解碼器是否卡住：太久沒有進出，或一直收資料卻沒有畫面。 */
 private static final class Watchdog {
  long moved=System.currentTimeMillis(),output;
  void in(){moved=System.currentTimeMillis();if(output==0)output=moved;}
  void out(){output=moved=System.currentTimeMillis();}
  boolean idle(){return System.currentTimeMillis()-moved>STALL_MS;}
  boolean silent(){return output>0&&System.currentTimeMillis()-output>NO_OUTPUT_MS;}
 }

 /** 只把關鍵影格送進解碼器。關鍵影格可獨立解碼，不需要中間的畫面。 */
 private void decodeKeyframes(MediaExtractor ex,MediaCodec codec,List<Long> keys,long durationUs)throws Exception{
  MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();Watchdog dog=new Watchdog();
  long started=System.currentTimeMillis(),budget=keyframeBudgetMs(durationUs);
  int next=0,fed=0;boolean inputDone=false,thinned=false;
  while(true){
   check.check();
   if(dog.idle()){if(inputDone)return;throw new IllegalStateException("decoder stalled");}
   if(dog.silent())throw new IllegalStateException("decoder gives no output");
   boolean moved=false;
   if(!inputDone){
    int in=codec.dequeueInputBuffer(0);
    if(in>=0){
     moved=true;dog.in();
     if(next>=keys.size()){codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
     else{
      long key=keys.get(next);
      report("關鍵影格",key,durationUs);
      ex.seekTo(key,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
      ByteBuffer buf=codec.getInputBuffer(in);
      int size=ex.readSampleData(buf,0);
      if(size<0){codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
      else codec.queueInputBuffer(in,0,size,ex.getSampleTime(),0);
      // 照目前速度做不完時跳著取，寧可變疏也要涵蓋到片尾
      int stride=1;fed++;
      if(fed>=20){
       long used=System.currentTimeMillis()-started,left=Math.max(1,budget-used);
       stride=(int)Math.min(keys.size(),Math.max(1,(keys.size()-next)*(used/(double)fed)/left));
       if(stride>1&&!thinned){thinned=true;lastMode+=" thinned-from="+key/1000+"ms";}
      }
      next+=stride;
     }
    }
   }
   if(drain(codec,info,moved?0:TIMEOUT_US,dog,Long.MIN_VALUE,durationUs,null))return;
  }
 }

 /**
  * 逐格解碼（關鍵影格稀疏時），每 stepUs 取一張計算指紋，其餘畫面直接丟棄。
  * @return 正常解完回傳 true；超過時間預算時回傳 false（已解到 reachedUs）
  */
 private boolean decodeSequential(MediaExtractor ex,MediaCodec codec,long stepUs,long deadline,long durationUs)throws Exception{
  ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
  MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();Watchdog dog=new Watchdog();
  boolean inputDone=false;nextUs=0;
  while(true){
   check.check();
   if(dog.idle()){if(inputDone)return true;throw new IllegalStateException("decoder stalled");}
   if(dog.silent())throw new IllegalStateException("decoder gives no output");
   if(System.currentTimeMillis()>deadline)return false;
   boolean moved=false;
   if(!inputDone){
    int in=codec.dequeueInputBuffer(0);
    if(in>=0){
     moved=true;dog.in();
     ByteBuffer buf=codec.getInputBuffer(in);
     int size=ex.readSampleData(buf,0);
     if(size<0){codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
     else{codec.queueInputBuffer(in,0,size,ex.getSampleTime(),0);ex.advance();}
    }
   }
   if(drain(codec,info,moved?0:TIMEOUT_US,dog,stepUs,durationUs,"逐格"))return true;
  }
 }
 private long nextUs;

 /**
  * 把解碼器目前吐出的畫面全部取走；只有第一次等待 waitUs。
  * @param stepUs 每隔多久取一張；Long.MIN_VALUE 代表每張都取
  * @return 收到結尾時為 true
  */
 private boolean drain(MediaCodec codec,MediaCodec.BufferInfo info,long waitUs,Watchdog dog,long stepUs,long durationUs,String stage){
  while(true){
   int o=codec.dequeueOutputBuffer(info,waitUs);
   if(o==MediaCodec.INFO_TRY_AGAIN_LATER)return false;
   if(o<0){waitUs=0;continue;} // 格式改變
   dog.out();waitUs=0;
   boolean eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0,all=stepUs==Long.MIN_VALUE;
   long pts=info.presentationTimeUs;
   if((info.size>0||!eos)&&(all||pts>=nextUs)){
    hashOutput(codec,o,pts,out);
    if(!all)nextUs=(pts/stepUs+1)*stepUs;
   }
   codec.releaseOutputBuffer(o,false);
   if(eos)return true;
   reachedUs=Math.max(reachedUs,pts);
   if(stage!=null)report(stage,pts,durationUs);
  }
 }

 private void hashOutput(MediaCodec codec,int index,long ptsUs,VideoPrint.Builder out){
  Image image=codec.getOutputImage(index);
  if(image==null)return;
  try{
   Image.Plane plane=image.getPlanes()[0];
   Rect crop=image.getCropRect();
   int w=crop!=null&&crop.width()>0?crop.width():image.getWidth();
   int h=crop!=null&&crop.height()>0?crop.height():image.getHeight();
   int x0=crop!=null?crop.left:0,y0=crop!=null?crop.top:0;
   ByteBuffer buf=plane.getBuffer();
   int offset=y0*plane.getRowStride()+x0*plane.getPixelStride();
   // 10 位元 HDR（P010）每個亮度值佔 2 位元組、小端序，讀高位元組即為前 8 位元
   if(image.getFormat()==ImageFormat.YCBCR_P010)offset+=1;
   Long hash=VideoPrint.hashLuma(buf,offset,w,h,plane.getRowStride(),plane.getPixelStride(),rotation);
   if(hash!=null)out.add(ptsUs/1000,hash);
  }finally{image.close();}
 }

 /** 備援：系統解碼器無法使用時，用 MediaMetadataRetriever 從 fromMs 開始取關鍵影格，加到 out。 */
 private void extractWithRetriever(Uri uri,long durationMs,long fromMs)throws Exception{
  if(durationMs-fromMs<1000)return;
  lastMode+=" +retriever-from="+fromMs+"ms";
  MediaMetadataRetriever r=new MediaMetadataRetriever();
  try{
   r.setDataSource(context,uri);
   long span=durationMs-fromMs,stepMs=Math.max(2000,span/RETRIEVER_MAX_FRAMES);
   int count=(int)((span+stepMs-1)/stepMs),done=0;
   long deadline=System.currentTimeMillis()+RETRIEVER_MAX_MS;
   int[] px=null;
   // 先疏後密跳著取：時間不夠時整支影片仍平均涵蓋
   for(int pass:new int[]{0,2,1,3})for(int i=pass;i<count;i+=4){
    check.check();
    if(System.currentTimeMillis()>deadline){lastMode+=" (逾時)";return;}
    report("相容模式",done++,count);
    long t=fromMs+i*stepMs;
    Bitmap frame=r.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,192,192);
    if(frame==null)continue;
    try{
     int w=frame.getWidth(),h=frame.getHeight();
     if(px==null||px.length<w*h)px=new int[w*h];
     frame.getPixels(px,0,w,0,0,w,h);
     Long hash=VideoPrint.hashArgb(px,w,h);
     if(hash!=null)out.add(t,hash);
    }finally{frame.recycle();}
   }
  }finally{r.release();}
 }
}
