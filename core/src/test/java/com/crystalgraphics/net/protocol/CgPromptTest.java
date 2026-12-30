package com.crystalgraphics.net.protocol;

import com.crystalgraphics.net.CgInMemoryTransport;
import com.crystalgraphics.platform.service.CgGameThreads;
import com.crystalgraphics.serialization.CgPlainOps;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static org.junit.Assert.assertEquals;

/** A prompt method is asked and answered between ticks; every other waits for its tick. */
public class CgPromptTest {

    private final Queue<Runnable> thread = new ArrayDeque<>();
    private final CgGameThreads.Binding binding = new CgGameThreads.Binding() {
        @Override
        public void execute(Runnable work) {
            thread.add(work);
        }

        @Override
        public boolean isCurrent() {
            return true;
        }
    };

    private final List<Object> answers = new ArrayList<>();
    private final CgProtocolConnection<Object> client;
    private final CgProtocolConnection<Object> server;

    public CgPromptTest() {
        CgInMemoryTransport<Object>[] pair = CgInMemoryTransport.pair();
        client = CgProtocols.open(pair[0], CgPlainOps.INSTANCE, pair[0]::deliver, null);
        server = CgProtocols.open(pair[1], CgPlainOps.INSTANCE, pair[1]::deliver, "player");
        for (CgProtocolConnection<Object> end : List.of(client, server)) {
            end.serveOn(() -> binding);
            end.prompt("quick/");
        }
        server.router().onRequest("quick/echo", (payload, respond) -> respond.ok(payload));
        server.router().onRequest("slow/echo", (payload, respond) -> respond.ok(payload));
    }

    private void ask(String method) {
        client.router().request(method, method, answers::add, answers::add, System.currentTimeMillis() + 60_000);
    }

    private void betweenTicks() {
        server.arrived();
        run();
        client.arrived();
        run();
    }

    private void run() {
        for (Runnable work; (work = thread.poll()) != null; ) work.run();
    }

    @Test
    public void aPromptRequestIsAnsweredWithoutATick() {
        ask("quick/echo");
        betweenTicks();
        assertEquals(List.of("quick/echo"), answers);
    }

    @Test
    public void anyOtherWaitsForTheTick() {
        ask("slow/echo");
        ask("quick/echo");
        betweenTicks();
        assertEquals(List.of("quick/echo"), answers);
        server.tick();
        client.tick();
        assertEquals(List.of("quick/echo", "slow/echo"), answers);
    }
}
