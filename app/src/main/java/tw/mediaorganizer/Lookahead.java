package tw.mediaorganizer;

import java.io.Closeable;
import java.util.ArrayDeque;
import java.util.concurrent.*;

/**
 * 同時處理好幾個項目，但依原本順序交回結果（純 Java，可在電腦上測試）。
 *
 * 分組的結果和處理順序有關，所以只把各項目互不相干的分析放到多條執行緒，分組仍由呼叫端逐一進行。
 * 最多只會提前處理 window 個，不會一次把整個相簿都排進記憶體。
 */
final class Lookahead<T> implements Closeable {
 interface Job<T>{T run(int index)throws Exception;}
 interface Check{void check()throws InterruptedException;}
 private final ExecutorService pool;private final int count,window;private final Job<T> job;
 private final ArrayDeque<Future<T>> ahead=new ArrayDeque<>();private int next;

 Lookahead(int threads,int window,int count,Job<T> job){pool=Executors.newFixedThreadPool(threads);this.window=Math.max(threads,window);this.count=count;this.job=job;}

 /** 依序取得下一個結果；等待時會持續呼叫 check，讓使用者能隨時停止。該項目失敗時丟出它的例外，不影響其他項目。 */
 T take(Check check)throws Exception{
  while(next<count&&ahead.size()<window){final int i=next++;ahead.add(pool.submit(()->job.run(i)));}
  Future<T> f=ahead.remove();
  while(true){
   check.check();
   try{return f.get(100,TimeUnit.MILLISECONDS);}
   catch(TimeoutException e){/* 繼續等 */}
   catch(ExecutionException e){
    Throwable t=e.getCause();
    if(t instanceof Exception)throw (Exception)t;
    // 一張超大的照片耗盡記憶體時只略過那張
    throw new Exception(t);
   }
  }
 }
 /** 取消還沒開始的，並等正在處理的做完，之後才能安全關閉共用的模型與檔案。 */
 @Override public void close(){
  pool.shutdownNow();
  boolean interrupted=false;
  long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
  while(!pool.isTerminated()&&System.nanoTime()<end)
   try{pool.awaitTermination(1,TimeUnit.SECONDS);}catch(InterruptedException e){interrupted=true;}
  if(interrupted)Thread.currentThread().interrupt();
 }
}
