package com.mmx.order.config;

import com.mmx.order.MmxApplication;
import com.mmx.order.support.SharedPostgresTestBase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * All {@code @Scheduled} relays share the application's scheduler. A relay that waits on a remote call (the leg-A
 * resend can wait 10 s on a silent hub) must not delay the others. The relays are off here, so that only the
 * tasks of this test occupy scheduler threads.
 */
@Tag("integration")
@TestPropertySource(properties = {
        "mmx.backoffice.outbox.relay-enabled=false",
        "mmx.oncall.outbox.relay-enabled=false",
        "mmx.institution.outbox.relay-enabled=false",
        "mmx.routing-outcome.outbox.relay-enabled=false",
})
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rest-test")
class SchedulerPoolIntegrationTest extends SharedPostgresTestBase {

    @Autowired
    TaskScheduler scheduler;

    @Test
    void aBlockedTask_doesNotStopAnotherScheduledTaskFromRunning() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch otherRan = new CountDownLatch(1);
        try {
            scheduler.schedule(() -> {
                blocked.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, Instant.now());
            assertThat(blocked.await(5, TimeUnit.SECONDS)).as("the first task is running").isTrue();

            scheduler.schedule(otherRan::countDown, Instant.now());

            assertThat(otherRan.await(2, TimeUnit.SECONDS))
                    .as("a second task runs while the first is blocked")
                    .isTrue();
        } finally {
            release.countDown();
        }
    }
}
