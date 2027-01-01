package com.crystalgraphics.media.party;

import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.crystalgraphics.storage.web.CgByteSource;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import javax.annotation.Nullable;

/*
 * A file on the server, read as it plays. Several pieces are asked for ahead of where it is being read, so the rate is
 * not one piece a round trip; the window grows each time a read has to wait. Only the window is held, never the file,
 * and nothing is written to disk.
 */
final class CgHostedSource implements CgByteSource {

    private static final int START_WINDOW = 4, MOST_WINDOW = 32, KEPT_BEHIND = 4;
    /* What the link is widened by, once: pieces in flight are otherwise held to 256 KB a round trip */
    private static final int WIDER = 1 << 20;

    private static final class Widened {
    }

    /* One client's link: reads queue here and leave on the client thread */
    static final class Link {
        static final Link GAME = new Link(CgNetwork::client);

        private record Send(CgHostedSource source, long index, CompletableFuture<CgMediaHosting.Piece> answer) {
        }

        private final Supplier<CgProtocolConnection<Object>> connection;
        private final ConcurrentLinkedQueue<Send> waiting = new ConcurrentLinkedQueue<>();

        Link(Supplier<CgProtocolConnection<Object>> connection) {
            this.connection = connection;
        }

        CgByteSource open(String url) {
            return new CgHostedSource(this, url.startsWith("hosted:") ? url.substring("hosted:".length()) : url);
        }

        /* Client thread */
        void tick() {
            for (Send send; (send = waiting.poll()) != null; ) {
                if (send.answer.isDone()) continue;
                CgProtocolConnection<Object> now = connection.get();
                if (now == null || now.isClosed()) {
                    send.answer.completeExceptionally(new IOException("not connected to a server"));
                    continue;
                }
                now.attachment(Widened.class, connection -> {
                    connection.widen(WIDER);
                    return new Widened();
                });
                CompletableFuture<CgMediaHosting.Piece> answer = send.answer;
                CgMediaHosting.READ.ask(now, new CgMediaHosting.Ask(send.source.path, send.index * CgMediaHosting.PIECE))
                        .then(answer::complete)
                        .onError(error -> answer.completeExceptionally(new IOException(error.code())));
            }
        }
    }

    private final Link link;
    private final String path;
    private final Map<Long, CompletableFuture<CgMediaHosting.Piece>> pieces = new HashMap<>();
    private int window = START_WINDOW;
    private volatile long length = -1;
    private volatile boolean closed;

    private CgHostedSource(Link link, String path) {
        this.link = link;
        this.path = path;
    }

    @Override
    public int read(long position, ByteBuffer into) throws IOException {
        if (position < 0) throw new IOException("a position before the start");
        if (!into.hasRemaining()) return 0;
        if (length >= 0 && position >= length) return -1;
        long index = position / CgMediaHosting.PIECE;
        CompletableFuture<CgMediaHosting.Piece> wanted = ask(index);
        CgMediaHosting.Piece piece;
        try {
            piece = wanted.get(150, TimeUnit.SECONDS);
        } catch (CancellationException | InterruptedException e) {
            throw new InterruptedIOException("closed");
        } catch (ExecutionException e) {
            synchronized (pieces) {
                pieces.remove(index, wanted);
            }
            if (e.getCause() instanceof InterruptedIOException stopped) throw stopped;
            throw new IOException(path + ": " + e.getCause().getMessage());
        } catch (TimeoutException e) {
            throw new IOException(path + ": the server did not answer");
        }
        length = piece.length();
        int from = (int) (position - index * CgMediaHosting.PIECE);
        if (from >= piece.body().length) return -1;
        int count = Math.min(into.remaining(), piece.body().length - from);
        into.put(piece.body(), from, count);
        return count;
    }

    /* The piece `index`, with the ones after it asked for and the ones far from it let go */
    private CompletableFuture<CgMediaHosting.Piece> ask(long index) throws IOException {
        synchronized (pieces) {
            if (closed) throw new InterruptedIOException("closed");
            CompletableFuture<CgMediaHosting.Piece> wanted = pieces.get(index);
            if (wanted != null && !wanted.isDone() && window < MOST_WINDOW) window = Math.min(MOST_WINDOW, window * 2);
            pieces.keySet().removeIf(held -> held < index - KEPT_BEHIND || held > index + window);
            // Nothing is known past the first until its answer says how long the file is
            long last = length < 0 ? index : Math.min(index + window - 1, (length - 1) / CgMediaHosting.PIECE);
            for (long each = index; each <= last; each++) {
                if (pieces.containsKey(each)) continue;
                CompletableFuture<CgMediaHosting.Piece> answer = new CompletableFuture<>();
                pieces.put(each, answer);
                link.waiting.add(new Link.Send(this, each, answer));
            }
            return pieces.get(index);
        }
    }

    @Override
    public long length() {
        return length;
    }

    @Override
    public boolean seekable() {
        return true;
    }

    /* Bytes held and asked for, for a test of what a long file costs */
    int held() {
        synchronized (pieces) {
            return pieces.size() * CgMediaHosting.PIECE;
        }
    }

    @Override
    public void close() {
        synchronized (pieces) {
            closed = true;
            InterruptedIOException stopped = new InterruptedIOException("closed");
            for (CompletableFuture<CgMediaHosting.Piece> piece : pieces.values()) piece.completeExceptionally(stopped);
            pieces.clear();
        }
    }
}
