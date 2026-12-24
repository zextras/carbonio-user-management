package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.testsupport.Concurrency;
import com.zextras.carbonio.user_management.testsupport.CountingLdap;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class CachedDirectoryTest {

  private static final String DOMAIN_ID = "d0000000-0000-0000-0000-000000000001";
  private static final String COS_ID = "c0000000-0000-0000-0000-000000000001";
  private static final long TTL_SECONDS = 900;

  @RegisterExtension
  final ZimbraLdap zimbra =
      ZimbraLdap.standard("zimbraDefaultDomainName: example.com", "zimbraLocale: it");

  @RegisterExtension final Concurrency threads = new Concurrency();
  private CountingLdap counting;
  private final FakeTime time = new FakeTime();

  @BeforeEach
  void setUp() throws Exception {
    zimbra.server("mbox1.example.com", "zimbraLocale: fr");
    zimbra.domain("example.com", DOMAIN_ID);
    zimbra.cos("default", COS_ID, "zimbraPrefLocale: de");
    counting = zimbra.counting();
  }

  private CachedDirectory cache(long ttlSeconds, long maxEntries) {
    return new CachedDirectory(
        new LdapDirectory(counting.ldap(), BASE),
        TestCacheSettings.of(ttlSeconds, maxEntries, time.ticker()),
        time.ticker(),
        LdapSettings.defaults());
  }

  record Lookup(
      String name,
      Function<CachedDirectory, Object> first,
      Function<CachedDirectory, Object> again) {
    static Arguments of(String name, Function<CachedDirectory, Object> lookup) {
      return Arguments.of(new Lookup(name, lookup, lookup));
    }

    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<Arguments> lookups() {
    return Stream.of(
        Lookup.of("cos by id", d -> d.cosById(COS_ID)),
        Lookup.of("missing cos by id", d -> d.cosById("nope")),
        Lookup.of("cos by name", d -> d.cosByName("default")),
        Lookup.of("missing cos by name", d -> d.cosByName("nope")),
        Arguments.of(
            new Lookup(
                "domain by name in another case",
                d -> d.domainByName("example.com"),
                d -> d.domainByName("EXAMPLE.com"))),
        Lookup.of("missing domain by name", d -> d.domainByName("missing.example")),
        Lookup.of("domain by id", d -> d.domainById(DOMAIN_ID)),
        Lookup.of("missing domain by id", d -> d.domainById("missing-id")),
        Lookup.of("server", d -> d.serverByName("mbox1.example.com")),
        Lookup.of("missing server", d -> d.serverByName("missing")),
        Lookup.of("config", CachedDirectory::config));
  }

  @ParameterizedTest
  @MethodSource("lookups")
  void everyLookupPresentOrMissingIsReadOncePerTtl(Lookup lookup) {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    lookup.first().apply(directory);
    lookup.again().apply(directory);
    assertThat(counting.reads()).hasSize(1);

    time.setNanos(TimeUnit.SECONDS.toNanos(TTL_SECONDS - 1));
    lookup.again().apply(directory);
    assertThat(counting.reads()).hasSize(1);

    time.setNanos(TimeUnit.SECONDS.toNanos(TTL_SECONDS + 1));
    lookup.again().apply(directory);
    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void reloadConfigBypassesAndReplacesTheCachedEntry() throws Exception {
    CachedDirectory directory = cache(TTL_SECONDS, 100);
    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("it");
    zimbra.modify(
        "cn=config,cn=zimbra", new Modification(ModificationType.REPLACE, "zimbraLocale", "es"));

    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("it");
    time.advanceNanos(1);
    assertThat(directory.reloadConfig(directory.now()).getAttributeValue("zimbraLocale"))
        .isEqualTo("es");
    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("es");

    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void aTtlOfZeroOrLessDisablesEveryCache(long ttlSeconds) {
    CachedDirectory directory = cache(ttlSeconds, 100);

    directory.cosById(COS_ID);
    directory.cosById(COS_ID);
    directory.cosByName("default");
    directory.cosByName("default");
    directory.domainByName("example.com");
    directory.domainByName("example.com");
    directory.domainById(DOMAIN_ID);
    directory.domainById(DOMAIN_ID);
    directory.serverByName("mbox1.example.com");
    directory.serverByName("mbox1.example.com");
    directory.config();
    directory.config();
    time.advanceNanos(1);
    directory.reloadConfig(directory.now());
    directory.config();

    assertThat(counting.reads()).hasSize(14);
  }

  @Test
  void fixupAddsTheDefaultDomainFromTheCachedConfigAndConvertsIdn() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThat(directory.fixupAddress(" user ")).isEqualTo("user@example.com");
    assertThat(directory.fixupAddress("user@bücher.example"))
        .isEqualTo("user@xn--bcher-kva.example");
    assertThat(directory.fixupAddress("other")).isEqualTo("other@example.com");

    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void aLocalPartWithoutAnyDefaultDomainIsAnIllegalArgument() throws Exception {
    zimbra.modify(
        "cn=config,cn=zimbra",
        new Modification(ModificationType.DELETE, "zimbraDefaultDomainName"));
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThatThrownBy(() -> directory.fixupAddress("user"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(directory.fixupAddress("user@example.org")).isEqualTo("user@example.org");
  }

  private final class SlowConfig extends LdapDirectory {
    final AtomicInteger reads = new AtomicInteger();
    final AtomicInteger running = new AtomicInteger();
    final AtomicInteger maxRunning = new AtomicInteger();
    volatile CountDownLatch release = new CountDownLatch(0);

    SlowConfig() {
      super(counting.ldap(), BASE);
    }

    @Override
    public Entry config() {
      reads.incrementAndGet();
      maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
      try {
        release.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        running.decrementAndGet();
      }
      return super.config();
    }
  }

  private CachedDirectory cacheOver(LdapDirectory ldap) {
    return new CachedDirectory(
        ldap,
        TestCacheSettings.of(TTL_SECONDS, 100, time.ticker()),
        time.ticker(),
        LdapSettings.defaults());
  }

  @Test
  void aConfigReloadWaiterGivesUpAfterTheBudgetOfTheConfiguredLdapSettings() throws Exception {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory =
        new CachedDirectory(
            slow,
            TestCacheSettings.of(TTL_SECONDS, 100, time.ticker()),
            time.ticker(),
            new LdapSettings(5, 100, 3_000, 100));
    slow.release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<Entry> leader = executor.submit(() -> directory.reloadConfig(directory.now()));
      Thread.sleep(300);
      long start = System.nanoTime();
      Future<Entry> waiter = executor.submit(() -> directory.reloadConfig(directory.now()));
      assertThatThrownBy(() -> waiter.get(10, TimeUnit.SECONDS))
          .hasCauseInstanceOf(DirectoryException.class);
      long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
      slow.release.countDown();
      leader.get(10, TimeUnit.SECONDS);

      assertThat(waitedMillis).isBetween(2_100L, 4_500L);
    } finally {
      slow.release.countDown();
      executor.shutdownNow();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void concurrentConfigReadsShareOneRead(boolean expired) throws Exception {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory = cacheOver(slow);
    directory.config();
    if (expired) {
      time.setNanos(TimeUnit.SECONDS.toNanos(TTL_SECONDS + 1));
    } else {
      time.advanceNanos(1);
    }
    long arrival = directory.now();
    slow.reads.set(0);
    slow.release = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(20);

    List<CompletableFuture<Entry>> calls = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      calls.add(
          threads.onThread(
              () -> {
                started.countDown();
                return expired ? directory.config() : directory.reloadConfig(arrival);
              }));
    }
    Concurrency.await(started);
    Thread.sleep(300);
    slow.release.countDown();
    for (CompletableFuture<Entry> call : calls) {
      assertThat(call.get(10, TimeUnit.SECONDS)).isNotNull();
    }

    assertThat(slow.reads.get()).isEqualTo(1);
  }

  @Test
  void aReloadStartedAfterTheArrivalIsReusedWithoutReading() {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory = cacheOver(slow);
    long arrival = directory.now();
    time.advanceNanos(5);
    directory.reloadConfig(directory.now());
    slow.reads.set(0);

    directory.reloadConfig(arrival);

    assertThat(slow.reads.get()).isZero();
  }

  @Test
  void aReloadStartedBeforeTheArrivalIsNotReusedAndNeverRunsInParallelWithTheNext()
      throws Exception {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory = cacheOver(slow);
    slow.release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<Entry> first = executor.submit(() -> directory.reloadConfig(directory.now()));
      while (slow.reads.get() < 1) {
        Thread.sleep(5);
      }
      time.advanceNanos(5);
      long laterArrival = directory.now();
      Future<Entry> second = executor.submit(() -> directory.reloadConfig(laterArrival));
      Thread.sleep(300);
      assertThat(slow.running.get()).isEqualTo(1);

      slow.release.countDown();
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }

    assertThat(slow.reads.get()).isEqualTo(2);
    assertThat(slow.maxRunning.get()).isEqualTo(1);
  }

  private final class FailingFirstConfigRead extends LdapDirectory {
    final AtomicInteger reads = new AtomicInteger();
    final CountDownLatch release = new CountDownLatch(1);
    private final Supplier<Throwable> failure;

    FailingFirstConfigRead(Supplier<Throwable> failure) {
      super(counting.ldap(), BASE);
      this.failure = failure;
    }

    @Override
    public Entry config() {
      if (reads.incrementAndGet() == 1) {
        try {
          release.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        throw sneaky(failure.get());
      }
      return super.config();
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> RuntimeException sneaky(Throwable throwable) throws T {
    throw (T) throwable;
  }

  static Stream<Throwable> firstConfigReadFailures() {
    return Stream.of(new DirectoryException("ldap down", null), new StackOverflowError("boom"));
  }

  @ParameterizedTest
  @MethodSource("firstConfigReadFailures")
  void aFailureOfTheFirstConfigReadReachesTheWaiterAndTheNextCallReadsAgain(Throwable failure)
      throws Exception {
    FailingFirstConfigRead failing = new FailingFirstConfigRead(() -> failure);
    CachedDirectory directory = cacheOver(failing);
    CompletableFuture<Entry> leader = threads.onThread(directory::config);
    while (failing.reads.get() < 1) {
      Thread.sleep(5);
    }
    CompletableFuture<Entry> waiter = threads.onThread(directory::config);
    Thread.sleep(300);
    failing.release.countDown();

    assertThatThrownBy(() -> leader.get(5, TimeUnit.SECONDS)).hasCause(failure);
    assertThatThrownBy(() -> waiter.get(5, TimeUnit.SECONDS))
        .hasCauseInstanceOf(
            failure instanceof RuntimeException ? failure.getClass() : DirectoryException.class);

    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("it");
    assertThat(failing.reads.get()).isEqualTo(2);
  }
}
