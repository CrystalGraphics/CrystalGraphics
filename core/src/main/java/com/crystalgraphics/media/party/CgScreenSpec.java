package com.crystalgraphics.media.party;

import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;

import java.util.ArrayList;
import java.util.List;

/**
 * A screen of a party's, described on the server and drawn by every client with the engine's own material. Where it is
 * is measured from the party's anchor, in blocks.
 *
 * <pre>{@code
 * party.screen(CgScreenSpec.wall(CgScreenSpec.Facing.NORTH, 8, 4.5f).at(0, 3, 0));
 *
 * CgScreenSpec.wall(CgScreenSpec.Facing.EAST, 4, 2.25f)
 *         .lit()                          // lit by the world, as a poster; it glows unless said
 *         .speaker(-2, 0, 0)              // measured from the screen; one at its middle unless said
 *         .speaker(2, 0, 0);
 * }</pre>
 *
 * @param x     the middle of the screen, from the anchor
 * @param yaw   degrees it is turned from facing south, toward east
 * @param pitch degrees it is tipped back; 0 stands upright, 90 faces up
 * @param width in blocks; {@code height} keeps the video's shape only where you give the two in its ratio
 */
public record CgScreenSpec(float x, float y, float z, float yaw, float pitch, float width, float height,
                           boolean worldLit, List<Speaker> speakers) {

    public enum Facing {
        SOUTH(0), EAST(90), NORTH(180), WEST(-90);

        private final float yaw;

        Facing(float yaw) {
            this.yaw = yaw;
        }
    }

    /** Somewhere its sound comes from, measured from the screen's middle. */
    public record Speaker(float x, float y, float z) {
        static final CgCodec<Speaker> CODEC = CgCodecs.record(
                CgCodecs.field("x", CgCodecs.FLOAT, Speaker::x),
                CgCodecs.field("y", CgCodecs.FLOAT, Speaker::y),
                CgCodecs.field("z", CgCodecs.FLOAT, Speaker::z),
                Speaker::new);
    }

    private static final int MOST_SPEAKERS = 8;

    static final CgCodec<CgScreenSpec> CODEC = CgCodecs.record(
            CgCodecs.field("x", CgCodecs.FLOAT, CgScreenSpec::x),
            CgCodecs.field("y", CgCodecs.FLOAT, CgScreenSpec::y),
            CgCodecs.field("z", CgCodecs.FLOAT, CgScreenSpec::z),
            CgCodecs.field("r", CgCodecs.FLOAT, CgScreenSpec::yaw),
            CgCodecs.field("p", CgCodecs.FLOAT, CgScreenSpec::pitch),
            CgCodecs.field("w", CgCodecs.FLOAT, CgScreenSpec::width),
            CgCodecs.field("h", CgCodecs.FLOAT, CgScreenSpec::height),
            CgCodecs.field("l", CgCodecs.BOOL, CgScreenSpec::worldLit),
            CgCodecs.field("s", CgCodecs.listOf(Speaker.CODEC), CgScreenSpec::speakers),
            CgScreenSpec::new);

    public CgScreenSpec {
        if (!(width >= 0.1f && width <= 256 && height >= 0.1f && height <= 256)) {
            throw new IllegalArgumentException("a screen is between 0.1 and 256 blocks a side, not " + width + " x " + height);
        }
        if (speakers.size() > MOST_SPEAKERS) throw new IllegalArgumentException("more than " + MOST_SPEAKERS + " speakers");
        speakers = List.copyOf(speakers);
    }

    /** A screen facing {@code facing}, standing on the anchor. */
    public static CgScreenSpec wall(Facing facing, float width, float height) {
        return new CgScreenSpec(0, height / 2, 0, facing.yaw, 0, width, height, false, List.of());
    }

    public CgScreenSpec at(float x, float y, float z) {
        return new CgScreenSpec(x, y, z, yaw, pitch, width, height, worldLit, speakers);
    }

    public CgScreenSpec turned(float degrees) {
        return new CgScreenSpec(x, y, z, degrees, pitch, width, height, worldLit, speakers);
    }

    /** Tipped back by {@code degrees}: 90 lies on its back facing up, negative leans over and faces down. */
    public CgScreenSpec tilted(float degrees) {
        return new CgScreenSpec(x, y, z, yaw, degrees, width, height, worldLit, speakers);
    }

    public CgScreenSpec lit() {
        return new CgScreenSpec(x, y, z, yaw, pitch, width, height, true, speakers);
    }

    public CgScreenSpec speaker(float x, float y, float z) {
        List<Speaker> more = new ArrayList<>(speakers);
        more.add(new Speaker(x, y, z));
        return new CgScreenSpec(this.x, this.y, this.z, yaw, pitch, width, height, worldLit, more);
    }
}
