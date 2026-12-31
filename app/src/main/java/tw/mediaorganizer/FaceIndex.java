package tw.mediaorganizer;

import java.util.ArrayList;
import java.util.List;

/**
 * 每組人物的代表臉，找出最像的一組（純邏輯，可在電腦上測試）。
 *
 * 臉多時要比很多次：先比前 HEAD 維，其餘部分最多能加多少可由兩邊的長度算出上限（柯西不等式），
 * 加上去也達不到門檻的就不必比完。只是省略不可能的，結果和逐一比完相同。
 */
final class FaceIndex {
 private static final int HEAD=96;
 /** 容許浮點誤差，寧可多比幾個也不漏掉。 */
 private static final float SLACK=1e-4f;
 private final List<float[]> people=new ArrayList<>();
 /** 每組的前 HEAD 維連續存放（不足補 0），大多數比對只會讀到這裡。 */
 private float[] heads=new float[64*HEAD],tails=new float[64];

 /** 新增一組，編號依序為 0、1、2… */
 void add(float[] v){
  int n=people.size();
  if(n==tails.length){tails=java.util.Arrays.copyOf(tails,n*2);heads=java.util.Arrays.copyOf(heads,n*2*HEAD);}
  System.arraycopy(v,0,heads,n*HEAD,Math.min(HEAD,v.length));
  tails[n]=tail(v);people.add(v);
 }
 /** @return 相似度達到 threshold 之中最像的一組；都不到時為 -1 */
 int find(float[] v,double threshold){
  int best=-1,count=people.size(),head=Math.min(HEAD,v.length);double score=threshold;
  float tail=tail(v),floor=(float)score-SLACK;
  for(int i=0;i<count;i++){
   float s=dot(v,heads,i*HEAD,0,head);
   if(s+tail*tails[i]<floor)continue;
   float[] p=people.get(i);if(p.length!=v.length)continue;
   s+=dot(v,p,0,head,v.length);
   if(s>=score){score=s;best=i;floor=s-SLACK;}
  }
  return best;
 }
 private static float tail(float[] v){int head=Math.min(HEAD,v.length);return (float)Math.sqrt(dot(v,v,0,head,v.length));}
 /** a 的 from..to 與 b 從 at+from 開始的同樣長度。 */
 private static float dot(float[] a,float[] b,int at,int from,int to){
  float w=0,x=0,y=0,z=0;int i=from;
  for(;i+3<to;i+=4){int j=at+i;w+=a[i]*b[j];x+=a[i+1]*b[j+1];y+=a[i+2]*b[j+2];z+=a[i+3]*b[j+3];}
  for(;i<to;i++)w+=a[i]*b[at+i];
  return w+x+y+z;
 }
}
