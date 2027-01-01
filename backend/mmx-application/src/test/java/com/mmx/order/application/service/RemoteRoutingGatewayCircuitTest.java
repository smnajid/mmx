package com.mmx.order.application.service;

import com.mmx.order.application.port.in.RemoteOrderOutcome;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.OperationalSignalPort;
import com.mmx.order.application.port.out.RemoteRoutingCircuitOpenException;
import com.mmx.order.application.port.out.RemoteRoutingCircuitPolicy;
import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingInvalidRequestException;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The circuit breaker around leg A. It makes one request per call: resending is owned by the stored requests,
 * not by the gateway.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order; opening the
 * circuit emits an operational signal, never a state transition; an HTTP 400 does not count toward it.
 */
@Tag("fast")
class RemoteRoutingGatewayCircuitTest {

    private static final Instant T0 = Instant.parse("2026-05-01T12:00:00Z");
    private static final Duration RECOVERY = Duration.ofSeconds(30);

    private Instant now = T0;
    private final Clock clock = () -> now;
    private final List<Signal> signals = new ArrayList<>();
    private final OperationalSignalPort signalPort = new RecordingSignalPort();
    private final ScriptedHub hub = new ScriptedHub();

    private record Signal(int consecutiveFailures, Instant openedAt) {}

    private final class RecordingSignalPort implements OperationalSignalPort {
        @Override
        public void emitRemoteRoutingCircuitOpen(
                RemoteRoutingRequest request, int consecutiveFailures, Instant openedAt) {
            signals.add(new Signal(consecutiveFailures, openedAt));
        }

        @Override
        public void emitAcceptedForRefusedOrder(RemoteOrderOutcome.Accepted outcome) {
            throw new AssertionError("the gateway does not see leg-B outcomes");
        }
    }

    @Test
    void oneCallSendsOneRequest_andPassesTheFailureOn() {
        ResilientRemoteRoutingGateway gateway = gateway(3);
        RemoteRoutingTransientFailureException timeout = hub.unanswered();

        assertThatThrownBy(() -> gateway.route(request())).isSameAs(timeout);

        assertThat(hub.calls()).isEqualTo(1);
    }

    @Test
    void anAnswerIsReturnedAsIs() {
        ResilientRemoteRoutingGateway gateway = gateway(3);
        RemoteRoutingResponse reject = new RemoteRoutingResponse.Reject("Grant violation");
        hub.then(() -> reject);

        assertThat(gateway.route(request())).isSameAs(reject);
    }

    @Test
    void theCircuitOpensAfterTheConfiguredNumberOfConsecutiveUnansweredRequests_andSignalsOnce() {
        ResilientRemoteRoutingGateway gateway = gateway(3);
        hub.unanswered();
        hub.unanswered();
        RemoteRoutingTransientFailureException tripping = hub.unanswered();

        unanswered(gateway);
        unanswered(gateway);
        assertThat(signals).isEmpty();
        // it was sent, so it fails as itself and not as a refusal
        assertThatThrownBy(() -> gateway.route(request())).isSameAs(tripping);

        assertThat(signals).containsExactly(new Signal(3, T0));
        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingCircuitOpenException.class);
        assertThat(hub.calls()).isEqualTo(3);
    }

    @Test
    void anAnswerResetsTheCount() {
        ResilientRemoteRoutingGateway gateway = gateway(2);
        hub.unanswered();
        hub.accept();
        hub.unanswered();

        unanswered(gateway);
        gateway.route(request());
        unanswered(gateway);

        assertThat(signals).isEmpty();
    }

    @Test
    void anOpenCircuitFailsFastUntilTheRecoveryDurationHasPassed() {
        ResilientRemoteRoutingGateway gateway = open();
        now = T0.plus(RECOVERY).minusMillis(1);

        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingCircuitOpenException.class);

        assertThat(hub.calls()).isEqualTo(1);
        assertThat(signals).hasSize(1);
    }

    @Test
    void afterRecovery_exactlyOneOfSeveralConcurrentCallersIsLetThrough() throws Exception {
        ResilientRemoteRoutingGateway gateway = open();
        now = T0.plus(RECOVERY);
        int callers = 8;
        CountDownLatch refused = new CountDownLatch(callers - 1);
        CountDownLatch probeMayReturn = new CountDownLatch(1);
        hub.always(() -> {
            await(probeMayReturn);
            return new RemoteRoutingResponse.Accept(T0);
        });
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<RemoteRoutingResponse>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(pool.submit(() -> {
                    try {
                        return gateway.route(request());
                    } catch (RemoteRoutingCircuitOpenException open) {
                        refused.countDown();
                        throw open;
                    }
                }));
            }

            assertThat(refused.await(2, TimeUnit.SECONDS)).as("all other callers refused").isTrue();
            probeMayReturn.countDown();

            int answered = 0;
            for (Future<RemoteRoutingResponse> result : results) {
                try {
                    result.get(5, TimeUnit.SECONDS);
                    answered++;
                } catch (ExecutionException refusedCall) {
                    assertThat(refusedCall).hasCauseInstanceOf(RemoteRoutingCircuitOpenException.class);
                }
            }
            assertThat(answered).isEqualTo(1);
            assertThat(hub.calls()).isEqualTo(2);
        } finally {
            probeMayReturn.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void anAnsweredProbeClosesTheCircuit_andStartsCountingAfresh() {
        ResilientRemoteRoutingGateway gateway = open(2);
        now = T0.plus(RECOVERY);
        hub.accept();
        hub.unanswered();
        hub.accept();

        assertThat(gateway.route(request()).isAccepted()).isTrue();
        unanswered(gateway);
        assertThat(gateway.route(request()).isAccepted()).isTrue();
        assertThat(signals).hasSize(1);
    }

    @Test
    void aFailedProbeReopensTheCircuitForAnotherRecoveryDuration() {
        ResilientRemoteRoutingGateway gateway = open();
        now = T0.plus(RECOVERY);
        RemoteRoutingTransientFailureException probe = hub.unanswered();

        assertThatThrownBy(() -> gateway.route(request())).isSameAs(probe);
        now = now.plus(RECOVERY).minusMillis(1);
        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingCircuitOpenException.class);

        assertThat(hub.calls()).isEqualTo(2);
        assertThat(signals).containsExactly(new Signal(1, T0), new Signal(2, T0.plus(RECOVERY)));
    }

    @Test
    void anInvalidRequestIsPassedOn_andDoesNotCount() {
        ResilientRemoteRoutingGateway gateway = gateway(2);
        RemoteRoutingInvalidRequestException invalid = hub.invalidRequest();
        hub.invalidRequest();
        hub.invalidRequest();
        hub.accept();

        assertThatThrownBy(() -> gateway.route(request())).isSameAs(invalid);
        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingInvalidRequestException.class);
        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingInvalidRequestException.class);

        assertThat(gateway.route(request()).isAccepted()).isTrue();
        assertThat(signals).isEmpty();
    }

    @Test
    void anInvalidRequestDoesNotResetTheCountEither() {
        ResilientRemoteRoutingGateway gateway = gateway(2);
        hub.unanswered();
        hub.invalidRequest();
        hub.unanswered();

        unanswered(gateway);
        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingInvalidRequestException.class);
        unanswered(gateway);

        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingCircuitOpenException.class);
    }

    @Test
    void anInvalidRequestOnTheProbeClosesTheCircuit() {
        ResilientRemoteRoutingGateway gateway = open(2);
        now = T0.plus(RECOVERY);
        hub.invalidRequest();
        hub.unanswered();
        hub.accept();

        assertThatThrownBy(() -> gateway.route(request())).isInstanceOf(RemoteRoutingInvalidRequestException.class);
        // closed, with a fresh count: one more silence does not reopen it
        unanswered(gateway);

        assertThat(gateway.route(request()).isAccepted()).isTrue();
    }

    @Test
    void aProbeThatFailsUnexpectedlyFreesTheProbeForTheNextCaller() {
        ResilientRemoteRoutingGateway gateway = open();
        now = T0.plus(RECOVERY);
        hub.then(() -> {
            throw new IllegalStateException("unreadable response");
        });
        hub.accept();

        assertThatThrownBy(() -> gateway.route(request())).hasMessage("unreadable response");

        assertThat(gateway.route(request()).isAccepted()).isTrue();
    }

    @Test
    void anUnexpectedFailureWhileClosedLeavesTheCircuitClosed() {
        ResilientRemoteRoutingGateway gateway = gateway(1);
        hub.then(() -> {
            throw new IllegalStateException("unreadable response");
        });
        hub.accept();

        assertThatThrownBy(() -> gateway.route(request())).hasMessage("unreadable response");

        assertThat(gateway.route(request()).isAccepted()).isTrue();
    }

    @Test
    void aLateFailureOfARequestSentBeforeTheCircuitOpened_neitherSignalsAgainNorDelaysRecovery() {
        ResilientRemoteRoutingGateway gateway = gateway(1);
        RemoteRoutingTransientFailureException slow = new RemoteRoutingTransientFailureException("slow timeout");
        hub.then(() -> {
            // while this request is still on the wire, another one trips the circuit
            unanswered(gateway);
            now = now.plusSeconds(10);
            throw slow;
        });
        hub.unanswered();
        hub.accept();

        assertThatThrownBy(() -> gateway.route(request())).isSameAs(slow);

        assertThat(signals).containsExactly(new Signal(1, T0));
        now = T0.plus(RECOVERY);
        assertThat(gateway.route(request()).isAccepted()).isTrue();
    }

    @Test
    void thePolicyNeedsAPositiveThresholdAndRecoveryDuration() {
        assertThatThrownBy(() -> new RemoteRoutingCircuitPolicy(0, RECOVERY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemoteRoutingCircuitPolicy(1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemoteRoutingCircuitPolicy(1, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new RemoteRoutingCircuitPolicy(1, Duration.ofMillis(1)).failureThreshold()).isEqualTo(1);
    }

    private ResilientRemoteRoutingGateway gateway(int failureThreshold) {
        return new ResilientRemoteRoutingGateway(
                hub, clock, signalPort, new RemoteRoutingCircuitPolicy(failureThreshold, RECOVERY));
    }

    private ResilientRemoteRoutingGateway open() {
        return open(1);
    }

    /** A gateway whose circuit has just opened, at T0. */
    private ResilientRemoteRoutingGateway open(int failureThreshold) {
        ResilientRemoteRoutingGateway gateway = gateway(failureThreshold);
        for (int i = 0; i < failureThreshold; i++) {
            hub.unanswered();
        }
        for (int i = 0; i < failureThreshold; i++) {
            unanswered(gateway);
        }
        return gateway;
    }

    private static void unanswered(ResilientRemoteRoutingGateway gateway) {
        assertThatThrownBy(() -> gateway.route(request()))
                .isExactlyInstanceOf(RemoteRoutingTransientFailureException.class);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static RemoteRoutingRequest request() {
        return new RemoteRoutingRequest(
                new LegalEntityCode("CGD"),
                RoutingId.fromClientOrderId(UUID.fromString("00000000-0000-0000-0000-000000000001")),
                new PortfolioNumber("CGD-LOC-001"),
                "BNP",
                new ExternalOrderReference("PM-CLIENT-77"),
                "EUR",
                new BigDecimal("1000000.00"),
                LocalDate.of(2026, 5, 6),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                Tenor._3M,
                null,
                new BigDecimal("3.25"),
                null,
                "CGD-CLIENT-ACC");
    }

    private static final class ScriptedHub implements RemoteRoutingGateway {
        private final Deque<Supplier<RemoteRoutingResponse>> script = new ArrayDeque<>();
        private Supplier<RemoteRoutingResponse> otherwise;
        private final AtomicInteger calls = new AtomicInteger();

        void then(Supplier<RemoteRoutingResponse> step) {
            script.addLast(step);
        }

        void always(Supplier<RemoteRoutingResponse> step) {
            otherwise = step;
        }

        void accept() {
            then(() -> new RemoteRoutingResponse.Accept(T0));
        }

        RemoteRoutingTransientFailureException unanswered() {
            RemoteRoutingTransientFailureException failure =
                    new RemoteRoutingTransientFailureException("read timed out");
            then(() -> {
                throw failure;
            });
            return failure;
        }

        RemoteRoutingInvalidRequestException invalidRequest() {
            RemoteRoutingInvalidRequestException failure = new RemoteRoutingInvalidRequestException("HTTP 400");
            then(() -> {
                throw failure;
            });
            return failure;
        }

        int calls() {
            return calls.get();
        }

        @Override
        public RemoteRoutingResponse route(RemoteRoutingRequest request) {
            calls.incrementAndGet();
            Supplier<RemoteRoutingResponse> step;
            synchronized (script) {
                step = script.isEmpty() ? otherwise : script.pollFirst();
            }
            if (step == null) {
                throw new AssertionError("unexpected request to the hub");
            }
            return step.get();
        }
    }
}
