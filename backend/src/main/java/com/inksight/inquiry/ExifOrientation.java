package com.inksight.inquiry;

import java.awt.Color;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/**
 * JPEG의 EXIF 방향(1~8)을 읽고 그에 맞게 사진을 돌린다. 휴대폰은 사진을 눕힌 채 저장하고 "이렇게 돌려서 보라"는 값만 적어 두는데,
 * 우리는 사진을 다시 JPEG로 저장하면서 그 값을 버리므로 미리 돌려 놓아야 AI와 화면이 같은 모습을 본다.
 */
final class ExifOrientation {
    private ExifOrientation() {}

    /** 방향 값(1~8). JPEG가 아니거나 EXIF가 없거나 깨졌으면 1(그대로). 어떤 경우에도 예외를 던지지 않는다. */
    static int of(byte[] b) {
        try {
            if (b == null || b.length < 4 || (b[0] & 0xFF) != 0xFF || (b[1] & 0xFF) != 0xD8) {
                return 1;
            }
            int i = 2;
            while (i + 4 <= b.length && (b[i] & 0xFF) == 0xFF) {
                int marker = b[i + 1] & 0xFF;
                if (marker == 0xFF) { // 채움 바이트
                    i++;
                    continue;
                }
                if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    i += 2;
                    continue;
                }
                if (marker == 0xDA || marker == 0xD9) { // 그림 데이터 시작. 여기서부터는 표시 정보가 없다
                    return 1;
                }
                int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                if (len < 2) {
                    return 1;
                }
                if (marker == 0xE1 && len >= 16 && i + 4 + 6 <= b.length && b[i + 4] == 'E' && b[i + 5] == 'x'
                        && b[i + 6] == 'i' && b[i + 7] == 'f' && b[i + 8] == 0 && b[i + 9] == 0) {
                    int o = tiffOrientation(b, i + 10, Math.min(b.length, i + 2 + len));
                    if (o >= 1) {
                        return o;
                    }
                }
                i += 2 + len;
            }
        } catch (RuntimeException e) {
            // 깨진 EXIF는 없는 것으로 본다
        }
        return 1;
    }

    private static int tiffOrientation(byte[] b, int tiff, int end) {
        if (tiff + 8 > end) {
            return -1;
        }
        boolean le = b[tiff] == 'I' && b[tiff + 1] == 'I';
        if (!le && !(b[tiff] == 'M' && b[tiff + 1] == 'M')) {
            return -1;
        }
        long ifd = tiff + u32(b, tiff + 4, le);
        if (ifd + 2 > end) {
            return -1;
        }
        int n = u16(b, (int) ifd, le);
        for (int k = 0; k < n; k++) {
            int pos = (int) ifd + 2 + 12 * k;
            if (pos + 12 > end) {
                return -1;
            }
            if (u16(b, pos, le) == 0x0112) {
                int v = u16(b, pos + 8, le); // 형식 SHORT, 개수 1: 값이 항목 안에 들어 있다
                return v >= 1 && v <= 8 ? v : -1;
            }
        }
        return -1;
    }

    private static int u16(byte[] b, int p, boolean le) {
        return le ? (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8) : ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static long u32(byte[] b, int p, boolean le) {
        return le
                ? (b[p] & 0xFFL) | ((b[p + 1] & 0xFFL) << 8) | ((b[p + 2] & 0xFFL) << 16) | ((b[p + 3] & 0xFFL) << 24)
                : ((b[p] & 0xFFL) << 24) | ((b[p + 1] & 0xFFL) << 16) | ((b[p + 2] & 0xFFL) << 8) | (b[p + 3] & 0xFFL);
    }

    /** 방향 값에 맞게 돌리거나 뒤집은 새 사진. 1이면 그대로 돌려준다. */
    static BufferedImage apply(BufferedImage img, int orientation) {
        if (orientation < 2 || orientation > 8) {
            return img;
        }
        int w = img.getWidth(), h = img.getHeight();
        AffineTransform t = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0); // 좌우 뒤집기
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h); // 180도
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h); // 상하 뒤집기
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0); // 시계 방향 90도
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            default -> new AffineTransform(0, -1, 1, 0, 0, w); // 8: 반시계 방향 90도
        };
        boolean swap = orientation >= 5;
        BufferedImage out = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        g.drawImage(img, t, null);
        g.dispose();
        return out;
    }
}
