import javax.imageio.ImageIO; import java.awt.*; import java.awt.image.*; import java.io.File;
// Regenerates the launcher icons from the outline. Usage (JDK 17, from the project root):
//   sips -s format png art/icon-outline.webp --out /tmp/outline.png
//   java -Djava.awt.headless=true art/Icons.java /tmp/outline.png app/src/main/res
// Writes legacy square icons (light + night) and an adaptive foreground (white, transparent).
public class Icons {
  static BufferedImage src; static int l, t, r, b;
  static Image tinted(int rgb, int width) {
    int w = r - l + 1, h = b - t + 1; BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) { int a = src.getRGB(l + x, t + y) >>> 24; o.setRGB(x, y, (a << 24) | rgb); }
    return o.getScaledInstance(width, Math.round(width * h / (float) w), Image.SCALE_AREA_AVERAGING);
  }
  static void write(File f, int size, Integer bg, int fg, float fraction) throws Exception {
    BufferedImage o = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB); Graphics2D g = o.createGraphics();
    if (bg != null) { g.setColor(new Color(bg)); g.fillRect(0, 0, size, size); }
    Image im = tinted(fg, Math.round(size * fraction)); while (im.getWidth(null) < 0) Thread.sleep(5);
    g.drawImage(im, (size - im.getWidth(null)) / 2, (size - im.getHeight(null)) / 2, null);
    f.getParentFile().mkdirs(); ImageIO.write(o, "png", f);
  }
  public static void main(String[] a) throws Exception {
    src = ImageIO.read(new File(a[0])); l = src.getWidth(); t = src.getHeight(); r = 0; b = 0;
    for (int y = 0; y < src.getHeight(); y++) for (int x = 0; x < src.getWidth(); x++) if ((src.getRGB(x, y) >>> 24) > 8) { l = Math.min(l, x); r = Math.max(r, x); t = Math.min(t, y); b = Math.max(b, y); }
    System.out.printf("outline bbox %d,%d - %d,%d%n", l, t, r, b);
    String[] d = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"}; float[] k = {1, 1.5f, 2, 3, 4};
    for (int i = 0; i < d.length; i++) {
      int legacy = Math.round(48 * k[i]), adaptive = Math.round(108 * k[i]);
      write(new File(a[1], "mipmap-" + d[i] + "/ic_launcher.png"), legacy, 0xFFFFFF, 0x000000, 0.80f);        // light: black on white
      write(new File(a[1], "mipmap-night-" + d[i] + "/ic_launcher.png"), legacy, 0x000000, 0xFFFFFF, 0.80f);  // dark: white on black
      write(new File(a[1], "drawable-" + d[i] + "/ic_launcher_outline.png"), adaptive, null, 0xFFFFFF, 0.50f); // fits the 66 dp safe circle
    }
  }
}
