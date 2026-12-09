package com.agrihungry.image;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageUploadValidator.ValidatedImage;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * 검증을 마친 사진(JPEG·PNG)을 서버가 다시 인코딩한 새 JPEG로 바꾼다: 픽셀 수 확인(디코드 전) → 디코드 → 긴 변 축소와 EXIF 방향 반영 → 새 JPEG로 인코딩. 새로 만든 파일이라 EXIF·위치정보 등
 * 메타데이터를 옮기지 않는다. 모두 메모리에서 하며({@code ImageIO}의 디스크 캐시를 쓰지 않는다) 어디에도 저장하거나 기록하지 않는다. AI 코칭 사진과 챌린지 인증 사진이 함께 쓴다. 동시 처리
 * 수 제한은 호출자가 한다(디코드는 메모리를 많이 쓴다).
 *
 * <p>JDK에 WebP 디코더가 없어 WebP는 받지 않는다. 확장자·Content-Type이 아니라 파일 내용과 실제 디코드로 정한다.
 */
public final class JpegReencoder {

    private static final float JPEG_QUALITY = 0.85f;

    private final int maxEdge;
    private final long maxPixels;
    private final String formatMessage;
    private final String brokenMessage;
    private final String pixelsMessage;

    /**
     * @param maxEdge 결과의 긴 변 상한(px)
     * @param maxPixels 디코드하기 전에 거절하는 픽셀 수(가로×세로) 상한
     * @param formatMessage 허용하지 않는 형식일 때의 안내
     */
    public JpegReencoder(int maxEdge, long maxPixels, String formatMessage) {
        this.maxEdge = maxEdge;
        this.maxPixels = maxPixels;
        this.formatMessage = formatMessage;
        this.brokenMessage = "사진을 읽을 수 없습니다. 다른 JPEG, PNG 사진을 올려 주세요.";
        this.pixelsMessage = "사진의 가로·세로가 너무 큽니다. 더 작은 사진을 올려 주세요.";
    }

    /** @throws BusinessException 400 {@code INVALID_IMAGE}: WebP, 읽을 수 없는 파일, 너무 큰 가로·세로 */
    public byte[] reencode(ValidatedImage upload) {
        if (upload.format() == ImageFormat.WEBP) {
            throw invalid(formatMessage);
        }
        BufferedImage decoded = decode(upload.bytes(), upload.format());
        int orientation = upload.format() == ImageFormat.JPEG ? ExifOrientation.read(upload.bytes()) : 1;
        return encode(render(decoded, orientation));
    }

    private BufferedImage decode(byte[] bytes, ImageFormat expected) {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw invalid(brokenMessage);
            }
            ImageReader reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase(expected.name())) {
                    throw invalid(formatMessage);
                }
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                // 압축을 풀기 전에 머리말의 크기만으로 거절한다(디코드 폭탄).
                if (width < 1 || height < 1 || (long) width * height > maxPixels) {
                    throw invalid(pixelsMessage);
                }
                ImageReadParam param = reader.getDefaultReadParam();
                // 큰 사진은 건너뛰며 읽어 메모리를 줄인다. 읽은 긴 변은 상한 이상, 상한의 2배 미만이 된다.
                int step = Math.max(1, Math.max(width, height) / maxEdge);
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } catch (BusinessException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // 깨진 파일은 디코더가 여러 종류의 예외를 던진다. 메시지에는 파일 내용이 섞일 수 있어 버린다.
            throw invalid(brokenMessage);
        }
    }

    /** 긴 변을 상한 이하로 줄이고(키우지 않는다) EXIF 방향을 픽셀에 반영한다. 투명한 부분은 흰색이 된다. */
    private BufferedImage render(BufferedImage source, int orientation) {
        double scale = Math.min(1.0, (double) maxEdge / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        boolean swapped = orientation >= 5;
        BufferedImage target =
                new BufferedImage(swapped ? height : width, swapped ? width : height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, target.getWidth(), target.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.transform(orient(orientation, width, height));
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    /** 저장된 좌표(width×height)를 바로 선 화면 좌표로 옮기는 변환. 인자는 {@code (m00, m10, m01, m11, m02, m12)}. */
    private static AffineTransform orient(int orientation, int width, int height) {
        return switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width);
            default -> new AffineTransform();
        };
    }

    private static byte[] encode(BufferedImage image) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException e) {
            throw new IllegalStateException("jpeg encoding failed", e);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static BusinessException invalid(String detail) {
        return new BusinessException(ErrorCode.INVALID_IMAGE, detail);
    }
}
