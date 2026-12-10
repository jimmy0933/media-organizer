import tw.mediaorganizer.VideoPrint;
import java.io.*;import java.nio.file.*;import java.util.*;
public class Eval {
 // [來源, 起, 迄] 片段（秒）
 static Map<String,double[][]> truth=new LinkedHashMap<>();
 static String[] src={"ed","sintel","bbb"};
 static void t(String name,double[]... segs){truth.put(name,segs);}
 static{
  t("s1_ed_full.mp4",new double[]{0,0,654});t("s2_sintel_full.mp4",new double[]{1,0,888});t("s3_bbb_trailer.mov",new double[]{2,0,33});
  t("p1_ed_losslesscut.mp4",new double[]{0,120,300});t("p2_ed_reenc720.mp4",new double[]{0,200,260});t("p3_sintel_20s_30fps.mp4",new double[]{1,400,420});
  t("p4_compilation_ed_sintel.mp4",new double[]{0,500,515},new double[]{1,100,115});t("p5_sintel_hevc_bright.mp4",new double[]{1,600,660});
  t("p6_ed_vertical_letterbox.mp4",new double[]{0,300,340});t("p7_trailer_plus_8s_sintel.mp4",new double[]{2,0,33},new double[]{1,700,708});
  t("n1_ed_000_100.mp4",new double[]{0,0,100});t("n2_ed_400_500.mp4",new double[]{0,400,500});t("n3_sintel_000_060.mp4",new double[]{1,0,60});t("n4_sintel_300_360.mp4",new double[]{1,300,360});
 }
 static double overlap(String x,String y){double o=0;for(double[] a:truth.get(x))for(double[] b:truth.get(y))if(a[0]==b[0])o=Math.max(o,Math.min(a[2],b[2])-Math.max(a[1],b[1]));return o;}
 static String run(String... cmd)throws Exception{Process p=new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();String s=new String(p.getInputStream().readAllBytes());p.waitFor();return s;}
 public static void main(String[] a)throws Exception{
  String dir=a[0];int bits=Integer.parseInt(a[1]),minFrames=Integer.parseInt(a[2]),gapMs0=Integer.parseInt(a[3]),binMs=Integer.parseInt(a[4]);String mode=a.length>5?a[5]:"key";
  List<String> names=new ArrayList<>(truth.keySet());List<VideoPrint.Print> prints=new ArrayList<>();
  File cache=new File(dir,".cache");cache.mkdirs();
  for(String n:names){
   int gapMs=gapMs0;
   File f=new File(dir,n);
   String[] wh=run("ffprobe","-v","error","-select_streams","v:0","-show_entries","stream=width,height","-of","csv=p=0",f.getPath()).trim().split(",");
   int w=Integer.parseInt(wh[0]),h=Integer.parseInt(wh[1]);
   File times=new File(cache,n+".t"),raw=new File(cache,n+".gray");
   if(!raw.exists()){
    Files.writeString(times.toPath(),run("ffprobe","-v","error","-skip_frame","nokey","-select_streams","v:0","-show_entries","frame=pts_time","-of","csv=p=0",f.getPath()));
    new ProcessBuilder("ffmpeg","-v","error","-skip_frame","nokey","-i",f.getPath(),"-fps_mode","passthrough","-f","rawvideo","-pix_fmt","gray","-y",raw.getPath()).inheritIO().start().waitFor();
   }
   String[] ts=Files.readString(times.toPath()).trim().split("\\s+");
   double dur=Double.parseDouble(run("ffprobe","-v","error","-show_entries","format=duration","-of","csv=p=0",f.getPath()).trim());
   if(mode.startsWith("device")){gapMs=dur<=300?1000:dur<=1800?2000:(int)Math.max(3000,dur*1000/1200);}
   boolean grid=mode.startsWith("grid")||(mode.startsWith("hybrid")&&dur/ts.length>2.0)||(mode.startsWith("device")&&dur/Math.min(ts.length,dur*1000/gapMs)>gapMs/1000.0+1.0);
   if(grid){
    int fps=mode.startsWith("device")?1:Integer.parseInt(mode.replaceAll("[a-z]",""));
    File graw=new File(cache,n+".grid"+fps);
    if(!graw.exists())new ProcessBuilder("ffmpeg","-v","error","-i",f.getPath(),"-vf","fps="+fps+":round=near","-f","rawvideo","-pix_fmt","gray","-y",graw.getPath()).inheritIO().start().waitFor();
    byte[] gall=Files.readAllBytes(graw.toPath());int gf=gall.length/(w*h);
    VideoPrint.Builder gb=new VideoPrint.Builder();
    for(int i=0;i<gf;i+=(mode.startsWith("device")?gapMs/1000:1)){Long hv=VideoPrint.hashLuma(gall,i*w*h,w,h,w,1);if(hv!=null)gb.add(i*1000L/fps,hv);}
    prints.add(gb.build());System.out.printf("%-34s GRID frames=%d hashed=%d (avg key gap %.1fs)%n",n,gf,gb.size(),dur/ts.length);continue;
   }
   byte[] all=Files.readAllBytes(raw.toPath());int frames=all.length/(w*h);
   VideoPrint.Builder b=new VideoPrint.Builder();int used=0;
   for(int i=0;i<Math.min(frames,ts.length);i++){
    long tms=Math.round(Double.parseDouble(ts[i].replace(",",""))*1000);
    if(b.size()>0&&tms<b.lastTime()+gapMs)continue;
    used++;
    Long hv=VideoPrint.hashLuma(all,i*w*h,w,h,w,1);if(hv!=null)b.add(tms,hv);
   }
   prints.add(b.build());
   System.out.printf("%-34s %dx%d keyframes=%d used=%d hashed=%d%n",n,w,h,ts.length,used,b.size());
  }
  long t0=System.nanoTime();
  List<VideoPrint.Match> ms=VideoPrint.find(prints,bits,minFrames,binMs,null);
  long t1=System.nanoTime();
  Set<String> found=new HashSet<>();int tp=0,fp=0,fn=0;
  for(VideoPrint.Match m:ms){String x=names.get(m.a),y=names.get(m.b);double o=overlap(x,y);found.add(x+"|"+y);
   String tag=o>=3?"TP":o>0?"OK?":"FP";if(o>=3)tp++;else if(o<=0)fp++;
   System.out.printf("%-3s %-30s %-30s frames=%-4d A %.0f-%.0fs B %.0f-%.0fs (truth overlap %.0fs)%n",tag,x,y,m.frames,m.startA/1000.0,m.endA/1000.0,m.startB/1000.0,m.endB/1000.0,o);}
  for(int i=0;i<names.size();i++)for(int j=i+1;j<names.size();j++){double o=overlap(names.get(i),names.get(j));if(o>=3&&!found.contains(names.get(i)+"|"+names.get(j))){fn++;System.out.printf("MISS %-30s %-30s overlap %.0fs%n",names.get(i),names.get(j),o);}}
  System.out.printf("bits=%d minFrames=%d gap=%d bin=%d -> TP=%d FP=%d FN=%d  match time %.1f ms%n",bits,minFrames,gapMs0,binMs,tp,fp,fn,(t1-t0)/1e6);
 }
}
