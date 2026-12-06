#!/usr/bin/env python3
"""Render production CoverNoteView through minimal Java2D Android adapters.

This checks shared drawing geometry and composition, not Android layout, panel
activation, exact Android font metrics, touch, or device GPU behavior. Production
onDraw is compiled unchanged; no drawing is reimplemented by the preview host.
"""
import argparse
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--ecj', type=Path, required=True)
parser.add_argument('--output', type=Path, default=root / 'build/cover-preview')
args = parser.parse_args()
output = args.output.resolve()
generated = output / 'adapter-src'
classes = output / 'adapter-classes'
generated.mkdir(parents=True, exist_ok=True)
classes.mkdir(parents=True, exist_ok=True)
sources = {}

sources['android/content/Context.java'] = '''package android.content;
public final class Context {
 private final android.content.res.Resources resources;
 public Context(float density){resources=new android.content.res.Resources(density);}
 public android.content.res.Resources getResources(){return resources;}
}'''
sources['android/content/res/Resources.java'] = '''package android.content.res;
public final class Resources {
 private final android.util.DisplayMetrics metrics=new android.util.DisplayMetrics();
 public Resources(float density){metrics.density=density;}
 public android.util.DisplayMetrics getDisplayMetrics(){return metrics;}
}'''
sources['android/util/DisplayMetrics.java'] = '''package android.util;
public final class DisplayMetrics { public float density; }'''
sources['android/os/SystemClock.java'] = '''package android.os;
public final class SystemClock { public static long elapsedRealtime(){return 2000L;} }'''
sources['android/view/View.java'] = '''package android.view;
public class View {
 public static final int IMPORTANT_FOR_ACCESSIBILITY_YES=1;
 private final android.content.Context context; private int width,height;
 public View(android.content.Context context){this.context=context;}
 public android.content.res.Resources getResources(){return context.getResources();}
 public int getWidth(){return width;}public int getHeight(){return height;}
 public int getPaddingLeft(){return 0;}public int getPaddingRight(){return 0;}public int getPaddingTop(){return 0;}public int getPaddingBottom(){return 0;}
 public void setFocusable(boolean value){}public void setClickable(boolean value){}
 public void setContentDescription(String value){}public void setImportantForAccessibility(int value){}public void setWillNotDraw(boolean value){}
 public void invalidate(){}protected void onDraw(android.graphics.Canvas canvas){}
 public boolean removeCallbacks(Runnable callback){return true;}public boolean postDelayed(Runnable callback,long delay){return true;}
 protected void onAttachedToWindow(){}protected void onDetachedFromWindow(){}
 protected void onMeasure(int widthSpec,int heightSpec){}protected void setMeasuredDimension(int w,int h){}
 public static int resolveSize(int size,int spec){return size;}
 public void layout(int l,int t,int r,int b){width=r-l;height=b-t;}
 public void draw(android.graphics.Canvas canvas){onDraw(canvas);}
}'''
sources['android/graphics/RectF.java'] = '''package android.graphics;
public final class RectF {
 public float left,top,right,bottom;
 public void set(float l,float t,float r,float b){left=l;top=t;right=r;bottom=b;}
 public float width(){return right-left;}public float height(){return bottom-top;}
}'''
sources['android/graphics/Typeface.java'] = '''package android.graphics;
public final class Typeface {
 public static final int NORMAL=0;final boolean medium;
 private Typeface(boolean medium){this.medium=medium;}
 public static Typeface create(String name,int style){return new Typeface(name.contains("medium"));}
}'''
sources['android/graphics/Paint.java'] = '''package android.graphics;
public final class Paint {
 public static final int ANTI_ALIAS_FLAG=1;public enum Style {FILL,STROKE}public enum Cap {ROUND,BUTT}public enum Align {LEFT,CENTER,RIGHT}
 public static final class FontMetrics {public float ascent,descent;}
 static final java.awt.font.FontRenderContext FRC=new java.awt.font.FontRenderContext(null,true,true);
 int color=0xff000000;float strokeWidth=1,textSize=12;Style style=Style.FILL;Cap cap=Cap.BUTT;Align align=Align.LEFT;Typeface typeface=Typeface.create("sans-serif",0);
 public Paint(int flags){}public void setColor(int value){color=value;}public void setStyle(Style value){style=value;}
 public void setStrokeWidth(float value){strokeWidth=value;}public void setStrokeCap(Cap value){cap=value;}
 public void setTypeface(Typeface value){typeface=value;}public void setTextSize(float value){textSize=value;}public void setTextAlign(Align value){align=value;}
 java.awt.Font font(){return new java.awt.Font("Noto Sans CJK KR",typeface.medium?java.awt.Font.BOLD:java.awt.Font.PLAIN,12).deriveFont(textSize);}
 public float measureText(String value){return (float)font().getStringBounds(value,FRC).getWidth();}
 public float getFontMetrics(FontMetrics value){java.awt.font.LineMetrics metrics=font().getLineMetrics("Hg한",FRC);value.ascent=-metrics.getAscent();value.descent=metrics.getDescent();return metrics.getHeight();}
}'''
sources['android/graphics/Canvas.java'] = '''package android.graphics;
public final class Canvas {
 private java.awt.Graphics2D graphics;private final java.util.ArrayDeque<java.awt.Graphics2D> stack=new java.util.ArrayDeque<java.awt.Graphics2D>();private final int width,height;
 public Canvas(java.awt.image.BufferedImage image){width=image.getWidth();height=image.getHeight();graphics=image.createGraphics();graphics.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,java.awt.RenderingHints.VALUE_ANTIALIAS_ON);graphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);graphics.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS,java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);}
 public int save(){stack.push(graphics);graphics=(java.awt.Graphics2D)graphics.create();return stack.size();}public void restore(){graphics.dispose();graphics=stack.pop();}
 public void translate(float x,float y){graphics.translate(x,y);}
 private void apply(Paint p){graphics.setComposite(java.awt.AlphaComposite.SrcOver);graphics.setColor(new java.awt.Color(p.color,true));graphics.setStroke(new java.awt.BasicStroke(Math.max(.00001f,p.strokeWidth),p.cap==Paint.Cap.ROUND?java.awt.BasicStroke.CAP_ROUND:java.awt.BasicStroke.CAP_BUTT,java.awt.BasicStroke.JOIN_ROUND));}
 private void shape(java.awt.Shape s,Paint p){apply(p);if(p.style==Paint.Style.STROKE)graphics.draw(s);else graphics.fill(s);}
 public void drawColor(int color){graphics.setComposite(java.awt.AlphaComposite.Src);graphics.setColor(new java.awt.Color(color,true));graphics.fillRect(0,0,width,height);}
 public void drawRoundRect(RectF r,float rx,float ry,Paint p){shape(new java.awt.geom.RoundRectangle2D.Float(r.left,r.top,r.width(),r.height(),rx*2,ry*2),p);}
 public void drawCircle(float cx,float cy,float radius,Paint p){shape(new java.awt.geom.Ellipse2D.Float(cx-radius,cy-radius,radius*2,radius*2),p);}
 public void drawLine(float x0,float y0,float x1,float y1,Paint p){apply(p);graphics.draw(new java.awt.geom.Line2D.Float(x0,y0,x1,y1));}
 public void drawText(String value,float x,float y,Paint p){apply(p);graphics.setFont(p.font());float width=p.measureText(value);float left=p.align==Paint.Align.CENTER?x-width*.5f:p.align==Paint.Align.RIGHT?x-width:x;graphics.drawString(value,left,y);}
 public void finish(){graphics.dispose();}
}'''
sources['CoverPreview.java'] = '''import java.awt.image.BufferedImage;
import java.io.File;import javax.imageio.ImageIO;import com.minelab.foldtone.CoverNoteView;
public final class CoverPreview {
 public static void main(String[] args)throws Exception{
  int[][] sizes={{720,1600},{340,360},{1100,600}};String[] cases={"sharp","long-scale","waiting"};
  int[] rowTop={36,760,1175},previewWidth={300,340,370};
  BufferedImage sheet=new BufferedImage(1110,1400,BufferedImage.TYPE_INT_RGB);java.awt.Graphics2D collage=sheet.createGraphics();collage.setColor(new java.awt.Color(32,38,53));collage.fillRect(0,0,1110,1400);collage.setFont(new java.awt.Font("SansSerif",java.awt.Font.PLAIN,14));
  for(int row=0;row<sizes.length;row++)for(int col=0;col<cases.length;col++){
   int w=sizes[row][0],h=sizes[row][1];CoverNoteView view=new CoverNoteView(new android.content.Context(row==1?1f:2f));view.layout(0,0,w,h);
   if(col==0)view.update("C♯4","도♯",277.2,52.8,"반음계 · 12음 · C4 – C5",true);
   else if(col==1)view.update("A4","라",440,160,"펜타토닉 · 5음 · C3 – C5",false);
   else view.update("—","각도 대기",Double.NaN,Double.NaN,"장음계 · 도레미 · C3 – C5",false);
   BufferedImage image=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);android.graphics.Canvas canvas=new android.graphics.Canvas(image);view.draw(canvas);canvas.finish();String name="cover-"+w+"x"+h+"-"+cases[col]+".png";ImageIO.write(image,"png",new File(args[0],name));
   int scaledW=previewWidth[row],scaledH=Math.round(h*scaledW/(float)w),x=col*370+(370-scaledW)/2,y=rowTop[row];collage.drawImage(image,x,y,scaledW,scaledH,null);collage.setColor(java.awt.Color.WHITE);collage.drawString(w+"x"+h+" / "+cases[col],col*370+12,y-12);System.out.println(name);
  }
  collage.dispose();ImageIO.write(sheet,"png",new File(args[0],"cover-contact-sheet.png"));
 }
}'''

for name, code in sources.items():
    destination = generated / name
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(code + '\n', encoding='utf-8')
production = root / 'app/src/main/java/com/minelab/foldtone/CoverNoteView.java'
java_files = sorted(generated.rglob('*.java')) + [production]
subprocess.run(['java', '-jar', str(args.ecj), '-8', '-encoding', 'UTF-8',
                '-d', str(classes)] + [str(p) for p in java_files], check=True)
subprocess.run(['java', '-Djava.awt.headless=true', '-cp', str(classes),
                'CoverPreview', str(output)], check=True)
print('Java2D approximation of production CoverNoteView saved to:', output)
