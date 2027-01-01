package com.mmx.order.adapter.out.messaging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mmx.order.adapter.out.messaging.entity.LegARequestOutboxEntity;
import com.mmx.order.adapter.out.messaging.repository.SpringDataLegARequestOutboxRepository;
import com.mmx.order.application.port.out.LegARequestOutbox.Claim;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.NoticePeriod;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

/**
 * Stored leg-A requests of a client deployment: what was built at intake is what is sent again, and
 * resending backs off without ever giving up. The repository is a mock over an in-memory table; locking and
 * the SQL itself are proven on PostgreSQL in {@code mmx-bootstrap}.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
@Tag("fast")
@ExtendWith(MockitoExtension.class)
class LegARequestOutboxAdapterTest {

    private static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final Duration INITIAL = Duration.ofSeconds(15);
    private static final Duration MAX = Duration.ofSeconds(60);

    @Mock
    SpringDataLegARequestOutboxRepository repository;

    private final Map<UUID, LegARequestOutboxEntity> table = new LinkedHashMap<>();
    private final Logger adapterLogger = (Logger) LoggerFactory.getLogger(LegARequestOutboxAdapter.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private LegARequestOutboxAdapter adapter;

    @BeforeEach
    void setUp() {
        lenient().when(repository.save(any())).thenAnswer(call -> store(call.getArgument(0)));
        lenient().when(repository.saveAndFlush(any())).thenAnswer(call -> store(call.getArgument(0)));
        lenient().when(repository.findById(any()))
                .thenAnswer(call -> Optional.ofNullable(table.get(call.<UUID>getArgument(0))));
        lenient().when(repository.lockByRoutingId(any()))
                .thenAnswer(call -> Optional.ofNullable(table.get(call.<UUID>getArgument(0))));
        lenient().when(repository.lockNextDue(any())).thenAnswer(call -> table.values().stream()
                .filter(row -> row.getStatus().equals("PENDING")
                        && !row.getNextAttemptAt().isAfter(call.getArgument(0)))
                .min(Comparator.comparing(LegARequestOutboxEntity::getNextAttemptAt)));
        logs.start();
        adapterLogger.addAppender(logs);
        adapter = new LegARequestOutboxAdapter(repository, INITIAL, MAX);
    }

    @AfterEach
    void detach() {
        adapterLogger.detachAppender(logs);
    }

    @Test
    void a_stored_request_comes_back_with_every_field_and_exact_decimals() {
        RemoteRoutingRequest request = fullRequest();
        UUID clientOrderId = UUID.randomUUID();

        adapter.schedule(clientOrderId, request, NOW);

        assertThat(adapter.claimNextDue(NOW.plus(INITIAL)))
                .contains(new Claim(clientOrderId, request, 2, NOW.plus(INITIAL)));
    }

    @Test
    void optional_fields_left_empty_stay_empty() {
        RemoteRoutingRequest request = requestWithoutOptionalFields();
        UUID clientOrderId = UUID.randomUUID();

        adapter.schedule(clientOrderId, request, NOW);

        assertThat(adapter.claimNextDue(NOW.plus(INITIAL)))
                .contains(new Claim(clientOrderId, request, 2, NOW.plus(INITIAL)));
    }

    @Test
    void schedule_records_attempt_1_and_is_next_due_after_the_initial_backoff() {
        RemoteRoutingRequest request = fullRequest();
        UUID clientOrderId = UUID.randomUUID();

        adapter.schedule(clientOrderId, request, NOW);

        assertThat(table).containsOnlyKeys(request.routingId().value());
        LegARequestOutboxEntity row = table.get(request.routingId().value());
        assertThat(row.getClientOrderId()).isEqualTo(clientOrderId);
        assertThat(row.getStatus()).isEqualTo("PENDING");
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getCreatedAt()).isEqualTo(NOW);
        assertThat(row.getLastAttemptAt()).isEqualTo(NOW);
        assertThat(row.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(15));
        assertThat(adapter.claimNextDue(NOW.plusSeconds(15).minusMillis(1))).isEmpty();
    }

    @Test
    void successive_claims_wait_30_then_60_then_60_seconds() {
        RemoteRoutingRequest request = fullRequest();
        adapter.schedule(UUID.randomUUID(), request, NOW);
        Instant due = NOW.plusSeconds(15);

        for (int[] claim : new int[][] {{2, 30}, {3, 60}, {4, 60}}) {
            assertThat(adapter.claimNextDue(due)).isPresent();

            LegARequestOutboxEntity row = table.get(request.routingId().value());
            assertThat(row.getAttempts()).isEqualTo(claim[0]);
            assertThat(row.getLastAttemptAt()).isEqualTo(due);
            assertThat(row.getNextAttemptAt()).isEqualTo(due.plusSeconds(claim[1]));
            assertThat(adapter.claimNextDue(due)).as("claimed again before it is due").isEmpty();
            due = row.getNextAttemptAt();
        }
    }

    @Test
    void a_released_claim_gets_back_its_due_time_and_attempt_count() {
        RemoteRoutingRequest request = fullRequest();
        adapter.schedule(UUID.randomUUID(), request, NOW);
        Claim claim = adapter.claimNextDue(NOW.plusSeconds(20)).orElseThrow();

        adapter.release(claim);

        LegARequestOutboxEntity row = table.get(request.routingId().value());
        assertThat(row.getStatus()).isEqualTo("PENDING");
        assertThat(row.getAttempts()).isEqualTo(1);
        assertThat(row.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(15));
        assertThat(adapter.claimNextDue(NOW.plusSeconds(20))).contains(claim);
    }

    @Test
    void releasing_a_claim_that_was_claimed_again_or_closed_changes_nothing() {
        RemoteRoutingRequest request = fullRequest();
        adapter.schedule(UUID.randomUUID(), request, NOW);
        Claim first = adapter.claimNextDue(NOW.plusSeconds(15)).orElseThrow();
        adapter.claimNextDue(NOW.plusSeconds(45)).orElseThrow();
        LegARequestOutboxEntity row = table.get(request.routingId().value());

        adapter.release(first);

        assertThat(row.getAttempts()).isEqualTo(3);
        assertThat(row.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(105));

        Claim latest = adapter.claimNextDue(NOW.plusSeconds(105)).orElseThrow();
        adapter.close(request.routingId());
        adapter.release(latest);

        assertThat(row.getStatus()).isEqualTo("CLOSED");
        assertThat(row.getAttempts()).isEqualTo(4);
    }

    @Test
    void a_closed_request_is_never_due_again_and_closing_it_again_changes_nothing() {
        RemoteRoutingRequest request = fullRequest();
        adapter.schedule(UUID.randomUUID(), request, NOW);

        adapter.close(request.routingId());
        adapter.close(request.routingId());
        adapter.close(new RoutingId(UUID.randomUUID()));

        assertThat(table).containsOnlyKeys(request.routingId().value());
        assertThat(table.get(request.routingId().value()).getStatus()).isEqualTo("CLOSED");
        assertThat(adapter.claimNextDue(NOW.plus(Duration.ofDays(1)))).isEmpty();
    }

    @Test
    void a_payload_that_is_not_json_is_logged_without_its_content_and_the_next_due_request_is_returned() {
        assertSkippedAndLogged("{\"clientCounterpartyAccount\":\"SECRET-ACCOUNT\", SECRET-GARBAGE");
    }

    @Test
    void a_payload_with_an_unknown_value_is_logged_without_its_content_and_the_next_due_request_is_returned() {
        RemoteRoutingRequest request = fullRequest();
        adapter.schedule(UUID.randomUUID(), request, NOW);
        assertThat(table).containsKey(request.routingId().value());
        String payload = table.remove(request.routingId().value())
                .getPayload()
                .replace("\"TERM\"", "\"SECRET-ORDER-TYPE\"");

        assertSkippedAndLogged(payload);
    }

    @Test
    void every_port_method_requires_an_existing_transaction() {
        List<String> portMethods = List.of("schedule", "claimNextDue", "release", "close");

        assertThat(portMethods).allSatisfy(name -> {
            Transactional tx = Arrays.stream(LegARequestOutboxAdapter.class.getDeclaredMethods())
                    .filter(method -> method.getName().equals(name))
                    .findFirst()
                    .orElseThrow()
                    .getAnnotation(Transactional.class);
            assertThat(tx).as("%s must be @Transactional", name).isNotNull();
            assertThat(tx.propagation()).as(name).isEqualTo(Propagation.MANDATORY);
        });
    }

    @Test
    void a_backoff_that_would_not_push_the_due_time_forward_is_refused() {
        assertThatThrownBy(() -> new LegARequestOutboxAdapter(repository, Duration.ZERO, MAX))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LegARequestOutboxAdapter(repository, MAX, INITIAL))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertSkippedAndLogged(String unreadablePayload) {
        UUID unreadableId = UUID.randomUUID();
        table.put(unreadableId, new LegARequestOutboxEntity(
                unreadableId, UUID.randomUUID(), unreadablePayload, NOW.minusSeconds(60), NOW));
        RemoteRoutingRequest next = requestWithoutOptionalFields();
        UUID clientOrderId = UUID.randomUUID();
        adapter.schedule(clientOrderId, next, NOW);
        Instant claimedAt = NOW.plus(INITIAL);

        assertThat(adapter.claimNextDue(claimedAt))
                .contains(new Claim(clientOrderId, next, 2, NOW.plus(INITIAL)));

        LegARequestOutboxEntity unreadable = table.get(unreadableId);
        assertThat(unreadable.getStatus()).isEqualTo("PENDING");
        assertThat(unreadable.getNextAttemptAt()).isEqualTo(claimedAt.plusSeconds(30));
        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage())
                    .contains(unreadableId.toString())
                    .doesNotContain("SECRET");
            assertThat(event.getThrowableProxy()).as("an exception message can quote the payload").isNull();
        });
    }

    private LegARequestOutboxEntity store(LegARequestOutboxEntity row) {
        table.put(row.getRoutingId(), row);
        return row;
    }

    private static RemoteRoutingRequest fullRequest() {
        return new RemoteRoutingRequest(
                new LegalEntityCode("CGD"),
                new RoutingId(UUID.randomUUID()),
                new PortfolioNumber("LOC-EUR-001"),
                "HSBC-01",
                new ExternalOrderReference("CGD-PM-1"),
                "EUR",
                new BigDecimal("12345678901234567.89"),
                LocalDate.of(2026, 8, 7),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                Tenor._3M,
                NoticePeriod._48H,
                new BigDecimal("3.2500"),
                new ContractNumber("CN-SOURCE-1"),
                "CGD-CLIENT-ACC");
    }

    private static RemoteRoutingRequest requestWithoutOptionalFields() {
        return new RemoteRoutingRequest(
                new LegalEntityCode("CGD"),
                new RoutingId(UUID.randomUUID()),
                new PortfolioNumber("LOC-EUR-002"),
                "HSBC-01",
                new ExternalOrderReference("CGD-PM-2"),
                "CHF",
                new BigDecimal("100.00"),
                LocalDate.of(2026, 8, 8),
                OrderType.ON_CALL,
                OrderOperation.SUBSCRIPTION,
                null,
                null,
                null,
                null,
                "CGD-CLIENT-ACC");
    }
}
