package tw.mediaorganizer;

import java.util.*;

/** 一組重複檔案裡該留哪一個、該勾選哪些（純邏輯，可在電腦上測試）。 */
final class KeepRules {
 private KeepRules(){}

 /** 最值得保留的排前面：解析度高、檔案大（壓縮少）、較早的原檔。 */
 static final Comparator<Scanner.Item> QUALITY=(a,b)->{
  long pa=(long)a.width*a.height,pb=(long)b.width*b.height;
  if(pa!=pb)return Long.compare(pb,pa);
  if(a.size!=b.size)return Long.compare(b.size,a.size);
  return Long.compare(a.modified,b.modified);
 };
 /** 影片先留內容較長的；差不到 1 秒視為一樣長。 */
 static final Comparator<Scanner.Item> VIDEO=(a,b)->{
  long da=a.duration/1000,db=b.duration/1000;
  return da!=db?Long.compare(db,da):QUALITY.compare(a,b);
 };

 /** outer 的解析度（看短邊）能不能代替 inner；差 15% 以內視為相當，查不到解析度時不擋。 */
 static boolean sharpEnough(Scanner.Item inner,Scanner.Item outer){
  int a=Math.min(inner.width,inner.height),b=Math.min(outer.width,outer.height);
  return a<=0||b<=0||b*100L>=a*85L;
 }

 static List<Scanner.Item> active(List<Scanner.Item> items){
  List<Scanner.Item> out=new ArrayList<>();for(Scanner.Item i:items)if(!i.removed)out.add(i);return out;
 }
 private static Scanner.Item best(List<Scanner.Item> items,Comparator<Scanner.Item> order){return items.isEmpty()?null:Collections.min(items,order);}

 /** 「選取其餘項目」：勾選這組除了一個以外的全部，一定會留一個。已手動勾選的優先當作要刪的。 */
 static void selectOthers(List<Scanner.Item> items,Set<Scanner.Item> selected){
  List<Scanner.Item> active=active(items),free=new ArrayList<>(active);
  if(active.size()<2)return;
  free.removeAll(selected);
  Scanner.Item keep=best(free.isEmpty()?active:free,QUALITY);
  selected.addAll(active);selected.remove(keep);
 }

 /** 目前的勾選會讓整組一份都不留的群組。 */
 static List<List<Scanner.Item>> wiped(List<List<Scanner.Item>> groups,Set<Scanner.Item> selected){
  List<List<Scanner.Item>> out=new ArrayList<>();
  for(List<Scanner.Item> g:groups){List<Scanner.Item> a=active(g);if(a.size()>1&&selected.containsAll(a))out.add(a);}
  return out;
 }
 /** 每組取消勾選最好的一份，直到沒有任何一組被整組刪除。 */
 static void keepOneEach(List<List<Scanner.Item>> groups,Set<Scanner.Item> selected){
  for(List<Scanner.Item> g:groups){
   List<Scanner.Item> a=active(g);
   if(a.size()>1&&selected.containsAll(a))selected.remove(best(a,a.get(0).video?VIDEO:QUALITY));
  }
 }
}
