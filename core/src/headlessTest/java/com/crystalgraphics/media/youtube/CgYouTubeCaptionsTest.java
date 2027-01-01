package com.crystalgraphics.media.youtube;

import com.crystalgraphics.media.subtitle.CgCueSpan;
import com.crystalgraphics.media.subtitle.CgSubtitles;
import com.crystalgraphics.media.subtitle.CgTextCue;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public class CgYouTubeCaptionsTest {

    private static final String PENS = "\"pens\":[{},{\"foForeAlpha\":0},"
            + "{\"etEdgeType\":4,\"fcForeColor\":14487873,\"foForeAlpha\":254,\"boBackAlpha\":0},"
            + "{\"etEdgeType\":4,\"fcForeColor\":14487873,\"boBackAlpha\":0,\"rbRuby\":1},"
            + "{\"etEdgeType\":4,\"boBackAlpha\":0,\"rbRuby\":2},"
            + "{\"etEdgeType\":4,\"fcForeColor\":16711422,\"boBackAlpha\":0,\"rbRuby\":4},"
            + "{\"etEdgeType\":3,\"fcForeColor\":14487873,\"boBackAlpha\":0,\"rbRuby\":1},"
            + "{\"etEdgeType\":3,\"fcForeColor\":16711422,\"boBackAlpha\":0,\"rbRuby\":4}],"
            + "\"wpWinPositions\":[{},{\"apPoint\":4,\"ahHorPos\":50,\"avVerPos\":7}]";

    private static String line(int base, int reading) {
        return "{\"tStartMs\":62746,\"dDurationMs\":434,\"wpWinPosId\":1,\"segs\":["
                + "{\"utf8\":\"\u200B\",\"pPenId\":1},{\"utf8\":\"\u200B \u200B\",\"pPenId\":2},"
                + "{\"utf8\":\"商\",\"pPenId\":" + base + "},{\"utf8\":\"(\",\"pPenId\":4},"
                + "{\"utf8\":\"しょう\",\"pPenId\":" + reading + "},{\"utf8\":\")\",\"pPenId\":4}]}";
    }

    @Test
    public void onlyALowLineHeldByItsBottomIsLeftToStack() {
        String held = "{\"wpWinPositions\":[{\"apPoint\":%d,\"ahHorPos\":50,\"avVerPos\":85}],"
                + "\"events\":[{\"tStartMs\":0,\"dDurationMs\":900,\"wpWinPosId\":0,\"segs\":[{\"utf8\":\"a\"}]}]}";
        assertFalse(CgYouTubeCaptions.vtt(String.format(held, 7)).contains("line:"));
        assertTrue(CgYouTubeCaptions.vtt(String.format(held, 4)).contains("line:84%,center"));
    }

    @Test
    public void aStyledLineIsOneCueWithItsColoursReadingAndEdges() {
        String json = "{" + PENS + ",\"events\":[" + line(3, 5) + "," + line(6, 7) + "]}";
        List<CgTextCue> cues = CgSubtitles.parse(CgYouTubeCaptions.vtt(json).getBytes(StandardCharsets.UTF_8));
        assertEquals(1, cues.size());
        CgTextCue cue = cues.get(0);
        assertEquals(62.746, cue.start(), 1e-6);
        assertEquals(9f, cue.line(), 0f);
        assertEquals(CgTextCue.Align.CENTER, cue.lineAlign());
        assertEquals(Set.of("edge-soft", "edge-glow", "edgecolor-222222", "nobg", "yt"), cue.classes());
        CgCueSpan word = cue.spans().get(0);
        assertEquals("商", word.text());
        assertEquals("しょう", word.ruby());
        assertEquals(0xFFDD1141, word.color());
        assertEquals(0xFFFEFEFE, word.rubyColor());
    }

    @Test
    public void anAuthorsFaceSizeAndEdgeColourAreCueClasses() {
        String json = "{\"pens\":[{},{\"fsFontStyle\":5,\"szPenSize\":200,\"etEdgeType\":3,\"ecEdgeColor\":255}],"
                + "\"events\":[{\"tStartMs\":0,\"dDurationMs\":500,\"segs\":[{\"utf8\":\"hi\",\"pPenId\":1}]}]}";
        CgTextCue cue = CgSubtitles.parse(CgYouTubeCaptions.vtt(json).getBytes(StandardCharsets.UTF_8)).get(0);
        assertEquals(Set.of("yt", "font-5", "size-125", "edge-glow", "edgecolor-0000FF"), cue.classes());
    }

    private static List<CgTextCue> read(String pens, String events) {
        String json = "{\"pens\":[{}," + pens + "],\"wsWinStyles\":[{},{\"juJustifCode\":0,\"pdPrintDir\":2}],"
                + "\"events\":[" + events + "]}";
        return CgSubtitles.parse(CgYouTubeCaptions.vtt(json).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void wordsTimedWithinALineAppearInTurnHoldingTheirPlace() {
        List<CgTextCue> cues = read("{}", "{\"tStartMs\":1000,\"dDurationMs\":900,\"segs\":["
                + "{\"utf8\":\"one \"},{\"utf8\":\"two\",\"tOffsetMs\":400}]}");
        assertEquals(2, cues.size());
        assertEquals(1.4, cues.get(0).end(), 1e-6);
        assertEquals(Set.of("hidden"), cues.get(0).spans().get(1).classes());
        assertEquals("one two", cues.get(1).plain());
        assertEquals(Set.of(), cues.get(1).spans().get(0).classes());
    }

    @Test
    public void whatOneRunHasAloneStaysOnIt() {
        List<CgTextCue> cues = read("{\"ofOffset\":2,\"foForeAlpha\":128,\"bcBackColor\":255},{\"hgHorizGroup\":1}",
                "{\"tStartMs\":0,\"dDurationMs\":500,\"wsWinStyleId\":1,\"segs\":["
                        + "{\"utf8\":\"a\",\"pPenId\":1},{\"utf8\":\"12\",\"pPenId\":2}]}");
        CgTextCue cue = cues.get(0);
        assertEquals(Set.of("yt", "nobg", "justify-start", "vertical-rl"), cue.classes());
        assertEquals(Set.of("sup", "bg-0000FFC0"), cue.spans().get(0).classes());
        assertEquals(0x80FFFFFF, cue.spans().get(0).color());
        assertEquals(Set.of("upright", "bg-080808C0"), cue.spans().get(1).classes());
    }

    @Test
    public void plainTagsMakePlainRuns() {
        List<CgCueSpan> spans = CgTextCue.of(0, 1, "a <i>b &amp;</i> <c.yellow>c</c>").spans();
        assertEquals("b &", spans.get(1).text());
        assertEquals(true, spans.get(1).italic());
        assertEquals(0xFFFFFF00, spans.get(3).color());
        assertNull(spans.get(0).ruby());
    }
}
