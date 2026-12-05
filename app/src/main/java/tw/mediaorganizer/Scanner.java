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
  Uri uri;String name,mime,path;long size,duration;boolean video;File thumb;Similarity.Signature[] signatures,dense;List<FaceEngine.FaceSample> faces=new ArrayList<>();boolean removed;
 }
 static final class Group {
  String title;
  final List<Item> items=new ArrayList<>();
  float[] person;File face;
  Group(String t){title=t;}
  synchronized void addItem(Item item){if(!items.contains(item))items.add(item);}
  synchronized Group snapshot(){
   Group g=new Group(title);
   g.items.addAll(items);
   g.person=person!=null?person.clone():null;
   g.face=face;
   return g;
  }
 }
 static final class Result {
  final List<Item> all=new ArrayList<>();
  final List<Group> exact=new ArrayList<>(),similar=new ArrayList<>(),people=new ArrayList<>(),partial=new ArrayList<>();
  int unreadable,faceFailures;String faceError="";
  synchronized Result snapshot(){
   Result copy=new Result();
   copy.all.addAll(all);
   for(Group g:exact)copy.exact.add(g.snapshot());
   for(Group g:similar)copy.similar.add(g.snapshot());
   for(Group g:people)copy.people.add(g.snapshot());
   for(Group g:partial)copy.partial.add(g.snapshot());
   copy.unreadable=unreadable;
   copy.faceFailures=faceFailures;
   copy.faceError=faceError;
   return copy;
  }
 }
 interface Progress {void report(String s);boolean cancelled();void onPartialResult(Result partial);}
 final Context context;final Progress progress;final boolean people;final int bits;final double faceThreshold;final Set<String> sourceFilters;final int mediaType;final long generation;
 Scanner(Context c,Progress p,boolean f,int b,double t,Set<String> srcs,int m,long gen){context=c;progress=p;people=f;bits=b;faceThreshold=t;sourceFilters=srcs!=null?srcs:Collections.emptySet();mediaType=m;generation=gen;}
 private void check(Result result)throws InterruptedException{if(progress!=null&&(progress.cancelled()||Thread.currentThread().isInterrupted())){progress.onPartialResult(result.snapshot());throw new InterruptedException();}}
 Result run()throws Exception{
  Result result=new Result();
  if(mediaType!=2)query(result,false);
  if(mediaType!=1)query(result,true);
  check(result);
  if(progress!=null)progress.onPartialResult(result.snapshot());
  Map<String,List<Item>> sizes=new HashMap<>();
  synchronized(result){for(Item item:result.all)sizes.computeIfAbsent((item.video?"v":"p")+item.size,k->new ArrayList<>()).add(item);}
  Map<String,Group> hashes=new LinkedHashMap<>();int i=0;
  for(List<Item> candidates:sizes.values())if(candidates.size()>1)for(Item item:candidates){
   check(result);progress.report("檔案雜湊核對 · "+(++i)+" 個候選");
   try{
    String hash=sha(item.uri,result);
    Group group=hashes.computeIfAbsent((item.video?"v":"p")+hash,k->new Group("完全重複 · SHA-256"));
    group.addItem(item);
    boolean newGroup=false;
    synchronized(result){if(group.items.size()==2){result.exact.add(group);newGroup=true;}}
    if(newGroup&&progress!=null)progress.onPartialResult(result.snapshot());
   }
   catch(InterruptedException e){throw e;}
   catch(IOException e){synchronized(result){result.unreadable++;}}
   if(i%5==0&&progress!=null)progress.onPartialResult(result.snapshot());
  }
  if(progress!=null)progress.onPartialResult(result.snapshot());

  FaceEngine engine=null;if(people)try{engine=new FaceEngine(context);}catch(Exception|LinkageError e){synchronized(result){result.faceError="人物模型無法啟動："+e.getClass().getSimpleName();}}
  List<Group> representatives=new ArrayList<>();
  List<Group> candidatePeople=new ArrayList<>();
  try{
   int total;synchronized(result){total=result.all.size();}
   for(i=0;i<total;i++){
    check(result);Item item;synchronized(result){item=result.all.get(i);}
    progress.report("分析 "+(i+1)+" / "+total+" · "+item.name);
    try{
     analyze(item,engine,result);
     if(item.signatures!=null){
      Group found=null;
      for(Group g:representatives){
       Item other;synchronized(g){other=g.items.get(0);}
       if(item.video!=other.video)continue;
       boolean same=item.video?Similarity.video(item.signatures,other.signatures,bits):Similarity.visual(item.signatures[0],other.signatures[0],bits);
       if(same){found=g;break;}
      }
      if(found==null){
       found=new Group(item.video?"相似影片 · 多畫面比對":"相似照片 · 畫面比對");
       representatives.add(found);
      }
      found.addItem(item);
      boolean newSimilar=false;
      synchronized(result){if(found.items.size()==2){result.similar.add(found);newSimilar=true;}}
      if(newSimilar&&progress!=null)progress.onPartialResult(result.snapshot());
     }
     if(people){
      boolean hasFaceErr;synchronized(result){hasFaceErr=!result.faceError.isEmpty();}
      if(!hasFaceErr){
       for(FaceEngine.FaceSample f:item.faces){
        Group best=null;double score=faceThreshold;
        for(Group g:candidatePeople){
         double s=Similarity.cosine(f.vector,g.person);
         if(s>=score){score=s;best=g;}
        }
        if(best==null){
         best=new Group("疑似同一人物 · 請人工確認");
         best.person=f.vector;best.face=f.thumbnail;
         candidatePeople.add(best);
        }
        best.addItem(item);
        boolean newPerson=false;
        synchronized(result){if(best.items.size()==2&&!result.people.contains(best)){result.people.add(best);newPerson=true;}}
        if(newPerson&&progress!=null)progress.onPartialResult(result.snapshot());
       }
      }
     }
    }catch(InterruptedException e){throw e;}
    catch(Exception e){synchronized(result){result.unreadable++;}}
    if(i%5==0&&progress!=null)progress.onPartialResult(result.snapshot());
   }
  }finally{if(engine!=null)engine.close();}
  if(progress!=null)progress.onPartialResult(result.snapshot());
  if(mediaType!=1)partialVideos(result);
  if(progress!=null)progress.onPartialResult(result.snapshot());
  return result.snapshot();
 }
 static final long STEP_MS=3000,MIN_PARTIAL_MS=15000;static final int MAX_DENSE=2400,MIN_FRAMES=(int)(MIN_PARTIAL_MS/STEP_MS);
 private static String clock(long ms){long s=ms/1000;return s>=3600?String.format(Locale.US,"%d:%02d:%02d",s/3600,s/60%60,s%60):String.format(Locale.US,"%d:%02d",s/60,s%60);}
 private static String shortName(String n){if(n==null)return "";return n.length()>18?n.substring(0,17)+"…":n;}
 /** 找出只有一段連續內容重複的影片（整支相同／相似的已在其他分類）。 */
 private void partialVideos(Result result)throws InterruptedException{
  List<Item> videos=new ArrayList<>();
  synchronized(result){for(Item item:result.all)if(item.video&&item.dense!=null)videos.add(item);}
  Map<Item,Set<Group>> together=new HashMap<>();
  synchronized(result){for(List<Group> list:Arrays.asList(result.exact,result.similar))for(Group g:list)for(Item it:g.items)together.computeIfAbsent(it,k->new HashSet<>()).add(g);}
  Map<Item,Group> owner=new HashMap<>();Map<Group,List<String>> notes=new HashMap<>();
  for(int x=0;x<videos.size();x++){
   check(result);progress.report("部分重複比對 · "+(x+1)+" / "+videos.size());
   Item a=videos.get(x);
   for(int y=x+1;y<videos.size();y++){
    Item b=videos.get(y);
    Set<Group> ga=together.get(a),gb=together.get(b);
    if(ga!=null&&gb!=null&&!Collections.disjoint(ga,gb))continue;
    Similarity.Segment seg=Similarity.partial(a.dense,b.dense,bits,MIN_FRAMES);
    if(seg==null)continue;
    Group g=owner.get(a),h=owner.get(b);
    if(g==null)g=h;
    if(g==null){g=new Group("");}
    else if(h!=null&&h!=g){synchronized(result){for(Item it:h.items){g.addItem(it);owner.put(it,g);}result.partial.remove(h);}notes.computeIfAbsent(g,k->new ArrayList<>()).addAll(notes.getOrDefault(h,Collections.emptyList()));}
    g.addItem(a);g.addItem(b);owner.put(a,g);owner.put(b,g);
    List<String> list=notes.computeIfAbsent(g,k->new ArrayList<>());
    if(list.size()<4)list.add(shortName(a.name)+" "+clock(seg.startA*STEP_MS)+"–"+clock((seg.startA+seg.length)*STEP_MS)+" ≈ "+shortName(b.name)+" "+clock(seg.startB*STEP_MS)+"–"+clock((seg.startB+seg.length)*STEP_MS));
    g.title="部分重複影片 · 連續片段比對\n"+String.join("\n",list);
    synchronized(result){if(!result.partial.contains(g))result.partial.add(g);}
    if(progress!=null)progress.onPartialResult(result.snapshot());
   }
  }
 }
 private void query(Result result,boolean video)throws InterruptedException{
  Uri base=video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
  String[] columns={"_id","_display_name","mime_type","_size","relative_path",video?"duration":"width"};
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
   if(cursor==null)return;while(cursor.moveToNext()){check(result);Item item=new Item();item.uri=ContentUris.withAppendedId(base,cursor.getLong(0));item.name=cursor.getString(1);item.mime=cursor.getString(2);item.size=cursor.getLong(3);item.path=cursor.getString(4);item.video=video;item.duration=video?cursor.getLong(5):0;synchronized(result){result.all.add(item);}}
  }catch(SecurityException e){progress.report((video?"影片":"圖片")+"讀取權限不足");}
 }
 private String sha(Uri uri,Result result)throws IOException,InterruptedException,NoSuchAlgorithmException{
  MessageDigest digest=MessageDigest.getInstance("SHA-256");try(InputStream in=context.getContentResolver().openInputStream(uri)){
   if(in==null)throw new IOException();byte[] buffer=new byte[262144];int count;while((count=in.read(buffer))!=-1){check(result);digest.update(buffer,0,count);}}
  StringBuilder s=new StringBuilder();for(byte b:digest.digest())s.append(String.format(Locale.US,"%02x",b&255));return s.toString();
 }
 private void analyze(Item item,FaceEngine engine,Result result)throws Exception{
  if(!item.video){Bitmap bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(),item.uri),(decoder,info,source)->{int w=info.getSize().getWidth(),h=info.getSize().getHeight();float scale=Math.min(1f,640f/Math.max(w,h));decoder.setTargetSize(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);});
   try{item.thumb=writeThumb(bitmap,"photo");item.signatures=new Similarity.Signature[]{signature(bitmap)};faces(item,bitmap,engine,result);}finally{bitmap.recycle();}
  }else{MediaMetadataRetriever retriever=new MediaMetadataRetriever();try{
   retriever.setDataSource(context,item.uri);String duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);if(duration!=null)item.duration=Long.parseLong(duration);
   if(item.duration<=0)throw new IOException("影片時長不可讀");item.signatures=new Similarity.Signature[7];
   for(int n=0;n<7;n++){check(result);long time=(long)(item.duration*1000*(n+.5)/7);Bitmap frame=retriever.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST,640,640);if(frame!=null){try{if(item.thumb==null)item.thumb=writeThumb(frame,"video");item.signatures[n]=signature(frame);faces(item,frame,engine,result);}finally{frame.recycle();}}}
   if(item.duration>=MIN_PARTIAL_MS){int count=(int)Math.min(MAX_DENSE,item.duration/STEP_MS);item.dense=new Similarity.Signature[count];
    for(int n=0;n<count;n++){check(result);Bitmap frame=retriever.getScaledFrameAtTime(n*STEP_MS*1000L,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,160,160);if(frame!=null){try{item.dense[n]=signature(frame);}finally{frame.recycle();}}}}
  }finally{retriever.release();}}
 }
 private void faces(Item item,Bitmap bitmap,FaceEngine engine,Result result){
  if(engine==null||item.faces.size()>=8)return;
  try{for(FaceEngine.FaceSample sample:engine.extract(bitmap)){
   boolean duplicate=false;for(FaceEngine.FaceSample old:item.faces)if(Similarity.cosine(old.vector,sample.vector)>=faceThreshold){duplicate=true;break;}
   if(duplicate||item.faces.size()>=8)sample.crop.recycle();else {sample.thumbnail=writeThumb(sample.crop,"face-sample");sample.crop.recycle();sample.crop=null;item.faces.add(sample);}
  }}catch(Exception e){result.faceFailures++;}
 }
 private File writeThumb(Bitmap bitmap,String prefix)throws IOException{
  File directory=new File(context.getCacheDir(),"thumbs_" + generation);directory.mkdirs();File file=new File(directory,prefix+UUID.randomUUID()+".jpg");
  float scale=Math.min(1f,220f/Math.max(bitmap.getWidth(),bitmap.getHeight()));Bitmap thumb=Bitmap.createScaledBitmap(bitmap,Math.max(1,(int)(bitmap.getWidth()*scale)),Math.max(1,(int)(bitmap.getHeight()*scale)),true);
  try(OutputStream out=new FileOutputStream(file)){thumb.compress(Bitmap.CompressFormat.JPEG,80,out);}finally{if(thumb!=bitmap)thumb.recycle();}return file;
 }
 private Similarity.Signature signature(Bitmap bitmap){
  Bitmap tiny=Bitmap.createScaledBitmap(bitmap,9,8,true);int[] p=new int[72];tiny.getPixels(p,0,9,0,0,9,8);if(tiny!=bitmap)tiny.recycle();
  long hash=0;double r=0,g=0,b=0,sum=0,sq=0;for(int y=0;y<8;y++)for(int x=0;x<9;x++){int c=p[y*9+x];r+=Color.red(c);g+=Color.green(c);b+=Color.blue(c);double gray=.299*Color.red(c)+.587*Color.green(c)+.114*Color.blue(c);sum+=gray;sq+=gray*gray;if(x<8){int d=p[y*9+x+1];double next=.299*Color.red(d)+.587*Color.green(d)+.114*Color.blue(d);if(gray>next)hash|=1L<<(y*8+x);}}
  return new Similarity.Signature(hash,r/72,g/72,b/72,sq/72-Math.pow(sum/72,2),(double)bitmap.getWidth()/bitmap.getHeight());
 }
}
