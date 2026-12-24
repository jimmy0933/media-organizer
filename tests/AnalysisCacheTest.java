package tw.mediaorganizer;

import java.io.*;
import java.util.*;

public class AnalysisCacheTest {
 static int checks;
 static void check(boolean v,String l){if(!v)throw new AssertionError(l);checks++;System.out.println("PASS "+l);}
 static AnalysisCache.Entry entry(String uri,long size,long mod){
  AnalysisCache.Entry e=new AnalysisCache.Entry();e.uri=uri;e.size=size;e.modified=mod;e.thumb="/data/thumbs/"+uri.hashCode()+".jpg";return e;
 }
 public static void main(String[] args)throws Exception{
  File f=File.createTempFile("analysis",".bin");f.delete();
  AnalysisCache c=new AnalysisCache(f);
  check(c.loaded==0&&c.get("a",1,1)==null,"new cache is empty");
  AnalysisCache.Entry a=entry("content://照片/1",100,5);a.photoHash=-7;a.photo=new double[]{1,2,3,4,1.5};a.sha="ab";
  a.faceThreshold=.65;a.faces.add(new float[]{.1f,.2f});a.faceThumbs.add("/x/face1.jpg");
  c.put(a);
  AnalysisCache.Entry v=entry("content://v/2",200,6);v.duration=9000;v.print=new VideoPrint.Print(new int[]{0,1000},new long[]{-1,42});v.degradedTries=1;
  c.put(v);c.close();

  c=new AnalysisCache(f);
  AnalysisCache.Entry r=c.get(a.uri,100,5);
  check(c.loaded==2&&r!=null&&r.photoHash==-7&&r.photo[4]==1.5&&r.sha.equals("ab"),"photo survives reopen");
  check(r.faceThreshold==.65&&r.faces.get(0)[1]==.2f&&r.faceThumbs.get(0).equals("/x/face1.jpg"),"faces survive reopen");
  AnalysisCache.Entry w=c.get(v.uri,200,6);
  check(w.duration==9000&&w.print.hash[1]==42&&w.print.timeMs[1]==1000&&w.degradedTries==1&&w.photo==null&&w.sha==null,"video print survives reopen");
  check(c.get(a.uri,101,5)==null&&c.get(a.uri,100,9)==null,"changed file is analysed again");
  AnalysisCache.Entry a2=entry(a.uri,100,9);c.put(a2);c.close();
  c=new AnalysisCache(f);
  check(c.size()==2&&c.get(a.uri,100,9)!=null&&c.get(a.uri,100,5)==null,"later record wins");c.close();

  // 寫到一半被系統終止
  long whole=f.length();
  try(RandomAccessFile x=new RandomAccessFile(f,"rw")){x.setLength(whole-5);}
  c=new AnalysisCache(f);
  check(c.get(a.uri,100,5)!=null&&c.get(v.uri,200,6)!=null,"torn tail keeps earlier records");
  c.put(entry("n",1,1));c.close();
  c=new AnalysisCache(f);check(c.size()==3&&c.get("n",1,1)!=null,"append works after torn tail");

  check(c.thumbNames().contains("face1.jpg")&&c.thumbNames().size()==4,"referenced thumbnails listed");
  c.compact(null);check(c.size()==3,"compact without filter keeps all");
  c.compact(new HashSet<>(Arrays.asList(a.uri)));c.close();
  c=new AnalysisCache(f);check(c.size()==1&&c.get(a.uri,100,5)!=null,"compact drops deleted files");c.close();

  try(FileOutputStream o=new FileOutputStream(f)){o.write("garbage!!garbage".getBytes());}
  c=new AnalysisCache(f);check(c.size()==0,"foreign file ignored");c.put(a);c.close();
  c=new AnalysisCache(f);check(c.size()==1,"cache usable after reset");c.close();
  f.delete();
  c=new AnalysisCache(new File("/nonexistent/dir/x.bin"));c.put(a);
  check(c.get(a.uri,100,5)!=null,"unwritable location does not break scanning");c.close();
  System.out.println(checks+" analysis cache checks passed");
 }
}
