package io.github.ivanbely.wallet.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** Safe to run on every instance at once: batches are claimed with {@code FOR UPDATE SKIP LOCKED}. */
@Component
@ConditionalOnProperty(name = "wallet.holds.expiry.enabled", havingValue = "true", matchIfMissing = true)
public class HoldExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiryJob.class);

    private final HoldService holdService;
    private final Clock clock;
    private final int batchSize;

    public HoldExpiryJob(HoldService holdService, Clock clock,
                         @Value("${wallet.holds.expiry.batch-size:500}") int batchSize) {
        this.holdService = holdService;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${wallet.holds.expiry.interval:5s}")
    public void expireDueHolds() {
        int total = 0;
        int expired;
        do {
            expired = holdService.expireDue(Timestamps.now(clock), batchSize);
            total += expired;
        } while (expired == batchSize);
        if (total > 0) {
            log.info("Expired {} holds", total);
        }
    }
}
