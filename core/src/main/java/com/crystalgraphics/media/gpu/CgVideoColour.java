package com.crystalgraphics.media.gpu;

import com.crystalgraphics.media.video.CgVideoFrame;

/**
 * The matrix from a frame's stored numbers to RGB: ISO/IEC 23091 matrix coefficients, range and bit depth in one.
 *
 * <pre>{@code
 * float[] rows = new float[12];
 * CgVideoColour.rows(frame, rows);   // r = rows[0]*y + rows[1]*u + rows[2]*v + rows[3], then g and b
 * }</pre>
 */
public final class CgVideoColour {

    private CgVideoColour() {
    }

    public static void rows(CgVideoFrame frame, float[] into) {
        int depth = frame.bitDepth();
        // What the file does not say goes by size, as players do: HD and up is BT.709
        int matrix = frame.matrix() == 2 ? frame.height() >= 720 ? 1 : 6 : frame.matrix();
        // A semi-planar frame above 8 bits holds its bits at the top of 16
        double unit = frame.semiPlanar() && depth > 8 ? 1.0 / (1 << (16 - depth)) : 1;
        double top = (1 << depth) - 1, step = 1 << (depth - 8);
        double yScale, cScale, yBlack, cMid = 128 * step;
        if (frame.fullRange()) {
            yScale = cScale = 1 / top;
            yBlack = 0;
        } else {
            yScale = 1 / (219 * step);
            cScale = 1 / (224 * step);
            yBlack = 16 * step;
        }
        if (matrix == 0) {
            // Planes are G, B, R
            set(into, 0, 0, 0, yScale, -yBlack * yScale, unit);
            set(into, 4, yScale, 0, 0, -yBlack * yScale, unit);
            set(into, 8, 0, yScale, 0, -yBlack * yScale, unit);
            return;
        }
        double kr, kb;
        switch (matrix) {
            case 1 -> {
                kr = 0.2126;
                kb = 0.0722;
            }
            case 9, 10 -> {
                kr = 0.2627;
                kb = 0.0593;
            }
            case 7 -> {
                kr = 0.212;
                kb = 0.087;
            }
            case 4 -> {
                kr = 0.30;
                kb = 0.11;
            }
            default -> {
                kr = 0.299;
                kb = 0.114;
            }
        }
        double kg = 1 - kr - kb;
        double rv = 2 * (1 - kr), bu = 2 * (1 - kb);
        double gu = -bu * kb / kg, gv = -rv * kr / kg;
        double offset = -yBlack * yScale;
        set(into, 0, yScale, 0, rv * cScale, offset - rv * cMid * cScale, unit);
        set(into, 4, yScale, gu * cScale, gv * cScale, offset - (gu + gv) * cMid * cScale, unit);
        set(into, 8, yScale, bu * cScale, 0, offset - bu * cMid * cScale, unit);
    }

    private static void set(float[] into, int at, double y, double u, double v, double w, double unit) {
        into[at] = (float) (y * unit);
        into[at + 1] = (float) (u * unit);
        into[at + 2] = (float) (v * unit);
        into[at + 3] = (float) w;
    }
}
