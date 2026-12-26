package tw.mediaorganizer;

import java.nio.ByteBuffer;
import java.util.*;

public class VideoPrintTest {
 static int checks;
 static void check(boolean value,String label){if(!value)throw new AssertionError(label);checks++;System.out.println("PASS "+label);}

 /** 以幾個柔和的亮度斑塊合成一張畫面，scene 決定內容。 */
 static byte[] scene(long seed,int w,int h,double shift,double gain,int noise){
  Random r=new Random(seed);int blobs=6;double[][] b=new double[blobs][4];
  for(double[] x:b){x[0]=r.nextDouble();x[1]=r.nextDouble();x[2]=.08+r.nextDouble()*.25;x[3]=r.nextDouble()*200-60;}
  Random n=new Random(seed*31+w);byte[] out=new byte[w*h];
  for(int y=0;y<h;y++)for(int x=0;x<w;x++){
   double v=90;for(double[] q:b){double dx=(double)x/w-q[0]-shift,dy=(double)y/h-q[1];v+=q[3]*Math.exp(-(dx*dx+dy*dy)/(2*q[2]*q[2]));}
   v=v*gain+(noise>0?n.nextGaussian()*noise:0);out[y*w+x]=(byte)Math.max(0,Math.min(255,(int)v));
  }
  return out;
 }
 static Long hash(byte[] f,int w,int h){return VideoPrint.hashLuma(f,0,w,h,w,1);}
 static int dist(Long a,Long b){return Long.bitCount(a^b);}

 /** 把畫面縮放後放進黑色直式畫布中央（模擬直式影片加黑邊）。 */
 static byte[] letterbox(byte[] src,int w,int h,int cw,int ch){
  byte[] out=new byte[cw*ch];Arrays.fill(out,(byte)16);
  int nh=h*cw/w,top=(ch-nh)/2;
  for(int y=0;y<nh;y++)for(int x=0;x<cw;x++)out[(top+y)*cw+x]=src[(y*h/nh)*w+(x*w/cw)];
  return out;
 }

 static VideoPrint.Print print(long[] hashes,int startMs,int stepMs){
  VideoPrint.Builder b=new VideoPrint.Builder();for(int i=0;i<hashes.length;i++)b.add(startMs+(long)i*stepMs,hashes[i]);return b.build();
 }

 public static void main(String[] args){
  // ---- 畫面雜湊 ----
  byte[] base=scene(1,640,360,0,1,0);Long h0=hash(base,640,360);
  check(h0!=null,"content frame hashed");
  check(dist(h0,hash(scene(1,1280,720,0,1,6),1280,720))<=6,"different resolution and noise stay close");
  check(dist(h0,hash(scene(1,640,360,0,1.15,0),640,360))<=6,"brightness change stays close");
  check(dist(h0,hash(scene(1,640,360,.01,1,3),640,360))<=10,"slight motion stays close");
  check(dist(h0,hash(scene(2,640,360,0,1,0),640,360))>12,"different scene is far");
  byte[] boxed=letterbox(base,640,360,720,1280);
  check(dist(h0,hash(boxed,720,1280))<=8,"vertical letterbox cropped before hashing");
  byte[] black=new byte[640*360];Arrays.fill(black,(byte)16);
  check(hash(black,640,360)==null,"black frame skipped");
  byte[] gray=new byte[640*360];Arrays.fill(gray,(byte)128);
  check(hash(gray,640,360)==null,"flat frame skipped");
  check(VideoPrint.hashLuma(base,0,10,10,10,1)==null,"tiny frame rejected");

  // ByteBuffer 與交錯像素（pixelStride 2、含 row padding）結果一致
  int stride=640*2+64;byte[] wide=new byte[stride*360];
  for(int y=0;y<360;y++)for(int x=0;x<640;x++)wide[y*stride+x*2]=base[y*640+x];
  check(h0.equals(VideoPrint.hashLuma(ByteBuffer.wrap(wide),0,640,360,stride,2)),"ByteBuffer with stride matches array");
  byte[] offsetBuf=new byte[100+640*360];System.arraycopy(base,0,offsetBuf,100,base.length);
  check(h0.equals(VideoPrint.hashLuma(offsetBuf,100,640,360,640,1)),"plane offset honored");
  int[] argb=new int[640*360];for(int i=0;i<argb.length;i++){int v=base[i]&255;argb[i]=0xFF000000|(v<<16)|(v<<8)|v;}
  check(dist(h0,VideoPrint.hashArgb(argb,640,360))<=2,"bitmap path compatible with luma path");

  // ---- 比對 ----
  Random r=new Random(42);
  long[] a=new long[120],b=new long[60],c=new long[80];
  for(int i=0;i<a.length;i++)a[i]=r.nextLong();
  for(int i=0;i<b.length;i++)b[i]=r.nextLong();
  for(int i=0;i<c.length;i++)c[i]=r.nextLong();
  // B 的 10..19 秒 = A 的 70..79 秒（加 3 位元雜訊）
  for(int i=0;i<10;i++)b[10+i]=a[70+i]^(7L<<(i*5));
  List<VideoPrint.Print> ps=new ArrayList<>(Arrays.asList(print(a,0,1000),print(b,300,1000),print(c,0,1000)));
  List<VideoPrint.Match> m=VideoPrint.find(ps,10,3,1000,null);
  check(m.size()==1&&m.get(0).a==0&&m.get(0).b==1,"shared segment found between A and B only");
  check(m.get(0).frames==10,"all shared frames counted");
  check(m.get(0).startA==70000&&m.get(0).endA==79000,"segment time in A");
  check(m.get(0).startB==10300&&m.get(0).endB==19300,"segment time in B");

  // 只有 2 張相符：不足 3 張
  long[] d=c.clone();d[5]=a[3];d[6]=a[4];
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(d,0,1000)),10,3,1000,null).isEmpty(),"two matching frames insufficient");
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(d,0,1000)),10,2,1000,null).size()==1,"minFrames respected");

  // 時間位移不一致（同樣的畫面但順序打亂）不算
  long[] e=c.clone();e[2]=a[50];e[30]=a[10];e[60]=a[90];e[75]=a[20];
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(e,0,1000)),10,3,1000,null).isEmpty(),"inconsistent offsets rejected");

  // 允許 ±1 秒的取樣誤差（不同編碼的取樣時間對不齊）
  long[] f=c.clone();
  for(int i=0;i<6;i++)f[20+i]=a[40+i];
  VideoPrint.Builder jitter=new VideoPrint.Builder();
  for(int i=0;i<f.length;i++)jitter.add(i*1000L+(i%2==0?600:-400),f[i]);
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),jitter.build()),10,3,1000,null).size()==1,"sampling jitter tolerated");

  // 雙方都是同一張靜止畫面（例如同一個房間），不能只靠它判定
  long still=r.nextLong();long[] s1=new long[30],s2=new long[30];
  for(int i=0;i<30;i++){s1[i]=still^(1L<<(i%3));s2[i]=still^(1L<<(i%4));}
  check(VideoPrint.find(Arrays.asList(print(s1,0,1000),print(s2,0,1000)),10,3,1000,null).isEmpty(),"static identical scene alone not a match");

  // 鏈狀：A~B、B~C → 呼叫端會併成同一組；這裡確認兩對都被找到
  long[] g=new long[50];for(int i=0;i<g.length;i++)g[i]=r.nextLong();
  for(int i=0;i<5;i++)g[30+i]=b[40+i];
  List<VideoPrint.Match> chain=VideoPrint.find(Arrays.asList(print(a,0,1000),print(b,0,1000),print(g,0,1000)),10,3,1000,null);
  check(chain.size()==2,"each overlapping pair reported");

  check(VideoPrint.find(ps,10,3,1000,()->true).isEmpty(),"cancel stops matching");
  check(VideoPrint.find(new ArrayList<>(),10,3,1000,null).isEmpty(),"no videos no matches");
  check(VideoPrint.find(Arrays.asList(null,print(a,0,1000)),10,3,1000,null).isEmpty(),"missing print ignored");

  // 效能：500 支、每支 600 張畫面（共 30 萬張），比對要在數秒內完成
  List<VideoPrint.Print> many=new ArrayList<>();
  for(int v=0;v<500;v++){long[] x=new long[600];for(int i=0;i<x.length;i++)x[i]=r.nextLong();many.add(print(x,0,1000));}
  long t0=System.nanoTime();List<VideoPrint.Match> big=VideoPrint.find(many,10,3,1000,null);long ms=(System.nanoTime()-t0)/1_000_000;
  System.out.println("  300k frames matched in "+ms+" ms");
  check(big.isEmpty()&&ms<10000,"large library matched quickly without false matches");

  // ---- 左右翻轉、旋轉 ----
  byte[] flip=new byte[base.length];for(int y=0;y<360;y++)for(int x=0;x<640;x++)flip[y*640+x]=base[y*640+639-x];
  check(dist(VideoPrint.mirror(h0),hash(flip,640,360))<=6,"mirrored hash predicts flipped frame");
  byte[] turned=new byte[base.length]; // 逆時針躺著存放：順時針轉 90 度後等於 base
  for(int y=0;y<360;y++)for(int x=0;x<640;x++)turned[(639-x)*360+y]=base[y*640+x];
  check(dist(h0,VideoPrint.hashLuma(ByteBuffer.wrap(turned),0,360,640,360,1,90))<=2,"rotation 90 normalised");
  check(dist(h0,VideoPrint.hashLuma(ByteBuffer.wrap(turned),0,360,640,360,1,0))>12,"unrotated frame would not match");
  byte[] upside=new byte[base.length];for(int i=0;i<base.length;i++)upside[base.length-1-i]=base[i];
  check(dist(h0,VideoPrint.hashLuma(ByteBuffer.wrap(upside),0,640,360,640,1,180))<=2,"rotation 180 normalised");
  long[] fl=c.clone();for(int i=0;i<8;i++)fl[20+i]=VideoPrint.mirror(a[30+i]);
  m=VideoPrint.find(Arrays.asList(print(a,0,1000),print(fl,0,1000)),10,3,1000,null);
  check(m.size()==1&&m.get(0).mirrored&&m.get(0).startA==30000&&m.get(0).startB==20000,"flipped segment found");

  // ---- 多段、散落、候選召回 ----
  long[] mix=c.clone();for(int i=0;i<8;i++){mix[5+i]=a[60+i];mix[40+i]=a[10+i];}
  m=VideoPrint.find(Arrays.asList(print(a,0,1000),print(mix,0,1000)),10,3,1000,null);
  check(m.size()==1&&m.get(0).segments.size()==2&&m.get(0).frames==16,"two separate segments both reported");
  long[] far=new long[120];for(int i=0;i<120;i++)far[i]=r.nextLong();far[5]=a[5];far[45]=a[45];far[100]=a[100];
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(far,0,1000)),10,3,1000,null).isEmpty(),"scattered coincidences rejected");
  long[] noisy=c.clone();for(int i=0;i<4;i++)noisy[10+i]=a[20+i]^0x0007000300070003L; // 10 位元分散在四個區塊
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(noisy,0,1000)),10,3,1000,null).size()==1,"evenly spread bit errors still found");
  long[] weak=c.clone();for(int i=0;i<3;i++)weak[10+i]=a[20+i]^0x0007000F00070003L;
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(weak,0,1000)),12,3,1000,null).isEmpty(),"borderline loose match needs more frames");
  weak[13]=a[23]^0x0007000F00070003L;
  check(VideoPrint.find(Arrays.asList(print(a,0,1000),print(weak,0,1000)),12,3,1000,null).size()==1,"loose match accepted with one more frame");

  // ---- 包含關係與可勾選刪除 ----
  VideoPrint.Print full=print(a,0,1000),cut=print(Arrays.copyOfRange(a,30,70),0,1000);
  m=VideoPrint.find(Arrays.asList(full,cut),10,3,1000,null);
  check(VideoPrint.contained(m.get(0),true,cut,full,40000),"trimmed clip is inside the full video");
  check(!VideoPrint.contained(m.get(0),false,full,cut,120000),"full video is not inside the clip");
  VideoPrint.Print half=print(mix,0,1000);
  m=VideoPrint.find(Arrays.asList(full,half),10,3,1000,null);
  check(!VideoPrint.contained(m.get(0),true,half,full,80000),"partly shared video is not contained");
  long[] hole=Arrays.copyOfRange(a,30,70);for(int i=15;i<25;i++)hole[i]=r.nextLong();
  m=VideoPrint.find(Arrays.asList(full,print(hole,0,1000)),10,3,1000,null);
  check(!VideoPrint.contained(m.get(0),true,print(hole,0,1000),full,40000),"clip with replaced middle is not contained");
  check(!VideoPrint.contained(VideoPrint.find(Arrays.asList(full,cut),10,3,1000,null).get(0),true,cut,full,60000),"unsampled tail is not contained");

  long[] tail=Arrays.copyOfRange(a,30,110);for(int i=71;i<80;i++)tail[i]=r.nextLong();
  m=VideoPrint.find(Arrays.asList(full,print(tail,0,1000)),10,3,1000,null);
  check(!VideoPrint.contained(m.get(0),true,print(tail,0,1000),full,80000),"clip with its own ending is not contained");
  long[] sparse=Arrays.copyOfRange(a,30,110);for(int i=0;i<80;i++)if(i%6!=0)sparse[i]=r.nextLong();
  m=VideoPrint.find(Arrays.asList(full,print(sparse,0,1000)),10,3,1000,null);
  check(m.isEmpty()||!VideoPrint.contained(m.get(0),true,print(sparse,0,1000),full,80000),"clip matching one second in six is not contained");
  long[] half2=new long[60];for(int i=0;i<60;i++)half2[i]=a[i*2];
  m=VideoPrint.find(Arrays.asList(print(half2,0,2000),cut),10,3,1000,null);
  check(VideoPrint.contained(m.get(0),true,cut,print(half2,0,2000),40000),"clip inside a sparsely sampled long video");
  check(!VideoPrint.contained(m.get(0),true,cut,print(half2,0,3000),40000),"too sparsely sampled video proves nothing");

  boolean[] none=new boolean[3];
  check(Arrays.equals(VideoPrint.redundant(new int[]{0,1,2},none,new int[][]{{1,0}}),new boolean[]{false,true,false}),"only contained video picked");
  check(Arrays.equals(VideoPrint.redundant(new int[]{0,1,2},none,new int[][]{{0,1},{1,0},{1,2},{2,1}}),new boolean[]{false,true,false}),"chain keeps a container for every pick");
  check(Arrays.equals(VideoPrint.redundant(new int[]{0,1,2},new boolean[]{true,false,false},new int[][]{{1,0}}),new boolean[3]),"nothing picked once its container is gone");

  // ---- 記憶體：大量共用片頭、大量靜止畫面 ----
  long[] intro=new long[10];for(int i=0;i<10;i++)intro[i]=r.nextLong();
  many.clear();for(int v=0;v<800;v++){long[] x=new long[60];for(int i=0;i<60;i++)x[i]=i<10?intro[i]:r.nextLong();many.add(print(x,0,1000));}
  check(VideoPrint.find(many,10,3,1000,null).size()==800*799/2,"800 videos sharing an intro");
  many.clear();for(int v=0;v<400;v++){long[] x=new long[300];for(int i=0;i<300;i++)x[i]=still^(1L<<r.nextInt(64));many.add(print(x,0,1000));}
  t0=System.nanoTime();check(VideoPrint.find(many,10,3,1000,null).isEmpty(),"400 static videos handled");
  System.out.println("  static library in "+(System.nanoTime()-t0)/1_000_000+" ms");

  System.out.println(checks+" video print checks passed");
 }
}
