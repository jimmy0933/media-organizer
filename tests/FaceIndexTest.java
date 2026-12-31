package tw.mediaorganizer;

import java.util.*;

/** 加速後的人物分組必須和逐一比對的結果相同。 */
public class FaceIndexTest {
 static int checks;
 static void check(boolean v,String l){if(!v)throw new AssertionError(l);checks++;System.out.println("PASS "+l);}
 /** concentrated：前幾維特別大，讓提早淘汰的判斷更常落在邊界。 */
 static List<float[]> faces(int n,long seed,boolean concentrated,float noise){
  Random r=new Random(seed);List<float[]> out=new ArrayList<>();
  for(int i=0;i<n;i++){
   float[] v=new float[192];float[] base=i>0&&r.nextInt(10)<6?out.get(r.nextInt(i)):null;
   for(int k=0;k<192;k++)v[k]=base!=null?base[k]+(float)r.nextGaussian()*noise:(float)r.nextGaussian()*(concentrated&&k<20?6:1);
   out.add(Similarity.unit(v));
  }
  return out;
 }
 static int[] slow(List<float[]> faces,double threshold){
  int[] out=new int[faces.size()];List<float[]> groups=new ArrayList<>();
  for(int i=0;i<out.length;i++){
   int best=-1;double score=threshold;
   for(int g=0;g<groups.size();g++){double s=Similarity.dot(faces.get(i),groups.get(g));if(s>=score){score=s;best=g;}}
   if(best<0){best=groups.size();groups.add(faces.get(i));}
   out[i]=best;
  }
  return out;
 }
 static int[] fast(List<float[]> faces,double threshold){
  int[] out=new int[faces.size()];FaceIndex index=new FaceIndex();int groups=0;
  for(int i=0;i<out.length;i++){int g=index.find(faces.get(i),threshold);if(g<0){g=groups++;index.add(faces.get(i));}out[i]=g;}
  return out;
 }
 public static void main(String[] args){
  FaceIndex empty=new FaceIndex();
  check(empty.find(Similarity.unit(new float[]{1,2,3}),.5)==-1,"no people yet");
  empty.add(Similarity.unit(new float[]{1,2,3}));
  check(empty.find(Similarity.unit(new float[]{1,2,3}),.72)==0&&empty.find(Similarity.unit(new float[]{-1,2,-3}),.72)==-1,"short vectors work");
  for(boolean concentrated:new boolean[]{false,true})for(float noise:new float[]{.03f,.06f})for(double t:new double[]{.72,.65,.58}){
   List<float[]> f=faces(1500,7,concentrated,noise);
   check(Arrays.equals(slow(f,t),fast(f,t)),"same groups as comparing everything ("+(concentrated?"concentrated":"even")+", noise "+noise+", "+t+")");
  }
  List<float[]> many=faces(8000,3,false,.03f);
  long a=System.nanoTime();int[] s=slow(many,.72);long b=System.nanoTime();int[] q=fast(many,.72);long c=System.nanoTime();
  System.out.println("  8000 張臉：逐一比對 "+(b-a)/1000000+"ms，現在 "+(c-b)/1000000+"ms");
  check(Arrays.equals(s,q),"same groups for many faces");
  System.out.println(checks+" face index checks passed");
 }
}
