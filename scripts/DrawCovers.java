import java.awt.*;
import java.awt.font.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.Map;
import java.util.Random;
import javax.imageio.*;
import javax.imageio.stream.ImageOutputStream;

/**
 * Draws the covers for the pictures in the README. None of these comics exists.
 *
 *   java scripts/DrawCovers.java app/src/test/covers
 *
 * The same numbers give the same pictures, every time.
 */
public class DrawCovers {
    static final int W = 720, H = 1080;
    static Font face;
    static Graphics2D g;
    static Random random;

    interface Art { void draw(); }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        face = Font.createFont(Font.TRUETYPE_FONT, new File("app/src/main/res/font/archivo.ttf"));
        Path out = Path.of(args.length > 0 ? args[0] : "app/src/test/covers");
        Files.createDirectories(out);

        cover(out, "The Lantern Courier", 1, () -> {
            sky(0x0D1030, 0x2B2358, 0xB4604A);
            stars(120, 620);
            glow(360, 520, 520, 0xFFB45A, 170);
            hills(760, 60, 0x1D1740, 0x130F2C);
            // The lantern is the largest thing on the page, and the courier walks inside its light.
            fill(0x0A0A16, new RoundRectangle2D.Double(262, 300, 196, 34, 14, 14));
            fill(0x0A0A16, new RoundRectangle2D.Double(262, 640, 196, 40, 14, 14));
            fill(0xFFD88F, new RoundRectangle2D.Double(278, 334, 164, 306, 30, 30));
            fill(0xFFF3D0, new Ellipse2D.Double(318, 420, 84, 150));
            stroke(0x0A0A16, 12, new Arc2D.Double(300, 210, 120, 180, 0, 180, Arc2D.OPEN));
            stroke(0x0A0A16, 8, new Line2D.Double(332, 334, 332, 640));
            stroke(0x0A0A16, 8, new Line2D.Double(388, 334, 388, 640));
            walker(360, 900, 1.1, 0x07070F);
            title("The Lantern\nCourier", 70, 0xFFF4DC, 56, 116);
        });
        cover(out, "Kite Season", 2, () -> {
            fill(0xF1EBDD, new Rectangle(0, 0, W, H));
            for (int i = 0; i < 5; i++) hill(700 + i * 78, 46 - i * 4, .006 + i * .0012, i * 2.1, mix(0xD9D2C2, 0x2A2B2E, i / 4.0));
            g.translate(30, 60);
            Path2D kite = new Path2D.Double();
            kite.moveTo(430, 170); kite.lineTo(590, 330); kite.lineTo(400, 590); kite.lineTo(270, 300); kite.closePath();
            fill(0xD8412F, kite);
            Path2D half = new Path2D.Double();
            half.moveTo(430, 170); half.lineTo(400, 590); half.lineTo(270, 300); half.closePath();
            fill(0xB32F22, half);
            g.translate(-30, -60);
            stroke(0x2A2B2E, 5, new CubicCurve2D.Double(430, 650, 490, 740, 250, 780, 210, 930));
            fill(0x17181A, new Ellipse2D.Double(192, 898, 30, 32));
            fill(0x17181A, new RoundRectangle2D.Double(190, 930, 36, 74, 20, 20));
            title("Kite\nSeason", 104, 0x17181A, 48, 140);
        });
        cover(out, "Salt Tower", 3, () -> {
            sky(0x07333C, 0x11636A, 0x8FC9B8);
            fill(0xF3E9CF, new Ellipse2D.Double(200, 260, 360, 360));
            // Wider towards the sea, with one lit window for each floor.
            for (int i = 0; i < 9; i++) {
                double top = 330 + i * 72, a = 52 + i * 6;
                Path2D floor = new Path2D.Double();
                floor.moveTo(360 - a, top); floor.lineTo(360 + a, top); floor.lineTo(360 + a + 6, top + 72); floor.lineTo(360 - a - 6, top + 72); floor.closePath();
                fill(i % 2 == 0 ? 0xF9F6EC : 0xC44B3B, floor);
                fill(0x0B2A30, new RoundRectangle2D.Double(346, top + 20, 28, 36, 28, 28));
            }
            fill(0x0B2A30, new Rectangle2D.Double(296, 306, 128, 26));
            fill(0xFFD36E, new Rectangle2D.Double(322, 246, 76, 60));
            Path2D roof = new Path2D.Double();
            roof.moveTo(306, 250); roof.lineTo(414, 250); roof.lineTo(360, 180); roof.closePath();
            fill(0x0B2A30, roof);
            for (int i = 0; i < 4; i++) hill(900 + i * 48, 14, .02 - i * .003, i * 1.7, mix(0x2C8586, 0x062830, i / 3.0));
            title("Salt\nTower", 92, 0xF9F6EC, 40, 122);
        });
        cover(out, "Moss Kingdom", 4, () -> {
            sky(0xEAF0C6, 0xA9CB95, 0x3C7A56);
            glow(380, 430, 420, 0xFFFBD0, 200);
            for (int i = 0; i < 7; i++) {
                double x = 30 + i * 112, w = 34 + random.nextInt(40);
                // Pale at the top, where the light comes in and the title is.
                Color wood = new Color(mix(0x7DAA78, 0x2F6A4C, i % 3 / 2.0));
                g.setPaint(new GradientPaint(0, 150, new Color(wood.getRed(), wood.getGreen(), wood.getBlue(), 40), 0, 520, wood));
                g.fill(new Rectangle2D.Double(x, 0, w, H));
            }
            mushroom(250, 860, 1.9, 0xE5563C);
            mushroom(520, 930, 1.35, 0xF0A63A);
            mushroom(110, 980, .9, 0xF6D9C0);
            hill(960, 22, .014, 1, 0x1C4A36);
            hill(1010, 18, .02, 4, 0x103326);
            walker(400, 970, .62, 0x0A1F17);
            title("Moss\nKingdom", 88, 0x0F3024, 48, 126);
        });
        cover(out, "Glass Harbor", 5, () -> {
            sky(0xFFC9A3, 0xF58C83, 0x9A4C7E);
            fill(0xFFF1D6, new Ellipse2D.Double(250, 380, 300, 300));
            fill(0x5B2A5E, new Rectangle(0, 640, W, H - 640));
            for (int i = 0; i < 26; i++) {
                double y = 652 + i * 16, w = 300 - i * 6 + random.nextInt(60);
                fill(mix(0xFFD9B0, 0x7C3A6E, i / 25.0), new RoundRectangle2D.Double(400 - w / 2 + random.nextInt(24) - 12, y, w, 6, 6, 6));
            }
            boat(200, 760, 1.25, 0x2B1235, 0xFFF1D6);
            boat(540, 690, .7, 0x3D1A48, 0xFFD9B0);
            boat(520, 910, 1.7, 0x1B0A24, 0xF7867C);
            title("Glass\nHarbor", 96, 0x3A1540, 48, 134);
        });
        cover(out, "Midnight Ramen", 6, () -> {
            sky(0x16060C, 0x3A0B17, 0x5E101C);
            stroke(0xFF4D5E, 16, new Ellipse2D.Double(110, 260, 500, 500));
            glow(360, 510, 420, 0xFF4D5E, 90);
            for (int i = 0; i < 3; i++) stroke(0xF8E3D0, 14, new CubicCurve2D.Double(270 + i * 90, 560, 220 + i * 90, 480, 330 + i * 90, 420, 270 + i * 90, 330));
            stroke(0xE8B04A, 14, new Line2D.Double(470, 380, 400, 640));
            stroke(0xE8B04A, 14, new Line2D.Double(520, 390, 430, 640));
            fill(0xF8E3D0, new Arc2D.Double(150, 420, 420, 440, 180, 180, Arc2D.PIE));
            fill(0xC22F3D, new Arc2D.Double(150, 500, 420, 280, 180, 180, Arc2D.CHORD));
            fill(0xF8E3D0, new RoundRectangle2D.Double(130, 620, 460, 34, 30, 30));
            fill(0xF8E3D0, new RoundRectangle2D.Double(280, 842, 160, 34, 10, 10));
            title("Midnight\nRamen", 84, 0xFFF1E6, 48, 122);
        });
        cover(out, "Orbit Club", 7, () -> {
            fill(0x111214, new Rectangle(0, 0, W, H));
            stars(160, H);
            for (int i = 0; i < 4; i++) stroke(mix(0xF2C230, 0x3B3420, i / 3.0), 3, new Ellipse2D.Double(360 - 170 - i * 82, 600 - 170 - i * 82, 340 + i * 164, 340 + i * 164));
            fill(0xF2C230, new Ellipse2D.Double(250, 490, 220, 220));
            fill(0xD99A1C, new Arc2D.Double(250, 490, 220, 220, 200, 180, Arc2D.CHORD));
            fill(0xE5533D, new Ellipse2D.Double(520, 398, 74, 74));
            fill(0x58B7C9, new Ellipse2D.Double(92, 690, 104, 104));
            fill(0xF4EFE2, new Ellipse2D.Double(560, 800, 44, 44));
            title("Orbit\nClub", 112, 0xF4EFE2, 48, 146);
        });
        cover(out, "Winter Line", 8, () -> {
            sky(0xDCE9F2, 0xB4CFE2, 0xEAF2F6);
            for (int i = 0; i < 3; i++) hill(520 + i * 80, 70 - i * 14, .007 + i * .002, i * 2.6, mix(0xA9C3D8, 0xF7FBFD, i / 2.0));
            // The train comes from far away, so each car is larger than the one behind it.
            double x = 690;
            for (int i = 0; i < 6; i++) {
                double s = .42 + i * .17, w = 128 * s;
                x -= w + 6;
                double y = 800 - 40 * s + i * 16;
                fill(i == 5 ? 0xC23B33 : 0x24405C, new RoundRectangle2D.Double(x, y - 100 * s, w, 100 * s, 16 * s, 16 * s));
                for (int k = 0; k < 3; k++) fill(0xFFE2A0, new RoundRectangle2D.Double(x + (14 + k * 38) * s, y - 78 * s, 24 * s, 30 * s, 6, 6));
            }
            for (int i = 0; i < 90; i++) fill(0xFFFFFF, new Ellipse2D.Double(random.nextInt(W), random.nextInt(H), 4 + random.nextInt(9), 4 + random.nextInt(9)));
            title("Winter\nLine", 100, 0x1B3149, 48, 136);
        });
        cover(out, "Paper Tigers", 9, () -> {
            fill(0xF08A24, new Rectangle(0, 0, W, H));
            for (int i = 0; i < 8; i++) for (int side = -1; side <= 1; side += 2) {
                double y = 300 + i * 92, long1 = 210 - Math.abs(i - 3) * 22 + random.nextInt(40), edge = side < 0 ? 0 : W;
                Path2D stripe = new Path2D.Double();
                stripe.moveTo(edge, y - 30); stripe.quadTo(edge - side * long1 * .6, y - 26, edge - side * long1, y + 34); stripe.quadTo(edge - side * long1 * .5, y + 14, edge, y + 26); stripe.closePath();
                fill(0x1A1512, stripe);
            }
            fill(0xFFF3DF, new Ellipse2D.Double(236, 560, 110, 78));
            fill(0xFFF3DF, new Ellipse2D.Double(374, 560, 110, 78));
            fill(0x1A1512, new Ellipse2D.Double(278, 566, 30, 66));
            fill(0x1A1512, new Ellipse2D.Double(412, 566, 30, 66));
            Path2D nose = new Path2D.Double();
            nose.moveTo(310, 740); nose.lineTo(410, 740); nose.lineTo(360, 800); nose.closePath();
            fill(0x1A1512, nose);
            stroke(0x1A1512, 12, new Arc2D.Double(280, 770, 80, 80, 180, 180, Arc2D.OPEN));
            stroke(0x1A1512, 12, new Arc2D.Double(360, 770, 80, 80, 180, 180, Arc2D.OPEN));
            title("Paper\nTigers", 104, 0x1A1512, 48, 140);
        });
        cover(out, "Lantern Street", 10, () -> {
            sky(0x12303A, 0x1E5560, 0xE8B27A);
            for (int side = -1; side <= 1; side += 2) for (int i = 0; i < 4; i++) {
                // The street gets narrower with every house, and the houses lower.
                double s = 1 - i * .22, x = 360 + side * (110 + 270 * s), w = 190 * s, top = 860 - 560 * s;
                fill(mix(0x0B1D24, 0x1B4650, i / 3.0), new Rectangle2D.Double(x - w, top, w * 2, H - top));
                for (int k = 0; k < 10; k++) if (random.nextInt(3) > 0) fill(0xFFCF7D, new Rectangle2D.Double(x - w * .6 + (k % 2) * w * .75, top + (40 + k / 2 * 86) * s, 40 * s, 50 * s));
            }
            Path2D road = new Path2D.Double();
            road.moveTo(330, 800); road.lineTo(390, 800); road.lineTo(640, H); road.lineTo(80, H); road.closePath();
            fill(0x0A161B, road);
            for (int i = 0; i < 4; i++) {
                double s = 1 - i * .2, y = 330 + i * 92;
                stroke(0x081216, 3, new QuadCurve2D.Double(360 - 330 * s, y - 40, 360, y + 40 * s, 360 + 330 * s, y - 40));
                for (int k = -2; k <= 2; k++) {
                    double x = 360 + k * 120 * s, down = y - Math.abs(k) * 12 * s;
                    glow(x, down + 34 * s, 80 * s, 0xFF7A4D, 120);
                    fill(0xF25B3A, new Ellipse2D.Double(x - 24 * s, down + 6 * s, 48 * s, 56 * s));
                    fill(0xFFD58A, new Rectangle2D.Double(x - 12 * s, down + 2 * s, 24 * s, 7 * s));
                }
            }
            walker(360, 940, .8, 0x04090B);
            title("Lantern\nStreet", 92, 0xFFF1DC, 48, 122);
        });
    }

    static void cover(Path out, String name, int seed, Art art) throws IOException {
        BufferedImage image = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        random = new Random(seed);
        g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        art.draw();
        g.dispose();
        Path file = out.resolve(name + ".jpg");
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam how = writer.getDefaultWriteParam();
        how.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        how.setCompressionQuality(.86f);
        Files.deleteIfExists(file);
        try (ImageOutputStream to = ImageIO.createImageOutputStream(file.toFile())) {
            writer.setOutput(to);
            writer.write(null, new IIOImage(image, null, null), how);
        }
        System.out.println(name + "  " + Files.size(file) / 1000 + " KB");
    }

    static void sky(int top, int middle, int bottom) {
        g.setPaint(new LinearGradientPaint(0, 0, 0, H, new float[] {0, .55f, 1}, new Color[] {new Color(top), new Color(middle), new Color(bottom)}));
        g.fillRect(0, 0, W, H);
    }

    static void fill(int color, Shape shape) {
        g.setColor(new Color(color));
        g.fill(shape);
    }

    static void stroke(int color, float width, Shape shape) {
        g.setColor(new Color(color));
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(shape);
    }

    static int mix(int a, int b, double part) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) out |= (int) Math.round((a >> shift & 255) * (1 - part) + (b >> shift & 255) * part) << shift;
        return out;
    }

    static void stars(int count, int down) {
        for (int i = 0; i < count; i++) {
            g.setColor(new Color(255, 248, 226, 70 + random.nextInt(170)));
            double s = 2 + random.nextDouble() * 4;
            g.fill(new Ellipse2D.Double(random.nextInt(W), random.nextInt(down), s, s));
        }
    }

    static void glow(double x, double y, double s, int color, int strength) {
        Color c = new Color(color);
        g.setPaint(new RadialGradientPaint(new Point2D.Double(x, y), (float) s, new float[] {0, 1}, new Color[] {new Color(c.getRed(), c.getGreen(), c.getBlue(), strength), new Color(c.getRed(), c.getGreen(), c.getBlue(), 0)}));
        g.fill(new Ellipse2D.Double(x - s, y - s, s * 2, s * 2));
    }

    static void hills(double y, double high, int back, int front) {
        hill(y, high, .008, 1, back);
        hill(y + 110, high * .7, .011, 4, front);
    }

    static void hill(double base, double high, double often, double from, int color) {
        Path2D hill = new Path2D.Double();
        hill.moveTo(0, H);
        for (int x = 0; x <= W; x += 4) hill.lineTo(x, base + Math.sin(x * often + from) * high + Math.sin(x * often * 2.7 + from * 2) * high * .3);
        hill.lineTo(W, H);
        hill.closePath();
        fill(color, hill);
    }

    /** Somebody with a hat and a bag, seen from behind. */
    static void walker(double x, double y, double s, int color) {
        fill(color, new RoundRectangle2D.Double(x - 26 * s, y - 120 * s, 52 * s, 120 * s, 36 * s, 36 * s));
        fill(color, new Ellipse2D.Double(x - 20 * s, y - 158 * s, 40 * s, 42 * s));
        fill(color, new Ellipse2D.Double(x - 40 * s, y - 150 * s, 80 * s, 16 * s));
        fill(color, new RoundRectangle2D.Double(x + 14 * s, y - 78 * s, 40 * s, 46 * s, 8 * s, 8 * s));
        fill(color, new Rectangle2D.Double(x - 18 * s, y - 10 * s, 13 * s, 44 * s));
        fill(color, new Rectangle2D.Double(x + 6 * s, y - 10 * s, 13 * s, 44 * s));
    }

    static void mushroom(double x, double y, double s, int color) {
        fill(0xF7EBD3, new RoundRectangle2D.Double(x - 22 * s, y - 120 * s, 44 * s, 170 * s, 30 * s, 30 * s));
        fill(color, new Arc2D.Double(x - 110 * s, y - 210 * s, 220 * s, 220 * s, 0, 180, Arc2D.CHORD));
        for (double[] dot : new double[][] {{-52, -138, 34}, {4, -178, 26}, {40, -136, 40}}) fill(0xFFF6E6, new Ellipse2D.Double(x + dot[0] * s, y + dot[1] * s, dot[2] * s, dot[2] * s * .8));
    }

    static void boat(double x, double y, double s, int hull, int sail) {
        Path2D under = new Path2D.Double();
        under.moveTo(x - 70 * s, y); under.lineTo(x + 70 * s, y); under.lineTo(x + 46 * s, y + 28 * s); under.lineTo(x - 50 * s, y + 28 * s); under.closePath();
        fill(hull, under);
        Path2D cloth = new Path2D.Double();
        cloth.moveTo(x - 4 * s, y - 130 * s); cloth.lineTo(x - 4 * s, y - 10 * s); cloth.lineTo(x - 62 * s, y - 10 * s); cloth.closePath();
        fill(sail, cloth);
        Path2D front = new Path2D.Double();
        front.moveTo(x + 6 * s, y - 104 * s); front.lineTo(x + 6 * s, y - 10 * s); front.lineTo(x + 50 * s, y - 10 * s); front.closePath();
        fill(sail, front);
    }

    static void title(String words, int size, int color, int x, int y) {
        g.setColor(new Color(color));
        for (String line : words.split("\n")) {
            Font font = face.deriveFont(Map.of(TextAttribute.SIZE, (float) size, TextAttribute.WEIGHT, 2.4f, TextAttribute.WIDTH, .8f, TextAttribute.TRACKING, -.01f));
            g.setFont(font);
            g.drawString(line, x, y);
            y += Math.round(size * .96f);
        }
    }
}
