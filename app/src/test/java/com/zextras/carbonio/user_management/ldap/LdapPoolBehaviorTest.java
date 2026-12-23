package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchScope;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LdapPoolBehaviorTest {

  private static final String BASE = "dc=root";
  private static final String BIND_DN = "cn=bind";

  private final AtomicInteger binds = new AtomicInteger();
  private final AtomicInteger searches = new AtomicInteger();
  private volatile CountDownLatch holdSearches = new CountDownLatch(0);
  private final AtomicInteger dropSearches = new AtomicInteger();
  private volatile long sleepMillis;
  private InMemoryDirectoryServer server;
  private LDAPConnectionPool pool;

  @BeforeEach
  void setUp() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE);
    config.setSchema(null);
    config.addAdditionalBindCredentials(BIND_DN, "secret");
    config.addInMemoryOperationInterceptor(
        new InMemoryOperationInterceptor() {
          @Override
          public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest request) {
            binds.incrementAndGet();
          }

          @Override
          public void processSearchRequest(InMemoryInterceptedSearchRequest request) {
            searches.incrementAndGet();
            if (dropSearches.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
              restartTheServerDroppingEveryConnection();
              return;
            }
            try {
              holdSearches.await(10, TimeUnit.SECONDS);
              Thread.sleep(sleepMillis);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        });
    server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: " + BASE, "objectClass: domain", "dc: root");
  }

  private void restartTheServerDroppingEveryConnection() {
    try {
      server.shutDown(true);
      server.startListening();
    } catch (LDAPException e) {
      throw new IllegalStateException(e);
    }
  }

  @AfterEach
  void tearDown() {
    holdSearches.countDown();
    if (pool != null) {
      pool.close();
    }
    server.shutDown(true);
  }

  private LDAPConnectionPool pool(int size, long responseTimeoutMillis, long maxWaitMillis)
      throws LDAPException {
    pool =
        LdapConnectionPoolProducer.newPool(
            "ldap://127.0.0.1:" + server.getListenPort(),
            BIND_DN,
            "secret",
            false,
            size,
            new LdapSettings(size, maxWaitMillis, 3_000, responseTimeoutMillis));
    return pool;
  }

  @Test
  void exhaustedPoolWaitsThenFailsWithoutOpeningAnotherConnection() throws Exception {
    int size = 2;
    LdapDirectory directory = new LdapDirectory(pool(size, 10_000, 300), BASE);
    holdSearches = new CountDownLatch(1);
    List<CompletableFuture<?>> busy =
        List.of(
            CompletableFuture.supplyAsync(() -> directory.accountById("busy-1")),
            CompletableFuture.supplyAsync(() -> directory.accountById("busy-2")));
    waitUntil(() -> searches.get() == size);

    long start = System.nanoTime();
    assertThatThrownBy(() -> directory.accountById("third")).isInstanceOf(DirectoryException.class);
    long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

    assertThat(waitedMillis).isGreaterThanOrEqualTo(250).isLessThan(5_000);
    assertThat(binds.get()).isEqualTo(size);
    assertThat(searches.get()).isEqualTo(size);
    holdSearches.countDown();
    for (CompletableFuture<?> call : busy) {
      call.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void aTimedOutOperationIsNotSentAgainOnAnotherConnection() throws Exception {
    LDAPConnectionPool timing = pool(2, 300, 300);
    sleepMillis = 1_200;

    assertThatThrownBy(() -> timing.search(BASE, SearchScope.SUB, "(uid=x)"))
        .isInstanceOfSatisfying(
            LDAPException.class, e -> assertThat(e.getResultCode()).isEqualTo(ResultCode.TIMEOUT));
    Thread.sleep(1_500);

    assertThat(searches.get()).isEqualTo(1);
  }

  @Test
  void aDroppedConnectionIsRetriedOnce() throws Exception {
    LDAPConnectionPool retrying = pool(1, 5_000, 1_000);
    dropTheConnectionDuringTheNextSearches(1);

    assertThat(retrying.getEntry(BASE)).isNotNull();

    assertThat(searches.get()).isEqualTo(2);
    assertThat(binds.get()).isEqualTo(2);
  }

  @Test
  void aSecondLossInARowIsNotRetriedAThirdTime() throws Exception {
    LDAPConnectionPool retrying = pool(1, 5_000, 1_000);
    dropTheConnectionDuringTheNextSearches(2);

    assertThatThrownBy(() -> retrying.getEntry(BASE))
        .isInstanceOfSatisfying(
            LDAPException.class,
            e -> assertThat(e.getResultCode()).isEqualTo(ResultCode.SERVER_DOWN));

    assertThat(searches.get()).isEqualTo(2);
  }

  @Test
  void aTimeoutFailureNamesNeitherTheFilterNorTheAddressItSearchedFor() throws Exception {
    LdapDirectory directory = new LdapDirectory(pool(2, 300, 300), BASE);
    sleepMillis = 1_200;

    assertThatThrownBy(() -> directory.accountByAddress("private.person@example.com"))
        .isInstanceOf(DirectoryException.class)
        .satisfies(
            e -> {
              assertThat(e).hasMessage("LDAP search failed: account by address");
              assertThat(e.getCause())
                  .isInstanceOfSatisfying(
                      LDAPException.class,
                      cause -> assertThat(cause.getResultCode()).isEqualTo(ResultCode.TIMEOUT));
              for (Throwable t = e; t != null; t = t.getCause()) {
                assertThat(String.valueOf(t.getMessage())).doesNotContain("private.person");
              }
            });
  }

  private void dropTheConnectionDuringTheNextSearches(int count) {
    dropSearches.set(count);
  }

  private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(condition.getAsBoolean()).isTrue();
  }
}
