package com.crystalgraphics.media.image.codec.gif;

import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageFormat;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;

/** A GIF walked block by block: the screen first, then one image at each {@link #nextImage}. */
final class CgGifBlocks {

    final byte[] file;
    final int width;
    final int height;
    private final int globalTable;
    private final int globalColours;
    private int at;

    /** How many times it plays so far as the walk has read; 1 without a loop extension. */
    int plays = 1;

    // The image nextImage stopped at, with its graphic control
    int x, y, frameWidth, frameHeight;
    boolean interlaced;
    int table, colours;
    int minCodeSize;
    /** Where its data's first sub-block starts. */
    int data;
    int disposal, delayCentis, transparent;
    @Nullable String problem;

    CgGifBlocks(byte[] file, CgDecodeRequest request) throws CgImageException {
        this.file = file;
        if (file.length < 13) throw new CgImageException(request.name(), CgImageFormat.GIF, "no screen descriptor");
        width = word(6);
        height = word(8);
        int flags = file[10] & 0xFF;
        globalColours = (flags & 0x80) != 0 ? 2 << (flags & 7) : 0;
        globalTable = 13;
        at = 13 + globalColours * 3;
    }

    /** Moves to the next image; false at the trailer, the end of the file, or a fault ({@link #problem} says). */
    boolean nextImage() {
        disposal = delayCentis = 0;
        transparent = -1;
        while (at < file.length) {
            int block = file[at++] & 0xFF;
            if (block == 0x3B) {
                at = file.length;
                return false;
            }
            if (block == 0x21) {
                if (at >= file.length) break;
                int label = file[at++] & 0xFF;
                if (label == 0xF9 && at + 5 <= file.length && (file[at] & 0xFF) == 4) {
                    int control = file[at + 1] & 0xFF;
                    disposal = (control >> 2) & 7;
                    delayCentis = word(at + 2);
                    transparent = (control & 1) != 0 ? file[at + 4] & 0xFF : -1;
                } else if (label == 0xFF) {
                    loop();
                }
                if (!skipSubBlocks()) break;
            } else if (block == 0x2C) {
                return image();
            } else {
                problem = "an unknown block " + block;
                at = file.length;
                return false;
            }
        }
        if (problem == null) problem = "the file is cut short";
        at = file.length;
        return false;
    }

    private boolean image() {
        if (file.length - at < 10) {
            problem = "the file is cut short";
            at = file.length;
            return false;
        }
        x = word(at);
        y = word(at + 2);
        frameWidth = word(at + 4);
        frameHeight = word(at + 6);
        int flags = file[at + 8] & 0xFF;
        interlaced = (flags & 0x40) != 0;
        at += 9;
        if ((flags & 0x80) != 0) {
            colours = 2 << (flags & 7);
            table = at;
            at += colours * 3;
        } else {
            colours = globalColours;
            table = globalTable;
        }
        if (at >= file.length || colours == 0 || table + colours * 3 > file.length) {
            problem = colours == 0 ? "a frame with no palette" : "the file is cut short";
            at = file.length;
            return false;
        }
        minCodeSize = file[at++] & 0xFF;
        data = at;
        if (minCodeSize < 1 || minCodeSize > 11 || frameWidth == 0 || frameHeight == 0) {
            problem = "a frame of " + frameWidth + "x" + frameHeight + ", code size " + minCodeSize;
            at = file.length;
            return false;
        }
        // A cut file still answers this frame; the next call reports the cut
        if (!skipSubBlocks()) at = file.length;
        return true;
    }

    private void loop() {
        // An application extension: its 11-byte name, then NETSCAPE2.0's one sub-block (1, count)
        if (file.length - at < 16 || (file[at] & 0xFF) != 11) return;
        String name = new String(file, at + 1, 11, StandardCharsets.US_ASCII);
        if (!name.equals("NETSCAPE2.0") && !name.equals("ANIMEXTS1.0")) return;
        if ((file[at + 12] & 0xFF) < 3 || (file[at + 13] & 0xFF) != 1) return;
        int count = word(at + 14);
        plays = count == 0 ? 0 : count + 1;
    }

    private boolean skipSubBlocks() {
        while (at < file.length) {
            int size = file[at++] & 0xFF;
            if (size == 0) return true;
            at += size;
        }
        return false;
    }

    private int word(int from) {
        return (file[from] & 0xFF) | (file[from + 1] & 0xFF) << 8;
    }
}
