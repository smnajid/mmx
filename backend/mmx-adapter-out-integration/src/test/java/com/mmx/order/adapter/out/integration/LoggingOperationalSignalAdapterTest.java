package com.mmx.order.adapter.out.integration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mmx.order.application.port.in.RemoteOrderOutcome;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.RoutingId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec: {@code order-routing} — leg-B {@code ACCEPTED} for an order that leg A refused logs one WARN line that
 * identifies the order by its routing id and LegalEntity.
 */
@Tag("fast")
class LoggingOperationalSignalAdapterTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(LoggingOperationalSignalAdapter.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    @Test
    void acceptedForARefusedOrder_logsOneWarnLineNamingTheOrder() {
        UUID routingId = UUID.fromString("0f6f6d1e-6a4e-3f0a-9d0b-2d7c1c9a5b11");

        new LoggingOperationalSignalAdapter()
                .emitAcceptedForRefusedOrder(new RemoteOrderOutcome.Accepted(
                        new LegalEntityCode("CGD"), new RoutingId(routingId), Instant.parse("2026-05-01T12:00:00Z")));

        assertThat(appender.list).singleElement().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.WARN);
            assertThat(line.getFormattedMessage())
                    .contains("0f6f6d1e-6a4e-3f0a-9d0b-2d7c1c9a5b11", "CGD", "2026-05-01T12:00:00Z");
        });
    }
}
