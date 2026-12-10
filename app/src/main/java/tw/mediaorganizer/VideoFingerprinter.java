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
 /** 逐格解碼最多花多久；超過就把剩下的部分改成只解碼關鍵影格。 */
 static final long SEQUENTIAL_MAX_MS=60_000;
 /** 備援方式（MediaMetadataRetriever）最多花多久、取幾張。 */
 static final long RETRIEVER_MAX_MS=30_000;static final int RETRIEVER_MAX_FRAMES=150;
 private static final long TIMEOUT_US=10_000;
 /** 連續這麼多輪（每輪最多約 20 毫秒）沒有任何進度就視為解碼器卡住。 */
 private static final int STALL_LIMIT=500;

 private final Context context;
 private final Check check;
 private final Progress progress;
 private long lastReport;
 /** 最後一次使用的取樣方式，供除錯與測試記錄。 */
 String lastMode="";
 /** 系統解碼器失敗、改用備援方式時的錯誤摘要。 */
 String lastError="";

 VideoFingerprinter(Context c,Check k,Progress p){context=c;check=k;progress=p;}

 /** 取樣間隔：5 分鐘內每秒一張，30 分鐘內每 2 秒一張，更長的影片最多約 1200 張。 */
 static long gapUs(long durationUs){
  if(durationUs<=5*60_000_000L)return 1_000_000L;
  if(durationUs<=30*60_000_000L)return 2_000_000L;
  return Math.max(3_000_000L,durationUs/1200);
 }
 private void report(String stage,long posUs,long durationUs){
  if(progress==null||durationUs<=0)return;
  long now=System.currentTimeMillis();
  if(now-lastReport<500)return;
  lastReport=now;
  progress.update(stage,(int)Math.max(0,Math.min(99,posUs*100/durationUs)));
 }

 VideoPrint.Print extract(Uri uri,long durationMs)throws InterruptedException{
  try{
   VideoPrint.Print p=extractWithCodec(uri,durationMs);
   if(p!=null&&p.size()>0)return p;
   lastError="解碼器沒有輸出可用畫面 ("+lastMode+")";
  }catch(InterruptedException e){throw e;}
  catch(Exception|LinkageError e){lastError=e.getClass().getSimpleName()+": "+e.getMessage()+" ("+lastMode+")";}
  try{return extractWithRetriever(uri,durationMs);}
  catch(InterruptedException e){throw e;}
  catch(Exception|LinkageError e){return null;}
 }

 private VideoPrint.Print extractWithCodec(Uri uri,long durationMs)throws Exception{
  MediaExtractor ex=new MediaExtractor();
  MediaCodec codec=null;
  try{
   ex.setDataSource(context,uri,null);
   int track=-1;MediaFormat format=null;
   for(int i=0;i<ex.getTrackCount();i++){
    MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);
    if(mime!=null&&mime.startsWith("video/")){track=i;format=f;break;}
   }
   if(track<0)return null;
   ex.selectTrack(track);
   long durationUs=format.containsKey(MediaFormat.KEY_DURATION)?format.getLong(MediaFormat.KEY_DURATION):durationMs*1000L;
   if(durationUs<=0)durationUs=durationMs*1000L;
   long stepUs=gapUs(durationUs);

   // 1. 列出關鍵影格（間隔至少 stepUs），判斷關鍵影格密度
   List<Long> keys=new ArrayList<>();
   long t=0,prev=-1;
   while(keys.size()<MAX_FRAMES){
    check.check();
    ex.seekTo(t,MediaExtractor.SEEK_TO_NEXT_SYNC);
    long s=ex.getSampleTime();
    // 部分機型的解析器把 NEXT_SYNC 當成 PREVIOUS_SYNC：自己往後找到下一個關鍵影格
    int guard=0;
    while(s>=0&&(s<t||(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)==0)&&guard++<5000){ex.advance();s=ex.getSampleTime();}
    if(s<0||s<=prev||(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)==0)break;
    keys.add(s);prev=s;t=s+stepUs;
    if(durationUs>0&&t>durationUs)break;
   }
   if(keys.isEmpty())return null;
   double spanSec=Math.max(durationUs,keys.get(keys.size()-1))/1e6;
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
   lastMode=(keyOnly?"keyframes":"sequential")+" keys="+keys.size()+" step="+stepUs/1000+"ms "+mime+" "+(format.containsKey(MediaFormat.KEY_WIDTH)?format.getInteger(MediaFormat.KEY_WIDTH)+"x"+format.getInteger(MediaFormat.KEY_HEIGHT):"")+" "+codec.getName();
   VideoPrint.Builder out=new VideoPrint.Builder();
   if(keyOnly)decodeKeyframes(ex,codec,keys,out,durationUs);
   else{
    // 逐格解碼有時間上限；超過就把剩下的部分改成只解碼關鍵影格
    long budgetMs=Math.min(SEQUENTIAL_MAX_MS,15_000+durationUs/1000/40);
    long reached=decodeSequential(ex,codec,stepUs,out,System.currentTimeMillis()+budgetMs,durationUs);
    if(reached>=0){
     codec.flush();
     List<Long> rest=new ArrayList<>();for(long k:keys)if(k>reached)rest.add(k);
     lastMode+=" +keyframes-from="+reached/1000+"ms";
     decodeKeyframes(ex,codec,rest,out,durationUs);
    }
   }
   return out.build();
  }finally{
   if(codec!=null){try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}
   ex.release();
  }
 }

 /** 只把關鍵影格送進解碼器。關鍵影格可獨立解碼，不需要中間的畫面。 */
 private void decodeKeyframes(MediaExtractor ex,MediaCodec codec,List<Long> keys,VideoPrint.Builder out,long durationUs)throws Exception{
  MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
  int next=0,stall=0;boolean inputDone=false;
  while(true){
   check.check();
   if(++stall>STALL_LIMIT){if(inputDone)return;throw new IllegalStateException("decoder stalled");}
   if(!inputDone){
    int in=codec.dequeueInputBuffer(TIMEOUT_US);
    if(in>=0){
     stall=0;
     if(next>=keys.size()){codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
     else{
      long key=keys.get(next++);
      report("關鍵影格",key,durationUs);
      ex.seekTo(key,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
      ByteBuffer buf=codec.getInputBuffer(in);
      int size=ex.readSampleData(buf,0);
      if(size<0){codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
      else codec.queueInputBuffer(in,0,size,ex.getSampleTime(),0);
     }
    }
   }
   int o=codec.dequeueOutputBuffer(info,TIMEOUT_US);
   if(o>=0){
    stall=0;
    boolean eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
    if(info.size>0||!eos)hashOutput(codec,o,info.presentationTimeUs,out);
    codec.releaseOutputBuffer(o,false);
    if(eos)return;
   }
  }
 }

 /**
  * 逐格解碼（關鍵影格稀疏時），每 stepUs 取一張計算指紋，其餘畫面直接丟棄。
  * @return 正常解完回傳 -1；超過時間預算時回傳已解到的時間（微秒）
  */
 private long decodeSequential(MediaExtractor ex,MediaCodec codec,long stepUs,VideoPrint.Builder out,long deadline,long durationUs)throws Exception{
  ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
  MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
  long nextUs=0,lastPts=0;int stall=0;boolean inputDone=false;
  while(true){
   check.check();
   if(++stall>STALL_LIMIT){if(inputDone)return -1;throw new IllegalStateException("decoder stalled");}
   if(System.currentTimeMillis()>deadline)return lastPts;
   if(!inputDone){
    int in=codec.dequeueInputBuffer(TIMEOUT_US);
    if(in>=0){
     stall=0;
     ByteBuffer buf=codec.getInputBuffer(in);
     int size=ex.readSampleData(buf,0);
     if(size<0){codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
     else{codec.queueInputBuffer(in,0,size,ex.getSampleTime(),0);ex.advance();}
    }
   }
   int o=codec.dequeueOutputBuffer(info,TIMEOUT_US);
   if(o>=0){
    stall=0;
    boolean eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
    long pts=info.presentationTimeUs;
    if((info.size>0||!eos)&&pts>=nextUs){
     hashOutput(codec,o,pts,out);
     nextUs=(pts/stepUs+1)*stepUs;
    }
    if(!eos){lastPts=Math.max(lastPts,pts);report("逐格",pts,durationUs);}
    codec.releaseOutputBuffer(o,false);
    if(eos)return -1;
   }
  }
 }

 private static void hashOutput(MediaCodec codec,int index,long ptsUs,VideoPrint.Builder out){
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
   Long hash=VideoPrint.hashLuma(buf,offset,w,h,plane.getRowStride(),plane.getPixelStride());
   if(hash!=null)out.add(ptsUs/1000,hash);
  }finally{image.close();}
 }

 /** 備援：系統解碼器無法使用時，用 MediaMetadataRetriever 每 2 秒取一張關鍵影格。 */
 private VideoPrint.Print extractWithRetriever(Uri uri,long durationMs)throws Exception{
  lastMode="retriever";
  MediaMetadataRetriever r=new MediaMetadataRetriever();
  try{
   r.setDataSource(context,uri);
   long stepMs=Math.max(2000,durationMs/RETRIEVER_MAX_FRAMES);
   long deadline=System.currentTimeMillis()+RETRIEVER_MAX_MS;
   VideoPrint.Builder out=new VideoPrint.Builder();
   long last=Long.MIN_VALUE;int[] px=null;
   for(long t=0;t<durationMs&&System.currentTimeMillis()<deadline;t+=stepMs){
    check.check();
    report("相容模式",t*1000,durationMs*1000);
    Bitmap frame=r.getScaledFrameAtTime(t*1000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,192,192);
    if(frame==null)continue;
    try{
     int w=frame.getWidth(),h=frame.getHeight();
     if(px==null||px.length<w*h)px=new int[w*h];
     frame.getPixels(px,0,w,0,0,w,h);
     Long hash=VideoPrint.hashArgb(px,w,h);
     // 關鍵影格稀疏時同一張畫面會重複出現，只保留一次
     if(hash!=null&&hash!=last){out.add(t,hash);last=hash;}
    }finally{frame.recycle();}
   }
   return out.build();
  }finally{r.release();}
 }
}
