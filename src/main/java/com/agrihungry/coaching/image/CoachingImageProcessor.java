package com.agrihungry.coaching.image;

import com.agrihungry.coaching.config.CropCoachingProperties;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.image.ImageFormat;
import com.agrihungry.image.ImageUploadValidator;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.concurrent.Semaphore;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 올린 사진을 모델에 보낼 JPEG로 바꾼다: 크기·형식 확인 → 픽셀 수 확인(디코드 전) → 디코드 → 긴 변 축소와 방향 반영 → 새 JPEG로 인코딩(EXIF·위치정보 등 메타데이터는 옮기지
 * 않는다). 모두 메모리에서 한다({@code ImageIO}의 디스크 캐시를 쓰지 않는다). 어디에도 저장하거나 기록하지 않는다.
 *
 * <p>디코드는 메모리를 많이 써서 동시에 {@code max-concurrent-decodes}건까지만 처리하고, 자리가 없으면 기다리지 않고 거절한다.
 *
 * <p>받는 형식은 JPEG·PNG다(JDK에 WebP 디코더가 없다). 확장자·Content-Type이 아니라 파일 내용과 실제 디코드로 정한다.
 */
@Slf4j
@Component
public class CoachingImageProcessor {

    static final String FORMAT_MESSAGE = "JPEG, PNG 사진만 올릴 수 있습니다.";
    private static final String BROKEN_MESSAGE = "사진을 읽을 수 없습니다. 다른 JPEG, PNG 사진을 올려 주세요.";
    private static final String PIXELS_MESSAGE = "사진의 가로·세로가 너무 큽니다. 더 작은 사진을 올려 주세요.";
    private static final float JPEG_QUALITY = 0.85f;

    private final ImageUploadValidator validator;
    private final CropCoachingProperties properties;
    private final Semaphore decodeSlots;

    public CoachingImageProcessor(ImageUploadValidator validator, CropCoachingProperties properties) {
        this.validator = validator;
        this.properties = properties;
        this.decodeSlots = new Semaphore(properties.maxConcurrentDecodes());
    }

    /**
     * @return 모델에 보낼 JPEG 바이트
     * @throws BusinessException 400 {@code INVALID_IMAGE}, 413 {@code IMAGE_TOO_LARGE}, 처리 자리가 없으면 503 {@code AI_UNAVAILABLE}
     */
    public byte[] prepare(MultipartFile file) {
        if (!decodeSlots.tryAcquire()) {
            log.warn("crop image decode busy. limit={}", properties.maxConcurrentDecodes());
            throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
        }
        try {
            return convert(file);
        } finally {
            decodeSlots.release();
        }
    }

    private byte[] convert(MultipartFile file) {
        ImageUploadValidator.ValidatedImage upload =
                validator.validate(file, properties.maxImageBytes(), FORMAT_MESSAGE);
        if (upload.format() == ImageFormat.WEBP) {
            throw invalid(FORMAT_MESSAGE);
        }
        BufferedImage decoded = decode(upload.bytes(), upload.format());
        int orientation = upload.format() == ImageFormat.JPEG ? ExifOrientation.read(upload.bytes()) : 1;
        return encode(render(decoded, orientation));
    }

    private BufferedImage decode(byte[] bytes, ImageFormat expected) {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw invalid(BROKEN_MESSAGE);
            }
            ImageReader reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase(expected.name())) {
                    throw invalid(FORMAT_MESSAGE);
                }
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                // 압축을 풀기 전에 머리말의 크기만으로 거절한다(디코드 폭탄).
                if (width < 1 || height < 1 || (long) width * height > properties.maxImagePixels()) {
                    throw invalid(PIXELS_MESSAGE);
                }
                ImageReadParam param = reader.getDefaultReadParam();
                // 큰 사진은 건너뛰며 읽어 메모리를 줄인다. 읽은 긴 변은 상한 이상, 상한의 2배 미만이 된다.
                int step = Math.max(1, Math.max(width, height) / properties.maxEdge());
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } catch (BusinessException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // 깨진 파일은 디코더가 여러 종류의 예외를 던진다. 메시지에는 파일 내용이 섞일 수 있어 버린다.
            throw invalid(BROKEN_MESSAGE);
        }
    }

    /** 긴 변을 상한 이하로 줄이고(키우지 않는다) EXIF 방향을 픽셀에 반영한다. 투명한 부분은 흰색이 된다. */
    private BufferedImage render(BufferedImage source, int orientation) {
        double scale = Math.min(1.0, (double) properties.maxEdge() / Math.max(source.getWidth(), source.getHeight()));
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
