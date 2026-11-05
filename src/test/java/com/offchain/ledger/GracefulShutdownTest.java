package com.offchain.ledger;

import com.hazelcast.core.HazelcastInstance;
import com.offchain.ledger.metrics.LedgerMetrics;
import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.model.LedgerEvent;
import com.offchain.ledger.persistence.EventJournal;
import com.offchain.ledger.persistence.LedgerState;
import com.offchain.ledger.service.LedgerEngine;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.runtime.graceful.GracefulShutdownListener;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.inject.Singleton;
import net.openhft.chronicle.queue.ChronicleQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What SIGTERM does. Micronaut's shutdown hook calls {@code EmbeddedServer.stop()}, so these tests
 * call that too, on a server of their own, and check what callers and the journal see.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class GracefulShutdownTest {

    private static final String SLOW_ENDPOINT = "test.slow-endpoint";
    private static final String STUCK_JOURNAL = "test.stuck-journal";

    /** Lets a test hold work in flight until it has seen shutdown begin. */
    @Singleton
    @Requires(property = SLOW_ENDPOINT)
    static class Gate {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
    }

    @Controller("/slow")
    @Requires(property = SLOW_ENDPOINT)
    static class SlowController {
        private final Gate gate;

        SlowController(Gate gate) {
            this.gate = gate;
        }

        @Get
        @ExecuteOn(TaskExecutors.BLOCKING)
        String slow() throws InterruptedException {
            gate.entered.countDown();
            gate.release.await();
            return "finished";
        }
    }

    /** A journal whose disk has stalled: the first append never returns until the test ends. */
    @Singleton
    @Replaces(EventJournal.class)
    @Requires(property = STUCK_JOURNAL)
    static class StuckJournal extends EventJournal {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        StuckJournal(ChronicleQueue queue, LedgerMetrics metrics) {
            super(queue, metrics);
        }

        @Override
        public void append(LedgerEvent event) {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void shutdownIsTurnedOnAndOwnedByMicronaut() {
        try (EmbeddedServer server = start(journalPath(), Map.of())) {
            ApplicationContext context = server.getApplicationContext();

            assertThat(context.findBean(GracefulShutdownListener.class)).isPresent();
            assertThat(context.getBean(HazelcastInstance.class).getConfig().getProperty("hazelcast.shutdownhook.enabled"))
                    .as("Hazelcast's own hook would race Micronaut's and kill the member mid-drain")
                    .isEqualTo("false");
        }
    }

    @Test
    void requestInFlightFinishesWhileNewConnectionsAreRefused() throws Exception {
        EmbeddedServer server = start(journalPath(), Map.of(SLOW_ENDPOINT, "true"));
        ApplicationContext context = server.getApplicationContext();
        Gate gate = context.getBean(Gate.class);
        HazelcastInstance hazelcast = context.getBean(HazelcastInstance.class);
        int port = server.getPort();

        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest slow = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/slow")).build();
            CompletableFuture<HttpResponse<String>> response = client.sendAsync(slow, HttpResponse.BodyHandlers.ofString());
            gate.entered.await();

            CompletableFuture<Void> stopping = CompletableFuture.runAsync(server::stop);
            while (acceptsConnections(port)) {
                Thread.onSpinWait();
            }

            assertThat(response).isNotDone();
            assertThat(stopping).isNotDone();
            assertThat(hazelcast.getLifecycleService().isRunning()).as("resources outlive the request").isTrue();

            gate.release.countDown();

            assertThat(response.join().statusCode()).isEqualTo(200);
            assertThat(response.join().body()).isEqualTo("finished");
            stopping.join();
            assertThat(hazelcast.getLifecycleService().isRunning()).isFalse();
        }
    }

    @Test
    void queuedCommandsAreJournaledBeforeResourcesClose() {
        Path journal = journalPath();
        EmbeddedServer server = start(journal, Map.of());
        ApplicationContext context = server.getApplicationContext();
        LedgerEngine engine = context.getBean(LedgerEngine.class);
        ChronicleQueue queue = context.getBean(ChronicleQueue.class);
        HazelcastInstance hazelcast = context.getBean(HazelcastInstance.class);

        List<String> accounts = new ArrayList<>();
        List<CompletableFuture<CommandResult>> replies = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            String account = "drain-" + i;
            accounts.add(account);
            replies.add(engine.submit(new LedgerCommand.OpenAccount(account, AccountType.ASSET, false)));
        }

        server.stop();

        assertThat(replies).allSatisfy(reply -> {
            assertThat(reply).isDone();
            assertThat(reply.join().status()).isEqualTo(CommandResult.Status.ACCEPTED);
        });
        assertThat(queue.isClosed()).as("journal closed").isTrue();
        assertThat(hazelcast.getLifecycleService().isRunning()).as("Hazelcast member stopped").isFalse();

        // A new process, with an empty Hazelcast, finds every command in the journal it left behind.
        try (EmbeddedServer restarted = start(journal, Map.of())) {
            ApplicationContext next = restarted.getApplicationContext();
            assertThat(next.getBean(EventJournal.class).lastSeq()).isEqualTo(accounts.size());
            assertThat(accounts).allSatisfy(id -> assertThat(next.getBean(LedgerState.class).account(id)).isPresent());
        }
    }

    @Test
    void stalledDrainGivesUpAndStillClosesResources() {
        EmbeddedServer server = start(journalPath(), Map.of(STUCK_JOURNAL, "true", "ledger.disruptor.drain-timeout", "100ms"));
        ApplicationContext context = server.getApplicationContext();
        StuckJournal journal = context.getBean(StuckJournal.class);
        ChronicleQueue queue = context.getBean(ChronicleQueue.class);
        HazelcastInstance hazelcast = context.getBean(HazelcastInstance.class);

        try {
            CompletableFuture<CommandResult> reply = context.getBean(LedgerEngine.class)
                    .submit(new LedgerCommand.OpenAccount("stuck", AccountType.ASSET, false));
            journal.entered.await();

            server.stop();

            assertThat(reply).isNotDone();
            assertThat(queue.isClosed()).isTrue();
            assertThat(hazelcast.getLifecycleService().isRunning()).isFalse();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        } finally {
            journal.release.countDown();
        }
    }

    private static EmbeddedServer start(Path journal, Map<String, Object> extra) {
        Map<String, Object> properties = new HashMap<>(extra);
        properties.put("ledger.journal.path", journal.toString());
        return ApplicationContext.run(EmbeddedServer.class, properties, "test");
    }

    private static Path journalPath() {
        return Path.of("build/test-journal", "shutdown-" + UUID.randomUUID());
    }

    private static boolean acceptsConnections(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("localhost", port), 1_000);
            return true;
        } catch (IOException refused) {
            return false;
        }
    }
}
