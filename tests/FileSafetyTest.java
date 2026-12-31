package tw.mediaorganizer;

import java.io.*;
import java.util.*;

/** 直接測試正式程式的保留、移動復原與垃圾桶紀錄。 */
public class FileSafetyTest {
 static int checks;
 static void check(boolean v,String l){if(!v)throw new AssertionError(l);checks++;System.out.println("PASS "+l);}
 static Scanner.Item item(int w,int h,long size,long modified){Scanner.Item i=new Scanner.Item();i.width=w;i.height=h;i.size=size;i.modified=modified;return i;}
 static Set<Scanner.Item> set(Scanner.Item... i){return new LinkedHashSet<>(Arrays.asList(i));}

 /** 模擬媒體庫：網址 → 目前位置。 */
 static final Map<String,String[]> disk=new HashMap<>();
 static void move(MoveJournal j,String op,String uri,String to,boolean succeeds)throws Exception{
  String[] at=disk.get(uri);
  j.append(new MoveJournal.Record(uri,at[0],at[1],to,at[1],op));
  if(succeeds)disk.put(uri,new String[]{to,at[1]});
 }
 static File dir()throws Exception{File d=File.createTempFile("journal","");d.delete();d.mkdirs();return d;}

 public static void main(String[] args)throws Exception{
  // ---- 保留哪一份 ----
  Scanner.Item original=item(4000,3000,5_000_000,100),chat=item(1600,1200,300_000,900),resaved=item(4000,3000,2_000_000,500);
  List<Scanner.Item> g=Arrays.asList(chat,resaved,original); // 掃描順序：新的在前
  Set<Scanner.Item> sel=set();KeepRules.selectOthers(g,sel);
  check(sel.equals(set(chat,resaved)),"best quality kept, not the newest");
  sel=set(original);KeepRules.selectOthers(g,sel);
  check(sel.equals(set(original,chat)),"manually ticked item stays ticked and another copy is kept");
  sel=set(original,chat,resaved);KeepRules.selectOthers(g,sel);
  check(!sel.contains(original)&&sel.size()==2,"fully ticked group is reduced to keep one");
  Scanner.Item older=item(100,100,10,1),newer=item(100,100,10,2);
  sel=set();KeepRules.selectOthers(Arrays.asList(newer,older),sel);
  check(sel.equals(set(newer)),"identical files keep the earliest");
  original.removed=true;sel=set();KeepRules.selectOthers(g,sel);
  check(sel.equals(set(chat)),"already deleted file cannot be the kept one");
  resaved.removed=true;sel=set();KeepRules.selectOthers(g,sel);
  check(sel.isEmpty(),"last remaining copy is never ticked");
  original.removed=resaved.removed=false;

  Scanner.Item other=item(10,10,1,1);
  List<List<Scanner.Item>> groups=Arrays.asList(Arrays.asList(chat,resaved),g,Arrays.asList(older,other));
  sel=set(chat,resaved,original,other);
  check(KeepRules.wiped(groups,sel).size()==2,"groups about to lose every copy are detected");
  KeepRules.keepOneEach(groups,sel);
  check(KeepRules.wiped(groups,sel).isEmpty()&&sel.contains(other),"keep-one leaves a copy in every group and other ticks alone");
  Scanner.Item longV=item(640,360,10,1),shortV=item(1920,1080,99,1);longV.video=shortV.video=true;longV.duration=60000;shortV.duration=20000;
  sel=set(longV,shortV);KeepRules.keepOneEach(Arrays.asList(Arrays.asList(shortV,longV)),sel);
  check(sel.equals(set(shortV)),"longer video kept");

  // 短片在長片裡：同組還有別的影片，所以整組檢查抓不到
  Scanner.Item clip=item(640,360,1,1),film=item(640,360,9,1),longer=item(640,360,20,1),twin=item(640,360,9,2),none=item(1,1,1,1);
  clip.duration=10000;film.duration=60000;longer.duration=90000;for(Scanner.Item v:Arrays.asList(clip,film,longer,twin))v.video=true;
  List<Scanner.Item[]> in=new ArrayList<>();in.add(new Scanner.Item[]{clip,film});
  List<List<Scanner.Item>> dup=Arrays.asList(Arrays.asList(film,twin)),nodup=new ArrayList<>();
  check(KeepRules.lost(in,nodup,set(clip)).isEmpty()&&KeepRules.lost(in,nodup,set(film)).isEmpty(),"deleting only one of the pair is fine");
  check(KeepRules.wiped(Arrays.asList(Arrays.asList(clip,film,none)),set(clip,film)).isEmpty()&&KeepRules.lost(in,nodup,set(clip,film)).equals(set(clip)),"clip deleted together with its container is detected");
  check(KeepRules.lost(in,dup,set(clip,film)).isEmpty()&&!KeepRules.lost(in,dup,set(clip,film,twin)).isEmpty(),"identical copy of the container keeps the content");
  in.add(new Scanner.Item[]{film,longer});
  check(KeepRules.lost(in,nodup,set(clip,film)).isEmpty(),"content kept through a longer container");
  sel=set(clip,film,longer);KeepRules.keepContainers(in,nodup,sel);
  check(KeepRules.lost(in,nodup,sel).isEmpty()&&sel.contains(clip)&&sel.size()<3,"keep-one unticks a container");
  film.removed=true;in.remove(1);
  check(KeepRules.lost(in,nodup,set(clip)).isEmpty(),"no warning for a container deleted earlier");

  // 掃描後在別的程式刪除或編輯過
  Scanner.Item x=item(4000,3000,9,1),y=item(4000,3000,9,5),z=item(4000,3000,9,7);int id=0;
  for(Scanner.Item q:Arrays.asList(x,y,z))q.uri=android.net.Uri.parse("content://p/"+id++);
  List<List<Scanner.Item>> pair=Arrays.asList(Arrays.asList(x,y)),trio=Arrays.asList(Arrays.asList(x,y,z));List<Scanner.Item[]> none2=new ArrayList<>();
  Map<String,long[]> library=new HashMap<>();for(Scanner.Item q:Arrays.asList(x,y,z))library.put(q.uri.toString(),new long[]{q.size,q.modified});
  sel=set();KeepRules.selectOthers(pair.get(0),sel);check(sel.equals(set(y)),"later copy ticked");
  KeepRules.Refreshed rf=KeepRules.refresh(Arrays.asList(x,y,z),pair,none2,pair,sel,library);
  check(rf.outdated==0&&rf.released==0&&sel.equals(set(y)),"nothing changed, ticks untouched");
  library.remove(x.uri.toString());rf=KeepRules.refresh(Arrays.asList(x,y,z),pair,none2,pair,sel,library);
  check(rf.outdated==1&&rf.released==1&&sel.isEmpty()&&x.removed,"kept copy deleted elsewhere: last copy is unticked");
  x.removed=false;sel=set(y,z);rf=KeepRules.refresh(Arrays.asList(x,y,z),trio,none2,trio,sel,library);
  check(rf.released==1&&sel.equals(set(z)),"best remaining copy becomes the kept one");
  x.removed=false;sel=set(y);rf=KeepRules.refresh(Arrays.asList(x,y,z),trio,none2,trio,sel,library);
  check(rf.outdated==1&&rf.released==0&&sel.equals(set(y)),"another copy is still kept: ticks untouched");
  x.removed=false;library.put(x.uri.toString(),new long[]{8,99});sel=set(y);rf=KeepRules.refresh(Arrays.asList(x,y,z),pair,none2,pair,sel,library);
  check(rf.released==1&&sel.isEmpty(),"kept copy edited elsewhere: original is unticked");
  x.removed=false;sel=set(x);rf=KeepRules.refresh(Arrays.asList(x,y,z),pair,none2,pair,sel,library);
  check(rf.released==1&&sel.isEmpty(),"ticked file edited elsewhere is unticked");
  library.remove(x.uri.toString());x.removed=false;sel=set(x);rf=KeepRules.refresh(Arrays.asList(x,y,z),pair,none2,pair,sel,library);
  check(rf.outdated==1&&rf.released==0&&sel.isEmpty(),"ticked file already deleted elsewhere is just dropped");
  // 短片 y 在長片 x 裡，長片在別處刪掉；同組還有別的影片沒勾
  x.removed=false;for(Scanner.Item q:Arrays.asList(x,y,z))q.video=true;List<Scanner.Item[]> holds=new ArrayList<>();holds.add(new Scanner.Item[]{y,x});
  sel=set(y);rf=KeepRules.refresh(Arrays.asList(x,y,z),trio,holds,nodup,sel,library);
  check(rf.released==1&&sel.isEmpty(),"clip is unticked when its container was deleted elsewhere");

  check(!KeepRules.sharpEnough(item(640,360,1,1),item(426,240,1,1)),"360p clip is not replaced by a 240p video");
  check(KeepRules.sharpEnough(item(360,640,1,1),item(1920,1080,1,1))&&KeepRules.sharpEnough(item(640,360,1,1),item(640,352,1,1)),"sharper or similar video can replace a clip");
  check(KeepRules.sharpEnough(item(0,0,1,1),item(426,240,1,1)),"unknown resolution does not block");

  // ---- 移動復原 ----
  File d=dir();MoveJournal j=new MoveJournal(d);MoveJournal.Locator loc=disk::get;
  for(String u:"abcd".split(""))disk.put(u,new String[]{"DCIM/Camera/",u+".jpg"});
  move(j,"1","a","X/",true);j.promote(loc);move(j,"1","b","X/",true);j.promote(loc);
  check(j.undoable(loc).size()==2,"batches of one move accumulate");
  move(j,"2","c","Y/",true);j.promote(loc);
  check(j.undoable(loc).size()==1&&j.undoable(loc).get(0).uri.equals("c"),"new move replaces the previous undo record");
  move(j,"3","d","Z/",false);j.promote(loc);
  check(j.undoable(loc).size()==1&&j.undoable(loc).get(0).uri.equals("c"),"failed move keeps the previous undo record");
  move(j,"4","a","W/",true);j=new MoveJournal(d);j.promote(loc);
  MoveJournal.Record r=j.undoable(loc).get(0);
  check(j.undoable(loc).size()==1&&r.uri.equals("a")&&r.oldPath.equals("X/")&&r.oldName.equals("a.jpg"),"interrupted move is recovered with its latest origin");
  j.promote(loc);check(j.undoable(loc).size()==1,"promoting twice does not duplicate");
  disk.put("a",new String[]{"Elsewhere/","a.jpg"});
  check(j.undoable(loc).isEmpty(),"file moved elsewhere afterwards is left alone");
  disk.put("a",new String[]{"W/","a.jpg"});j.remove(Arrays.asList("a"));
  check(j.undoable(loc).isEmpty()&&!j.mixed(),"undone file leaves the journal");

  // 1.8.0 以前：多次移動混在一起、沒有識別碼
  d=dir();disk.put("a",new String[]{"C/","a.jpg"});
  MoveJournal.save(new File(d,"move-journal.json"),"[{\"uri\":\"a\",\"path\":\"A/\",\"name\":\"a.jpg\",\"newPath\":\"B/\",\"newName\":\"a.jpg\"},{\"uri\":\"a\",\"path\":\"B/\",\"name\":\"a.jpg\",\"newPath\":\"C/\",\"newName\":\"a.jpg\"}]");
  j=new MoveJournal(d);
  check(j.mixed()&&j.undoable(loc).size()==1&&j.undoable(loc).get(0).oldPath.equals("B/"),"legacy journal undoes only the last hop");
  move(j,"5","b","Q/",true);j.promote(loc);
  check(!j.mixed()&&j.undoable(loc).size()==1&&j.undoable(loc).get(0).uri.equals("b"),"legacy records dropped after the next move");

  // ---- 垃圾桶紀錄 ----
  d=dir();TrashLog t=new TrashLog(d);long now=1_000_000_000_000L;
  check(t.latest(now).isEmpty(),"empty trash log");
  t.add(Arrays.asList("p","q"),"1",now);t.add(Arrays.asList("r"),"2",now+1);t.add(Arrays.asList("s"),"2",now+2);
  check(new TrashLog(d).latest(now+3).equals(Arrays.asList("r","s")),"latest deletion spans its batches");
  t.remove(Arrays.asList("r","s"),now+4);
  check(t.latest(now+5).equals(Arrays.asList("p","q")),"earlier deletion available after restoring the latest");
  check(t.latest(now+TrashLog.KEEP_MS+1).isEmpty(),"entries expire with the system trash");
  System.out.println(checks+" file safety checks passed");
 }
}
