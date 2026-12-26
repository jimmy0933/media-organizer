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
  /** 依時間排序後輸出，並去掉連續重複的同一張畫面（備援取樣會重複取到同一個關鍵影格）。 */
  public Print buildSorted(){
   Integer[] order=new Integer[n];for(int i=0;i<n;i++)order[i]=i;
   Arrays.sort(order,(x,y)->Integer.compare(t[x],t[y]));
   Builder b=new Builder();
   for(int i:order)if(b.n==0||(t[i]!=b.t[b.n-1]&&h[i]!=b.h[b.n-1]))b.add(t[i],h[i]);
   return b.build();
  }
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
  return hashLuma(i->y[i]&255,offset,width,height,rowStride,pixelStride,0);
 }
 /** 直接讀 MediaCodec 輸出的亮度平面，不必複製整個畫面。 */
 public static Long hashLuma(java.nio.ByteBuffer y,int offset,int width,int height,int rowStride,int pixelStride){
  return hashLuma(y,offset,width,height,rowStride,pixelStride,0);
 }
 /** @param rotation 播放時要順時針轉幾度（0/90/180/270）；直拍影片的解碼畫面是躺著的，轉正後才能和其他版本對上 */
 public static Long hashLuma(java.nio.ByteBuffer y,int offset,int width,int height,int rowStride,int pixelStride,int rotation){
  return hashLuma(i->y.get(i)&255,offset,width,height,rowStride,pixelStride,rotation);
 }
 interface Pixels {int at(int index);}
 static Long hashLuma(Pixels y,int offset,int width,int height,int rowStride,int pixelStride,int rotation){
  if(width<GRID/2||height<GRID/2)return null;
  int[] g=new int[GRID*GRID];
  for(int gy=0;gy<GRID;gy++){
   int ya=offset+(int)((gy+.25)*height/GRID)*rowStride,yb=offset+(int)((gy+.75)*height/GRID)*rowStride;
   for(int gx=0;gx<GRID;gx++){
    int xa=(int)((gx+.25)*width/GRID)*pixelStride,xb=(int)((gx+.75)*width/GRID)*pixelStride;
    g[gy*GRID+gx]=y.at(ya+xa)+y.at(ya+xb)+y.at(yb+xa)+y.at(yb+xb);
   }
  }
  return hashGrid(rotate(g,rotation));
 }
 private static int[] rotate(int[] g,int degrees){
  int turns=((degrees%360+360)%360)/90;
  for(int k=0;k<turns;k++){
   int[] o=new int[g.length];
   for(int y=0;y<GRID;y++)for(int x=0;x<GRID;x++)o[y*GRID+x]=g[(GRID-1-x)*GRID+y];
   g=o;
  }
  return g;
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

 /** 一段連續的共用內容。時間單位毫秒。 */
 public static final class Segment {
  public final int frames,startA,endA,startB,endB;
  /** B 的時間減 A 的時間（相符畫面的中位數）。 */
  public final int offset;
  Segment(int n,int sa,int ea,int sb,int eb,int off){frames=n;startA=sa;endA=ea;startB=sb;endB=eb;offset=off;}
 }
 /** 兩支影片共用的內容；segments 第一段屬於相符最多的位移，startA…endB 是第一段的時間。 */
 public static final class Match {
  public final int a,b,frames;public final int startA,endA,startB,endB;
  public final List<Segment> segments;
  /** true 代表 B 是左右翻轉的版本。 */
  public final boolean mirrored;
  Match(int a,int b,List<Segment> segs,boolean mirrored){
   this.a=a;this.b=b;segments=segs;this.mirrored=mirrored;
   int n=0;for(Segment s:segs)n+=s.frames;frames=n;
   Segment s=segs.get(0);startA=s.startA;endA=s.endA;startB=s.startB;endB=s.endB;
  }
  @Override public String toString(){return a+"<->"+b+" frames="+frames+" segments="+segments.size()+(mirrored?" mirrored":"")+" A "+startA+"-"+endA+" B "+startB+"-"+endB;}
 }

 /** 取消檢查；回傳 true 代表要中止。 */
 public interface Cancel {boolean cancelled();}

 /** 左右翻轉後的畫面雜湊：每列的比較順序反過來、大小關係也反過來。 */
 static long mirror(long h){return ~Long.reverseBytes(Long.reverse(h));}

 /** 畫面總數在這以內時多查一圈鄰近索引，幾乎不漏；更大的相簿用較小的範圍換取速度。 */
 static final int WIDE_PROBE_FRAMES=100_000;
 /** 單支影片最多累積幾筆相符畫面（每筆 8 位元組），避免大量靜止畫面耗盡記憶體。 */
 static final int MAX_HITS=2_000_000;
 private static final int MAX_CLUSTERS=6;
 /** 用寬鬆門檻時，張數剛好踩線的片段仍要符合這個較嚴的位元差。 */
 private static final int CLOSE_BITS=10;
 /** 同一位移上，相符畫面相隔超過這麼久就拆成兩段。 */
 private static final int SPLIT_MS=15_000;

 /**
  * 找出所有共用內容的影片對。
  * 一次處理一支影片：查索引找出其他影片的相似畫面，馬上結算、丟棄，記憶體用量不隨影片對數成長。
  * @param maxBits 兩張畫面雜湊相差幾個位元以內算相同
  * @param minFrames 同一時間位移上至少要有幾張不同的畫面相符
  * @param binMs 時間位移的容許誤差
  */
 public static List<Match> find(List<Print> prints,int maxBits,int minFrames,int binMs,Cancel cancel){
  return new Matcher(prints,maxBits,minFrames,binMs,cancel).run();
 }

 private static final class Matcher {
  final int maxBits,minFrames,windowMs,videos,total,radius;final Cancel cancel;
  final int[] first,vid,tm,step;final long[] hs;
  final int[][] start=new int[4][],index=new int[4][];
  final int[] masks;
  final int commonLimit;
  long[] hits=new long[4096];int hitCount;
  final int[] seen;int seenStamp;
  final int[] count;
  final List<Match> out=new ArrayList<>();

  Matcher(List<Print> prints,int maxBits,int minFrames,int binMs,Cancel cancel){
   this.maxBits=maxBits;this.minFrames=minFrames;this.windowMs=3*binMs;this.cancel=cancel;
   videos=prints.size();first=new int[videos+1];step=new int[videos];
   for(int v=0;v<videos;v++){Print p=prints.get(v);first[v+1]=first[v]+(p==null?0:p.size());step[v]=stepMs(p);}
   total=first[videos];vid=new int[total];tm=new int[total];hs=new long[total];
   for(int v=0;v<videos;v++){Print p=prints.get(v);if(p==null)continue;for(int i=0;i<p.size();i++){int k=first[v]+i;vid[k]=v;tm[k]=p.timeMs[i];hs[k]=p.hash[i];}}
   radius=total<=WIDE_PROBE_FRAMES?2:1;
   int[] m=new int[radius==2?137:17];int n=1;
   for(int i=0;i<16;i++)m[n++]=1<<i;
   if(radius==2)for(int i=0;i<16;i++)for(int j=i+1;j<16;j++)m[n++]=(1<<i)|(1<<j);
   masks=m;
   // 一張畫面若和太多畫面相似，代表是常見的靜止畫面，沒有鑑別力
   commonLimit=Math.max(256,videos*4);
   seen=new int[total];count=new int[total];
  }

  List<Match> run(){
   if(total==0||stop())return out;
   for(int c=0;c<4;c++){
    int[] s=new int[65537],ix=new int[total];
    for(int i=0;i<total;i++)s[chunk(hs[i],c)+1]++;
    for(int i=0;i<65536;i++)s[i+1]+=s[i];
    int[] at=Arrays.copyOf(s,65536);
    for(int i=0;i<total;i++)ix[at[chunk(hs[i],c)]++]=i;
    start[c]=s;index[c]=ix;
   }
   int[] matched=new int[videos];Arrays.fill(matched,-1);
   for(int q=0;q<videos;q++){
    for(int pass=0;pass<2;pass++){
     if(stop())return out;
     boolean mirrored=pass==1;
     hitCount=0;
     for(int f=first[q];f<first[q+1]&&hitCount<MAX_HITS;f++)collect(f,mirrored?mirror(hs[f]):hs[f],first[q+1]);
     if(hitCount<minFrames)continue;
     Arrays.sort(hits,0,hitCount);
     int s=0;
     while(s<hitCount){
      int b=vid[(int)(hits[s]>>>32)],e=s+1,limit=first[b+1];
      while(e<hitCount&&(int)(hits[e]>>>32)<limit)e++;
      if(!mirrored||matched[b]!=q){
       Match m=pair(q,b,s,e,mirrored);
       if(m!=null){matched[b]=q;out.add(m);}
      }
      s=e;
     }
    }
   }
   Collections.sort(out,(x,y)->x.a!=y.a?Integer.compare(x.a,y.a):Integer.compare(x.b,y.b));
   return out;
  }
  private boolean stop(){return cancel!=null&&cancel.cancelled();}
  private static int chunk(long h,int c){return (int)((h>>>(c*16))&0xFFFF);}

  /** 找出編號在 after 之後、和 h 相似的畫面，記到 hits（目標畫面編號 << 32 | 來源畫面編號）。 */
  private void collect(int f,long h,int after){
   int before=hitCount;
   for(int c=0;c<4;c++){
    int base=chunk(h,c);int[] s=start[c],ix=index[c];
    for(int m:masks){
     int key=base^m;
     // 索引由小到大排列：從尾端往回掃，遇到不需要的編號就停
     for(int i=s[key+1]-1,lo=s[key];i>=lo;i--){
      int g=ix[i];if(g<after)break;
      long x=h^hs[g];
      if(Long.bitCount(x)>maxBits)continue;
      // 前面的區塊已經找到過同一張
      boolean dup=false;for(int d=0;d<c&&!dup;d++)dup=Integer.bitCount(chunk(x,d))<=radius;
      if(dup)continue;
      if(hitCount-before>=commonLimit||hitCount>=MAX_HITS){hitCount=before;return;}
      if(hitCount==hits.length)hits=Arrays.copyOf(hits,Math.min(MAX_HITS,hits.length*2));
      hits[hitCount++]=((long)g<<32)|f;
     }
    }
   }
  }

  /** 結算一對影片：反覆取出相符最多的時間位移，直到不夠門檻。 */
  private Match pair(int a,int b,int from,int to,boolean mirrored){
   int n=to-from;
   // 翻轉比對多了一次巧合的機會，要求多一張
   int need=minFrames+(mirrored?1:0);
   if(n<need)return null;
   long[] by=new long[n];
   for(int i=0;i<n;i++){long x=hits[from+i];by[i]=((long)(tm[(int)(x>>>32)]-tm[(int)x])<<32)|i;}
   Arrays.sort(by);
   List<Segment> segs=null;
   for(int round=0;round<MAX_CLUSTERS&&n>=need;round++){
    // 位移視窗滑動，隨時維持視窗內兩邊各有幾張不同的畫面
    int lo=0,da=0,db=0,best=0,bestLo=0,bestHi=0;
    for(int hi=0;hi<n;hi++){
     long x=hits[from+(int)by[hi]];
     if(count[(int)x]++==0)da++;
     if(count[(int)(x>>>32)]++==0)db++;
     while((by[hi]>>32)-(by[lo]>>32)>=windowMs){
      long y=hits[from+(int)by[lo++]];
      if(--count[(int)y]==0)da--;
      if(--count[(int)(y>>>32)]==0)db--;
     }
     int c=Math.min(da,db);
     if(c>best){best=c;bestLo=lo;bestHi=hi+1;}
    }
    for(int i=lo;i<n;i++){long y=hits[from+(int)by[i]];count[(int)y]=0;count[(int)(y>>>32)]=0;}
    if(best<need)break;
    long[] win=new long[bestHi-bestLo];
    for(int i=bestLo;i<bestHi;i++){long x=hits[from+(int)by[i]];win[i-bestLo]=(x<<32)|(x>>>32);}
    Arrays.sort(win);
    List<Segment> found=split(win,a,b);
    // 真正共用的片段，相符畫面會集中在一起；散落在幾分鐘內的零星相符是巧合
    int solid=found.isEmpty()?0:found.get(0).frames;
    if(solid>=need&&(solid>need||maxBits<=CLOSE_BITS||close(win,mirrored)>=need)&&diverse(win)){
     if(segs==null){segs=found;need++;}else segs.addAll(found);
    }
    // 已用掉的畫面不再參與下一輪
    seenStamp++;
    for(long x:win){seen[(int)(x>>>32)]=seenStamp;seen[(int)x]=seenStamp;}
    int k=0;
    for(int i=0;i<n;i++){long x=hits[from+(int)by[i]];if(seen[(int)x]!=seenStamp&&seen[(int)(x>>>32)]!=seenStamp)by[k++]=by[i];}
    n=k;
   }
   return segs==null?null:new Match(a,b,segs,mirrored);
  }

  /** 視窗內有幾張畫面是「很像」而不只是「有點像」；張數剛好踩線時要全部都很像。 */
  private int close(long[] win,boolean mirrored){
   int n=0,last=-1;
   for(long x:win){
    int f=(int)(x>>>32);if(f==last)continue;
    if(Long.bitCount((mirrored?mirror(hs[f]):hs[f])^hs[(int)x])<=CLOSE_BITS){n++;last=f;}
   }
   return n;
  }

  /** 相符的畫面不能全是同一個靜止畫面，否則可能只是場景相近（同一個房間、同一張片頭卡）。 */
  private boolean diverse(long[] win){
   long rep=hs[(int)(win[0]>>>32)];
   for(long x:win)if(Long.bitCount(rep^hs[(int)(x>>>32)])>maxBits*2)return true;
   return false;
  }

  /** win 依 A 的時間排序；中間空太久就拆段，只有一張畫面的零星段落丟掉。 */
  private List<Segment> split(long[] win,int a,int b){
   int gap=Math.max(SPLIT_MS,4*Math.max(step[a],step[b]));
   List<Segment> all=new ArrayList<>();
   int s=0;
   for(int i=1;i<=win.length;i++)
    if(i==win.length||tm[(int)(win[i]>>>32)]-tm[(int)(win[i-1]>>>32)]>gap){
     Segment g=segment(win,s,i);if(g.frames>=2)all.add(g);s=i;
    }
   Collections.sort(all,(x,y)->Integer.compare(y.frames,x.frames));
   return all;
  }
  private Segment segment(long[] win,int s,int e){
   int[] ga=new int[e-s],gb=new int[e-s],off=new int[e-s];
   for(int i=s;i<e;i++){ga[i-s]=tm[(int)(win[i]>>>32)];gb[i-s]=tm[(int)win[i]];off[i-s]=gb[i-s]-ga[i-s];}
   Arrays.sort(gb);Arrays.sort(off);
   int na=1,nb=1;
   for(int i=1;i<ga.length;i++){if(ga[i]!=ga[i-1])na++;if(gb[i]!=gb[i-1])nb++;}
   return new Segment(Math.min(na,nb),ga[0],ga[ga.length-1],gb[0],gb[gb.length-1],off[off.length/2]);
  }
 }

 /** 取樣間隔的中位數（毫秒）。 */
 static int stepMs(Print p){
  if(p==null||p.size()<2)return 1000;
  int[] d=new int[p.size()-1];for(int i=0;i<d.length;i++)d[i]=p.timeMs[i+1]-p.timeMs[i];
  Arrays.sort(d);return Math.max(200,d[d.length/2]);
 }

 /** 兩邊任一支被共用內容涵蓋的時間（毫秒，已合併重疊）。 */
 public static long covered(Match m,boolean ofB,int step,long durationMs){
  long[][] r=new long[m.segments.size()][];int k=0;
  for(Segment s:m.segments)r[k++]=new long[]{Math.max(0,(ofB?s.startB:s.startA)-step),Math.min(durationMs,(ofB?s.endB:s.endA)+step)};
  Arrays.sort(r,(x,y)->Long.compare(x[0],y[0]));
  long sum=0,end=0;for(long[] x:r){long s=Math.max(x[0],end);if(x[1]>s){sum+=x[1]-s;end=x[1];}}
  return sum;
 }

 /** 差這麼多位元以內當作同一時間的同一畫面；只用在時間已對齊的畫面，所以比找候選時寬。 */
 static final int ALIGNED_BITS=18;
 /** 取樣比這更疏（超過 30 分鐘的影片）時，空檔太大，無法保證沒有獨有內容。 */
 static final int MAX_CHECK_STEP_MS=2500;
 /**
  * B（或 A）的內容是否整支都出現在另一支裡。供「可以刪除哪一支」使用，寧可漏判也不誤判。
  * 取樣較疏的一方逐張到另一方的對應時間找同一畫面：至少 85% 找得到，且只容許單獨一張落空；
  * 頭尾沒對上、沒取到畫面（全黑）的空檔太長、左右翻轉，都不算。約 4 秒以內的差異仍可能看不出來。
  */
 public static boolean contained(Match m,boolean ofB,Print inner,Print outer,long durationMs){
  if(m.mirrored||durationMs<=0||inner.size()<3)return false;
  int si=stepMs(inner),so=stepMs(outer),coarse=Math.max(si,so);
  if(coarse>MAX_CHECK_STEP_MS)return false;
  boolean byInner=si>=so;Print probe=byInner?inner:outer,other=byInner?outer:inner;
  int reach=Math.min(si,so)+700;
  long edge=coarse+1200,hole=2L*coarse+700;
  for(Segment s:m.segments){
   // 以每一段的時間差各試一次；整支包含時，只需要一個時間差就能解釋整支
   long toOuter=ofB?-(long)s.offset:s.offset,last=0;
   int total=0,hit=0;boolean ok=true;
   for(int i=0;i<probe.size();i++){
    long t=byInner?probe.timeMs[i]:probe.timeMs[i]-toOuter; // 內層的時間
    if(t<0||t>durationMs)continue;
    total++;
    if(!near(other,probe.timeMs[i]+(byInner?toOuter:-toOuter),reach,probe.hash[i]))continue;
    if(t-last>(hit==0?edge:hole)){ok=false;break;}
    hit++;last=t;
   }
   if(ok&&hit>=3&&durationMs-last<=edge&&hit*100>=total*85)return true;
  }
  return false;
 }
 private static boolean near(Print p,long at,int reach,long hash){
  int k=Arrays.binarySearch(p.timeMs,(int)Math.max(0,Math.min(Integer.MAX_VALUE,at-reach)));if(k<0)k=-k-1;
  for(;k<p.size()&&p.timeMs[k]<=at+reach;k++)if(Long.bitCount(hash^p.hash[k])<=ALIGNED_BITS)return true;
  return false;
 }

 /**
  * 從一組影片挑出可以勾選刪除的：每一支被挑出的，都整支包含在某一支「留下來」的影片裡。
  * @param order 優先保留的順序（影片編號，最想留的在前）
  * @param blocked 不能當作保留對象的影片（已移除，或使用者已勾選要刪）
  * @param inside inside[i]={內容被包含的影片, 包含它的影片}
  */
 public static boolean[] redundant(int[] order,boolean[] blocked,int[][] inside){
  boolean[] pick=new boolean[blocked.length],keep=new boolean[blocked.length];
  for(int v:order){
   if(blocked[v])continue;
   for(int[] p:inside)if(p[0]==v&&keep[p[1]]){pick[v]=true;break;}
   if(!pick[v])keep[v]=true;
  }
  return pick;
 }
}
