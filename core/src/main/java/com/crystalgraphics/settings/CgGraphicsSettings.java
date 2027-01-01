package com.crystalgraphics.settings;

/**
 * CrystalGraphics' own settings: what a player changes about effects and the camera, in
 * {@code config/crystalgraphics.toml}, and what may be fetched from the web, in {@code config/crystalgraphics/web.toml}
 * ({@link #WEB_FILE}). The engine applies them; an effect never reads one.
 *
 * <pre>{@code
 * float share = CgGraphicsSettings.DENSITY.get();
 * if (CgGraphicsSettings.QUALITY.get().atLeast(CgQuality.MEDIUM)) ...
 * for (CgSetting s : CgGraphicsSettings.FILE.settings()) ...   // a settings screen; WEB_FILE's are apart
 * }</pre>
 *
 * <p>Performance settings are ours, never Minecraft's: its Particles and Graphics options price its own renderer, and
 * players lower them for frames ours do not cost. Comfort settings multiply Minecraft's own accessibility scales, so
 * they can lower a shake and never raise one.</p>
 */
public final class CgGraphicsSettings {

    public static final CgSettings FILE = CgSettings.file("crystalgraphics");

    public static final CgSetting.Number DENSITY = FILE.number("effects", "density", "Particle density",
            "Share of each effect's particles to spawn, thinned evenly so an effect keeps its shape.",
            1f, 0f, 1f, 0.05f);

    public static final CgSetting.Number MEDIA_SCREENS = FILE.number("media", "max_screens", "Video screens at once",
            "The most watch party screens that load and play at once; the nearest win. 0 shows none.",
            4f, 0f, 16f, 1f);

    public static final CgSetting.Number MEDIA_QUALITY = FILE.number("media", "video_quality", "Video quality",
            "The most lines a watch party's video is fetched at, such as 1080; 0 picks by the connection.",
            0f, 0f, 4320f, 1f);

    public static final CgSetting.Toggle FOLLOW_MINECRAFT_PARTICLES = FILE.toggle("effects", "follow_minecraft_particles",
            "Follow Minecraft's Particles", "Also spawn Minecraft's Particles share: 50% on Decreased, 15% on Minimal.",
            false);

    public static final CgSetting.Choice<CgQuality> QUALITY = FILE.choice("effects", "quality", "Quality",
            "How much each effect draws. Low drops distortion and optional layers, draws a cheaper bloom, and halves optional"
                    + " particles. Minecraft's Particles caps it: Medium on Decreased, Low on Minimal.",
            CgQuality.ULTRA);

    public static final CgSetting.Choice<CgQuality> ANTI_ALIASING = FILE.choice("rendering", "anti_aliasing", "Anti-aliasing",
            "How much temporal super resolution does where the picture changes. Low lets a newly seen edge smooth over a few"
                    + " frames; Medium and High smooth it at once; Ultra follows each edge farther.",
            CgQuality.LOW);

    // Ambient occlusion, as Unreal's: r.DefaultFeature.AmbientOcclusion, r.AmbientOcclusion.Method,
    // r.AmbientOcclusionLevels, r.AmbientOcclusionMaxQuality

    public static final CgSetting.Toggle AMBIENT_OCCLUSION = FILE.toggle("rendering", "ambient_occlusion", "Ambient occlusion",
            "Darkens the sky's light in corners, creases and under objects, from what the screen shows near each pixel."
                    + " Off, only where a camera or an area asks for it.",
            true);

    public static final CgSetting.Toggle AMBIENT_OCCLUSION_DOWNSAMPLE = FILE.toggle("rendering", "ambient_occlusion_downsample",
            "Downsampled ambient occlusion", "CACAO at a quarter of the pixels, brought back up by depth: under half the"
                    + " cost at full resolution.",
            true);

    public static final CgSetting.Toggle GTAO_DOWNSAMPLE = FILE.toggle("rendering", "gtao_downsample",
            "Half-resolution GTAO", "GTAO at half the resolution, brought back up: about a third of its cost, softer in"
                    + " fine creases and silhouettes. On by default (Unreal's is off).",
            true);

    public static final CgSetting.Number AMBIENT_OCCLUSION_METHOD = FILE.number("rendering", "ambient_occlusion_method",
            "Ambient occlusion method", "0 SSAO, Unreal's; 1 GTAO, Unreal's nearer a ray-traced reference, the default;"
                    + " 2 AMD's FidelityFX CACAO, darker by design.",
            1f, 0f, 2f, 1f);

    public static final CgSetting.Number AMBIENT_OCCLUSION_LEVELS = FILE.number("rendering", "ambient_occlusion_levels",
            "Ambient occlusion levels", "0 off; 1 to 3, SSAO's sizes (full, then half, then quarter); GTAO and CACAO run at"
                    + " any above 0. -1 follows Quality (Low off) and SSAO's levels the post settings' quality.",
            -1f, -1f, 3f, 1f);

    public static final CgSetting.Number AMBIENT_OCCLUSION_MAX_QUALITY = FILE.number("rendering",
            "ambient_occlusion_max_quality", "Ambient occlusion max quality",
            "The most samples an area's quality may ask for, 0 to 100. -1 follows Quality (Low 0, Medium 60, High and Ultra 100).",
            -1f, -1f, 100f, 1f);

    // Motion blur, as Unreal's: r.DefaultFeature.MotionBlur, r.MotionBlurQuality, r.MotionBlur.Scale, .Amount, .Max, .TargetFPS

    public static final CgSetting.Toggle MOTION_BLUR = FILE.toggle("rendering", "motion_blur", "Motion blur",
            "Blurs what moves, and the world while the camera turns, along its motion as a film camera's shutter would."
                    + " Off, nothing blurs unless a camera or an area asks for it.",
            false);

    public static final CgSetting.Number MOTION_BLUR_QUALITY = FILE.number("rendering", "motion_blur_quality", "Motion blur quality",
            "Samples per pixel: 0 off, 1 to 4 for 4, 8, 12 or 16. -1 follows Quality (Low off, Medium and High 12, Ultra 16).",
            -1f, -1f, 4f, 1f);

    public static final CgSetting.Number MOTION_BLUR_SCALE = FILE.number("rendering", "motion_blur_scale", "Motion blur scale",
            "Scales every camera's and area's motion blur amount.", 1f, 0f, 50f, 0.05f);

    public static final CgSetting.Number MOTION_BLUR_AMOUNT = FILE.number("rendering", "motion_blur_amount", "Motion blur amount",
            "Replaces every camera's and area's amount, 0 to 1 of a frame's motion; -1 keeps theirs.", -1f, -1f, 1f, 0.05f);

    public static final CgSetting.Number MOTION_BLUR_MAX = FILE.number("rendering", "motion_blur_max", "Motion blur max",
            "Replaces the longest blur, in percent of the screen's width; -1 keeps theirs.", -1f, -1f, 100f, 0.5f);

    public static final CgSetting.Number MOTION_BLUR_TARGET_FPS = FILE.number("rendering", "motion_blur_target_fps",
            "Motion blur target FPS", "Replaces the frame rate whose shutter the blur is; 0 follows the game's, -1 keeps theirs.",
            -1f, -1f, 120f, 1f);

    public static final CgSetting.Number SHAKE = FILE.number("comfort", "shake", "Camera shake",
            "Scales camera shake, on top of Minecraft's Screen Effects.", 1f, 0f, 1f, 0.05f);

    public static final CgSetting.Number FOV_KICK = FILE.number("comfort", "fov_kick", "Field of view kick",
            "Scales the field-of-view punch of big impacts, on top of Minecraft's FOV Effects.", 1f, 0f, 1f, 0.05f);

    public static final CgSetting.Number FLASHES = FILE.number("comfort", "flashes", "Screen flashes",
            "Scales full-screen flashes and impact frames; 0 for none, for sensitivity to flashing light.", 1f, 0f, 1f, 0.05f);

    public static final CgSetting.Toggle SUBTITLES = FILE.toggle("comfort", "subtitles", "Subtitles",
            "Shows the lines moves and mods give their sounds at the bottom of the screen.",
            true);

    public static final CgSetting.Toggle ANIMATE_PICTURES = FILE.toggle("pictures", "animate", "Animated pictures",
            "Plays animated pictures and emoji; off, each shows its first frame.", true);

    /** Web files, in {@code config/crystalgraphics/web.toml}: what a player allows to be fetched. */
    public static final CgSettings WEB_FILE = CgSettings.file("crystalgraphics/web");

    public static final CgSetting.Toggle WEB = WEB_FILE.toggle("", "enabled", "Web pictures and files",
            "Fetches pictures, style sheets and fonts that UIs and mods link to on the web.", true);

    public static final CgSetting.Toggle WEB_FROM_SERVERS = WEB_FILE.toggle("", "servers", "Web files from servers",
            "Loads what a server's UI links to, through that server.", true);

    public static final CgSetting.Toggle WEB_ROUTE = WEB_FILE.toggle("", "route", "Serve web files to players",
            "On a server: fetches what its UIs link to and sends it to the players shown them.", true);

    public static final CgSetting.Toggle WEB_HTTP = WEB_FILE.toggle("", "http", "Plain http",
            "Fetches http:// links, which anyone between you and the site can read or change.", false);

    public static final CgSetting.Number WEB_CACHE_MB = WEB_FILE.number("", "cache_mb", "Web cache size (MB)",
            "The most disk web files are kept in; 0 for a share of the free space.", 0f, 0f, 4096f, 64f);

    private CgGraphicsSettings() {
    }
}
