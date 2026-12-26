package com.crystalgraphics.svg;

import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** {@link SvgDocument#reload}: a file's shapes replaced, what Java added kept, and a broken save ignored. */
public class SvgDocumentReloadTest {

    private Path file;

    @Before
    public void makeFile() throws IOException {
        file = Files.createTempFile("drawing", ".svg");
    }

    @After
    public void deleteFile() throws IOException {
        Files.deleteIfExists(file);
    }

    private void save(String text) throws IOException {
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private SvgDocument load() {
        return SvgDocument.loadOrEmpty(file.toString(), new SvgBasicStyleSource());
    }

    private static List<String> ids(SvgDocument document) {
        return document.children().stream().map(SvgNode::id).collect(Collectors.toList());
    }

    @Test
    public void aSaveThatGivesAZeroViewBoxASizeDrawsAgain() throws IOException {
        save("<svg viewBox='0 0 0 10'><circle id='a'/></svg>");
        SvgDocument drawing = load();
        assertTrue(drawing.collapsed());
        save("<svg><circle id='a'/></svg>");
        assertTrue(drawing.reload());
        assertFalse(drawing.collapsed());
        save("<svg viewBox='0 0 10 0'><circle id='a'/></svg>");
        assertTrue(drawing.reload());
        assertTrue(drawing.collapsed());
    }

    @Test
    public void aSaveReplacesTheFilesShapesUnderTheOnesFromJava() throws IOException {
        save("<svg viewBox='0 0 10 10'><circle id='a'/><circle id='b'/></svg>");
        SvgDocument drawing = load();
        drawing.append(SvgShape.circle(1, 1, 1).id("mine"));
        assertFalse("nothing was saved", drawing.reload());

        save("<svg viewBox='0 0 20 20'><rect id='c'/><circle id='a'/><rect id='d'/></svg>");
        assertTrue(drawing.reload());
        assertEquals(Arrays.asList("c", "a", "d", "mine"), ids(drawing));
        assertArrayEquals(new float[] {0, 0, 20, 20}, drawing.viewBox(), 0f);
    }

    @Test
    public void aBrokenOrMissingFileChangesNothingAndAMendedOneIsRead() throws IOException {
        save("<svg><circle id='a'/></svg>");
        SvgDocument drawing = load();
        save("<svg><circle id='a'");
        assertFalse(drawing.reload());
        Files.delete(file);
        assertFalse(drawing.reload());
        assertEquals(Arrays.asList("a"), ids(drawing));
        save("<svg><circle id='b'/></svg>");
        assertTrue(drawing.reload());
        assertEquals(Arrays.asList("b"), ids(drawing));
    }

    @Test
    public void aFileThatWasNotThereFillsTheEmptyDrawing() throws IOException {
        Files.delete(file);
        SvgDocument drawing = load();
        assertTrue(drawing.children().isEmpty());
        save("<svg viewBox='0 0 8 8' class='lamp'><circle id='a'/></svg>");
        assertTrue(drawing.reload());
        assertEquals(Arrays.asList("a"), ids(drawing));
        assertTrue(drawing.classes().contains("lamp"));
    }

    @Test
    public void theRootTakesTheFilesAttributesAndKeepsWhatJavaSet() throws IOException {
        save("<svg viewBox='0 0 10 10' class='old both' opacity='0.5' fill='red'/>");
        SvgDocument drawing = load();
        drawing.addClass("mine").presentation("fill-color", "blue");
        drawing.viewBox(0, 0, 4, 4);
        save("<svg viewBox='0 0 30 30' class='both new' fill='green'/>");
        assertTrue(drawing.reload());
        assertEquals(Set.of("both", "mine", "new"), drawing.classes());
        assertNull("taken out of the file", drawing.writtenOwn("opacity"));
        assertEquals("blue", drawing.writtenOwn("fill-color"));
        assertArrayEquals(new float[] {0, 0, 4, 4}, drawing.viewBox(), 0f);
    }
}
