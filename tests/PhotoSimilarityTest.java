package tw.mediaorganizer;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.List;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** 用畫出來的截圖和真實畫面檢查「相似照片」：不同內容不可湊成一組，縮小或重新壓縮的同一張要認得出來。 */
public class PhotoSimilarityTest {
 static final int[] BITS={5,8,12};static int checks;
 static void check(boolean v,String l){if(!v)throw new AssertionError(l);checks++;System.out.println("PASS "+l);}
 static BufferedImage scale(BufferedImage s,int max){
  double k=Math.min(1,max/(double)Math.max(s.getWidth(),s.getHeight()));int w=Math.max(1,(int)(s.getWidth()*k)),h=Math.max(1,(int)(s.getHeight()*k));
  BufferedImage o=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);Graphics g=o.createGraphics();g.drawImage(s.getScaledInstance(w,h,Image.SCALE_AREA_AVERAGING),0,0,null);g.dispose();return o;
 }
 static Similarity.Signature sig(BufferedImage full){BufferedImage s=scale(full,640);int w=s.getWidth(),h=s.getHeight();return Similarity.signature(s.getRGB(0,0,w,h,null,0,w),w,h);}
 static BufferedImage recompress(BufferedImage s,int max,float quality)throws Exception{
  ByteArrayOutputStream o=new ByteArrayOutputStream();ImageWriter w=ImageIO.getImageWritersByFormatName("jpg").next();ImageWriteParam p=w.getDefaultWriteParam();p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);p.setCompressionQuality(quality);
  try(MemoryCacheImageOutputStream out=new MemoryCacheImageOutputStream(o)){w.setOutput(out);w.write(null,new IIOImage(scale(s,max),null,null),p);}w.dispose();return ImageIO.read(new ByteArrayInputStream(o.toByteArray()));
 }
 static void line(Graphics2D g,Random r,int x,int y,int w){int end=x+w;while(x<end-40){int c=2+r.nextInt(6);for(int i=0;i<c&&x<end-20;i++){g.fillRect(x,y,3,26);g.fillRect(x,y+r.nextInt(3)*12,14,3);x+=20;}x+=14;}}
 static BufferedImage chat(int seed,boolean dark){
  Random r=new Random(seed);BufferedImage b=new BufferedImage(540,1170,BufferedImage.TYPE_INT_RGB);Graphics2D g=b.createGraphics();g.scale(.5,.5);
  g.setColor(dark?new Color(18,18,18):Color.WHITE);g.fillRect(0,0,1080,2340);g.setColor(dark?new Color(30,30,30):new Color(245,245,245));g.fillRect(0,0,1080,220);
  for(int y=260;y<2150;){boolean me=r.nextBoolean();int w=250+r.nextInt(550),h=90+r.nextInt(3)*60,x=me?1040-w:120;g.setColor(me?new Color(120,220,120):dark?new Color(50,50,50):new Color(232,232,232));g.fillRoundRect(x,y,w,h,40,40);g.setColor(me||!dark?Color.BLACK:Color.WHITE);for(int l=0;l<h/60;l++)line(g,r,x+30,y+30+l*60,w-60);y+=h+40;}
  g.dispose();return b;
 }
 static BufferedImage document(int seed){
  Random r=new Random(seed);BufferedImage b=new BufferedImage(540,1170,BufferedImage.TYPE_INT_RGB);Graphics2D g=b.createGraphics();g.scale(.5,.5);g.setColor(Color.WHITE);g.fillRect(0,0,1080,2340);g.setColor(Color.BLACK);
  for(int y=200;y<2200;y+=60)if(r.nextInt(9)>0)line(g,r,60,y,r.nextInt(5)==0?300+r.nextInt(500):950);g.dispose();return b;
 }
 static int pairs(List<Similarity.Signature> s,int bits){int n=0;for(int i=0;i<s.size();i++)for(int j=0;j<i;j++)if(Similarity.visual(s.get(i),s.get(j),bits))n++;return n;}
 public static void main(String[] args)throws Exception{
  List<Similarity.Signature> light=new ArrayList<>(),dark=new ArrayList<>(),docs=new ArrayList<>();
  for(int i=0;i<50;i++){light.add(sig(chat(i,false)));dark.add(sig(chat(i,true)));docs.add(sig(document(i)));}
  System.out.println("  誤判對數（一般）亮/暗/文件 "+pairs(light,8)+"/"+pairs(dark,8)+"/"+pairs(docs,8)+" 共 1225");
  check(pairs(light,5)==0&&pairs(dark,5)==0&&pairs(docs,5)==0,"different screenshots are never grouped (strict)");
  check(pairs(light,8)<=12&&pairs(dark,8)<=12&&pairs(docs,8)<=12,"different screenshots are rarely grouped (normal)");
  int same=0;for(int i=0;i<20;i++)if(Similarity.visual(light.get(i),sig(recompress(chat(i,false),400,.6f)),5))same++;
  check(same>=18,"resized screenshot recognised ("+same+"/20)");

  File[] files=new File("tests/fixtures/photos").listFiles((d,n)->n.endsWith(".jpg"));Arrays.sort(files);
  List<BufferedImage> photos=new ArrayList<>();List<Similarity.Signature> s=new ArrayList<>();
  for(File f:files){BufferedImage b=ImageIO.read(f);photos.add(b);s.add(sig(b));}
  check(files.length>=10&&pairs(s,8)==0,"different real scenes stay apart");
  int hit=0,total=0;
  for(int i=0;i<photos.size();i++)for(int max:new int[]{960,600,480,320}){if(s.get(i).variance<80)continue;total++;if(Similarity.visual(s.get(i),sig(recompress(photos.get(i),max,.5f)),5))hit++;}
  check(total>=32&&hit*100>=total*95,"recompressed or shrunk photo recognised ("+hit+"/"+total+")");
  System.out.println(checks+" photo similarity checks passed");
 }
}
