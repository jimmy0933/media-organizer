package tw.mediaorganizer;

public final class Similarity {
 public static final class Signature {
  public long hash; public double r,g,b,variance,aspect;
  public Signature(long h,double red,double green,double blue,double v,double a){hash=h;r=red;g=green;b=blue;variance=v;aspect=a;}
 }
 public static boolean visual(Signature a,Signature b,int bits){
  if(a==null||b==null||a.variance<80||b.variance<80)return false;
  if(Math.abs(Math.log(a.aspect/b.aspect))>.16)return false;
  double color=Math.abs(a.r-b.r)+Math.abs(a.g-b.g)+Math.abs(a.b-b.b);
  return Long.bitCount(a.hash^b.hash)<=bits && color<65;
 }
 public static double cosine(float[] a,float[] b){
  if(a==null||b==null||a.length!=b.length)return -1;
  double dot=0,na=0,nb=0;
  for(int i=0;i<a.length;i++){if(!Float.isFinite(a[i])||!Float.isFinite(b[i]))return -1;dot+=a[i]*b[i];na+=a[i]*a[i];nb+=b[i]*b[i];}
  return na>1e-12&&nb>1e-12?dot/Math.sqrt(na*nb):-1;
 }
 public static String escapeLike(String s){
  if(s==null)return "";
  return s.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");
 }
 public static boolean video(Signature[] a,Signature[] b,int bits){
  if(a==null||b==null||a.length<3||b.length<3)return false;
  int n=Math.min(a.length,b.length),matches=0;
  for(int i=0;i<n;i++)if(visual(a[i],b[i],bits))matches++;
  return matches>=Math.max(3,(int)Math.ceil(n*.6));
 }
 /** 部分重複的連續區段，單位為取樣畫面索引。 */
 public static final class Segment {
  public final int startA,startB,length;
  public Segment(int a,int b,int n){startA=a;startB=b;length=n;}
 }
 /**
  * 在兩支影片的密集取樣畫面中，找最長的連續對應區段（允許中間漏掉單一畫面）。
  * 對每個位移 d=j-i 沿對角線掃描，因此片頭被剪掉、只共用一段內容都能找到。
  * @param minFrames 區段至少要有多少張相符畫面才算
  */
 public static Segment partial(Signature[] a,Signature[] b,int bits,int minFrames){
  if(a==null||b==null||minFrames<1||a.length<minFrames||b.length<minFrames)return null;
  Segment best=null;
  for(int d=-(b.length-minFrames);d<=a.length-minFrames;d++){
   int i0=Math.max(0,-d),i1=Math.min(a.length,b.length-d);
   int start=-1,last=-1,matched=0;
   for(int i=i0;i<=i1;i++){
    boolean hit=i<i1&&quick(a[i],b[i+d],bits);
    if(hit){if(start<0){start=i;matched=0;}last=i;matched++;}
    if(start>=0&&(!hit&&i-last>=2||i==i1)){
     int len=last-start+1;
     if(matched>=minFrames&&(best==null||matched>best.length))best=new Segment(start,start+d,len);
     start=-1;
    }
   }
  }
  return best;
 }
 private static boolean quick(Signature x,Signature y,int bits){
  return x!=null&&y!=null&&Long.bitCount(x.hash^y.hash)<=bits&&visual(x,y,bits);
 }
}
