package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.media.CgMediaTrust;
import com.crystalgraphics.net.CgPeer;
import com.crystalgraphics.net.object.CgAnchor;
import com.crystalgraphics.net.object.CgNetObject;
import com.crystalgraphics.platform.command.CgCommandSource;
import com.crystalgraphics.platform.command.CgCommands;
import com.crystalgraphics.platform.world.CgPlayers;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.world.CgEntityQueries;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.annotation.Nullable;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

/**
 * A screen without a mod: {@code /cgmedia} on the server, {@code /cgmediac} on the client.
 *
 * <pre>
 * /cgmedia create 8 5 north          a screen where you stand (operators)
 * /cgmedia play https://youtu.be/…   on the nearest screen you may drive
 * /cgmedia queue hosted:movies/x.mp4
 * /cgmedia pause | resume | skip | seek 90 | remove
 *
 * /cgmediac allow [once|server|always]     let this screen load from its site
 * /cgmediac deny | hide | show | volume 40
 * /cgmediac quality 1080 | auto           yours alone, saved
 * </pre>
 */
public final class CgMediaCommands {

    /* How near a screen must be to be the one meant */
    private static final double REACH = 64;

    private CgMediaCommands() {
    }

    public static CgCommands.Contribution server() {
        return new Server();
    }

    public static CgCommands.Contribution client() {
        return new Client();
    }

    private static final class Server implements CgCommands.Contribution {
        @Override
        public <S> void build(CommandDispatcher<S> dispatcher, Function<S, CgCommandSource> view) {
            dispatcher.register(LiteralArgumentBuilder.<S>literal("cgmedia")
                    .then(LiteralArgumentBuilder.<S>literal("create").requires(s -> view.apply(s).level() >= 2)
                            .then(RequiredArgumentBuilder.<S, Integer>argument("width", IntegerArgumentType.integer(1, 64))
                                    .then(RequiredArgumentBuilder.<S, Integer>argument("height", IntegerArgumentType.integer(1, 64))
                                            .then(RequiredArgumentBuilder.<S, String>argument("facing", word())
                                                    .executes(ctx -> create(view.apply(ctx.getSource()),
                                                            getInteger(ctx, "width"), getInteger(ctx, "height"),
                                                            getString(ctx, "facing")))))))
                    .then(LiteralArgumentBuilder.<S>literal("play")
                            .then(RequiredArgumentBuilder.<S, String>argument("link", greedyString())
                                    .executes(ctx -> choose(view.apply(ctx.getSource()), getString(ctx, "link"), true))))
                    .then(LiteralArgumentBuilder.<S>literal("queue")
                            .then(RequiredArgumentBuilder.<S, String>argument("link", greedyString())
                                    .executes(ctx -> choose(view.apply(ctx.getSource()), getString(ctx, "link"), false))))
                    .then(LiteralArgumentBuilder.<S>literal("pause")
                            .executes(ctx -> drive(view.apply(ctx.getSource()), CgWatchParty::pause)))
                    .then(LiteralArgumentBuilder.<S>literal("resume")
                            .executes(ctx -> drive(view.apply(ctx.getSource()), CgWatchParty::play)))
                    .then(LiteralArgumentBuilder.<S>literal("skip")
                            .executes(ctx -> drive(view.apply(ctx.getSource()), CgWatchParty::skip)))
                    .then(LiteralArgumentBuilder.<S>literal("seek")
                            .then(RequiredArgumentBuilder.<S, Integer>argument("seconds", IntegerArgumentType.integer(0))
                                    .executes(ctx -> drive(view.apply(ctx.getSource()),
                                            party -> party.seek(getInteger(ctx, "seconds"))))))
                    .then(LiteralArgumentBuilder.<S>literal("remove").requires(s -> view.apply(s).level() >= 2)
                            .executes(ctx -> drive(view.apply(ctx.getSource()), CgWatchParty::despawn))));
        }
    }

    private static int create(CgCommandSource source, int width, int height, String facing) {
        UUID id = source.id();
        Object player = id == null ? null : CgPlayers.player(id);
        double[] at = new double[3];
        if (player == null || !CgEntityQueries.position(player, at)) {
            source.fail("Only a player in the world can place a screen");
            return 0;
        }
        CgScreenSpec.Facing toward;
        try {
            toward = CgScreenSpec.Facing.valueOf(facing.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            source.fail("Facing is north, south, east or west");
            return 0;
        }
        long owned = CgWatchParty.all().stream().filter(party -> id.equals(party.object().owner())).count();
        int most = CgMediaConfig.current().partiesPerPlayer();
        if (owned >= most) {
            source.fail("You already have " + owned + " screens, the most this server allows");
            return 0;
        }
        CgWatchParty.create(CgAnchor.at(player, at[0], at[1], at[2])).owner(id)
                .screen(CgScreenSpec.wall(toward, width, height)).persisted().spawn();
        source.reply("Screen placed. /cgmedia play <link> puts a video on it");
        return 1;
    }

    private static int choose(CgCommandSource source, String link, boolean now) {
        CgMediaRef ref;
        try {
            ref = CgMediaRef.parse(link);
        } catch (IllegalArgumentException bad) {
            source.fail(bad.getMessage());
            return 0;
        }
        String why = CgMediaConfig.current().refuses(ref);
        if (why != null) {
            source.fail(why);
            return 0;
        }
        return drive(source, party -> {
            if (now) party.play(ref);
            else party.queue(ref);
        });
    }

    private static int drive(CgCommandSource source, Consumer<CgWatchParty> what) {
        UUID id = source.id();
        CgWatchParty party = nearest(id);
        if (party == null) {
            source.fail(id == null ? "Only a player can reach a screen" : "No screen within " + (int) REACH + " blocks");
            return 0;
        }
        if (source.level() < 2 && !party.mayDrive(new CgPeer(id, source.name(), () -> CgPlayers.player(id)))) {
            source.fail("That screen is not yours to drive");
            return 0;
        }
        what.accept(party);
        return 1;
    }

    @Nullable
    private static CgWatchParty nearest(@Nullable UUID id) {
        Object player = id == null ? null : CgPlayers.player(id);
        double[] at = new double[3];
        if (player == null || !CgEntityQueries.position(player, at)) return null;
        CgWatchParty best = null;
        double near = REACH * REACH;
        for (CgWatchParty party : CgWatchParty.all()) {
            CgNetObject object = party.object();
            double dx = object.x() - at[0], dy = object.y() - at[1], dz = object.z() - at[2];
            double away = dx * dx + dy * dy + dz * dz;
            if (away <= near) {
                best = party;
                near = away;
            }
        }
        return best;
    }

    private static final class Client implements CgCommands.Contribution {
        @Override
        public <S> void build(CommandDispatcher<S> dispatcher, Function<S, CgCommandSource> view) {
            dispatcher.register(LiteralArgumentBuilder.<S>literal("cgmediac")
                    .then(LiteralArgumentBuilder.<S>literal("allow")
                            .executes(ctx -> answer(view.apply(ctx.getSource()), true, CgMediaTrust.Scope.SERVER))
                            .then(LiteralArgumentBuilder.<S>literal("once")
                                    .executes(ctx -> answer(view.apply(ctx.getSource()), true, CgMediaTrust.Scope.ONCE)))
                            .then(LiteralArgumentBuilder.<S>literal("server")
                                    .executes(ctx -> answer(view.apply(ctx.getSource()), true, CgMediaTrust.Scope.SERVER)))
                            .then(LiteralArgumentBuilder.<S>literal("always")
                                    .executes(ctx -> answer(view.apply(ctx.getSource()), true, CgMediaTrust.Scope.ALWAYS))))
                    .then(LiteralArgumentBuilder.<S>literal("deny")
                            .executes(ctx -> answer(view.apply(ctx.getSource()), false, CgMediaTrust.Scope.SERVER)))
                    .then(LiteralArgumentBuilder.<S>literal("hide")
                            .executes(ctx -> on(view.apply(ctx.getSource()), (party, source) -> party.hidden(true))))
                    .then(LiteralArgumentBuilder.<S>literal("show")
                            .executes(ctx -> {
                                CgWatchParties.views().forEach(party -> party.hidden(false));
                                return 1;
                            }))
                    .then(LiteralArgumentBuilder.<S>literal("quality")
                            .then(RequiredArgumentBuilder.<S, String>argument("lines", word())
                                    .executes(ctx -> quality(view.apply(ctx.getSource()), getString(ctx, "lines")))))
                    .then(LiteralArgumentBuilder.<S>literal("volume")
                            .then(RequiredArgumentBuilder.<S, Integer>argument("percent", IntegerArgumentType.integer(0, 100))
                                    .executes(ctx -> on(view.apply(ctx.getSource()),
                                            (party, source) -> party.volume(getInteger(ctx, "percent") / 100f))))));
        }
    }

    private static int answer(CgCommandSource source, boolean allow, CgMediaTrust.Scope scope) {
        CgPartyView refused = CgPartyScreens.nearest(CgPartyView.Status.REFUSED);
        if (CgPartyScreens.answer(allow, scope)) return 1;
        if (allow && refused != null) {
            refused.answer(true, scope);
            return 1;
        }
        source.fail("No screen is asking");
        return 0;
    }

    private static int quality(CgCommandSource source, String asked) {
        int lines;
        try {
            lines = asked.equalsIgnoreCase("auto") ? 0
                    : Integer.parseInt(asked.toLowerCase(Locale.ROOT).replaceAll("p$", ""));
        } catch (NumberFormatException unreadable) {
            lines = -1;
        }
        if (lines < 0 || lines > 4320) {
            source.fail("Quality is a height such as 1080 or 720, or auto");
            return 0;
        }
        CgGraphicsSettings.MEDIA_QUALITY.set(lines);
        for (CgPartyView view : CgWatchParties.views()) view.quality(lines);
        source.reply(lines == 0 ? "Video quality follows your connection" : "Videos play at up to " + lines + "p");
        return 1;
    }

    private static int on(CgCommandSource source, BiConsumer<CgPartyView, CgCommandSource> what) {
        CgPartyView view = CgPartyScreens.nearest(null);
        if (view == null) {
            source.fail("No screen nearby");
            return 0;
        }
        what.accept(view, source);
        return 1;
    }
}
