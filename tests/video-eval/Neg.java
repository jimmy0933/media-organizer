import tw.mediaorganizer.VideoPrint;
import java.io.*;import java.nio.file.*;import java.util.*;
public class Neg{
 static String run(String... c)throws Exception{Process p=new ProcessBuilder(c).redirectError(ProcessBuilder.Redirect.DISCARD).start();String s=new String(p.getInputStream().readAllBytes());p.waitFor();return s;}
 public static void main(String[] a)throws Exception{
  File dir=new File(a[0]);int bits=Integer.parseInt(a[1]),mf=Integer.parseInt(a[2]);
  File[] fs=dir.listFiles((d,n)->n.endsWith(".mp4"));Arrays.sort(fs);
  List<VideoPrint.Print> ps=new ArrayList<>();
  for(File f:fs){
   String[] wh=run("ffprobe","-v","error","-select_streams","v:0","-show_entries","stream=width,height","-of","csv=p=0",f.getPath()).trim().split(",");
   int w=Integer.parseInt(wh[0]),h=Integer.parseInt(wh[1]);
   File g=new File(f.getPath()+".grid1");
   if(!g.exists())new ProcessBuilder("ffmpeg","-v","error","-i",f.getPath(),"-vf","fps=1:round=near","-f","rawvideo","-pix_fmt","gray","-y",g.getPath()).start().waitFor();
   byte[] all=Files.readAllBytes(g.toPath());VideoPrint.Builder b=new VideoPrint.Builder();
   for(int i=0;i<all.length/(w*h);i++){Long hv=VideoPrint.hashLuma(all,i*w*h,w,h,w,1);if(hv!=null)b.add(i*1000L,hv);}
   ps.add(b.build());
  }
  List<VideoPrint.Match> ms=VideoPrint.find(ps,bits,mf,1000,null);
  int n=fs.length;System.out.println("videos="+n+" pairs="+(n*(n-1)/2)+" bits="+bits+" minFrames="+mf+" matches="+ms.size());
  for(VideoPrint.Match m:ms)System.out.println("  "+fs[m.a].getName()+" "+fs[m.b].getName()+" frames="+m.frames+" A "+m.startA/1000+"-"+m.endA/1000+" B "+m.startB/1000+"-"+m.endB/1000);
 }
}
