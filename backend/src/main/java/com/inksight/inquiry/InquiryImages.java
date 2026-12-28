package com.inksight.inquiry;

import com.inksight.common.ApiException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import javax.imageio.ImageIO;
import org.springframework.web.multipart.MultipartFile;

/** 문의에 첨부한 이미지를 줄여 JPEG로 다시 만든다 */
final class InquiryImages {
    static final int MAX_SIDE = 2576;
    static final long MAX_PIXELS = 100_000_000L;

    private InquiryImages() {}

    /**
     * jpeg/png만 받는다(파일 앞부분으로 확인). 긴 변이 MAX_SIDE를 넘으면 줄이고, 투명 배경은 흰색으로 채워 JPEG로 만든다.
     */
    public static byte[] toJpeg(MultipartFile file) {
        try {
            byte[] raw = file.getBytes();
            boolean jpg = raw.length > 3 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xD8;
            boolean png = raw.length > 8 && (raw[0] & 0xFF) == 0x89 && raw[1] == 'P' && raw[2] == 'N' && raw[3] == 'G';
            if (!jpg && !png) {
                throw ApiException.badRequest("JPEG 또는 PNG 사진만 올릴 수 있습니다");
            }
            BufferedImage src = decodeBounded(raw);
            int w = src.getWidth(), h = src.getHeight();
            double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
            int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
            BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, nw, nh);
            g.drawImage(src, 0, 0, nw, nh, null);
            g.dispose();
            // 휴대폰이 누인 채 저장한 사진을 EXIF 방향대로 세운다(다시 저장하면 그 표시가 사라지므로 미리 돌려 둔다)
            out = ExifOrientation.apply(out, jpg ? ExifOrientation.of(raw) : 1);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(out, "jpg", bos);
            return bos.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 사진을 메모리에 올리기 전에 헤더에서 가로·세로만 먼저 확인한다. 파일은 10MB 이하여도 압축률이 높은 사진(예: 한 색으로 채운 수만 픽셀 PNG)은
     * 풀면 수 GB가 되어 서버 메모리를 바닥낼 수 있다(압축 폭탄).
     * - 화소 수가 MAX_PIXELS를 넘으면 거절한다.
     * - 그보다 작아도 긴 변이 MAX_SIDE의 2배를 넘으면 줄여서 읽는다(부분 추출). 전체 크기로 풀지 않으므로 메모리가 일정하다.
     */
    static BufferedImage decodeBounded(byte[] raw) throws IOException {
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw ApiException.badRequest("사진을 읽을 수 없습니다");
            }
            var reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0) {
                    throw ApiException.badRequest("사진을 읽을 수 없습니다");
                }
                if ((long) w * h > MAX_PIXELS) {
                    throw ApiException.badRequest("사진이 너무 큽니다(" + w + "×" + h + "). 가로·세로 합쳐 "
                            + MAX_PIXELS / 1_000_000 + "백만 화소 이하로 줄여 올려 주세요.");
                }
                var param = reader.getDefaultReadParam();
                int step = Math.max(1, Math.max(w, h) / MAX_SIDE);
                if (step > 1) {
                    param.setSourceSubsampling(step, step, 0, 0);
                }
                BufferedImage img = reader.read(0, param);
                if (img == null) {
                    throw ApiException.badRequest("사진을 읽을 수 없습니다");
                }
                return img;
            } catch (javax.imageio.IIOException e) {
                // 깨진 파일, 지원하지 않는 색 형식(CMYK 등)
                throw ApiException.badRequest("사진을 읽을 수 없습니다. 다른 사진으로 올려 주세요.");
            } finally {
                reader.dispose();
            }
        }
    }
}
