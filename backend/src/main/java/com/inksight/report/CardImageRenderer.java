package com.inksight.report;

import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 카드 그림 위에 반응영역 표시를 그려 한 장의 PNG로 합친다. 검사 기록 화면(CardCanvas)과 같은 모양이다:
 * 일부 영역은 빨간 타원과 번호 동그라미, 전체(W)는 둥근 빨간 테두리와 "W : 번호" 표시.
 */
@Component
public class CardImageRenderer {
    private static final Color RED = new Color(0xD4, 0x3F, 0x3A);
    private static final Color TINT = new Color(0xD4, 0x3F, 0x3A, 15); // 6%
    private static final int WIDTH = 480; // 합친 그림의 가로(px). 문서에서는 작게 줄여 넣는다
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CardImageRenderer.class);

    static {
        System.setProperty("java.awt.headless", "true");
    }

    private final Path dir;

    @Autowired
    public CardImageRenderer(AppProperties props) {
        this(Path.of(props.cardImagePath()));
    }

    public CardImageRenderer(Path dir) {
        this.dir = locate(dir);
    }

    /**
     * 상대 경로는 서버를 띄운 폴더 기준이다. backend 폴더에서 띄우면 ../frontend/public/cards, 저장소 맨 위에서
     * (IDE 기본값) 띄우면 frontend/public/cards라서, 설정한 경로에 없으면 두 곳을 더 찾아 본다.
     */
    private static Path locate(Path configured) {
        for (Path p : new Path[]{configured, Path.of("frontend/public/cards"), Path.of("../frontend/public/cards")}) {
            Path abs = p.toAbsolutePath().normalize();
            if (Files.isRegularFile(abs.resolve("card1.jpg"))) {
                return abs;
            }
        }
        return configured.toAbsolutePath().normalize();
    }

    private static void drawMarks(Graphics2D g, int h, List<ExamDocument.Mark> marks) {
        g.setStroke(new BasicStroke(2.5f));
        for (ExamDocument.Mark m : marks) {
            Ellipse2D e = new Ellipse2D.Double((m.getCenterX() - m.getRadiusX()) * CardImageRenderer.WIDTH, (m.getCenterY() - m.getRadiusY()) * h,
                    2 * m.getRadiusX() * CardImageRenderer.WIDTH, 2 * m.getRadiusY() * h);
            g.setColor(TINT);
            g.fill(e);
            g.setColor(RED);
            g.draw(e);
        }
        // 번호는 타원 오른쪽 아래 근처에 둔다(화면과 같은 위치)
        for (int i = 0; i < marks.size(); i++) {
            ExamDocument.Mark m = marks.get(i);
            double x = Math.min(0.96, m.getCenterX() + m.getRadiusX() * 0.75) * CardImageRenderer.WIDTH;
            double y = Math.min(0.94, m.getCenterY() + m.getRadiusY() * 0.75) * h;
            badge(g, String.valueOf(i + 1), x, y);
        }
    }

    private static void badge(Graphics2D g, String text, double cx, double cy) {
        double d = 26;
        Ellipse2D c = new Ellipse2D.Double(cx - d / 2, cy - d / 2, d, d);
        g.setColor(Color.WHITE);
        g.fill(c);
        g.setColor(RED);
        g.setStroke(new BasicStroke(2f));
        g.draw(c);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
        FontMetrics fm = g.getFontMetrics();
        g.drawString(text, (float) (cx - fm.stringWidth(text) / 2.0), (float) (cy + (fm.getAscent() - fm.getDescent()) / 2.0));
    }

    private static void drawWhole(Graphics2D g, int h, int no) {
        g.setColor(TINT);
        g.fillRect(0, 0, CardImageRenderer.WIDTH, h);
        g.setColor(RED);
        g.setStroke(new BasicStroke(5f));
        g.draw(new RoundRectangle2D.Double(2.5, 2.5, CardImageRenderer.WIDTH - 5, h - 5, 16, 16));
        String text = "W : " + no;
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
        FontMetrics fm = g.getFontMetrics();
        int bw = fm.stringWidth(text) + 18;
        int bh = fm.getHeight() + 4;
        int x = CardImageRenderer.WIDTH - bw - 14;
        int y = 14;
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Double(x, y, bw, bh, 10, 10));
        g.setColor(RED);
        g.setStroke(new BasicStroke(2.5f));
        g.draw(new RoundRectangle2D.Double(x, y, bw, bh, 10, 10));
        g.drawString(text, x + 9, y + 2 + fm.getAscent());
    }

    /**
     * 합친 PNG. 카드 그림 파일이 없거나 읽을 수 없으면 null(문서에는 그림 없이 들어간다).
     */
    public byte[] render(ExamDocument.Response r) {
        int no = ExamService.CARDS.indexOf(r.getCard()) + 1;
        if (no == 0) {
            return null;
        }
        Path file = dir.resolve("card" + no + ".jpg");
        try {
            if (!Files.isRegularFile(file)) {
                log.warn("카드 그림을 찾지 못해 결과지에 넣지 않았습니다: {} (inksight.card-image-path 확인)", file);
                return null;
            }
            BufferedImage src = ImageIO.read(file.toFile());
            if (src == null) {
                return null;
            }
            int h = Math.round((float) WIDTH * src.getHeight() / src.getWidth());
            BufferedImage img = new BufferedImage(WIDTH, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.drawImage(src, 0, 0, WIDTH, h, null);
                if (r.isWholeW()) {
                    drawWhole(g, h, r.getNo());
                } else {
                    drawMarks(g, h, r.getMarks());
                }
            } finally {
                g.dispose();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 그림 크기 비율(가로/세로). 문서에 넣을 크기를 정할 때 쓴다.
     */
    public double aspect(ExamDocument.Response r) {
        int no = ExamService.CARDS.indexOf(r.getCard()) + 1;
        try {
            Path file = dir.resolve("card" + no + ".jpg");
            BufferedImage src = no == 0 || !Files.isRegularFile(file) ? null : ImageIO.read(file.toFile());
            return src == null ? 0 : (double) src.getWidth() / src.getHeight();
        } catch (IOException e) {
            return 0;
        }
    }
}
