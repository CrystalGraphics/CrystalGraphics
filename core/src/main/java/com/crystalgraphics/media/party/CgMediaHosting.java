package com.crystalgraphics.media.party;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.job.CgJobLoop;
import com.crystalgraphics.media.CgMediaRef;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.CgRequest;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.crystalgraphics.serialization.CgCodec;
import com.crystalgraphics.serialization.CgCodecs;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

/*
 * The server's half of a hosted file: ranges of files in the media folder, to players granted them, no faster in all
 * than the config's upload. Server thread; the reading itself is a worker's.
 */
final class CgMediaHosting {

    record Ask(String path, long offset) {
        static final CgCodec<Ask> CODEC = CgCodecs.record(
                CgCodecs.field("p", CgCodecs.STRING, Ask::path),
                CgCodecs.field("o", CgCodecs.LONG, Ask::offset),
                Ask::new);
    }

    record Piece(long length, byte[] body) {
        static final CgCodec<Piece> CODEC = CgCodecs.record(
                CgCodecs.field("s", CgCodecs.LONG, Piece::length),
                CgCodecs.field("b", CgCodecs.BYTES, Piece::body),
                Piece::new);
    }

    static final int PIECE = 256 << 10;
    static final String FULL = "the server's upload is full";

    /* One player's asks waiting to be sent, past which more is a client misbehaving */
    private static final int MOST_WAITING = 96;
    /* Ticks without an ask before a player no longer counts against the upload */
    private static final int IDLE_TICKS = 100;

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    static final CgRequest<Ask, Piece> READ = CgRequest
            .toServer("crystalgraphics:media/range", Ask.CODEC, Piece.CODEC)
            .timeout(120_000);

    private record Waiting(Ask ask, CgRequest.Reply<Piece> reply, CgJobLoop loop) {
    }

    private static final class Player {
        final CgProtocolConnection<Object> connection;
        /* Files, and folders ending in '/', it may read */
        final Set<String> granted = new HashSet<>();
        final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
        String streaming = "";
        long asked = -IDLE_TICKS;

        Player(CgProtocolConnection<Object> connection) {
            this.connection = connection;
        }
    }

    private static final List<Player> PLAYERS = new ArrayList<>();
    /* Bits a second of each file, once somebody has said how long it plays */
    private static final Map<String, Long> BITRATE = new ConcurrentHashMap<>();
    private static long ticks, budget;
    private static int turn;

    private CgMediaHosting() {
    }

    static void install() {
        READ.onServer((peer, ask, reply) -> {
            CgProtocolConnection<Object> connection = CgNetwork.forPlayer(peer.id());
            if (connection != null) ask(connection, ask, reply);
        });
    }

    /* Lets this player read `path`; a playlist's whole folder with it, for the files it names */
    static void grant(CgProtocolConnection<Object> connection, String path) {
        Player player = player(connection);
        player.granted.add(path);
        if (path.endsWith(".m3u8")) player.granted.add(path.substring(0, path.lastIndexOf('/') + 1) + "/*");
    }

    static void reset() {
        PLAYERS.clear();
        BITRATE.clear();
        ticks = budget = 0;
        turn = 0;
    }

    /* A file's length, as somebody who plays it found it: its bitrate, and how many the upload fits */
    static int measured(String path, double seconds) {
        Path file = file(path);
        if (file == null || !(seconds > 1) || path.endsWith(".m3u8")) return Integer.MAX_VALUE;
        try {
            long bits = (long) (Files.size(file) * 8 / seconds);
            BITRATE.put(path, bits);
            return (int) Math.max(0, CgMediaConfig.current().uploadMbit() * 1_000_000L / Math.max(1, bits));
        } catch (IOException gone) {
            return Integer.MAX_VALUE;
        }
    }

    private static Player player(CgProtocolConnection<Object> connection) {
        for (Player player : PLAYERS) {
            if (player.connection == connection) return player;
        }
        Player player = new Player(connection);
        PLAYERS.add(player);
        return player;
    }

    private static void ask(CgProtocolConnection<Object> connection, Ask ask, CgRequest.Reply<Piece> reply) {
        Player player = player(connection);
        if (!allowed(player, ask.path())) {
            LOG.warn("Media: {} asked for a file no party they see plays: {}", connection.peer(), ask.path());
            reply.fail("that file is not yours to read");
            return;
        }
        if (ask.offset() < 0 || player.waiting.size() >= MOST_WAITING) {
            reply.fail("too many asks");
            return;
        }
        if (!ask.path().equals(player.streaming) || ticks - player.asked > IDLE_TICKS) {
            if (!fits(player, ask.path())) {
                reply.fail(FULL);
                return;
            }
            player.streaming = ask.path();
        }
        player.asked = ticks;
        player.waiting.add(new Waiting(ask, reply, CgJobLoop.current()));
    }

    /* Whether one more viewer of `path` leaves every viewer enough */
    private static boolean fits(Player asking, String path) {
        long wanted = BITRATE.getOrDefault(path, 0L);
        if (wanted == 0) return true;
        for (Player player : PLAYERS) {
            if (player != asking && ticks - player.asked <= IDLE_TICKS) {
                wanted += BITRATE.getOrDefault(player.streaming, 0L);
            }
        }
        return wanted <= CgMediaConfig.current().uploadMbit() * 1_000_000L;
    }

    private static boolean allowed(Player player, String path) {
        if (!CgMediaRef.isInside(path)) return false;
        if (player.granted.contains(path)) return true;
        for (String grant : player.granted) {
            if (!grant.endsWith("/*")) continue;
            String folder = grant.substring(0, grant.length() - 2);
            if (folder.isEmpty() ? path.indexOf('/') < 0 : path.startsWith(folder)) return true;
        }
        return false;
    }

    /* Each tick sends a tick's worth of the upload, a piece a player in turn */
    static void serverTick() {
        ticks++;
        if (PLAYERS.isEmpty()) return;
        PLAYERS.removeIf(player -> player.connection.isClosed());
        long perTick = CgMediaConfig.current().uploadMbit() * 1_000_000L / 8 / 20;
        budget = Math.min(budget + perTick, Math.max(2 * perTick, PIECE));
        int empty = 0, size = PLAYERS.size();
        while (budget >= PIECE && empty < size) {
            Player player = PLAYERS.get(turn++ % size);
            Waiting next = player.waiting.poll();
            if (next == null) {
                empty++;
                continue;
            }
            empty = 0;
            budget -= PIECE;
            send(next);
        }
    }

    private static void send(Waiting waiting) {
        Path file = file(waiting.ask.path());
        if (file == null) {
            waiting.reply.fail("no such file on the server: " + waiting.ask.path());
            return;
        }
        long offset = waiting.ask.offset();
        CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
            try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
                long length = in.length();
                byte[] body = new byte[(int) Math.max(0, Math.min(PIECE, length - offset))];
                if (body.length > 0) {
                    in.seek(offset);
                    in.readFully(body);
                }
                waiting.loop.post(() -> waiting.reply.ok(new Piece(length, body)));
            } catch (IOException failed) {
                waiting.loop.post(() -> waiting.reply.fail("the server could not read it"));
            }
        });
    }

    /* The file a path names, held inside the media folder even through links; null where there is none */
    @Nullable
    static Path file(String path) {
        if (!CgMediaRef.isInside(path)) return null;
        try {
            Path root = CgMediaConfig.current().mediaFolder().toRealPath();
            Path file = root.resolve(path).toRealPath();
            return file.startsWith(root) && Files.isRegularFile(file) ? file : null;
        } catch (IOException missing) {
            return null;
        }
    }
}
