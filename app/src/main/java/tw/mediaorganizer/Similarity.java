package tw.mediaorganizer;

public final class Similarity {
 public static final class Signature {
  public long hash; public double r,g,b,variance,aspect;
  public Signature(long h,double red,double green,double blue,double v,double a){hash=h;r=red;g=green;b=blue;variance=v;aspect=a;}
 }
 /** 明暗差不到這個值視為一樣亮：大片同色的區塊，重新壓縮後的微小雜訊才不會改變結果。再大會讓不同的截圖變像。 */
 private static final double FLAT=.2;
 /**
  * 照片簽名：分成 9×8 格，每格取整塊的平均顏色，再比較左右相鄰格的明暗。
  * 一定要整塊平均：只取幾個點的話，截圖常常只取到背景，不同的內容會變成一樣。
  */
 static Signature signature(int[] argb,int w,int h){
  double[] gray=new double[72];double r=0,g=0,b=0,sum=0,sq=0;
  for(int y=0;y<8;y++)for(int x=0;x<9;x++){
   int x0=x*w/9,x1=Math.max(x0+1,(x+1)*w/9),y0=y*h/8,y1=Math.max(y0+1,(y+1)*h/8);
   long cr=0,cg=0,cb=0;
   for(int j=y0;j<y1;j++)for(int i=x0;i<x1;i++){int c=argb[Math.min(h-1,j)*w+Math.min(w-1,i)];cr+=c>>16&255;cg+=c>>8&255;cb+=c&255;}
   double n=(double)(x1-x0)*(y1-y0),R=cr/n,G=cg/n,B=cb/n,l=.299*R+.587*G+.114*B;
   r+=R;g+=G;b+=B;sum+=l;sq+=l*l;gray[y*9+x]=l;
  }
  long hash=0;for(int y=0;y<8;y++)for(int x=0;x<8;x++)if(gray[y*9+x]>gray[y*9+x+1]+FLAT)hash|=1L<<(y*8+x);
  return new Signature(hash,r/72,g/72,b/72,sq/72-Math.pow(sum/72,2),(double)w/h);
 }
 public static boolean visual(Signature a,Signature b,int bits){
  // 雜湊差異最快、也最能淘汰，先比
  if(a==null||b==null||Long.bitCount(a.hash^b.hash)>bits||a.variance<80||b.variance<80)return false;
  if(Math.abs(Math.log(a.aspect/b.aspect))>.16)return false;
  double color=Math.abs(a.r-b.r)+Math.abs(a.g-b.g)+Math.abs(a.b-b.b);
  return color<65;
 }
 /** 正規化成長度 1，之後用 dot 就等於餘弦相似度；含無效數值或全零時回傳 null。 */
 public static float[] unit(float[] v){
  double n=0;for(float x:v){if(Float.isNaN(x)||Float.isInfinite(x))return null;n+=x*x;}
  if(n<=1e-12)return null;
  n=Math.sqrt(n);float[] o=new float[v.length];for(int i=0;i<v.length;i++)o[i]=(float)(v[i]/n);return o;
 }
 public static float dot(float[] a,float[] b){
  if(a==null||b==null||a.length!=b.length)return -1;
  float d=0;for(int i=0;i<a.length;i++)d+=a[i]*b[i];return d;
 }
 /** 依序挑出彼此相似度都低於 threshold 的向量（同一個人只留第一張），最多 max 個；回傳索引。 */
 static java.util.List<Integer> distinct(java.util.List<float[]> vectors,double threshold,int max){
  java.util.List<Integer> kept=new java.util.ArrayList<>();
  for(int i=0;i<vectors.size()&&kept.size()<max;i++){
   boolean same=false;for(int k:kept)if(dot(vectors.get(k),vectors.get(i))>=threshold){same=true;break;}
   if(!same)kept.add(i);
  }
  return kept;
 }
 public static String escapeLike(String s){
  if(s==null)return "";
  return s.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");
 }
}
