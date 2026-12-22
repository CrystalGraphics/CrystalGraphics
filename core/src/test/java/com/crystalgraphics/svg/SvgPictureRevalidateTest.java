package com.crystalgraphics.svg;

import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * A resource reload re-parses only the icons whose file changed. The kept ones keep their IDENTITY, which is
 * what the path cache keys its rasters on, so an unchanged icon is neither parsed nor rasterised again.
 */
public class SvgPictureRevalidateTest {

    private static final String SQUARE =
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 16 16\"><rect width=\"8\" height=\"8\"/></svg>";
    private static final String WIDER =
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 16 16\"><rect width=\"12\" height=\"8\"/></svg>";

    private Path file;

    @After
    public void cleanUp() throws IOException {
        SvgPicture.invalidateCache();
        if (file != null) Files.deleteIfExists(file);
    }

    @Test
    public void anUnchangedIconKeepsItsDocumentAndAnEditedOneIsReplaced() throws IOException {
        file = Files.createTempFile("icon", ".svg");
        Files.write(file, SQUARE.getBytes(StandardCharsets.UTF_8));
        String path = file.toAbsolutePath().toString();

        SvgPicture first = SvgPicture.of(path);
        assertNotNull("the fixture loads", first);

        assertEquals("nothing changed, nothing dropped", 0, SvgPicture.revalidate());
        assertSame("the same document, so its raster survives", first, SvgPicture.of(path));

        Files.write(file, WIDER.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, SvgPicture.revalidate());
        assertNotSame("the edit is picked up", first, SvgPicture.of(path));
    }

    /** A save with a mistake in it, then one that mends it: a holder is told of both. */
    @Test
    public void aSavedFileIsReadAgainAndSoIsOneMendedAfterAMistake() throws IOException {
        file = Files.createTempFile("icon", ".svg");
        Files.write(file, SQUARE.getBytes(StandardCharsets.UTF_8));
        String path = file.toAbsolutePath().toString();
        SvgPicture first = SvgPicture.of(path);

        SvgPicture.changed("mymod:another.svg");
        assertSame("another file's save drops nothing here", first, SvgPicture.of(path));

        Files.write(file, "<svg".getBytes(StandardCharsets.UTF_8));
        SvgPicture.changed(path);
        assertNull("the mistake", SvgPicture.of(path));

        int seen = SvgPicture.generation();
        Files.write(file, WIDER.getBytes(StandardCharsets.UTF_8));
        SvgPicture.changed(path);
        assertNotEquals("told, though nothing was cached", seen, SvgPicture.generation());
        assertNotNull("the mended file", SvgPicture.of(path));
    }
}
