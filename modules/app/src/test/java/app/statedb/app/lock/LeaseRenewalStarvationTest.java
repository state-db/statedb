package app.statedb.app.lock;

import static io.quarkus.narayana.jta.QuarkusTransaction.requiringNew;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.app.DatabaseTest;
import app.statedb.persistence.lock.LeaseRevalidator;
import app.statedb.persistence.lock.StackLockRenewer;
import app.statedb.persistence.update.StackUpdate;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Guards renew against starving behind a stream of share-locking appenders. */
@QuarkusTest
class LeaseRenewalStarvationTest extends DatabaseTest {

  private static final String ORG_NAME = "starvation-org";
  // The CLI sends at most three batches at once, with a network round trip between them.
  private static final int APPENDER_THREADS = 3;
  private static final int MIN_RENEWAL_SAMPLES = 8;
  private static final int MIN_CONCURRENT_APPENDS = APPENDER_THREADS * 5;
  private static final Duration APPENDER_GAP = Duration.ofMillis(5);
  private static final Duration MAX_TEST_DURATION = Duration.ofSeconds(3);
  private static final Duration APPENDER_HOLD = Duration.ofMillis(5);
  private static final Duration RENEW_INTERVAL = Duration.ofMillis(15);

  @Inject StackLockRenewer renewer;
  @Inject LeaseRevalidator revalidator;

  private UUID leaseId;

  @BeforeEach
  void seed() {
    UUID stackId = db.seedStack(ORG_NAME).stackId();
    leaseId = db.seedActiveUpdate(stackId, StackUpdate.Kind.PREVIEW).leaseId();
  }

  @Test
  void renewalLatencyStaysBoundedUnderConcurrentAppenders() throws Exception {
    AtomicBoolean stop = new AtomicBoolean(false);
    AtomicBoolean measuring = new AtomicBoolean(false);
    AtomicInteger appendsDuringWindow = new AtomicInteger(0);
    CountDownLatch holdingLock = new CountDownLatch(APPENDER_THREADS);
    ExecutorService appenders = Executors.newFixedThreadPool(APPENDER_THREADS);
    List<Future<?>> futures = new ArrayList<>(APPENDER_THREADS);
    try {
      for (int i = 0; i < APPENDER_THREADS; i++) {
        futures.add(
            appenders.submit(
                () -> {
                  boolean signalled = false;
                  while (!stop.get()) {
                    boolean first = !signalled;
                    requiringNew()
                        .run(
                            () -> {
                              revalidator.requireLive(leaseId);
                              if (first) {
                                holdingLock.countDown();
                              }
                              sleep(APPENDER_HOLD);
                            });
                    signalled = true;
                    if (measuring.get()) {
                      appendsDuringWindow.incrementAndGet();
                    }
                    sleep(APPENDER_GAP);
                  }
                }));
      }

      assertTrue(holdingLock.await(10, TimeUnit.SECONDS), "appender workers did not acquire locks");
      measuring.set(true);

      long[] latenciesMs = new long[200];
      long deadline = System.nanoTime() + MAX_TEST_DURATION.toNanos();
      int count = 0;
      while (System.nanoTime() < deadline
          && count < latenciesMs.length
          && (count < MIN_RENEWAL_SAMPLES || appendsDuringWindow.get() < MIN_CONCURRENT_APPENDS)) {
        long start = System.nanoTime();
        renewer.renew(leaseId, null);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        latenciesMs[count++] = elapsedMs;
        sleep(RENEW_INTERVAL);
      }

      measuring.set(false);
      stop.set(true);
      appenders.shutdown();
      assertTrue(appenders.awaitTermination(10, TimeUnit.SECONDS));
      for (Future<?> future : futures) {
        future.get();
      }

      assertTrue(
          count >= MIN_RENEWAL_SAMPLES,
          "expected at least " + MIN_RENEWAL_SAMPLES + " renewal samples, saw " + count);
      assertTrue(
          appendsDuringWindow.get() >= MIN_CONCURRENT_APPENDS,
          "expected sustained concurrent appends during measurement, saw "
              + appendsDuringWindow.get());

      long[] samples = Arrays.copyOf(latenciesMs, count);
      Arrays.sort(samples);
      long slowest = samples[samples.length - 1];

      // PostgreSQL lets share lockers pass a waiting writer, so one renewal can wait several holds.
      assertTrue(slowest < 5000, "slowest renewal took " + slowest + "ms");
    } finally {
      measuring.set(false);
      stop.set(true);
      appenders.shutdownNow();
    }
  }

  private static void sleep(Duration d) {
    try {
      Thread.sleep(d.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
