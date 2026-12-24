package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CachedDirectoryTest {

  private static final String BASE = "dc=root";
  private static final String DOMAIN_ID = "d0000000-0000-0000-0000-000000000001";
  private static final String COS_ID = "c0000000-0000-0000-0000-000000000001";
  private static final long TTL_SECONDS = 900;

  private InMemoryDirectoryServer server;
  private CountingLdap counting;
  private AtomicLong now;

  @BeforeEach
  void setUp() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE, "cn=zimbra");
    config.setSchema(null);
    server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: " + BASE, "objectClass: domain", "dc: root");
    server.add("dn: cn=zimbra", "objectClass: organizationalRole", "cn: zimbra");
    server.add(
        "dn: cn=config,cn=zimbra",
        "objectClass: zimbraGlobalConfig",
        "cn: config",
        "zimbraDefaultDomainName: example.com",
        "zimbraLocale: it");
    server.add(
        "dn: cn=mbox1.example.com," + BASE,
        "objectClass: zimbraServer",
        "cn: mbox1.example.com",
        "zimbraLocale: fr");
    server.add(
        "dn: zimbraDomainName=example.com," + BASE,
        "objectClass: zimbraDomain",
        "zimbraDomainName: example.com",
        "zimbraId: " + DOMAIN_ID);
    server.add(
        "dn: cn=default," + BASE,
        "objectClass: zimbraCOS",
        "cn: default",
        "zimbraId: " + COS_ID,
        "zimbraPrefLocale: de");
    now = new AtomicLong(0);
    counting = new CountingLdap(server.getConnectionPool(1));
  }

  @AfterEach
  void tearDown() {
    server.shutDown(true);
  }

  private CachedDirectory cache(long ttlSeconds, long maxEntries) {
    return new CachedDirectory(
        new LdapDirectory(counting.ldap(), BASE),
        TestCacheSettings.of(ttlSeconds, maxEntries, now::get),
        now::get,
        LdapSettings.defaults());
  }

  @Test
  void cosByIdAndByNameAreReadOnce() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThat(directory.cosById(COS_ID)).isPresent();
    assertThat(directory.cosById(COS_ID)).isPresent();
    assertThat(directory.cosByName("default")).isPresent();
    assertThat(directory.cosByName("default")).isPresent();

    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void cosIsCachedWithTheProjectionOfBothInfoAndMyself() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    var cos = directory.cosById(COS_ID).orElseThrow();

    assertThat(cos.getAttributeValue("zimbraId")).isEqualTo(COS_ID);
    assertThat(cos.getAttributeValue("zimbraPrefLocale")).isEqualTo("de");
  }

  @Test
  void domainByNameAndByIdAreReadOnce() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThat(directory.domainByName("example.com")).isPresent();
    assertThat(directory.domainByName("EXAMPLE.com")).isPresent();
    assertThat(directory.domainById(DOMAIN_ID)).isPresent();
    assertThat(directory.domainById(DOMAIN_ID)).isPresent();

    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void missingDomainsAreCached() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThat(directory.domainByName("missing.example")).isEmpty();
    assertThat(directory.domainByName("missing.example")).isEmpty();
    assertThat(directory.domainById("missing-id")).isEmpty();
    assertThat(directory.domainById("missing-id")).isEmpty();

    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void serverIsReadOnceAndMissingServersAreCached() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThat(directory.serverByName("mbox1.example.com")).isPresent();
    assertThat(directory.serverByName("mbox1.example.com")).isPresent();
    assertThat(directory.serverByName("missing")).isEmpty();
    assertThat(directory.serverByName("missing")).isEmpty();

    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void missingCosIsCached() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    assertThat(directory.cosById("nope")).isEmpty();
    assertThat(directory.cosById("nope")).isEmpty();

    assertThat(counting.reads()).hasSize(1);
  }

  @Test
  void configIsReadOnce() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);

    directory.config();
    directory.config();

    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(1);
  }

  @Test
  void reloadConfigBypassesAndReplacesTheCachedEntry() throws Exception {
    CachedDirectory directory = cache(TTL_SECONDS, 100);
    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("it");
    server.modify(
        "cn=config,cn=zimbra", new Modification(ModificationType.REPLACE, "zimbraLocale", "es"));

    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("it");
    now.addAndGet(1);
    assertThat(directory.reloadConfig(directory.now()).getAttributeValue("zimbraLocale"))
        .isEqualTo("es");
    assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("es");

    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(2);
  }

  @Test
  void entriesExpireAfterTheTtl() {
    CachedDirectory directory = cache(TTL_SECONDS, 100);
    directory.serverByName("mbox1.example.com");

    now.set(TimeUnit.SECONDS.toNanos(TTL_SECONDS - 1));
    directory.serverByName("mbox1.example.com");
    assertThat(counting.reads()).hasSize(1);

    now.set(TimeUnit.SECONDS.toNanos(TTL_SECONDS + 1));
    directory.serverByName("mbox1.example.com");
    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void aZeroTtlDisablesEveryCache() {
    CachedDirectory directory = cache(0, 100);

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
    now.addAndGet(1);
    directory.reloadConfig(directory.now());
    directory.config();

    assertThat(counting.reads()).hasSize(14);
  }

  @Test
  void aNegativeTtlDisablesTheCaches() {
    CachedDirectory directory = cache(-1, 100);

    directory.serverByName("mbox1.example.com");
    directory.serverByName("mbox1.example.com");

    assertThat(counting.reads()).hasSize(2);
  }

  @Test
  void eachCacheHoldsAtMostTheConfiguredNumberOfEntries() {
    CachedDirectory directory = cache(TTL_SECONDS, 2);

    for (int i = 0; i < 20; i++) {
      directory.serverByName("server-" + i);
    }
    counting.reset();
    for (int i = 0; i < 20; i++) {
      directory.serverByName("server-" + i);
    }

    assertThat(counting.reads().size()).isGreaterThanOrEqualTo(18);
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
    server.modify(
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
        ldap, TestCacheSettings.of(TTL_SECONDS, 100, now::get), now::get, LdapSettings.defaults());
  }

  private static void awaitQuietly(CountDownLatch latch) throws InterruptedException {
    assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void aConfigReloadWaiterGivesUpAfterTheBudgetOfTheConfiguredLdapSettings() throws Exception {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory =
        new CachedDirectory(
            slow,
            TestCacheSettings.of(TTL_SECONDS, 100, now::get),
            now::get,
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

  @Test
  void concurrentConfigReloadsShareOneRead() throws Exception {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory = cacheOver(slow);
    directory.config();
    slow.reads.set(0);
    slow.release = new CountDownLatch(1);
    now.addAndGet(1);
    long arrival = directory.now();

    ExecutorService executor = Executors.newFixedThreadPool(20);
    try {
      List<Future<Entry>> calls = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        calls.add(executor.submit(() -> directory.reloadConfig(arrival)));
      }
      Thread.sleep(300);
      slow.release.countDown();
      for (Future<Entry> call : calls) {
        assertThat(call.get(10, TimeUnit.SECONDS)).isNotNull();
      }
    } finally {
      executor.shutdownNow();
    }

    assertThat(slow.reads.get()).isEqualTo(1);
  }

  @Test
  void aReloadStartedAfterTheArrivalIsReusedWithoutReading() {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory = cacheOver(slow);
    long arrival = directory.now();
    now.addAndGet(5);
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
      now.addAndGet(5);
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

  @Test
  void concurrentCallsOnAnExpiredConfigShareOneRead() throws Exception {
    SlowConfig slow = new SlowConfig();
    CachedDirectory directory = cacheOver(slow);
    directory.config();
    now.set(TimeUnit.SECONDS.toNanos(TTL_SECONDS + 1));
    slow.reads.set(0);
    slow.release = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(10);

    ExecutorService executor = Executors.newFixedThreadPool(10);
    try {
      List<Future<Entry>> calls = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        calls.add(
            executor.submit(
                () -> {
                  started.countDown();
                  return directory.config();
                }));
      }
      awaitQuietly(started);
      Thread.sleep(300);
      slow.release.countDown();
      for (Future<Entry> call : calls) {
        assertThat(call.get(10, TimeUnit.SECONDS)).isNotNull();
      }
    } finally {
      executor.shutdownNow();
    }

    assertThat(slow.reads.get()).isEqualTo(1);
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

  private void assertAFailedFirstReadDoesNotJamTheSingleFlight(Throwable failure) throws Exception {
    FailingFirstConfigRead failing = new FailingFirstConfigRead(() -> failure);
    CachedDirectory directory = cacheOver(failing);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<Entry> leader = executor.submit(directory::config);
      while (failing.reads.get() < 1) {
        Thread.sleep(5);
      }
      Future<Entry> waiter = executor.submit(directory::config);
      Thread.sleep(300);
      failing.release.countDown();

      assertThatThrownBy(() -> leader.get(5, TimeUnit.SECONDS)).hasCause(failure);
      assertThatThrownBy(() -> waiter.get(5, TimeUnit.SECONDS))
          .hasCauseInstanceOf(
              failure instanceof RuntimeException ? failure.getClass() : DirectoryException.class);

      assertThat(directory.config().getAttributeValue("zimbraLocale")).isEqualTo("it");
      assertThat(failing.reads.get()).isEqualTo(2);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void aRuntimeFailureOfTheFirstConfigReadReachesTheWaiterAndTheNextCallReadsAgain()
      throws Exception {
    assertAFailedFirstReadDoesNotJamTheSingleFlight(new DirectoryException("ldap down", null));
  }

  @Test
  void anErrorInTheFirstConfigReadReachesTheWaiterAndTheNextCallReadsAgain() throws Exception {
    assertAFailedFirstReadDoesNotJamTheSingleFlight(new StackOverflowError("boom"));
  }

  @Test
  void aFailedConfigReadWithTheServerDownFailsEveryCallAndNothingIsCached() {
    server.shutDown(true);
    CachedDirectory directory = cacheOver(new LdapDirectory(counting.ldap(), BASE));

    assertThatThrownBy(directory::config).isInstanceOf(DirectoryException.class);
    assertThatThrownBy(() -> directory.reloadConfig(directory.now()))
        .isInstanceOf(DirectoryException.class);
    assertThat(counting.reads("cn=config,cn=zimbra")).isEqualTo(2);
  }
}
