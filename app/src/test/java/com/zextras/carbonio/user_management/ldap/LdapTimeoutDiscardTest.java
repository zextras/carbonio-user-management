// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LdapTimeoutDiscardTest {

  private static final String BASE = "dc=root";
  private static final String BIND_DN = "cn=bind";
  private static final long RESPONSE_TIMEOUT_MILLIS = 300;

  private final AtomicInteger binds = new AtomicInteger();
  private final AtomicInteger searches = new AtomicInteger();
  private final AtomicInteger slowSearches = new AtomicInteger();
  private final AtomicInteger droppedSearches = new AtomicInteger();
  private volatile long bindDelayMillis;
  private volatile CountDownLatch holdSearches = new CountDownLatch(0);
  private final List<InMemoryDirectoryServer> servers = new ArrayList<>();
  private final List<AutoCloseable> closeables = new ArrayList<>();
  private LDAPConnectionPool pool;

  private InMemoryDirectoryServer newServer() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE);
    config.setSchema(null);
    config.addAdditionalBindCredentials(BIND_DN, "secret");
    config.addInMemoryOperationInterceptor(
        new InMemoryOperationInterceptor() {
          @Override
          public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest request) {
            binds.incrementAndGet();
            if (bindDelayMillis > 0) {
              try {
                Thread.sleep(bindDelayMillis);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }
          }

          @Override
          public void processSearchRequest(InMemoryInterceptedSearchRequest request) {
            searches.incrementAndGet();
            try {
              holdSearches.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            if (droppedSearches.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
              restart();
              return;
            }
            if (slowSearches.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
              try {
                Thread.sleep(RESPONSE_TIMEOUT_MILLIS * 4);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }
          }
        });
    InMemoryDirectoryServer server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: " + BASE, "objectClass: domain", "dc: root");
    servers.add(server);
    return server;
  }

  private void restart() {
    try {
      servers.getFirst().shutDown(true);
      servers.getFirst().startListening();
    } catch (LDAPException e) {
      throw new IllegalStateException(e);
    }
  }

  @AfterEach
  void tearDown() throws Exception {
    holdSearches.countDown();
    if (pool != null) {
      pool.close();
    }
    for (AutoCloseable closeable : closeables) {
      closeable.close();
    }
    for (InMemoryDirectoryServer server : servers) {
      server.shutDown(true);
    }
  }

  private LdapDirectory directory(String urls, int size) throws LDAPException {
    return directory(urls, size, RESPONSE_TIMEOUT_MILLIS);
  }

  private LdapDirectory directory(String urls, int size, long responseTimeoutMillis)
      throws LDAPException {
    pool =
        LdapConnectionPoolProducer.newPool(
            urls,
            BIND_DN,
            "secret",
            false,
            size,
            new LdapSettings(size, 300, 300, responseTimeoutMillis));
    return new LdapDirectory(pool, BASE);
  }

  private static String url(int port) {
    return "ldap://127.0.0.1:" + port;
  }

  private static ResultCode resultCode(DirectoryException e) {
    return ((LDAPException) e.getCause()).getResultCode();
  }

  @BeforeEach
  void reset() {
    binds.set(0);
    searches.set(0);
  }

  @Test
  void aTimedOutOperationIsExecutedOnce() throws Exception {
    LdapDirectory directory = directory(url(newServer().getListenPort()), 2);
    slowSearches.set(1);

    assertThatThrownBy(() -> directory.accountById("x"))
        .isInstanceOfSatisfying(
            DirectoryException.class, e -> assertThat(resultCode(e)).isEqualTo(ResultCode.TIMEOUT));
    Thread.sleep(RESPONSE_TIMEOUT_MILLIS * 6);

    assertThat(searches.get()).isEqualTo(1);
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
  }

  @Test
  void aTimedOutCallDoesNotWaitForTheReconnectAndTheNextCheckoutReplacesIt() throws Exception {
    LdapDirectory directory = directory(url(newServer().getListenPort()), 2);
    bindDelayMillis = RESPONSE_TIMEOUT_MILLIS * 5;
    slowSearches.set(1);

    long start = System.nanoTime();
    assertThatThrownBy(() -> directory.accountById("x")).isInstanceOf(DirectoryException.class);
    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

    assertThat(elapsedMillis).isLessThan(RESPONSE_TIMEOUT_MILLIS * 3);
    assertThat(binds.get()).isEqualTo(2);

    LDAPConnection held = pool.getConnection();
    bindDelayMillis = 0;
    assertThat(directory.accountById("x")).isEmpty();
    pool.releaseConnection(held);

    assertThat(binds.get()).isEqualTo(3);
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(2);
  }

  @Test
  void aLostConnectionIsStillReplacedAndRetriedOnce() throws Exception {
    LdapDirectory directory = directory(url(newServer().getListenPort()), 1);
    droppedSearches.set(1);

    assertThat(directory.accountById("x")).isEmpty();

    assertThat(searches.get()).isEqualTo(2);
    assertThat(binds.get()).isEqualTo(2);
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
  }

  @Test
  void aSecondLossInARowIsNotRetriedAgainAndReleasesTheConnection() throws Exception {
    LdapDirectory directory = directory(url(newServer().getListenPort()), 1);
    droppedSearches.set(2);

    assertThatThrownBy(() -> directory.accountById("x"))
        .isInstanceOfSatisfying(
            DirectoryException.class,
            e -> assertThat(resultCode(e)).isEqualTo(ResultCode.SERVER_DOWN));

    assertThat(searches.get()).isEqualTo(2);
    assertThat(directory.accountById("x")).isEmpty();
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
  }

  @Test
  void anOrdinaryFailureKeepsTheConnectionAndReleasesIt() throws Exception {
    InMemoryDirectoryServer server = newServer();
    for (int i = 0; i < 3; i++) {
      server.add(
          "dn: uid=twin" + i + "," + BASE,
          "objectClass: zimbraAccount",
          "uid: twin" + i,
          "zimbraId: dup");
    }
    LdapDirectory directory = directory(url(server.getListenPort()), 1);

    assertThatThrownBy(() -> directory.accountById("dup"))
        .isInstanceOf(AmbiguousMatchException.class);

    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
    assertThat(binds.get()).isEqualTo(1);
    assertThat(directory.accountById("none")).isEmpty();
    assertThat(binds.get()).isEqualTo(1);
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
  }

  @Test
  void aRuntimeFailureReleasesTheConnectionAsDefunct() throws Exception {
    LdapDirectory directory = directory(url(newServer().getListenPort()), 1);

    assertThatThrownBy(
            () ->
                LdapDirectory.execute(
                    pool,
                    connection -> {
                      throw new IllegalStateException("boom");
                    }))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("boom");

    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
    assertThat(directory.accountById("x")).isEmpty();
    assertThat(binds.get()).isEqualTo(2);
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
  }

  @Test
  void aLossWhoseReplacementFailsPropagatesAndTheNextOperationRecovers() throws Exception {
    InMemoryDirectoryServer server = newServer();
    LdapDirectory directory = directory(url(server.getListenPort()), 1);
    AtomicInteger runs = new AtomicInteger();

    assertThatThrownBy(
            () ->
                LdapDirectory.execute(
                    pool,
                    connection -> {
                      runs.incrementAndGet();
                      server.shutDown(true);
                      throw new LDAPException(ResultCode.SERVER_DOWN, "lost");
                    }))
        .isInstanceOfSatisfying(
            LDAPException.class,
            e -> assertThat(e.getResultCode()).isEqualTo(ResultCode.CONNECT_ERROR));
    assertThat(runs.get()).isEqualTo(1);

    server.startListening();

    assertThat(directory.accountById("x")).isEmpty();
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(1);
  }

  @Test
  void anExhaustedPoolWaitsThenFailsWithoutOpeningAnotherConnection() throws Exception {
    int size = 2;
    LdapDirectory directory = directory(url(newServer().getListenPort()), size, 10_000);
    binds.set(0);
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
    assertThat(binds.get()).isZero();
    assertThat(searches.get()).isEqualTo(size);
    holdSearches.countDown();
    for (CompletableFuture<?> call : busy) {
      call.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void aTimeoutFailureNamesNeitherTheFilterNorTheAddressItSearchedFor() throws Exception {
    LdapDirectory directory = directory(url(newServer().getListenPort()), 2);
    slowSearches.set(1);

    assertThatThrownBy(() -> directory.accountByAddress("private.person@example.com"))
        .isInstanceOf(DirectoryException.class)
        .satisfies(
            e -> {
              assertThat(e).hasMessage("LDAP search failed: account by address");
              assertThat(resultCode((DirectoryException) e)).isEqualTo(ResultCode.TIMEOUT);
              for (Throwable t = e; t != null; t = t.getCause()) {
                assertThat(String.valueOf(t.getMessage())).doesNotContain("private.person");
              }
            });
  }

  private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(condition.getAsBoolean()).isTrue();
  }

  @Test
  void aBlackHoledServerIsFailedOverWithinOnePoolOfRequests() throws Exception {
    int size = 3;
    InMemoryDirectoryServer first = newServer();
    InMemoryDirectoryServer second = newServer();
    BlackHoleProxy proxy = new BlackHoleProxy(first.getListenPort());
    closeables.add(proxy);
    LdapDirectory directory = directory(url(proxy.port) + " " + url(second.getListenPort()), size);
    assertThat(directory.accountById("x")).isEmpty();

    proxy.blackHole();

    List<String> outcomes = new ArrayList<>();
    for (int i = 0; i < size * 3; i++) {
      try {
        directory.accountById("x");
        outcomes.add("ok");
      } catch (DirectoryException e) {
        outcomes.add(resultCode(e).getName());
      }
    }

    int firstOk = outcomes.indexOf("ok");
    assertThat(firstOk).as("outcomes %s", outcomes).isBetween(1, size);
    assertThat(outcomes.subList(0, firstOk)).allMatch(ResultCode.TIMEOUT.getName()::equals);
    assertThat(outcomes.subList(firstOk, outcomes.size())).allMatch("ok"::equals);
    List<LDAPConnection> held = new ArrayList<>();
    for (int i = 0; i < size; i++) {
      held.add(pool.getConnection());
    }
    held.forEach(pool::releaseConnection);
    assertThat(pool.getCurrentAvailableConnections()).isEqualTo(size);
  }

  static final class BlackHoleProxy implements AutoCloseable {
    final ServerSocket listener = new ServerSocket();
    final int port;
    final List<Socket> sockets = new CopyOnWriteArrayList<>();
    final List<Socket> fillers = new ArrayList<>();
    final int upstreamPort;
    volatile boolean frozen;
    ServerSocket hole;

    BlackHoleProxy(int upstreamPort) throws IOException {
      this.upstreamPort = upstreamPort;
      listener.setReuseAddress(true);
      listener.bind(new InetSocketAddress("127.0.0.1", 0));
      port = listener.getLocalPort();
      Thread acceptor =
          new Thread(
              () -> {
                while (!listener.isClosed()) {
                  try {
                    Socket client = listener.accept();
                    Socket upstream = new Socket("127.0.0.1", upstreamPort);
                    sockets.add(client);
                    sockets.add(upstream);
                    pump(client, upstream);
                    pump(upstream, client);
                  } catch (IOException e) {
                    return;
                  }
                }
              });
      acceptor.setDaemon(true);
      acceptor.start();
    }

    private void pump(Socket from, Socket to) {
      Thread thread =
          new Thread(
              () -> {
                byte[] buffer = new byte[8192];
                try (InputStream in = from.getInputStream()) {
                  OutputStream out = to.getOutputStream();
                  int read;
                  while ((read = in.read(buffer)) >= 0) {
                    if (!frozen) {
                      out.write(buffer, 0, read);
                      out.flush();
                    }
                  }
                } catch (IOException ignored) {
                }
              });
      thread.setDaemon(true);
      thread.start();
    }

    void blackHole() throws Exception {
      frozen = true;
      listener.close();
      for (int attempt = 0; ; attempt++) {
        hole = new ServerSocket();
        hole.setReuseAddress(true);
        try {
          hole.bind(new InetSocketAddress("127.0.0.1", port), 1);
          break;
        } catch (java.net.BindException e) {
          hole.close();
          if (attempt == 100) {
            throw e;
          }
          Thread.sleep(100);
        }
      }
      for (int i = 0; i < 20; i++) {
        Socket socket = new Socket();
        try {
          socket.connect(new InetSocketAddress("127.0.0.1", port), 300);
          fillers.add(socket);
        } catch (SocketTimeoutException e) {
          socket.close();
          break;
        }
      }
    }

    @Override
    public void close() throws IOException {
      listener.close();
      if (hole != null) {
        hole.close();
      }
      for (Socket socket : sockets) {
        socket.close();
      }
      for (Socket socket : fillers) {
        socket.close();
      }
    }
  }
}
