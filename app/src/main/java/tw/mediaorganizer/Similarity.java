package tw.mediaorganizer;

public final class Similarity {
 public static final class Signature {
  public long hash; public double r,g,b,variance,aspect;
  public Signature(long h,double red,double green,double blue,double v,double a){hash=h;r=red;g=green;b=blue;variance=v;aspect=a;}
 }
 public static boolean visual(Signature a,Signature b,int bits){
  // 雜湊差異最快、也最能淘汰，先比
  if(a==null||b==null||Long.bitCount(a.hash^b.hash)>bits||a.variance<80||b.variance<80)return false;
  if(Math.abs(Math.log(a.aspect/b.aspect))>.16)return false;
  double color=Math.abs(a.r-b.r)+Math.abs(a.g-b.g)+Math.abs(a.b-b.b);
  return color<65;
 }
 public static double cosine(float[] a,float[] b){
  if(a==null||b==null||a.length!=b.length)return -1;
  double dot=0,na=0,nb=0;
  for(int i=0;i<a.length;i++){if(!Float.isFinite(a[i])||!Float.isFinite(b[i]))return -1;dot+=a[i]*b[i];na+=a[i]*a[i];nb+=b[i]*b[i];}
  return na>1e-12&&nb>1e-12?dot/Math.sqrt(na*nb):-1;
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
