package com.inksight.inquiry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class InquiryImagesTest {
    private static BufferedImage stored(byte[] upload) throws Exception {
        return ImageIO.read(new ByteArrayInputStream(InquiryImages.toJpeg(new MockMultipartFile("file", "p.jpg", "image/jpeg", upload))));
    }

    private static byte[] png(int w, int h) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY), "png", o);
        return o.toByteArray();
    }

    @Test
    void shrinksLargeImage() throws Exception {
        var img = stored(png(8000, 6000));
        assertThat(img.getWidth()).isEqualTo(InquiryImages.MAX_SIDE);
    }

    @Test
    void rejectsTooManyPixelsBrokenAndNonImage() throws Exception {
        byte[] bomb = png(12000, 9000);
        byte[] half = png(50, 50);
        half = java.util.Arrays.copyOf(half, half.length / 2);
        for (byte[] bad : new byte[][] {bomb, half, "hello world".getBytes()}) {
            assertThatThrownBy(() -> stored(bad)).isInstanceOf(ApiException.class);
        }
    }

    /** 왼쪽 절반 빨강, 오른쪽 절반 파랑인 가로 사진(300x100) JPEG에 EXIF 방향 값을 넣는다 */
    private static byte[] jpegWithOrientation(int orientation, boolean littleEndian) throws Exception {
        BufferedImage im = new BufferedImage(300, 100, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 300; x++) {
            for (int y = 0; y < 100; y++) {
                im.setRGB(x, y, x < 150 ? 0xFF0000 : 0x0000FF);
            }
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(im, "jpg", o);
        byte[] j = o.toByteArray();
        java.nio.ByteBuffer e = java.nio.ByteBuffer.allocate(36).order(java.nio.ByteOrder.BIG_ENDIAN);
        e.put((byte) 0xFF).put((byte) 0xE1).putShort((short) 34).put("Exif\0\0".getBytes());
        java.nio.ByteBuffer tiff = java.nio.ByteBuffer.allocate(26).order(littleEndian ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN);
        tiff.put((byte) (littleEndian ? 'I' : 'M')).put((byte) (littleEndian ? 'I' : 'M')).putShort((short) 42).putInt(8);
        tiff.putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0).putInt(0);
        e.put(tiff.array(), 0, 26);
        byte[] seg = e.array();
        byte[] out = new byte[j.length + seg.length];
        System.arraycopy(j, 0, out, 0, 2); // SOI
        System.arraycopy(seg, 0, out, 2, seg.length);
        System.arraycopy(j, 2, out, 2 + seg.length, j.length - 2);
        return out;
    }
    private static boolean isRed(int rgb) { return ((rgb >> 16) & 0xFF) > 150 && (rgb & 0xFF) < 100; }
    private static boolean isBlue(int rgb) { return (rgb & 0xFF) > 150 && ((rgb >> 16) & 0xFF) < 100; }

    @Test
    void exifOrientationIsAppliedSoPhotoStandsUpright() throws Exception {
        // 6 = 시계 방향 90도: 가로 사진(왼쪽 빨강)이 세워져 빨강이 위로 간다
        var six = stored(jpegWithOrientation(6, false));
        assertThat(six.getWidth()).isEqualTo(100);
        assertThat(six.getHeight()).isEqualTo(300);
        assertThat(isRed(six.getRGB(50, 20))).isTrue();
        assertThat(isBlue(six.getRGB(50, 280))).isTrue();
        // 8 = 반시계 방향 90도(리틀 엔디언 EXIF): 빨강이 아래로 간다
        var eight = stored(jpegWithOrientation(8, true));
        assertThat(eight.getWidth()).isEqualTo(100);
        assertThat(isBlue(eight.getRGB(50, 20))).isTrue();
        assertThat(isRed(eight.getRGB(50, 280))).isTrue();
        // 3 = 180도: 크기는 그대로, 빨강이 오른쪽으로 간다
        var three = stored(jpegWithOrientation(3, false));
        assertThat(three.getWidth()).isEqualTo(300);
        assertThat(isBlue(three.getRGB(20, 50))).isTrue();
        assertThat(isRed(three.getRGB(280, 50))).isTrue();
        // 2 = 좌우 뒤집기
        var two = stored(jpegWithOrientation(2, false));
        assertThat(isBlue(two.getRGB(20, 50))).isTrue();
        // 1 = 그대로
        var one = stored(jpegWithOrientation(1, false));
        assertThat(one.getWidth()).isEqualTo(300);
        assertThat(isRed(one.getRGB(20, 50))).isTrue();
    }

    @Test
    void brokenOrMissingExifIsIgnored() {
        assertThat(ExifOrientation.of(null)).isEqualTo(1);
        assertThat(ExifOrientation.of(new byte[] {1, 2, 3})).isEqualTo(1);
        byte[] cut = java.util.Arrays.copyOf(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0, 34, 'E', 'x', 'i', 'f', 0, 0, 'M', 'M'}, 14);
        assertThat(ExifOrientation.of(cut)).isEqualTo(1);
    }
}
