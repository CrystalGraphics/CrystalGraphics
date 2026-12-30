package com.crystalgraphics.media.image.codec.jpeg;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCodec;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import com.crystalgraphics.util.io.CgTextureIO;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.event.IIOReadProgressListener;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * JPEG and BMP stills, through Java's {@code ImageIO}. A JPEG turns as its EXIF orientation says, as browsers show it.
 * A CMYK or YCCK JPEG is refused: it needs its colour profile to mean anything.
 *
 * <p>Use it through {@link com.crystalgraphics.media.image.codec.CgImageCodecs}.</p>
 */
public final class CgImageIoCodec implements CgImageCodec {

    private final CgImageFormat format;

    public CgImageIoCodec(CgImageFormat format) {
        if (format != CgImageFormat.JPEG && format != CgImageFormat.BMP) {
            throw new IllegalArgumentException(format.title());
        }
        this.format = format;
    }

    @Override
    public CgImageFormat format() {
        return format;
    }

    @Override
    public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException {
        if (format == CgImageFormat.JPEG && CgJpegHeader.components(file) > 3) {
            throw error(request, "CMYK is not read");
        }
        ImageReader reader = reader(request);
        try (MemoryCacheImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            reader.setInput(in);
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (width <= 0 || height <= 0) throw error(request, "a " + width + "x" + height + " picture");
            boolean turned = orientation(file) >= 5;
            return new CgImageInfo(format, turned ? height : width, turned ? width : height, 1, 1);
        } catch (IOException | RuntimeException e) {
            // ImageIO throws unchecked on a broken file as often as not
            if (e instanceof CgImageException) throw (CgImageException) e;
            throw error(request, String.valueOf(e.getMessage()));
        } finally {
            reader.dispose();
        }
    }

    @Override
    public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) {
        return new CgFrameReader() {
            @Nullable private byte[] pixels;

            @Override
            public CgImageInfo info() {
                return info;
            }

            @Override
            public boolean next() throws CgImageException {
                if (pixels != null) return false;
                pixels = read(file, info, request);
                return true;
            }

            @Override
            public byte[] pixels() {
                if (pixels == null) throw new IllegalStateException("next() first");
                return pixels;
            }

            @Override
            public int durationMs() {
                return 0;
            }

            @Override
            @Nullable
            public String problem() {
                return null;
            }

            @Override
            public void close() {
            }
        };
    }

    private byte[] read(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        ImageReader reader = reader(request);
        try (MemoryCacheImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            reader.setInput(in);
            long deadline = request.deadline();
            reader.addIIOReadProgressListener(new Overdue(request, deadline));
            BufferedImage image = reader.read(0);
            // An aborted read answers a partial picture: this throws for it
            request.checkpoint(format, deadline);
            int orientation = orientation(file);
            int width = image.getWidth(), height = image.getHeight();
            if ((orientation >= 5 ? height : width) != info.width() || (orientation >= 5 ? width : height) != info.height()) {
                throw error(request, "its picture is not the size its header says");
            }
            byte[] rgba = new byte[width * height * 4];
            CgTextureIO.rgba(image).pixels().get(rgba);
            return orientation == 1 ? rgba : turn(rgba, width, height, orientation);
        } catch (IOException | RuntimeException e) {
            if (e instanceof CgImageException) throw (CgImageException) e;
            throw error(request, String.valueOf(e.getMessage()));
        } finally {
            reader.dispose();
        }
    }

    /** Aborts a read that is cancelled or past its deadline. */
    private static final class Overdue implements IIOReadProgressListener {
        private final CgDecodeRequest request;
        private final long deadline;

        Overdue(CgDecodeRequest request, long deadline) {
            this.request = request;
            this.deadline = deadline;
        }

        private void check(ImageReader reader) {
            if (request.cancelled().getAsBoolean() || System.nanoTime() - deadline > 0) reader.abort();
        }

        @Override public void imageProgress(ImageReader source, float percentageDone) { check(source); }
        @Override public void imageStarted(ImageReader source, int imageIndex) { check(source); }
        @Override public void imageComplete(ImageReader source) { }
        @Override public void sequenceStarted(ImageReader source, int minIndex) { }
        @Override public void sequenceComplete(ImageReader source) { }
        @Override public void thumbnailStarted(ImageReader source, int imageIndex, int thumbnailIndex) { }
        @Override public void thumbnailProgress(ImageReader source, float percentageDone) { }
        @Override public void thumbnailComplete(ImageReader source) { }
        @Override public void readAborted(ImageReader source) { }
    }

    private int orientation(byte[] file) {
        return format == CgImageFormat.JPEG ? CgJpegHeader.orientation(file) : 1;
    }

    /** EXIF's orientations 2 to 8, applied to a {@code width}x{@code height} picture. */
    private static byte[] turn(byte[] rgba, int width, int height, int orientation) {
        boolean swap = orientation >= 5;
        int w = swap ? height : width, h = swap ? width : height;
        byte[] out = new byte[rgba.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sx, sy;
                switch (orientation) {
                    case 2:
                        sx = width - 1 - x;
                        sy = y;
                        break;
                    case 3:
                        sx = width - 1 - x;
                        sy = height - 1 - y;
                        break;
                    case 4:
                        sx = x;
                        sy = height - 1 - y;
                        break;
                    case 5:
                        sx = y;
                        sy = x;
                        break;
                    case 6:
                        sx = y;
                        sy = height - 1 - x;
                        break;
                    case 7:
                        sx = width - 1 - y;
                        sy = height - 1 - x;
                        break;
                    default:
                        sx = width - 1 - y;
                        sy = x;
                        break;
                }
                System.arraycopy(rgba, (sy * width + sx) * 4, out, (y * w + x) * 4, 4);
            }
        }
        return out;
    }

    private ImageReader reader(CgDecodeRequest request) throws CgImageException {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format == CgImageFormat.JPEG ? "jpeg" : "bmp");
        if (!readers.hasNext()) throw error(request, "this Java has no reader for it");
        return readers.next();
    }

    private CgImageException error(CgDecodeRequest request, String reason) {
        return new CgImageException(request.name(), format, reason);
    }
}
