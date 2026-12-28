package tw.mediaorganizer;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;
import java.security.*;
import java.util.*;

final class Scanner {
 static final class Item {
  Uri uri;String name,mime,path;long size,duration,modified;int width,height;boolean video;File thumb;Similarity.Signature[] signatures;VideoPrint.Print print;List<FaceEngine.FaceSample> faces=new ArrayList<>();boolean removed;
 }
 static final class Group {
  String title;
  final List<Item> items=new ArrayList<>();
  float[] person;File face;
  /** 同一組在不同次快照之間的身分，介面用來記住展開狀態。 */
  Object key=new Object();
  /** 影片共用片段：{內容整支被包含的影片, 包含它的影片}。 */
  final List<Item[]> inside=new ArrayList<>();
  private final Set<Item> members=new HashSet<>();
  Group(String t){title=t;}
  synchronized void addItem(Item item){if(members.add(item))items.add(item);}
  synchronized Group snapshot(){
   Group g=new Group(title);
   g.items.addAll(items);
   g.person=person;
   g.face=face;g.key=key;g.inside.addAll(inside);
   return g;
  }
 }
 static final class Result {
  final List<Item> all=new ArrayList<>();
  final List<Group> exact=new ArrayList<>(),similar=new ArrayList<>(),people=new ArrayList<>(),partial=new ArrayList<>();
  int unreadable,faceFailures;String faceError="",videoError="";
  /** 沿用上次分析、不必重新解碼的檔案數。 */
  int reused;
  /** 影片取樣的支數與總耗時（毫秒），顯示在完成摘要，方便判斷速度。 */
  int videoPrints;long videoPrintMs;
  synchronized Result snapshot(){
   Result copy=new Result();
   copy.all.addAll(all);
   for(Group g:exact)copy.exact.add(g.snapshot());
   for(Group g:similar)copy.similar.add(g.snapshot());
   for(Group g:people)copy.people.add(g.snapshot());
   for(Group g:partial)copy.partial.add(g.snapshot());
   copy.unreadable=unreadable;
   copy.faceFailures=faceFailures;
   copy.faceError=faceError;copy.videoError=videoError;copy.reused=reused;
   copy.videoPrints=videoPrints;copy.videoPrintMs=videoPrintMs;
   return copy;
  }
 }
 interface Progress {
  void report(String s);
  /** 進入新階段：一定要顯示，不受更新頻率限制。 */
  void phase(String s);
  boolean cancelled();void onPartialResult(Result partial);}
 final Context context;final Progress progress;final boolean people;final int bits;final double faceThreshold;final Set<String> sourceFilters;final int mediaType;
 Scanner(Context c,Progress p,boolean f,int b,double t,Set<String> srcs,int m){context=c;progress=p;people=f;bits=b;faceThreshold=t;sourceFilters=srcs!=null?srcs:Collections.emptySet();mediaType=m;}
 private void check(Result result)throws InterruptedException{if(progress!=null&&(progress.cancelled()||Thread.currentThread().isInterrupted())){progress.onPartialResult(result.snapshot());throw new InterruptedException();}}
 Result run()throws Exception{
  Result result=new Result();
  if(mediaType!=2)query(result,false);
  if(mediaType!=1)query(result,true);
  check(result);
  long scanStart=System.currentTimeMillis();
  int videoCount=0;synchronized(result){for(Item it:result.all)if(it.video)videoCount++;}
  DiagLog.log("掃描開始 · 檔案 "+result.all.size()+"（照片 "+(result.all.size()-videoCount)+"、影片 "+videoCount+"）· 人物="+people+" 相似度位元="+bits+" 類型="+mediaType+" 來源篩選="+sourceFilters.size());
  publish(result,true);
  File thumbs=thumbDir(context);thumbs.mkdirs();
  try(AnalysisCache c=new AnalysisCache(cacheFile(context))){
   cache=c;
   DiagLog.log("沿用快取 · 已有 "+c.loaded+" 筆");
   return analyzeAll(result,scanStart);
  }
 }
 static File thumbDir(Context c){return new File(c.getFilesDir(),"thumbs");}
 static File cacheFile(Context c){return new File(c.getFilesDir(),"analysis-cache.bin");}
 private AnalysisCache cache;
 private long lastPublish,publishCost;
 /** 把目前結果送到畫面。每次都要複製整份結果，所以平時最多每秒一次，結果越大間隔越長。 */
 private void publish(Result result,boolean force){
  if(progress==null)return;
  long now=System.currentTimeMillis();
  if(!force&&now-lastPublish<Math.max(1000,publishCost*20))return;
  progress.onPartialResult(result.snapshot());
  lastPublish=System.currentTimeMillis();publishCost=lastPublish-now;
 }
 /** 取得這個檔案的快取紀錄；沒有或檔案改過時建立新的。 */
 private AnalysisCache.Entry entry(Item item){
  AnalysisCache.Entry e=cache.get(item.uri.toString(),item.size,item.modified);
  if(e==null){e=new AnalysisCache.Entry();e.uri=item.uri.toString();e.size=item.size;e.modified=item.modified;}
  return e;
 }
 private Result analyzeAll(Result result,long scanStart)throws Exception{
  Map<String,List<Item>> sizes=new HashMap<>();
  synchronized(result){for(Item item:result.all)sizes.computeIfAbsent((item.video?"v":"p")+item.size,k->new ArrayList<>()).add(item);}
  if(progress!=null)progress.phase("檔案雜湊核對中…");
  Map<String,Group> hashes=new LinkedHashMap<>();int i=0;
  for(List<Item> candidates:sizes.values())if(candidates.size()>1)for(Item item:candidates){
   check(result);progress.report("檔案雜湊核對 · "+(++i)+" 個候選");
   try{
    AnalysisCache.Entry e=entry(item);
    if(e.sha==null){e.sha=sha(item.uri,result);cache.put(e);}
    String hash=e.sha;
    Group group=hashes.computeIfAbsent((item.video?"v":"p")+hash,k->new Group("完全重複 · SHA-256"));
    group.addItem(item);
    synchronized(result){if(group.items.size()==2)result.exact.add(group);}
   }
   catch(InterruptedException e){throw e;}
   catch(IOException e){synchronized(result){result.unreadable++;}}
   publish(result,false);
  }
  publish(result,true);

  DiagLog.log("檔案雜湊核對完成 · 候選 "+i+" 個 · 耗時 "+(System.currentTimeMillis()-scanStart)+"ms");
  long analyzeStart=System.currentTimeMillis();long photoMs=0;int photos=0;
  FaceEngine engine=null;if(people)try{engine=new FaceEngine(context);}catch(Exception|LinkageError e){synchronized(result){result.faceError="人物模型無法啟動："+e.getClass().getSimpleName();}}
  List<Group> representatives=new ArrayList<>();
  List<Similarity.Signature> repSignatures=new ArrayList<>();
  List<Group> candidatePeople=new ArrayList<>();
  // 照片快、影片慢：先把照片全部分析完，照片的結果不必等影片
  List<Item> order=new ArrayList<>();
  synchronized(result){for(Item it:result.all)if(!it.video)order.add(it);for(Item it:result.all)if(it.video)order.add(it);}
  int photoCount=0;for(Item it:order)if(!it.video)photoCount++;
  final FaceEngine shared=engine;final int threads=photoThreads();
  final java.util.concurrent.atomic.AtomicLong photoWork=new java.util.concurrent.atomic.AtomicLong();
  Lookahead<Void> photoJobs=new Lookahead<>(threads,threads*3,photoCount,k->{
   Item it=order.get(k);long t=System.currentTimeMillis();
   try{analyze(it,shared,result);return null;}
   finally{long took=System.currentTimeMillis()-t;photoWork.addAndGet(took);if(took>3000)DiagLog.log("照片較慢 "+it.name+" "+took+"ms");}
  });
  try{
   int total=order.size();
   for(i=0;i<total;i++){
    check(result);Item item=order.get(i);
    label="分析 "+(i+1)+" / "+total+" · "+item.name;
    progress.report(label);
    long itemStart=System.currentTimeMillis();
    try{
     if(item.video)analyze(item,engine,result);
     else{photos++;try{photoJobs.take(()->check(result));}finally{photoMs+=System.currentTimeMillis()-itemStart;}}
     if(item.signatures!=null){
      Group found=null;
      for(int r=0;r<repSignatures.size();r++)
       if(Similarity.visual(item.signatures[0],repSignatures.get(r),bits)){found=representatives.get(r);break;}
      if(found==null){
       found=new Group("相似照片 · 畫面比對");
       representatives.add(found);repSignatures.add(item.signatures[0]);
      }
      found.addItem(item);
      synchronized(result){if(found.items.size()==2&&found.items.get(1)==item)result.similar.add(found);}
     }
     if(people){
      boolean hasFaceErr;synchronized(result){hasFaceErr=!result.faceError.isEmpty();}
      if(!hasFaceErr){
       for(FaceEngine.FaceSample f:item.faces){
        Group best=null;double score=faceThreshold;
        for(Group g:candidatePeople){
         double s=Similarity.dot(f.vector,g.person);
         if(s>=score){score=s;best=g;}
        }
        if(best==null){
         best=new Group("疑似同一人物 · 請人工確認");
         best.person=f.vector;best.face=f.thumbnail;
         candidatePeople.add(best);
        }
        int before=best.items.size();
        best.addItem(item);
        // 同一檔案可能有兩張臉都歸到這組，只有真的多一個檔案時才算成立
        synchronized(result){if(best.items.size()==2&&before==1)result.people.add(best);}
       }
      }
     }
    }catch(InterruptedException e){throw e;}
    catch(Exception e){synchronized(result){result.unreadable++;}DiagLog.error("分析 "+item.name,e);}
    publish(result,false);
   }
  }finally{photoJobs.close();if(engine!=null)engine.close();}
  DiagLog.log("分析完成 · 耗時 "+(System.currentTimeMillis()-analyzeStart)+"ms · 照片 "+photos+" 張 "+photoMs+"ms（同時 "+threads+" 張，工作量合計 "+photoWork.get()+"ms）· 影片 "+result.videoPrints+" 支取樣共 "+result.videoPrintMs+"ms · 沿用 "+result.reused+" 個 · 讀取失敗 "+result.unreadable);
  publish(result,true);
  if(mediaType!=1)try{partialVideos(result);}
  catch(InterruptedException e){throw e;}
  catch(RuntimeException|OutOfMemoryError e){
   // 其他分類的結果已經完成，不要因為影片比對失敗而整次作廢
   DiagLog.error("影片比對",e);synchronized(result){result.videoError="影片共用片段比對失敗（"+e.getClass().getSimpleName()+"），其他分類不受影響";}
  }
  publish(result,true);
  tidyCache(result);
  DiagLog.log("掃描完成 · 總耗時 "+(System.currentTimeMillis()-scanStart)+"ms · 重複 "+result.exact.size()+" 相似 "+result.similar.size()+" 影片共用 "+result.partial.size()+" 人物 "+result.people.size());
  return result.snapshot();
 }
 /** 同時分析幾張照片。留一點處理器給畫面；記憶體小的手機只用兩條。 */
 private int photoThreads(){
  android.app.ActivityManager am=(android.app.ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
  if(am!=null&&am.isLowRamDevice())return 2;
  return Math.max(2,Math.min(4,Runtime.getRuntime().availableProcessors()-1));
 }
 private static String clock(long ms){long s=ms/1000;return s>=3600?String.format(Locale.US,"%d:%02d:%02d",s/3600,s/60%60,s%60):String.format(Locale.US,"%d:%02d",s/60,s%60);}
 private static String shortName(String n){if(n==null)return "";return n.length()>18?n.substring(0,17)+"…":n;}
 /** 畫面雜湊相差幾個位元內算同一張畫面；依「相似度」設定 5/8/12 對應 8/10/12。 */
 static int partialBits(int bits){return bits<=5?8:bits<=8?10:12;}
 static final int PARTIAL_MIN_FRAMES=3,PARTIAL_BIN_MS=1000;
 /** 找出共用任何一段內容的影片（整支相同、剪掉頭尾、合輯、重新編碼都算）。檔案完全相同的已在「重複」。 */
 private void partialVideos(Result result)throws InterruptedException{
  List<Item> videos=new ArrayList<>();
  synchronized(result){for(Item item:result.all)if(item.video&&item.print!=null&&item.print.size()>0)videos.add(item);}
  if(videos.size()<2)return;
  check(result);progress.phase("比對影片共用片段 · "+videos.size()+" 支影片");
  List<VideoPrint.Print> prints=new ArrayList<>();for(Item v:videos)prints.add(v.print);
  long matchStart=System.currentTimeMillis();int frames=0;for(VideoPrint.Print p:prints)frames+=p.size();
  List<VideoPrint.Match> matches=VideoPrint.find(prints,partialBits(bits),PARTIAL_MIN_FRAMES,PARTIAL_BIN_MS,()->progress!=null&&progress.cancelled());
  check(result);
  DiagLog.log("影片比對 · "+videos.size()+" 支、"+frames+" 張畫面 · 相符 "+matches.size()+" 對 · 耗時 "+(System.currentTimeMillis()-matchStart)+"ms");
  Map<Item,Set<Group>> exact=new HashMap<>();
  synchronized(result){for(Group g:result.exact)for(Item it:g.items)exact.computeIfAbsent(it,k->new HashSet<>()).add(g);}
  int[] parent=new int[videos.size()];for(int i=0;i<parent.length;i++)parent[i]=i;
  List<VideoPrint.Match> kept=new ArrayList<>();int contained=0;
  for(VideoPrint.Match m:matches){
   Set<Group> ga=exact.get(videos.get(m.a)),gb=exact.get(videos.get(m.b));
   if(ga!=null&&gb!=null&&!Collections.disjoint(ga,gb))continue;
   kept.add(m);parent[find(parent,m.a)]=find(parent,m.b);
  }
  Map<Integer,Group> groups=new LinkedHashMap<>();Map<Group,List<String>> notes=new HashMap<>();
  for(VideoPrint.Match m:kept){
   Group g=groups.computeIfAbsent(find(parent,m.a),k->new Group(""));
   g.addItem(videos.get(m.a));g.addItem(videos.get(m.b));
   List<String> list=notes.computeIfAbsent(g,k->new ArrayList<>());
   Item va=videos.get(m.a),vb=videos.get(m.b);
   if(VideoPrint.contained(m,false,va.print,vb.print,va.duration)&&replaceable(va,vb)){g.inside.add(new Item[]{va,vb});contained++;}
   if(VideoPrint.contained(m,true,vb.print,va.print,vb.duration)&&replaceable(vb,va)){g.inside.add(new Item[]{vb,va});contained++;}
   if(list.size()<6)list.add(describe(m,va,vb));
  }
  DiagLog.log("影片分組 · "+groups.size()+" 組 · 整支包含 "+contained+" 筆");
  synchronized(result){
   for(Group g:groups.values()){
    List<String> list=notes.get(g);
    g.title="共用片段的影片 · "+g.items.size()+" 支\n"+String.join("\n",list);
    result.partial.add(g);
   }
  }
 }
 /** 內層刪掉後，外層能不能代替它：畫質不能明顯較差，內層有聲音時外層也要有。 */
 private boolean replaceable(Item inner,Item outer){
  if(!KeepRules.sharpEnough(inner,outer))return false;
  Boolean in=hasAudio(inner);if(in==null)return false;
  return !in||Boolean.TRUE.equals(hasAudio(outer));
 }
 private final Map<Item,Boolean> audio=new HashMap<>();
 /** @return 讀不到時為 null */
 private Boolean hasAudio(Item item){
  if(audio.containsKey(item))return audio.get(item);
  Boolean found=null;MediaExtractor ex=new MediaExtractor();
  try{
   ex.setDataSource(context,item.uri,null);found=false;
   for(int i=0;i<ex.getTrackCount();i++){String mime=ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);if(mime!=null&&mime.startsWith("audio/"))found=true;}
  }catch(Exception e){DiagLog.error("讀取音軌 "+item.name,e);}finally{ex.release();}
  audio.put(item,found);return found;
 }
 /** 例：甲 1:10–1:19 ≈ 乙 0:10–0:19；另 2 段（左右翻轉）· 約佔前者 8%、後者 40% */
 private static String describe(VideoPrint.Match m,Item a,Item b){
  int step=Math.max(VideoPrint.stepMs(a.print),VideoPrint.stepMs(b.print));
  String s=shortName(a.name)+" "+clock(m.startA)+"–"+clock(m.endA)+" ≈ "+shortName(b.name)+" "+clock(m.startB)+"–"+clock(m.endB);
  for(int i=1;i<m.segments.size()&&i<3;i++){VideoPrint.Segment g=m.segments.get(i);s+="；"+clock(g.startA)+"–"+clock(g.endA)+" ≈ "+clock(g.startB)+"–"+clock(g.endB);}
  if(m.segments.size()>3)s+="；另 "+(m.segments.size()-3)+" 段";
  if(m.mirrored)s+="（左右翻轉）";
  return s+" · 約佔前者 "+share(m,false,step,a.duration)+"%、後者 "+share(m,true,step,b.duration)+"%";
 }
 private static long share(VideoPrint.Match m,boolean ofB,int step,long duration){return duration<=0?0:Math.max(1,Math.min(100,VideoPrint.covered(m,ofB,step/2,duration)*100/duration));}
 /** 掃描完成後整理快取：看過整個相簿時移除已刪除的檔案，並清掉沒人用的縮圖。 */
 private void tidyCache(Result result){
  try{
   Set<String> keep=null;
   if(sawEverything()){keep=new HashSet<>();synchronized(result){for(Item it:result.all)keep.add(it.uri.toString());}}
   cache.compact(keep);
   Set<String> used=cache.thumbNames();
   synchronized(result){for(Item it:result.all)if(it.thumb!=null)used.add(it.thumb.getName());for(Group g:result.people)if(g.face!=null)used.add(g.face.getName());}
   File[] files=thumbDir(context).listFiles();int removed=0;
   if(files!=null)for(File f:files)if(!used.contains(f.getName())&&f.delete())removed++;
   DiagLog.log("快取整理 · 保留 "+cache.size()+" 筆 · 清掉舊縮圖 "+removed+" 個");
  }catch(IOException|RuntimeException e){DiagLog.error("快取整理",e);}
 }
 /** 這次有沒有看到整個相簿。只看到一部分時（篩選、部分授權、查詢失敗），沒看到的檔案不代表已刪除。 */
 private boolean queryFailed;
 private boolean sawEverything(){
  if(mediaType!=0||!sourceFilters.isEmpty()||queryFailed)return false;
  String[] needed=android.os.Build.VERSION.SDK_INT>=33?new String[]{"android.permission.READ_MEDIA_IMAGES","android.permission.READ_MEDIA_VIDEO"}:new String[]{"android.permission.READ_EXTERNAL_STORAGE"};
  for(String p:needed)if(context.checkSelfPermission(p)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return false;
  return true;
 }
 private static int find(int[] p,int x){while(p[x]!=x){p[x]=p[p[x]];x=p[x];}return x;}
 private void query(Result result,boolean video)throws InterruptedException{
  Uri base=video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
  String[] columns={"_id","_display_name","mime_type","_size","relative_path","date_modified","width","height",video?"duration":"_id"};
  StringBuilder selection=new StringBuilder("_size > 0");
  List<String> selectionArgsList=new ArrayList<>();
  if(!sourceFilters.isEmpty()){
   selection.append(" AND (");
   int idx=0;
   for(String src:sourceFilters){
    if(idx>0)selection.append(" OR ");
    selection.append("relative_path LIKE ? ESCAPE '\\'");
    selectionArgsList.add(Similarity.escapeLike(src)+"%");
    idx++;
   }
   selection.append(")");
  }
  String[] selectionArgs=selectionArgsList.isEmpty()?null:selectionArgsList.toArray(new String[0]);
  try(Cursor cursor=context.getContentResolver().query(base,columns,selection.toString(),selectionArgs,"date_added DESC")){
   if(cursor==null){queryFailed=true;return;}while(cursor.moveToNext()){check(result);Item item=new Item();item.uri=ContentUris.withAppendedId(base,cursor.getLong(0));item.name=cursor.getString(1);item.mime=cursor.getString(2);item.size=cursor.getLong(3);item.path=cursor.getString(4);item.modified=cursor.getLong(5);item.width=cursor.getInt(6);item.height=cursor.getInt(7);item.video=video;item.duration=video?cursor.getLong(8):0;synchronized(result){result.all.add(item);}}
  }catch(SecurityException e){queryFailed=true;progress.report((video?"影片":"圖片")+"讀取權限不足");}
 }
 private String sha(Uri uri,Result result)throws IOException,InterruptedException,NoSuchAlgorithmException{
  MessageDigest digest=MessageDigest.getInstance("SHA-256");try(InputStream in=context.getContentResolver().openInputStream(uri)){
   if(in==null)throw new IOException();byte[] buffer=new byte[262144];int count;while((count=in.read(buffer))!=-1){check(result);digest.update(buffer,0,count);}}
  StringBuilder s=new StringBuilder();for(byte b:digest.digest())s.append(String.format(Locale.US,"%02x",b&255));return s.toString();
 }
 private String label="";
 private void analyze(Item item,FaceEngine engine,Result result)throws Exception{
  AnalysisCache.Entry e=entry(item);
  // 縮圖被清掉時重做；人臉取樣和「相似程度」設定無關，改設定不必重做
  boolean thumbOk=e.thumb!=null&&new File(e.thumb).exists(),facesOk=engine==null||e.faceThreshold>=faceThreshold;
  boolean changed=item.video?analyzeVideo(item,e,thumbOk,facesOk,engine,result):analyzePhoto(item,e,thumbOk,facesOk,engine,result);
  if(changed)cache.put(e);else synchronized(result){result.reused++;}
  item.thumb=e.thumb==null?null:new File(e.thumb);
  if(engine!=null&&item.faces.isEmpty())for(int k=0;k<e.faces.size();k++){
   FaceEngine.FaceSample f=new FaceEngine.FaceSample(e.faces.get(k),null);
   if(e.faceThumbs.get(k)!=null)f.thumbnail=new File(e.faceThumbs.get(k));
   item.faces.add(f);
  }
  // 依目前的設定，把同一檔案裡視為同一人的臉合併
  List<float[]> vectors=new ArrayList<>();for(FaceEngine.FaceSample f:item.faces)vectors.add(f.vector);
  List<FaceEngine.FaceSample> kept=new ArrayList<>();for(int k:Similarity.distinct(vectors,faceThreshold,8))kept.add(item.faces.get(k));
  item.faces=kept;
 }
 /** 存進快取的人臉一律用最嚴格的設定（0.72）區分，放寬時再合併即可。 */
 static final double STORE_THRESHOLD=.72;private static final int STORE_FACES=16;
 /** 把這次取到的人臉記到快取；過程有失敗就不記，下次再試。 */
 private void rememberFaces(Item item,AnalysisCache.Entry e,boolean ok){
  if(!ok)return;
  e.faceThreshold=STORE_THRESHOLD;e.faces.clear();e.faceThumbs.clear();
  for(FaceEngine.FaceSample f:item.faces){e.faces.add(f.vector);e.faceThumbs.add(f.thumbnail==null?null:f.thumbnail.getPath());}
 }
 /** @return 有重新分析時為 true */
 private boolean analyzePhoto(Item item,AnalysisCache.Entry e,boolean thumbOk,boolean facesOk,FaceEngine engine,Result result)throws Exception{
  boolean fresh=e.photo==null||!thumbOk||!facesOk;
  if(fresh){
   Bitmap bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(),item.uri),(decoder,info,source)->{int w=info.getSize().getWidth(),h=info.getSize().getHeight();float scale=Math.min(1f,640f/Math.max(w,h));decoder.setTargetSize(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);});
   try{
    if(!thumbOk)e.thumb=writeThumb(bitmap,"photo").getPath();
    Similarity.Signature g=signature(bitmap);
    e.photoHash=g.hash;e.photo=new double[]{g.r,g.g,g.b,g.variance,g.aspect};
    if(!facesOk)rememberFaces(item,e,faces(item,bitmap,engine,result));
   }finally{bitmap.recycle();}
  }
  item.signatures=new Similarity.Signature[]{new Similarity.Signature(e.photoHash,e.photo[0],e.photo[1],e.photo[2],e.photo[3],e.photo[4])};
  return fresh;
 }
 private boolean analyzeVideo(Item item,AnalysisCache.Entry e,boolean thumbOk,boolean facesOk,FaceEngine engine,Result result)throws Exception{
  if(item.duration<=0)item.duration=e.duration;
  // 上次沒取完整的影片再給一次機會，之後就沿用，避免每次掃描都卡在同一支
  boolean printOk=e.duration>0&&(e.degradedTries==0?e.print!=null:e.degradedTries>=2);
  if(thumbOk&&facesOk&&printOk){item.print=e.print;return false;}
  long t0=System.currentTimeMillis();
  // 縮圖優先用系統已快取的媒體縮圖，最快
  if(!thumbOk){e.thumb=null;try{Bitmap t=context.getContentResolver().loadThumbnail(item.uri,new android.util.Size(320,320),null);try{e.thumb=writeThumb(t,"video").getPath();}finally{t.recycle();}}catch(Exception x){/* 下面改用影片畫面 */}}
  long tThumb=System.currentTimeMillis()-t0;
  int samples=!facesOk?7:e.thumb==null?1:0;
  if(item.duration<=0||samples>0){
   MediaMetadataRetriever retriever=new MediaMetadataRetriever();try{
    retriever.setDataSource(context,item.uri);
    if(item.duration<=0){String duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);if(duration!=null)item.duration=Long.parseLong(duration);}
    if(item.duration<=0)throw new IOException("影片時長不可讀");
    boolean ok=true;
    for(int n=0;n<samples;n++){
     check(result);long time=(long)(item.duration*1000*(n+.5)/samples);
     if(samples>1)progress.report(label+" · 人物取樣 "+(n+1)+"/"+samples);
     Bitmap frame=retriever.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,640,640);
     if(frame!=null){try{if(e.thumb==null)e.thumb=writeThumb(frame,"video").getPath();if(!facesOk)ok&=faces(item,frame,engine,result);}finally{frame.recycle();}}
    }
    if(!facesOk)rememberFaces(item,e,ok);
   }finally{retriever.release();}
  }
  e.duration=item.duration;
  long tFrames=System.currentTimeMillis()-t0-tThumb;
  if(printOk){item.print=e.print;return true;}
  // 取樣可能很久：先把縮圖和人臉存起來，中斷也不必重做
  cache.put(e);
  long started=System.currentTimeMillis();
  final String base=label;
  VideoFingerprinter printer=new VideoFingerprinter(context,()->check(result),(stage,pct)->progress.report(base+" · 影片取樣 "+pct+"%（"+stage+"）"));
  VideoPrint.Print print=printer.extract(item.uri,item.duration);
  // 重試的結果比上次差時留用上次的
  if(print!=null&&(e.print==null||!printer.degraded||print.size()>=e.print.size()))e.print=print;
  e.degradedTries=printer.degraded||print==null?e.degradedTries+1:0;
  item.print=e.print;
  synchronized(result){result.videoPrints++;result.videoPrintMs+=System.currentTimeMillis()-started;}
  DiagLog.log(String.format(Locale.US,"影片 %s · %.1fMB · %.0f秒 · 縮圖 %dms · 人物取樣 %d張 %dms · 指紋 %s · %d張 %dms%s%s",
   item.name,item.size/1048576.0,item.duration/1000.0,tThumb,samples,tFrames,printer.lastMode,print==null?0:print.size(),System.currentTimeMillis()-started,
   printer.degraded?" · 不完整":"",printer.lastError.isEmpty()?"":" · 解碼器錯誤 "+printer.lastError));
  return true;
 }
 /** @return 分析過程沒有失敗 */
 private boolean faces(Item item,Bitmap bitmap,FaceEngine engine,Result result){
  if(engine==null||item.faces.size()>=STORE_FACES)return true;
  try{for(FaceEngine.FaceSample sample:engine.extract(bitmap)){
   boolean duplicate=false;for(FaceEngine.FaceSample old:item.faces)if(Similarity.dot(old.vector,sample.vector)>=STORE_THRESHOLD){duplicate=true;break;}
   if(duplicate||item.faces.size()>=STORE_FACES)sample.crop.recycle();else {sample.thumbnail=writeThumb(sample.crop,"face-sample");sample.crop.recycle();sample.crop=null;item.faces.add(sample);}
  }return true;}catch(Exception e){synchronized(result){result.faceFailures++;}return false;}
 }
 private File writeThumb(Bitmap bitmap,String prefix)throws IOException{
  File directory=thumbDir(context);File file=new File(directory,prefix+UUID.randomUUID()+".jpg");
  float scale=Math.min(1f,220f/Math.max(bitmap.getWidth(),bitmap.getHeight()));Bitmap thumb=Bitmap.createScaledBitmap(bitmap,Math.max(1,(int)(bitmap.getWidth()*scale)),Math.max(1,(int)(bitmap.getHeight()*scale)),true);
  try(OutputStream out=new FileOutputStream(file)){thumb.compress(Bitmap.CompressFormat.JPEG,80,out);}finally{if(thumb!=bitmap)thumb.recycle();}return file;
 }
 private Similarity.Signature signature(Bitmap bitmap){
  Bitmap tiny=Bitmap.createScaledBitmap(bitmap,9,8,true);int[] p=new int[72];tiny.getPixels(p,0,9,0,0,9,8);if(tiny!=bitmap)tiny.recycle();
  long hash=0;double r=0,g=0,b=0,sum=0,sq=0;for(int y=0;y<8;y++)for(int x=0;x<9;x++){int c=p[y*9+x];r+=Color.red(c);g+=Color.green(c);b+=Color.blue(c);double gray=.299*Color.red(c)+.587*Color.green(c)+.114*Color.blue(c);sum+=gray;sq+=gray*gray;if(x<8){int d=p[y*9+x+1];double next=.299*Color.red(d)+.587*Color.green(d)+.114*Color.blue(d);if(gray>next)hash|=1L<<(y*8+x);}}
  return new Similarity.Signature(hash,r/72,g/72,b/72,sq/72-Math.pow(sum/72,2),(double)bitmap.getWidth()/bitmap.getHeight());
 }
}
