#!/usr/bin/env python3
"""Render the production character View through small Java2D Android API adapters.

These PNGs test composition and shared geometry, not an Android runtime, fonts,
touch input or device GPU behavior. The source PNG is read without modification.
"""
import argparse
from pathlib import Path
import subprocess

root = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--ecj', type=Path, required=True)
parser.add_argument('--output', type=Path, default=root / 'build/character-preview')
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
 public Context(String asset) { resources=new android.content.res.Resources(asset); }
 public android.content.res.Resources getResources(){return resources;}
 public String getPackageName(){return "com.minelab.foldtone";}
}'''
sources['android/content/res/Resources.java'] = '''package android.content.res;
public final class Resources {
 public final String asset; public Resources(String asset){this.asset=asset;}
 public int getIdentifier(String name,String type,String pkg){return 1;}
}'''
sources['android/os/SystemClock.java'] = '''package android.os;
public final class SystemClock { public static long elapsedRealtimeNanos(){return 2000000000L;} }'''
sources['android/view/View.java'] = '''package android.view;
public class View {
 public static final int IMPORTANT_FOR_ACCESSIBILITY_YES=1,VISIBLE=0; private int width,height;
 public View(android.content.Context c){} public int getWidth(){return width;} public int getHeight(){return height;}
 public int getPaddingLeft(){return 0;} public int getPaddingRight(){return 0;} public int getPaddingTop(){return 0;} public int getPaddingBottom(){return 0;}
 public void setContentDescription(String s){} public void setImportantForAccessibility(int i){} public void setWillNotDraw(boolean b){}
 public void invalidate(){} public void postInvalidateDelayed(long t){} public int getWindowVisibility(){return VISIBLE;} public boolean isShown(){return true;}
 protected void onAttachedToWindow(){} protected void onDetachedFromWindow(){} protected void onWindowVisibilityChanged(int v){}
 protected void onSizeChanged(int w,int h,int ow,int oh){} protected void onDraw(android.graphics.Canvas c){}
 public void layout(int l,int t,int r,int b){int ow=width,oh=height; width=r-l;height=b-t;onSizeChanged(width,height,ow,oh);}
 public void draw(android.graphics.Canvas c){onDraw(c);}
}'''
sources['android/graphics/Color.java'] = '''package android.graphics;
public final class Color {public static int rgb(int r,int g,int b){return 0xff000000|(r<<16)|(g<<8)|b;}}'''
sources['android/graphics/Bitmap.java'] = '''package android.graphics;
public final class Bitmap {
 public enum Config {ARGB_8888} final java.awt.image.BufferedImage image;
 Bitmap(java.awt.image.BufferedImage image){this.image=image;}
 public int getWidth(){return image.getWidth();} public int getHeight(){return image.getHeight();} public boolean isRecycled(){return false;}
}'''
sources['android/graphics/BitmapFactory.java'] = '''package android.graphics;
public final class BitmapFactory {
 public static final class Options {public boolean inScaled;public Bitmap.Config inPreferredConfig;}
 public static Bitmap decodeResource(android.content.res.Resources r,int id,Options o){try{return new Bitmap(javax.imageio.ImageIO.read(new java.io.File(r.asset)));}catch(java.io.IOException e){throw new RuntimeException(e);}}
}'''
sources['android/graphics/RectF.java'] = '''package android.graphics;
public final class RectF {
 public float left,top,right,bottom;public RectF(){}public RectF(float l,float t,float r,float b){set(l,t,r,b);}
 public void set(float l,float t,float r,float b){left=l;top=t;right=r;bottom=b;}public void set(RectF r){set(r.left,r.top,r.right,r.bottom);}
 public void inset(float dx,float dy){left+=dx;right-=dx;top+=dy;bottom-=dy;}public float width(){return right-left;}public float height(){return bottom-top;}
}'''
sources['android/graphics/Matrix.java'] = '''package android.graphics;
public final class Matrix {final java.awt.geom.AffineTransform value=new java.awt.geom.AffineTransform();
 public void setScale(float x,float y){value.setToScale(x,y);}public boolean postTranslate(float x,float y){value.preConcatenate(java.awt.geom.AffineTransform.getTranslateInstance(x,y));return true;}
}'''
sources['android/graphics/Shader.java'] = '''package android.graphics;
public abstract class Shader {
 public enum TileMode {CLAMP} java.awt.geom.AffineTransform local=new java.awt.geom.AffineTransform();
 public void setLocalMatrix(Matrix m){local=new java.awt.geom.AffineTransform(m.value);} abstract java.awt.Paint awt();
 static float[] positions(int n,float[] input){if(input!=null)return input;float[] f=new float[n];for(int i=0;i<n;i++)f[i]=i/(float)(n-1);return f;}
 static java.awt.Color[] colors(int[] input){java.awt.Color[] c=new java.awt.Color[input.length];for(int i=0;i<c.length;i++)c[i]=new java.awt.Color(input[i],true);return c;}
}'''
sources['android/graphics/LinearGradient.java'] = '''package android.graphics;
public final class LinearGradient extends Shader {
 final java.awt.geom.Point2D start,end;final float[] stops;final java.awt.Color[] colors;
 public LinearGradient(float x0,float y0,float x1,float y1,int[] c,float[] p,TileMode mode){start=new java.awt.geom.Point2D.Float(x0,y0);end=new java.awt.geom.Point2D.Float(x1,y1);colors=colors(c);stops=positions(c.length,p);}
 java.awt.Paint awt(){return new java.awt.LinearGradientPaint(start,end,stops,colors,java.awt.MultipleGradientPaint.CycleMethod.NO_CYCLE,java.awt.MultipleGradientPaint.ColorSpaceType.SRGB,local);}
}'''
sources['android/graphics/RadialGradient.java'] = '''package android.graphics;
public final class RadialGradient extends Shader {
 final java.awt.geom.Point2D center;final float radius;final float[] stops;final java.awt.Color[] colors;
 public RadialGradient(float x,float y,float r,int[] c,float[] p,TileMode mode){center=new java.awt.geom.Point2D.Float(x,y);radius=r;stops=positions(c.length,p);colors=colors(c);}
 java.awt.Paint awt(){return new java.awt.RadialGradientPaint(center,radius,stops,colors);}
}'''
sources['android/graphics/Paint.java'] = '''package android.graphics;
public final class Paint {
 public static final int ANTI_ALIAS_FLAG=1,FILTER_BITMAP_FLAG=2;public enum Style {FILL,STROKE}public enum Cap {ROUND,BUTT}
 int color=0xff000000,alpha=255;float width=1;Style style=Style.FILL;Cap cap=Cap.BUTT;Shader shader;
 public Paint(int flags){}public void setColor(int c){color=c;alpha=c>>>24;}public void setAlpha(int a){alpha=a;}
 public void setStyle(Style s){style=s;}public void setShader(Shader s){shader=s;}public void setStrokeWidth(float w){width=w;}public void setStrokeCap(Cap c){cap=c;}
}'''
sources['android/graphics/Path.java'] = '''package android.graphics;
public final class Path {public enum Direction {CW}final java.awt.geom.Path2D value=new java.awt.geom.Path2D.Float();
 public void reset(){value.reset();}public void addOval(RectF r,Direction d){value.append(new java.awt.geom.Ellipse2D.Float(r.left,r.top,r.width(),r.height()),false);}
}'''
sources['android/graphics/Canvas.java'] = '''package android.graphics;
public final class Canvas {
 private java.awt.Graphics2D g;private final java.util.ArrayDeque<java.awt.Graphics2D> stack=new java.util.ArrayDeque<java.awt.Graphics2D>();private final int width,height;
 public Canvas(java.awt.image.BufferedImage image){g=image.createGraphics();width=image.getWidth();height=image.getHeight();g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,java.awt.RenderingHints.VALUE_ANTIALIAS_ON);g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);}
 public int save(){stack.push(g);g=(java.awt.Graphics2D)g.create();return stack.size();}public void restore(){g.dispose();g=stack.pop();}
 public void translate(float x,float y){g.translate(x,y);}public void scale(float x,float y){g.scale(x,y);}public void rotate(float a){g.rotate(Math.toRadians(a));}
 public boolean clipPath(Path p){g.clip(p.value);return true;}public boolean clipRect(float l,float t,float r,float b){g.clip(new java.awt.geom.Rectangle2D.Float(l,t,r-l,b-t));return true;}
 private void apply(Paint p){g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER,p.alpha/255f));g.setPaint(p.shader==null?new java.awt.Color(p.color&0xffffff):p.shader.awt());g.setStroke(new java.awt.BasicStroke(Math.max(.00001f,p.width),p.cap==Paint.Cap.ROUND?java.awt.BasicStroke.CAP_ROUND:java.awt.BasicStroke.CAP_BUTT,java.awt.BasicStroke.JOIN_ROUND));}
 private void shape(java.awt.Shape s,Paint p){apply(p);if(p.style==Paint.Style.STROKE)g.draw(s);else g.fill(s);}
 public void drawColor(int c){g.setComposite(java.awt.AlphaComposite.Src);g.setColor(new java.awt.Color(c,true));g.fillRect(0,0,width,height);}
 public void drawRect(float l,float t,float r,float b,Paint p){shape(new java.awt.geom.Rectangle2D.Float(l,t,r-l,b-t),p);}
 public void drawOval(RectF r,Paint p){shape(new java.awt.geom.Ellipse2D.Float(r.left,r.top,r.width(),r.height()),p);}
 public void drawRoundRect(RectF r,float rx,float ry,Paint p){shape(new java.awt.geom.RoundRectangle2D.Float(r.left,r.top,r.width(),r.height(),rx*2,ry*2),p);}
 public void drawLine(float x0,float y0,float x1,float y1,Paint p){apply(p);g.draw(new java.awt.geom.Line2D.Float(x0,y0,x1,y1));}
 public void drawBitmap(Bitmap b,Object unused,RectF r,Paint p){apply(p);java.awt.geom.AffineTransform tx=java.awt.geom.AffineTransform.getTranslateInstance(r.left,r.top);tx.scale(r.width()/b.getWidth(),r.height()/b.getHeight());g.drawImage(b.image,tx,null);}
}'''
sources['CharacterPreview.java'] = '''import java.awt.image.BufferedImage;
import java.io.File;import javax.imageio.ImageIO;import com.minelab.foldtone.CharacterMotion;import com.minelab.foldtone.FoldCharacterView;
public final class CharacterPreview {
 public static void main(String[] args)throws Exception{
  int[][] sizes={{720,1280},{1100,900}};int[] angles={0,90,180};
  BufferedImage sheet=new BufferedImage(1080,1020,BufferedImage.TYPE_INT_RGB);java.awt.Graphics2D collage=sheet.createGraphics();collage.setColor(new java.awt.Color(12,16,32));collage.fillRect(0,0,1080,1020);
  for(int row=0;row<sizes.length;row++)for(int col=0;col<angles.length;col++){
   int w=sizes[row][0],h=sizes[row][1],angle=angles[col];FoldCharacterView view=new FoldCharacterView(new android.content.Context(args[0]));view.layout(0,0,w,h);view.setStageMode(true);view.update(angle,0,true);
   java.lang.reflect.Field f=FoldCharacterView.class.getDeclaredField("motion");f.setAccessible(true);CharacterMotion m=(CharacterMotion)f.get(view);m.advance(1.0);m.advance(1.0);
   BufferedImage image=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);view.draw(new android.graphics.Canvas(image));String name="character-"+w+"x"+h+"-"+angle+"deg.png";ImageIO.write(image,"png",new File(args[1],name));
   int y=row==0?25:705;int scaledH=Math.round(h*360f/w);collage.drawImage(image,col*360,y,360,scaledH,null);collage.setColor(java.awt.Color.WHITE);collage.drawString(w+"x"+h+" / "+angle+" degrees",col*360+12,y-7);System.out.println(name);
  }
  collage.dispose();ImageIO.write(sheet,"png",new File(args[1],"character-contact-sheet.png"));
 }
}'''

for name, code in sources.items():
    destination = generated / name
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(code + '\n', encoding='utf-8')
production = root / 'app/src/main/java/com/minelab/foldtone'
java_files = sorted(generated.rglob('*.java')) + [production / 'CharacterMotion.java', production / 'FoldCharacterView.java']
asset = root / 'app/src/main/res/drawable-nodpi/foldtone_character.png'
subprocess.run(['java', '-jar', str(args.ecj), '-8', '-encoding', 'UTF-8', '-d', str(classes)] + [str(p) for p in java_files], check=True)
subprocess.run(['java', '-Djava.awt.headless=true', '-cp', str(classes), 'CharacterPreview', str(asset), str(output)], check=True)
print('Java2D approximation of production View saved to:', output)
