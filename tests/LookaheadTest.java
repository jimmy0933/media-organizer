package tw.mediaorganizer;

import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.*;

/** 多條執行緒分析、人臉合併與快取同時寫入。 */
public class LookaheadTest {
 static int checks;
 static void check(boolean v,String l){if(!v)throw new AssertionError(l);checks++;System.out.println("PASS "+l);}
 static float[] at(double deg){return new float[]{(float)Math.cos(Math.toRadians(deg)),(float)Math.sin(Math.toRadians(deg))};}

 public static void main(String[] a)throws Exception{
  final int n=300;final AtomicInteger now=new AtomicInteger(),peak=new AtomicInteger(),started=new AtomicInteger();
  final Random r=new Random(1);final int[] nap=new int[n];for(int i=0;i<n;i++)nap[i]=r.nextInt(4);
  int maxAhead=0;boolean order=true;int failed=0;
  try(Lookahead<Integer> l=new Lookahead<>(4,12,n,i->{
   started.incrementAndGet();int c=now.incrementAndGet();peak.accumulateAndGet(c,Math::max);
   try{Thread.sleep(nap[i]);if(i%50==7)throw new java.io.IOException("bad "+i);if(i==100)throw new OutOfMemoryError("big");return i;}finally{now.decrementAndGet();}
  })){
   for(int i=0;i<n;i++){
    try{order&=l.take(()->{})==i;}
    catch(java.io.IOException e){failed++;order&=e.getMessage().equals("bad "+i);}
    catch(Exception e){failed++;order&=i==100&&e.getCause() instanceof OutOfMemoryError;}
    maxAhead=Math.max(maxAhead,started.get()-i);
   }
  }
  check(order,"results arrive in the original order");
  check(failed==7,"a failing item does not affect the others");
  check(peak.get()>1&&peak.get()<=4,"runs in parallel within the thread limit");
  check(maxAhead<=13,"work ahead is bounded");

  final AtomicInteger running=new AtomicInteger(),begun=new AtomicInteger();boolean stopped=false;long t0=System.nanoTime();
  Lookahead<Integer> l=new Lookahead<>(3,9,100,i->{begun.incrementAndGet();running.incrementAndGet();try{long end=System.nanoTime()+300_000_000L;while(System.nanoTime()<end);return i;}finally{running.decrementAndGet();}});
  try{l.take(()->{if(System.nanoTime()-t0>50_000_000L)throw new InterruptedException();});}catch(InterruptedException e){stopped=true;}finally{l.close();}
  check(stopped&&(System.nanoTime()-t0)/1000000<2000,"stopping does not wait for the whole queue");
  check(running.get()==0&&begun.get()<=3,"nothing still runs after close");
  try(Lookahead<Integer> none=new Lookahead<>(2,4,0,i->i)){check(true,"no photos");}

  // 0.72 → 約 43.9 度；0.58 → 約 54.5 度
  List<float[]> faces=Arrays.asList(at(0),at(50),at(10),at(100),at(180));
  check(Similarity.distinct(faces,.72,8).equals(Arrays.asList(0,1,3,4)),"strict setting separates faces");
  check(Similarity.distinct(faces,.58,8).equals(Arrays.asList(0,3,4)),"loose setting merges the stored faces");
  check(Similarity.distinct(faces,.72,2).equals(Arrays.asList(0,1))&&Similarity.distinct(new ArrayList<>(),.72,8).isEmpty(),"face limit");

  File f=File.createTempFile("cache","");f.delete();
  try(AnalysisCache c=new AnalysisCache(f)){
   Thread[] ts=new Thread[4];
   for(int t=0;t<4;t++){final int k=t;ts[t]=new Thread(()->{for(int i=0;i<500;i++){AnalysisCache.Entry e=new AnalysisCache.Entry();e.uri="u"+k+"-"+i;e.size=i;e.photo=new double[5];c.put(e);c.get("u0-"+i,i,0);}});ts[t].start();}
   for(Thread t:ts)t.join();
  }
  try(AnalysisCache c=new AnalysisCache(f)){check(c.loaded==2000,"parallel writes all survive reload");}
  f.delete();
  System.out.println(checks+" parallel analysis checks passed");
 }
}
