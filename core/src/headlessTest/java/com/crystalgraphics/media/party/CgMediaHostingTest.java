package com.crystalgraphics.media.party;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.net.CgNetwork;
import com.crystalgraphics.net.object.CgNetTestRig;
import com.crystalgraphics.net.protocol.CgProtocolConnection;
import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** A file only the server has, read as it plays over a 200 ms link. */
public class CgMediaHostingTest {

    private static final long SIZE = 1L << 30;

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private CgNetTestRig rig;
    private CgHostedSource.Link link;
    private ExecutorService reader;
    private File film;
    private int ticks;

    @Before
    public void start() throws IOException {
        File media = temp.newFolder("media");
        film = new File(media, "film.bin");
        // A gigabyte, empty but for a marker in each place read
        try (RandomAccessFile out = new RandomAccessFile(film, "rw")) {
            out.setLength(SIZE);
            for (long at : new long[] {0, 700L << 20, SIZE - 1024}) {
                out.seek(at);
                out.write(marker(at));
            }
        }
        Files.write(temp.getRoot().toPath().resolve("secret.txt"), new byte[] {1});
        CgWatchParty.install();
        CgMediaHosting.reset();
        CgMediaConfig.use(CgMediaConfig.DEFAULTS.withUpload(100, media.getAbsolutePath()));
        rig = CgNetTestRig.of(2).latencyTicks(2);
        link = new CgHostedSource.Link(() -> rig.client(0).connection());
        reader = Executors.newSingleThreadExecutor();
    }

    @After
    public void end() {
        reader.shutdownNow();
        rig.close();
        CgMediaConfig.use(null);
        CgMediaHosting.reset();
    }

    private static byte[] marker(long at) {
        byte[] bytes = new byte[1024];
        new Random(at).nextBytes(bytes);
        return bytes;
    }

    private <T> T ticking(Future<T> work) throws Exception {
        for (int i = 0; i < 20_000 && !work.isDone(); i++) {
            step();
            Thread.sleep(1);
        }
        return work.get(1, TimeUnit.SECONDS);
    }

    private void step() {
        link.tick();
        CgWatchParty.serverTick();
        rig.tick(1);
        CgJob.drain();
        ticks++;
    }

    private static byte[] read(CgByteSource source, long at, int length) throws IOException {
        ByteBuffer into = ByteBuffer.allocate(length);
        while (into.hasRemaining() && source.read(at + into.position(), into) >= 0) {
        }
        return into.array();
    }

    @Test
    public void aGigabyteStartsAtOncePlaysAndSeeksWithoutBeingHeld() throws Exception {
        CgMediaHosting.grant(server(), "film.bin");
        CgByteSource source = link.open("hosted:film.bin");

        byte[] start = ticking(reader.submit(() -> read(source, 0, 1024)));
        assertArrayEquals(marker(0), start);
        assertEquals(SIZE, source.length());
        assertTrue("started in " + ticks + " ticks", ticks <= 60);

        // 20 MB straight through, at a fair share of 100 Mbit: 12.5 MB a second
        ticks = 0;
        ticking(reader.submit(() -> read(source, 1024, 20 << 20)));
        assertTrue("20 MB took " + ticks + " ticks", ticks < 120);
        assertTrue(((CgHostedSource) source).held() <= 40 << 18);

        byte[] far = ticking(reader.submit(() -> read(source, 700L << 20, 1024)));
        assertArrayEquals(marker(700L << 20), far);
        byte[] last = ticking(reader.submit(() -> read(source, SIZE - 1024, 1024)));
        assertArrayEquals(marker(SIZE - 1024), last);
        assertTrue(((CgHostedSource) source).held() <= 40 << 18);
        source.close();
    }

    @Test
    public void onlyWhatWasGrantedIsRead() throws Exception {
        CgMediaHosting.grant(server(), "other.bin");
        for (String path : List.of("film.bin", "../secret.txt", "other.bin/../film.bin")) {
            CgByteSource source = link.open("hosted:" + path);
            try {
                ticking(reader.submit(() -> read(source, 0, 16)));
                fail(path + " was read");
            } catch (ExecutionException refused) {
                assertTrue(refused.getMessage(), refused.getMessage().contains("not yours"));
            }
        }
    }

    @Test
    public void aViewerTheUploadCannotServeIsTold() throws Exception {
        CgMediaHosting.grant(server(), "film.bin");
        CgMediaHosting.grant(server(1), "film.bin");
        // 1 GB over 100 seconds is some 86 Mbit/s: one viewer fits in 100, two do not
        assertEquals(1, CgMediaHosting.measured("film.bin", 100));
        CgByteSource first = link.open("film.bin");
        ticking(reader.submit(() -> read(first, 0, 1024)));

        CgHostedSource.Link second = new CgHostedSource.Link(() -> rig.client(1).connection());
        CgByteSource other = second.open("film.bin");
        Future<byte[]> refused = reader.submit(() -> read(other, 0, 1024));
        for (int i = 0; i < 200 && !refused.isDone(); i++) {
            second.tick();
            step();
            Thread.sleep(1);
        }
        try {
            refused.get(1, TimeUnit.SECONDS);
            fail("the second viewer was served");
        } catch (ExecutionException told) {
            assertTrue(told.getMessage(), told.getMessage().contains("upload is full"));
        }
    }

    private CgProtocolConnection<Object> server() {
        return server(0);
    }

    private CgProtocolConnection<Object> server(int client) {
        return CgNetwork.forPlayer(rig.client(client).id());
    }
}
