package com.agrihungry.coaching.support;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;

/** 테스트가 코드로 만드는 사진. 실제 사진 파일을 두지 않는다. */
public final class TestImages {

    /** EXIF에 넣는 표식. 모델에 보내는 사진에 남으면 안 된다. */
    public static final String EXIF_SENTINEL = "GPS-SENTINEL-37.88N-127.73E";

    private TestImages() {}

    /** 왼쪽 절반은 빨강, 오른쪽 절반은 파랑. */
    public static byte[] image(String format, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, width / 2, height);
        graphics.setColor(Color.BLUE);
        graphics.fillRect(width / 2, 0, width - width / 2, height);
        graphics.dispose();
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(image, format, bytes);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** SOI 뒤에 EXIF APP1(방향 + {@link #EXIF_SENTINEL})을 끼운 JPEG. */
    public static byte[] jpegWithExif(int width, int height, int orientation) {
        byte[] jpeg = image("jpg", width, height);
        byte[] sentinel = EXIF_SENTINEL.getBytes(StandardCharsets.US_ASCII);
        // TIFF: 머리(8) + 항목 수(2) + 항목 1개(12) + 다음 IFD(4) + 덧붙인 표식
        ByteBuffer tiff = ByteBuffer.allocate(26 + sentinel.length);
        tiff.put((byte) 'M').put((byte) 'M').putShort((short) 42).putInt(8);
        tiff.putShort((short) 1);
        tiff.putShort((short) 0x0112)
                .putShort((short) 3)
                .putInt(1)
                .putShort((short) orientation)
                .putShort((short) 0);
        tiff.putInt(0).put(sentinel);

        ByteBuffer out = ByteBuffer.allocate(jpeg.length + 10 + tiff.capacity());
        out.put(jpeg, 0, 2);
        out.put((byte) 0xFF).put((byte) 0xE1).putShort((short) (8 + tiff.capacity()));
        out.put("Exif\0\0".getBytes(StandardCharsets.US_ASCII)).put(tiff.array());
        out.put(jpeg, 2, jpeg.length - 2);
        return out.array();
    }

    /** 머리말만 아주 큰 크기를 선언한 작은 PNG(디코드 폭탄 모양). */
    public static byte[] hugeHeaderPng(int width, int height) {
        byte[] png = image("png", 2, 2);
        ByteBuffer buffer = ByteBuffer.wrap(png);
        // 시그니처 8 + 길이 4 + "IHDR" 4 뒤가 가로·세로다. CRC는 "IHDR"부터 13바이트 데이터까지.
        buffer.putInt(16, width).putInt(20, height);
        CRC32 crc = new CRC32();
        crc.update(png, 12, 17);
        buffer.putInt(29, (int) crc.getValue());
        return png;
    }

    /** 끝을 늘려 정확히 {@code size}바이트로 만든 JPEG(뒤의 바이트는 디코더가 읽지 않는다). */
    public static byte[] paddedJpeg(int size) {
        byte[] jpeg = image("jpg", 32, 32);
        byte[] padded = new byte[size];
        System.arraycopy(jpeg, 0, padded, 0, jpeg.length);
        return padded;
    }

    public static BufferedImage decode(byte[] bytes) {
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
