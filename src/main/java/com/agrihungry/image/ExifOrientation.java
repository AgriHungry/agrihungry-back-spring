package com.agrihungry.image;

/**
 * JPEG의 EXIF 방향(Orientation, 1~8)만 읽는다. 메타데이터를 버리기 전에 휴대폰 사진이 눕거나 뒤집히지 않게 픽셀에 반영하기 위함이다. 읽을 수 없으면 1(그대로)이다.
 * 모든 위치를 범위 확인하며 다른 값은 읽지 않는다.
 */
public final class ExifOrientation {

    private static final int ORIENTATION_TAG = 0x0112;

    private ExifOrientation() {}

    public static int read(byte[] jpeg) {
        int offset = 2;
        while (offset + 4 <= jpeg.length && (jpeg[offset] & 0xFF) == 0xFF) {
            int marker = jpeg[offset + 1] & 0xFF;
            if (marker == 0xFF) {
                offset++;
                continue;
            }
            // 압축 데이터(SOS)·끝(EOI) 뒤에는 APP1이 없다.
            if (marker == 0xDA || marker == 0xD9) {
                break;
            }
            int length = ((jpeg[offset + 2] & 0xFF) << 8) | (jpeg[offset + 3] & 0xFF);
            if (length < 2 || offset + 2 + length > jpeg.length) {
                break;
            }
            if (marker == 0xE1 && isExif(jpeg, offset + 4, length - 2)) {
                return fromTiff(jpeg, offset + 10, offset + 2 + length);
            }
            offset += 2 + length;
        }
        return 1;
    }

    private static boolean isExif(byte[] data, int start, int length) {
        return length >= 6
                && data[start] == 'E'
                && data[start + 1] == 'x'
                && data[start + 2] == 'i'
                && data[start + 3] == 'f'
                && data[start + 4] == 0
                && data[start + 5] == 0;
    }

    private static int fromTiff(byte[] data, int tiff, int end) {
        if (tiff + 8 > end) {
            return 1;
        }
        boolean little = data[tiff] == 'I';
        int ifdOffset = number(data, tiff + 4, 4, little);
        if (ifdOffset < 8 || ifdOffset > end - tiff - 2) {
            return 1;
        }
        int ifd = tiff + ifdOffset;
        int entries = number(data, ifd, 2, little);
        for (int i = 0; i < entries; i++) {
            int entry = ifd + 2 + i * 12;
            if (entry + 12 > end) {
                break;
            }
            if (number(data, entry, 2, little) == ORIENTATION_TAG) {
                int value = number(data, entry + 8, 2, little);
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static int number(byte[] data, int start, int bytes, boolean little) {
        int value = 0;
        for (int i = 0; i < bytes; i++) {
            int b = data[start + (little ? bytes - 1 - i : i)] & 0xFF;
            value = (value << 8) | b;
        }
        return value;
    }
}
