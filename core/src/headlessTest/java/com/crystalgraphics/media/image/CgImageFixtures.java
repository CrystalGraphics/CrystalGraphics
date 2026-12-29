package com.crystalgraphics.media.image;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The image fixtures under {@code src/test/resources/images} and their manifest. */
final class CgImageFixtures {

    record Fixture(String name, int width, int height, int plays, int[] durations, int tolerance, String expect) {

        boolean isOf(String... extensions) {
            return Arrays.stream(extensions).anyMatch(e -> name.endsWith("." + e));
        }

        byte[] bytes() throws IOException {
            return Files.readAllBytes(folder().resolve(name));
        }

        /** Frame {@code i} as RGBA8 from its reference PNG, or null where a large animation keeps only some. */
        byte[] reference(int i) throws IOException {
            File file = folder().resolve(name + "." + i + ".png").toFile();
            if (!file.exists()) return null;
            BufferedImage image = ImageIO.read(file);
            int[] argb = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
            byte[] rgba = new byte[argb.length * 4];
            for (int p = 0; p < argb.length; p++) {
                rgba[p * 4] = (byte) (argb[p] >> 16);
                rgba[p * 4 + 1] = (byte) (argb[p] >> 8);
                rgba[p * 4 + 2] = (byte) argb[p];
                rgba[p * 4 + 3] = (byte) (argb[p] >>> 24);
            }
            return rgba;
        }
    }

    static Path folder() {
        Path here = Paths.get("src/test/resources/images");
        return Files.isDirectory(here) ? here : Paths.get("core").resolve(here);
    }

    static List<Fixture> of(String... extensions) throws IOException {
        List<Fixture> fixtures = new ArrayList<>();
        for (String line : Files.readAllLines(folder().resolve("manifest.txt"), StandardCharsets.UTF_8)) {
            String[] part = line.split("\t");
            int[] durations = part[4].equals("-") ? new int[0]
                    : Arrays.stream(part[4].split(",")).mapToInt(Integer::parseInt).toArray();
            Fixture fixture = new Fixture(part[0], Integer.parseInt(part[1]), Integer.parseInt(part[2]),
                    Integer.parseInt(part[3]), durations, Integer.parseInt(part[5]), part[6]);
            if (fixture.isOf(extensions)) fixtures.add(fixture);
        }
        return fixtures;
    }
}
