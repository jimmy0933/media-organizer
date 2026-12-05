package tw.mediaorganizer;
public class SimilarityTest {
 static int checks;
 static void check(boolean value,String label){if(!value)throw new AssertionError(label);checks++;System.out.println("PASS "+label);}
 public static void main(String[] args){
  Similarity.Signature a=new Similarity.Signature(0x123456789abcdefL,120,80,60,1200,1.5);
  Similarity.Signature b=new Similarity.Signature(a.hash^7,124,82,58,1000,1.5);
  check(Similarity.visual(a,b,5),"near visual variant grouped");
  check(!Similarity.visual(a,new Similarity.Signature(a.hash,120,80,60,0,1.5),5),"blank frames excluded");
  check(!Similarity.visual(a,new Similarity.Signature(a.hash,120,80,60,1200,.7),5),"incompatible aspect excluded");
  check(!Similarity.visual(a,new Similarity.Signature(a.hash,255,0,255,1200,1.5),5),"different colors excluded");
  check(!Similarity.visual(a,new Similarity.Signature(~a.hash,120,80,60,1200,1.5),5),"different hashes excluded");
  check(Similarity.video(new Similarity.Signature[]{a,a,a,a,a,a,a},new Similarity.Signature[]{b,b,b,b,b,null,null},5),"video majority frames accepted");
  check(!Similarity.video(new Similarity.Signature[]{a,a,a,a,a,a,a},new Similarity.Signature[]{b,null,null,null,null,null,null},5),"one matching frame insufficient");
  check(Math.abs(Similarity.cosine(new float[]{1,2},new float[]{2,4})-1)<1e-6,"embedding scale invariance");
  check(Similarity.cosine(new float[]{1,0},new float[]{0,1})==0,"different embedding directions");
  check(Similarity.cosine(new float[]{0,0},new float[]{0,0})==-1,"zero embeddings rejected");
  check(Similarity.cosine(new float[]{Float.NaN},new float[]{1})==-1,"nonfinite embeddings rejected");
  check(!Similarity.visual(null,a,5),"unreadable image excluded");
  check(Similarity.escapeLike("trip_2026%").equals("trip\\_2026\\%"),"SQL LIKE wildcards escaped");
  java.util.Random rnd=new java.util.Random(7);
  Similarity.Signature[] longA=new Similarity.Signature[40],longB=new Similarity.Signature[30];
  for(int i=0;i<longA.length;i++)longA[i]=new Similarity.Signature(rnd.nextLong(),100+i,90,80,1500,1.78);
  for(int i=0;i<longB.length;i++)longB[i]=new Similarity.Signature(rnd.nextLong(),30,200-i,40,1500,1.78);
  for(int i=0;i<8;i++)longB[5+i]=new Similarity.Signature(longA[20+i].hash^1,longA[20+i].r,longA[20+i].g,longA[20+i].b,1500,1.78);
  Similarity.Segment seg=Similarity.partial(longA,longB,5,5);
  check(seg!=null&&seg.startA==20&&seg.startB==5&&seg.length==8,"partial segment found at different offsets");
  check(Similarity.partial(longA,longB,5,9)==null,"segment shorter than minimum rejected");
  longB[8]=new Similarity.Signature(~longB[8].hash,1,1,1,1500,1.78);
  seg=Similarity.partial(longA,longB,5,5);
  check(seg!=null&&seg.length==8,"single missed frame tolerated");
  longB[7]=longB[8];longB[9]=longB[8];
  check(Similarity.partial(longA,longB,5,5)==null,"broken run no longer matches");
  Similarity.Signature[] other=new Similarity.Signature[30];
  for(int i=0;i<other.length;i++)other[i]=new Similarity.Signature(rnd.nextLong(),250,10,10,1500,1.78);
  check(Similarity.partial(longA,other,5,5)==null,"unrelated videos not partial");
  check(Similarity.partial(null,longA,5,5)==null&&Similarity.partial(new Similarity.Signature[2],longA,5,5)==null,"too short or missing signatures rejected");
  System.out.println(checks+" checks passed");
 }
}
