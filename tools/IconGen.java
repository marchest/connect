import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.List;

/** Draws the Connect app icon: a bold "C" arc with an arrow shooting out of its
 *  mouth to the right (= "connect / send"). Emits multiple PNG sizes and a
 *  multi-resolution .ico. */
public class IconGen {

    static BufferedImage render(int S) {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        // Rounded-square background with a diagonal cyan->blue gradient.
        float arc = S * 0.24f;
        RoundRectangle2D bg = new RoundRectangle2D.Float(0, 0, S, S, arc, arc);
        g.setPaint(new GradientPaint(0, 0, new Color(0x18C6E0),
                S, S, new Color(0x2F6BED)));
        g.fill(bg);

        // Subtle top highlight for a little depth.
        g.setPaint(new GradientPaint(0, 0, new Color(255, 255, 255, 60),
                0, S * 0.55f, new Color(255, 255, 255, 0)));
        g.fill(bg);

        double cx = S / 2.0, cy = S / 2.0;
        double r = S * 0.28;
        double t = S * 0.115;               // stroke thickness of the C
        g.setColor(Color.WHITE);

        // The "C": an arc open on the right (gap ~ -46°..+46°).
        g.setStroke(new BasicStroke((float) t, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Arc2D c = new Arc2D.Double(cx - r, cy - r, 2 * r, 2 * r, 46, 268, Arc2D.OPEN);
        g.draw(c);

        // Arrow shooting right out of the C's mouth.
        double ta = t * 0.82;               // arrow stroke thickness
        double sx = cx - r * 0.15;          // shaft start (inside the C)
        double tipX = cx + r * 1.25;        // arrow tip (past the C)
        g.setStroke(new BasicStroke((float) ta, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(sx, cy, tipX, cy));           // shaft
        double head = r * 0.5;
        g.draw(new Line2D.Double(tipX, cy, tipX - head, cy - head)); // upper chevron
        g.draw(new Line2D.Double(tipX, cy, tipX - head, cy + head)); // lower chevron

        g.dispose();
        return img;
    }

    static byte[] png(BufferedImage img) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bos);
        return bos.toByteArray();
    }

    static void writeIco(int[] sizes, File out) throws IOException {
        List<byte[]> pngs = new ArrayList<>();
        for (int s : sizes) pngs.add(png(render(s)));
        try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            d.writeShort(Short.reverseBytes((short) 0));   // reserved
            d.writeShort(Short.reverseBytes((short) 1));   // type = icon
            d.writeShort(Short.reverseBytes((short) sizes.length));
            int offset = 6 + 16 * sizes.length;
            for (int i = 0; i < sizes.length; i++) {
                int s = sizes[i];
                d.writeByte(s >= 256 ? 0 : s);             // width
                d.writeByte(s >= 256 ? 0 : s);             // height
                d.writeByte(0);                            // palette
                d.writeByte(0);                            // reserved
                d.writeShort(Short.reverseBytes((short) 1));   // planes
                d.writeShort(Short.reverseBytes((short) 32));  // bpp
                d.writeInt(Integer.reverseBytes(pngs.get(i).length));
                d.writeInt(Integer.reverseBytes(offset));
                offset += pngs.get(i).length;
            }
            for (byte[] p : pngs) d.write(p);
        }
    }

    public static void main(String[] a) throws Exception {
        String outDir = a.length > 0 ? a[0] : ".";
        new File(outDir).mkdirs();
        // Preview on a mid-gray backdrop so rounded corners are visible.
        int S = 256;
        BufferedImage prev = new BufferedImage(S, S, BufferedImage.TYPE_INT_RGB);
        Graphics2D pg = prev.createGraphics();
        pg.setColor(new Color(0x9AA0A6)); pg.fillRect(0, 0, S, S);
        pg.drawImage(render(S), 0, 0, null); pg.dispose();
        ImageIO.write(prev, "png", new File(outDir, "icon-preview.png"));

        // Real assets.
        int[] sizes = {16, 24, 32, 48, 64, 128, 256};
        for (int s : sizes) ImageIO.write(render(s), "png", new File(outDir, "connect-" + s + ".png"));
        writeIco(sizes, new File(outDir, "connect.ico"));
        System.out.println("wrote preview + " + sizes.length + " pngs + connect.ico to " + outDir);
    }
}
