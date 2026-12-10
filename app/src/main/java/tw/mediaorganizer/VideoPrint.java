package tw.mediaorganizer;

import java.util.*;

/**
 * 影片「部分重複」比對核心（純 Java，不依賴 Android，可在電腦上測試）。
 *
 * 每支影片取一串畫面指紋（時間 + 64 位元 dHash）。所有影片的畫面放進同一個索引，
 * 找出雜湊接近的畫面對，再依「時間位移」投票：兩支影片若有多張畫面以一致的時間差相符，
 * 就代表它們共用一段內容。比對成本約與畫面總數成正比，不必兩兩影片逐格比較。
 */
public final class VideoPrint {
 private VideoPrint(){}

 /** 一支影片的畫面指紋。 */
 public static final class Print {
  public final int[] timeMs; public final long[] hash;
  public Print(int[] t,long[] h){timeMs=t;hash=h;}
  public int size(){return hash.length;}
 }

 /** 逐張累積畫面指紋；跳過全黑、單色等沒有內容的畫面。 */
 public static final class Builder {
  private int[] t=new int[64];private long[] h=new long[64];private int n;
  public void add(long timeMs,long hash){
   if(n==t.length){t=Arrays.copyOf(t,n*2);h=Arrays.copyOf(h,n*2);}
   t[n]=(int)Math.min(Integer.MAX_VALUE,Math.max(0,timeMs));h[n]=hash;n++;
  }
  public int size(){return n;}
  public long lastTime(){return n==0?Long.MIN_VALUE:t[n-1];}
  public Print build(){return new Print(Arrays.copyOf(t,n),Arrays.copyOf(h,n));}
 }

 static final int GRID=48;
 /** 畫面亮度變化太小（黑畫面、單色、淡入淡出）時不採用。 */
 static final double MIN_STD=10;

 /**
  * 由亮度平面計算 64 位元 dHash。會先裁掉上下左右的黑邊，
  * 讓直式加黑邊、信箱模式的版本也能和原片對上。
  * @return 雜湊；畫面沒有足夠內容時回傳 null
  */
 public static Long hashLuma(byte[] y,int offset,int width,int height,int rowStride,int pixelStride){
  return hashLuma(i->y[i]&255,offset,width,height,rowStride,pixelStride);
 }
 /** 直接讀 MediaCodec 輸出的亮度平面，不必複製整個畫面。 */
 public static Long hashLuma(java.nio.ByteBuffer y,int offset,int width,int height,int rowStride,int pixelStride){
  return hashLuma(i->y.get(i)&255,offset,width,height,rowStride,pixelStride);
 }
 interface Pixels {int at(int index);}
 static Long hashLuma(Pixels y,int offset,int width,int height,int rowStride,int pixelStride){
  if(width<GRID/2||height<GRID/2)return null;
  int[] g=new int[GRID*GRID];
  for(int gy=0;gy<GRID;gy++){
   int ya=offset+(int)((gy+.25)*height/GRID)*rowStride,yb=offset+(int)((gy+.75)*height/GRID)*rowStride;
   for(int gx=0;gx<GRID;gx++){
    int xa=(int)((gx+.25)*width/GRID)*pixelStride,xb=(int)((gx+.75)*width/GRID)*pixelStride;
    g[gy*GRID+gx]=y.at(ya+xa)+y.at(ya+xb)+y.at(yb+xa)+y.at(yb+xb);
   }
  }
  return hashGrid(g);
 }

 /** 由 ARGB 像素（Bitmap.getPixels）計算，和 hashLuma 結果相容。 */
 public static Long hashArgb(int[] px,int width,int height){
  if(width<GRID/2||height<GRID/2)return null;
  int[] g=new int[GRID*GRID];
  for(int gy=0;gy<GRID;gy++){
   int ya=(int)((gy+.25)*height/GRID),yb=(int)((gy+.75)*height/GRID);
   for(int gx=0;gx<GRID;gx++){
    int xa=(int)((gx+.25)*width/GRID),xb=(int)((gx+.75)*width/GRID);
    g[gy*GRID+gx]=luma(px[ya*width+xa])+luma(px[ya*width+xb])+luma(px[yb*width+xa])+luma(px[yb*width+xb]);
   }
  }
  return hashGrid(g);
 }
 private static int luma(int c){return (((c>>16)&255)*77+((c>>8)&255)*150+(c&255)*29)>>8;}

 /** g 為 GRID×GRID 的亮度（每格是 4 個取樣點的和，0..1020）。 */
 static Long hashGrid(int[] g){
  int top=0,bottom=GRID-1,left=0,right=GRID-1,limit=GRID*3/8;
  while(top<limit&&darkRow(g,top,left,right))top++;
  while(GRID-1-bottom<limit&&darkRow(g,bottom,left,right))bottom--;
  while(left<limit&&darkCol(g,left,top,bottom))left++;
  while(GRID-1-right<limit&&darkCol(g,right,top,bottom))right--;
  int rows=bottom-top+1,cols=right-left+1;
  if(rows<8||cols<9)return null;
  double[] cell=new double[72];double sum=0,sq=0;
  for(int r=0;r<8;r++){
   int ra=top+r*rows/8,rb=Math.max(ra+1,top+(r+1)*rows/8);
   for(int c=0;c<9;c++){
    int ca=left+c*cols/9,cb=Math.max(ca+1,left+(c+1)*cols/9);
    long s=0;int n=0;
    for(int yy=ra;yy<rb;yy++)for(int xx=ca;xx<cb;xx++){s+=g[yy*GRID+xx];n++;}
    double v=s/(4.0*n);cell[r*9+c]=v;sum+=v;sq+=v*v;
   }
  }
  double mean=sum/72,std=Math.sqrt(Math.max(0,sq/72-mean*mean));
  if(std<MIN_STD)return null;
  long hash=0;
  for(int r=0;r<8;r++)for(int c=0;c<8;c++)if(cell[r*9+c]>cell[r*9+c+1])hash|=1L<<(r*8+c);
  return hash;
 }
 private static boolean darkRow(int[] g,int row,int a,int b){
  int max=0;long s=0;for(int x=a;x<=b;x++){int v=g[row*GRID+x];s+=v;if(v>max)max=v;}
  return s/(double)(b-a+1)<4*24&&max<4*40;
 }
 private static boolean darkCol(int[] g,int col,int a,int b){
  int max=0;long s=0;for(int y=a;y<=b;y++){int v=g[y*GRID+col];s+=v;if(v>max)max=v;}
  return s/(double)(b-a+1)<4*24&&max<4*40;
 }

 /** 兩支影片共用的一段內容。時間單位毫秒。 */
 public static final class Match {
  public final int a,b,frames;public final int startA,endA,startB,endB;
  Match(int a,int b,int frames,int sa,int ea,int sb,int eb){this.a=a;this.b=b;this.frames=frames;startA=sa;endA=ea;startB=sb;endB=eb;}
  @Override public String toString(){return a+"<->"+b+" frames="+frames+" A "+startA+"-"+endA+" B "+startB+"-"+endB;}
 }

 /** 取消檢查；回傳 true 代表要中止。 */
 public interface Cancel {boolean cancelled();}

 /**
  * 找出所有共用內容的影片對。
  * @param maxBits 兩張畫面雜湊相差幾個位元以內算相同
  * @param minFrames 同一時間位移上至少要有幾張不同的畫面相符
  * @param binMs 時間位移的容許誤差
  */
 public static List<Match> find(List<Print> prints,int maxBits,int minFrames,int binMs,Cancel cancel){
  int total=0;for(Print p:prints)if(p!=null)total+=p.size();
  List<Match> out=new ArrayList<>();
  if(total==0)return out;
  int[] vid=new int[total],tm=new int[total];long[] hs=new long[total];
  int k=0;for(int v=0;v<prints.size();v++){Print p=prints.get(v);if(p==null)continue;for(int i=0;i<p.size();i++){vid[k]=v;tm[k]=p.timeMs[i];hs[k]=p.hash[i];k++;}}

  // 每個影片對、每個時間位移：記錄有哪些畫面相符
  Map<Long,Votes> votes=new HashMap<>();
  long[] keys=new long[total];
  int maxBucket=Math.max(64,prints.size()*4);
  for(int chunk=0;chunk<4;chunk++){
   if(cancel!=null&&cancel.cancelled())return out;
   for(int i=0;i<total;i++)keys[i]=(((hs[i]>>>(chunk*16))&0xFFFFL)<<32)|i;
   Arrays.sort(keys);
   int s=0;
   while(s<total){
    int e=s+1;long bucket=keys[s]>>>32;
    while(e<total&&(keys[e]>>>32)==bucket)e++;
    if(e-s>1&&e-s<=maxBucket){
     for(int x=s;x<e;x++){
      int f=(int)keys[x];
      for(int y=x+1;y<e;y++){
       int g=(int)keys[y];
       if(vid[f]==vid[g])continue;
       if(Long.bitCount(hs[f]^hs[g])>maxBits)continue;
       int fa=f,fb=g;if(vid[fa]>vid[fb]){fa=g;fb=f;}
       // 同一對畫面可能在多個區塊都被找到；Votes 以畫面編號去重
       long bin=Math.floorDiv(tm[fb]-tm[fa],binMs);
       long key=((long)vid[fa]<<42)|((long)vid[fb]<<21)|((bin+(1<<20))&0x1FFFFF);
       votes.computeIfAbsent(key,q->new Votes()).add(fa,fb,tm[fa],tm[fb]);
      }
     }
    }
    s=e;
   }
  }
  // 依影片對整理：取票數最多的位移（含相鄰位移，容許時間誤差）
  Map<Long,List<Long>> byPair=new HashMap<>();
  for(Long key:votes.keySet())byPair.computeIfAbsent(key>>>21,q->new ArrayList<>()).add(key);
  for(Map.Entry<Long,List<Long>> entry:byPair.entrySet()){
   if(cancel!=null&&cancel.cancelled())return out;
   int a=(int)(entry.getKey()>>>21),b=(int)(entry.getKey()&0x1FFFFF);
   Votes best=null;int bestCount=0;
   for(Long key:entry.getValue()){
    Votes merged=new Votes();
    for(int d=-1;d<=1;d++){Votes v=votes.get(key+d);if(v!=null)merged.merge(v);}
    int count=merged.distinctA();
    if(count>bestCount){bestCount=count;best=merged;}
   }
   if(best==null||bestCount<minFrames)continue;
   if(!best.diverse(hs,maxBits))continue;
   out.add(new Match(a,b,bestCount,best.minA,best.maxA,best.minB,best.maxB));
  }
  Collections.sort(out,(x,y)->x.a!=y.a?Integer.compare(x.a,y.a):Integer.compare(x.b,y.b));
  return out;
 }

 static final class Votes {
  final Set<Integer> fa=new HashSet<>(),fb=new HashSet<>();
  int minA=Integer.MAX_VALUE,maxA=Integer.MIN_VALUE,minB=Integer.MAX_VALUE,maxB=Integer.MIN_VALUE;
  void add(int a,int b,int ta,int tb){fa.add(a);fb.add(b);minA=Math.min(minA,ta);maxA=Math.max(maxA,ta);minB=Math.min(minB,tb);maxB=Math.max(maxB,tb);}
  void merge(Votes v){fa.addAll(v.fa);fb.addAll(v.fb);minA=Math.min(minA,v.minA);maxA=Math.max(maxA,v.maxA);minB=Math.min(minB,v.minB);maxB=Math.max(maxB,v.maxB);}
  int distinctA(){return Math.min(fa.size(),fb.size());}
  /** 相符的畫面不能全是同一個靜止畫面，否則可能只是場景相近（同一個房間、同一張片頭卡）。 */
  boolean diverse(long[] hs,int maxBits){
   List<Long> reps=new ArrayList<>();
   for(int f:fa){
    long h=hs[f];boolean near=false;
    for(long r:reps)if(Long.bitCount(r^h)<=maxBits*2){near=true;break;}
    if(!near){reps.add(h);if(reps.size()>=2)return true;}
   }
   return false;
  }
 }
}
