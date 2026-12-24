import java.awt.*;
import java.awt.font.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.*;
import javax.imageio.*;
import javax.imageio.stream.ImageOutputStream;

/**
 * Draws the comics in samples/. Yomu's screenshots and tests use them, so that no page of a real comic is ever in here.
 *
 *   java scripts/DrawSamples.java samples
 *
 * The same numbers give the same pictures, every time.
 */
public class DrawSamples {
    static Font face;

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        face = Font.createFont(Font.TRUETYPE_FONT, new File("app/src/main/res/font/archivo.ttf"));
        Path out = Path.of(args.length > 0 ? args[0] : "samples");
        String[][] courier = {
            {"The last letter", "Night post.\nOne letter left.", "Nobody writes\nto the lighthouse.", "Somebody did."},
            {"The bridge is out", "The bridge is out.", "It was here\nyesterday.", "Then we go around.\nThe long way."},
            {"The wrong address", "Number 45.", "There is no\nnumber 45.", "There is now."},
        };
        for (int c = 0; c < courier.length; c++) {
            List<byte[]> pages = strip(100 + c, courier[c], 6);
            write(out.resolve("The Lantern Courier"), String.format("The Lantern Courier - Chapter %02d - %s.cbz", c + 1, courier[c][0]), pages, null);
        }
        String[][] tower = {{"Low tide", "The tower grows\nat low tide.", "One floor\nevery night.", "Who lives\non top?"}, {"Second floor", "Salt on the stairs.", "Someone went up.", "Nobody came down."}};
        for (int c = 0; c < tower.length; c++) write(out.resolve("Salt Tower"), String.format("Salt Tower %03d.cbz", c + 1), strip(300 + c, tower[c], 5), null);
        String info = "<?xml version=\"1.0\"?><ComicInfo><Series>Kite Season</Series><Number>1</Number><Title>First wind</Title><Manga>YesAndRightToLeft</Manga></ComicInfo>";
        write(out.resolve("Kite Season"), "Kite Season - Chapter 1 - First wind.cbz", book(500, 8), info);
        write(out.resolve("Kite Season"), "Kite Season - Chapter 2 - No wind.cbz", book(520, 7), info.replace("<Number>1", "<Number>2").replace("First wind", "No wind"));
    }

    static void write(Path folder, String name, List<byte[]> pages, String info) throws IOException {
        Files.createDirectories(folder);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(folder.resolve(name)))) {
            zip.setMethod(ZipOutputStream.STORED);
            if (info != null) put(zip, "ComicInfo.xml", info.getBytes("UTF-8"));
            for (int i = 0; i < pages.size(); i++) put(zip, String.format("%03d.jpg", i + 1), pages.get(i));
        }
        System.out.println(name + "  " + Files.size(folder.resolve(name)) / 1000 + " KB");
    }

    static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        ZipEntry e = new ZipEntry(name);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        e.setSize(bytes.length);
        e.setCompressedSize(bytes.length);
        e.setCrc(crc.getValue());
        e.setTime(1_700_000_000_000L);
        zip.putNextEntry(e);
        zip.write(bytes);
        zip.closeEntry();
    }

    // A webtoon: one long picture, cut into pages at any place, as webtoons are.
    static List<byte[]> strip(int seed, String[] words, int count) throws IOException {
        Random random = new Random(seed);
        int w = 720, h = count * 1300;
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(image);
        float hue = new float[] {0.62f, 0.58f, 0.72f, 0.5f}[seed % 4];
        g.setPaint(new LinearGradientPaint(0, 0, 0, h, new float[] {0, .5f, 1}, new Color[] {Color.getHSBColor(hue, .62f, .13f), Color.getHSBColor(hue + .04f, .55f, .30f), Color.getHSBColor(hue + .4f, .45f, .55f)}));
        g.fillRect(0, 0, w, h);
        int y = 0, line = 1;
        title(g, words[0], seed % 100 + 1, w);
        y = 620;
        while (y < h - 700) {
            int ph = 560 + random.nextInt(420);
            boolean bleed = random.nextInt(3) == 0;
            Rectangle panel = bleed ? new Rectangle(0, y, w, ph) : new Rectangle(44, y, w - 88, ph);
            scene(g, panel, random, hue);
            if (line < words.length) {
                bubble(g, words[line], random.nextBoolean() ? 60 : w - 420, y + (random.nextBoolean() ? -50 : ph - 130), 360);
                line++;
            }
            y += ph + 110 + random.nextInt(220);
        }
        Rectangle last = new Rectangle(0, h - 640, w, 640);
        scene(g, last, random, hue);
        g.dispose();
        List<byte[]> pages = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < count; i++) {
            int end = i == count - 1 ? h : at + 1000 + random.nextInt(600);
            end = Math.min(end, h - (count - 1 - i) * 400);
            pages.add(jpg(image.getSubimage(0, at, w, end - at)));
            at = end;
        }
        return pages;
    }

    // A book: black and white, panels on paper, read from right to left.
    static List<byte[]> book(int seed, int count) throws IOException {
        List<byte[]> pages = new ArrayList<>();
        for (int p = 0; p < count; p++) {
            Random random = new Random(seed + p);
            int w = 900, h = 1280;
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = graphics(image);
            g.setColor(new Color(0xF6F5F1));
            g.fillRect(0, 0, w, h);
            int y = 60, rows = 2 + random.nextInt(2);
            for (int r = 0; r < rows; r++) {
                int ph = (h - 120 - (rows - 1) * 24) / rows;
                int split = random.nextInt(3) == 0 ? 0 : 280 + random.nextInt(260);
                if (split == 0) grey(g, new Rectangle(60, y, w - 120, ph), random);
                else {
                    grey(g, new Rectangle(60, y, split, ph), random);
                    grey(g, new Rectangle(60 + split + 18, y, w - 120 - split - 18, ph), random);
                }
                y += ph + 24;
            }
            if (p % 2 == 0) bubble(g, new String[] {"Wind.", "Hold the line!", "Higher.", "It let go."}[p / 2 % 4], 90, 90, 260);
            text(g, String.valueOf(p + 1), 24, w / 2 - 8, h - 22, new Color(0x55595C), 500);
            g.dispose();
            pages.add(jpg(image));
        }
        return pages;
    }

    static void grey(Graphics2D g, Rectangle r, Random random) {
        Shape old = g.getClip();
        g.clip(r);
        g.setPaint(new GradientPaint(0, r.y, new Color(0xFFFFFF), 0, r.y + r.height, new Color(0xB9BCBD)));
        g.fill(r);
        hills(g, r, random, i -> new Color(180 - i * 50, 183 - i * 50, 186 - i * 50));
        g.setColor(new Color(0x22262A));
        double x = r.x + r.width * (.25 + random.nextDouble() * .5), y = r.y + r.height * (.18 + random.nextDouble() * .2), s = r.height * .11;
        Path2D kite = new Path2D.Double();
        kite.moveTo(x, y - s);
        kite.lineTo(x + s * .7, y);
        kite.lineTo(x, y + s * 1.3);
        kite.lineTo(x - s * .7, y);
        kite.closePath();
        g.fill(kite);
        g.setStroke(new BasicStroke(3));
        g.draw(new CubicCurve2D.Double(x, y + s * 1.3, x + 60, y + s * 3, x - 70, y + s * 4, r.x + r.width * .4, r.y + r.height));
        g.setClip(old);
        g.setStroke(new BasicStroke(5));
        g.setColor(new Color(0x14181B));
        g.draw(r);
    }

    interface Shade { Color at(int layer); }

    static void hills(Graphics2D g, Rectangle r, Random random, Shade shade) {
        for (int layer = 0; layer < 3; layer++) {
            Path2D hill = new Path2D.Double();
            double base = r.y + r.height * (.52 + layer * .15), a = r.height * .09, f = .006 + random.nextDouble() * .008, o = random.nextDouble() * 9;
            hill.moveTo(r.x, r.y + r.height);
            for (int x = r.x; x <= r.x + r.width; x += 6) hill.lineTo(x, base + Math.sin(x * f + o) * a + Math.sin(x * f * 2.7 + o * 2) * a * .35);
            hill.lineTo(r.x + r.width, r.y + r.height);
            hill.closePath();
            g.setColor(shade.at(layer));
            g.fill(hill);
        }
    }

    static void scene(Graphics2D g, Rectangle r, Random random, float hue) {
        Shape old = g.getClip();
        g.clip(new RoundRectangle2D.Double(r.x, r.y, r.width, r.height, r.x == 0 ? 0 : 10, r.x == 0 ? 0 : 10));
        float warm = random.nextFloat() * .5f;
        g.setPaint(new GradientPaint(0, r.y, Color.getHSBColor(hue + .02f, .55f, .22f), 0, r.y + r.height, Color.getHSBColor(hue + .12f + warm * .5f, .5f, .72f)));
        g.fill(r);
        for (int i = 0; i < 50; i++) {
            g.setColor(new Color(255, 250, 230, 60 + random.nextInt(150)));
            double s = 1.5 + random.nextDouble() * 3;
            g.fill(new Ellipse2D.Double(r.x + random.nextInt(r.width), r.y + random.nextInt(Math.max(1, r.height / 2)), s, s));
        }
        double mx = r.x + r.width * (.2 + random.nextDouble() * .6), my = r.y + r.height * .26, ms = 60 + random.nextInt(60);
        glow(g, mx, my, ms * 3, new Color(255, 244, 214));
        g.setColor(new Color(0xFFF4D6));
        g.fill(new Ellipse2D.Double(mx - ms / 2, my - ms / 2, ms, ms));
        hills(g, r, random, i -> Color.getHSBColor(hue + .03f, .5f, .30f - i * .09f));
        int houses = 3 + random.nextInt(4);
        for (int i = 0; i < houses; i++) {
            int hw = 60 + random.nextInt(70), hh = 90 + random.nextInt(180), x = r.x + random.nextInt(Math.max(1, r.width - hw)), y = r.y + r.height - hh - random.nextInt(40);
            g.setColor(Color.getHSBColor(hue, .45f, .10f));
            g.fillRect(x, y, hw, hh + 60);
            g.fillPolygon(new int[] {x - 8, x + hw / 2, x + hw + 8}, new int[] {y, y - 36, y}, 3);
            g.setColor(new Color(0xFFC56B));
            for (int k = 0; k < 4; k++) if (random.nextBoolean()) g.fillRect(x + 14 + (k % 2) * (hw - 42), y + 22 + (k / 2) * 46, 14, 20);
        }
        double lx = r.x + r.width * (.25 + random.nextDouble() * .5), ly = r.y + r.height * .74;
        g.setColor(new Color(0x0B0D12));
        g.fill(new RoundRectangle2D.Double(lx - 16, ly - 70, 32, 90, 18, 18));
        g.fill(new Ellipse2D.Double(lx - 15, ly - 104, 30, 32));
        g.fillPolygon(new int[] {(int) lx - 24, (int) lx + 24, (int) lx}, new int[] {(int) ly - 92, (int) ly - 92, (int) ly - 122}, 3);
        g.setStroke(new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Double(lx + 10, ly - 50, lx + 46, ly - 62));
        glow(g, lx + 48, ly - 42, 120, new Color(255, 190, 90));
        g.setColor(new Color(0xFFD58A));
        g.fill(new RoundRectangle2D.Double(lx + 38, ly - 58, 20, 28, 8, 8));
        g.setClip(old);
    }

    static void glow(Graphics2D g, double x, double y, double s, Color c) {
        Paint old = g.getPaint();
        g.setPaint(new RadialGradientPaint(new Point2D.Double(x, y), (float) s, new float[] {0, 1}, new Color[] {new Color(c.getRed(), c.getGreen(), c.getBlue(), 120), new Color(c.getRed(), c.getGreen(), c.getBlue(), 0)}));
        g.fill(new Ellipse2D.Double(x - s, y - s, s * 2, s * 2));
        g.setPaint(old);
    }

    static void title(Graphics2D g, String name, int number, int w) {
        glow(g, w / 2.0, 330, 330, new Color(255, 190, 90));
        text(g, "Chapter " + number, 30, 60, 300, new Color(0xFFD58A), 560);
        int y = 370;
        for (String line : wrap(name, 14)) {
            text(g, line, 78, 58, y, new Color(0xFFF7E6), 720);
            y += 80;
        }
    }

    static List<String> wrap(String s, int n) {
        List<String> lines = new ArrayList<>();
        StringBuilder now = new StringBuilder();
        for (String word : s.split(" ")) {
            if (now.length() > 0 && now.length() + word.length() + 1 > n) {
                lines.add(now.toString());
                now = new StringBuilder();
            }
            now.append(now.length() == 0 ? "" : " ").append(word);
        }
        lines.add(now.toString());
        return lines;
    }

    static void bubble(Graphics2D g, String words, int x, int y, int w) {
        String[] lines = words.split("\n");
        int h = 70 + lines.length * 40;
        g.setColor(new Color(0xFFFFFF));
        g.fill(new RoundRectangle2D.Double(x, y, w, h, h, h));
        g.fillPolygon(new int[] {x + w / 2 - 14, x + w / 2 + 22, x + w / 2 + 30}, new int[] {y + h - 4, y + h - 4, y + h + 36}, 3);
        Font font = font(32, 560);
        FontMetrics m = g.getFontMetrics(font);
        for (int i = 0; i < lines.length; i++) text(g, lines[i], 32, x + (w - m.stringWidth(lines[i])) / 2, y + 62 + i * 40, new Color(0x14181B), 560);
    }

    static Font font(float size, int weight) {
        return face.deriveFont(weight >= 600 ? Font.BOLD : Font.PLAIN, size);
    }

    static void text(Graphics2D g, String s, float size, int x, int y, Color c, int weight) {
        g.setFont(font(size, weight));
        g.setColor(c);
        g.drawString(s, x, y);
    }

    static Graphics2D graphics(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    static byte[] jpg(BufferedImage image) throws IOException {
        BufferedImage copy = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        copy.createGraphics().drawImage(image, 0, 0, null);
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam how = writer.getDefaultWriteParam();
        how.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        how.setCompressionQuality(.8f);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(copy, null, null), how);
        }
        writer.dispose();
        return bytes.toByteArray();
    }
}
