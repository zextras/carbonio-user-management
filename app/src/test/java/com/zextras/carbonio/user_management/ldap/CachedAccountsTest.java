package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.zextras.carbonio.user_management.auth.AuthTokenVerifier;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CachedAccountsTest {

  private static final String BASE = "dc=root";
  private static final String DOMAIN_ID = "d0000000-0000-0000-0000-000000000001";
  private static final String ALIAS_DOMAIN_ID = "d0000000-0000-0000-0000-000000000002";
  private static final String ONE = "a0000000-0000-0000-0000-000000000001";
  private static final String TWO = "a0000000-0000-0000-0000-000000000002";
  private static final String THREE = "a0000000-0000-0000-0000-000000000003";
  private static final long TTL_SECONDS = 900;

  private InMemoryDirectoryServer server;
  private CountingLdap counting;
  private AtomicLong now;
  private CachedDirectory cached;
  private LdapUserDirectory directory;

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
        "zimbraDefaultDomainName: example.com");
    server.add(
        "dn: zimbraDomainName=example.com," + BASE,
        "objectClass: zimbraDomain",
        "zimbraDomainName: example.com",
        "zimbraId: " + DOMAIN_ID);
    server.add(
        "dn: zimbraDomainName=alias.example," + BASE,
        "objectClass: zimbraDomain",
        "zimbraDomainName: alias.example",
        "zimbraId: " + ALIAS_DOMAIN_ID,
        "zimbraDomainType: alias",
        "zimbraDomainAliasTargetId: " + DOMAIN_ID);
    server.add(
        "dn: cn=default," + BASE, "objectClass: zimbraCOS", "cn: default", "zimbraId: cos-1");
    account("one", ONE, "one@example.com", "zimbraMailAlias: first@example.com");
    account("two", TWO, "two@example.com", "zimbraOldMailAddress: older@example.com");
    account("three", THREE, "three@example.com", "displayName: Three");
    now = new AtomicLong(0);
    counting = new CountingLdap(server.getConnectionPool(1));
    cached =
        new CachedDirectory(
            new LdapDirectory(counting.ldap(), BASE),
            TestCacheSettings.of(TTL_SECONDS, now::get),
            now::get,
            LdapSettings.defaults());
    directory =
        new LdapUserDirectory(
            cached,
            new AccountResolver(cached),
            new AuthTokenVerifier(cached, Clock.systemUTC()),
            Clock.systemUTC());
  }

  @AfterEach
  void tearDown() {
    server.shutDown(true);
  }

  private void account(String uid, String id, String address, String... more) throws Exception {
    String[] lines = new String[5 + more.length];
    lines[0] = "dn: uid=" + uid + "," + BASE;
    lines[1] = "objectClass: zimbraAccount";
    lines[2] = "uid: " + uid;
    lines[3] = "zimbraId: " + id;
    lines[4] = "zimbraMailDeliveryAddress: " + address;
    System.arraycopy(more, 0, lines, 5, more.length);
    server.add(lines);
  }

  private long accountReads() {
    return counting.reads().stream().filter(r -> r.contains("zimbraId=")).count();
  }

  private long searchesFor(String address) {
    return counting.reads().stream().filter(r -> r.contains("=" + address)).count();
  }

  @Test
  void anAccountLoadedByIdServesEveryOtherPathWithoutReadingAgain() {
    directory.byId(ONE);
    counting.reset();

    assertThat(directory.byEmail("one@example.com")).isPresent();
    assertThat(directory.byEmail("first@example.com")).isPresent();
    assertThat(directory.byIds(List.of(ONE))).hasSize(1);
    assertThat(directory.byId(ONE)).isPresent();

    assertThat(counting.reads()).noneMatch(r -> r.contains("zimbraId=" + ONE));
    assertThat(searchesFor("one@example.com")).isZero();
    assertThat(searchesFor("first@example.com")).isZero();
  }

  @Test
  void anAccountLoadedByAddressServesTheIdAndTheBatchWithoutReadingAgain() {
    directory.byEmail("older@example.com");
    directory.byEmail("two@example.com");
    counting.reset();

    assertThat(directory.byId(TWO)).isPresent();
    assertThat(directory.byIds(List.of(TWO))).hasSize(1);
    assertThat(directory.byEmail("older@example.com")).isPresent();

    assertThat(accountReads()).isZero();
    assertThat(searchesFor("older@example.com")).isZero();
  }

  @Test
  void aBatchLoadedAccountServesTheIdAndTheAddresses() {
    directory.byIds(List.of(ONE, TWO));
    counting.reset();

    assertThat(directory.byId(ONE)).isPresent();
    assertThat(directory.byEmail("older@example.com")).isPresent();
    assertThat(directory.byEmail("first@example.com")).isPresent();

    assertThat(accountReads()).isZero();
    assertThat(searchesFor("older@example.com")).isZero();
  }

  @Test
  void aBatchSearchesOnlyTheIdsMissingFromTheCacheInOneQuery() {
    directory.byId(ONE);
    counting.reset();

    List<UserEntry> users = directory.byIds(List.of(ONE, TWO, THREE));

    assertThat(users).hasSize(3);
    List<String> searches = counting.reads().stream().filter(r -> r.contains("zimbraId=")).toList();
    assertThat(searches).hasSize(1);
    assertThat(searches.getFirst()).contains(TWO).contains(THREE).doesNotContain(ONE);
  }

  @Test
  void anAliasDomainAddressIsResolvedOnTheCachedTargetWithoutSearchingIt() {
    directory.byId(ONE);
    counting.reset();

    assertThat(directory.byEmail("one@alias.example")).isPresent();

    assertThat(searchesFor("one@alias.example")).isEqualTo(1);
    assertThat(searchesFor("one@example.com")).isZero();
  }

  @Test
  void anAliasDomainAddressSearchesTheTargetOnlyWhenItIsNotCached() {
    assertThat(directory.byEmail("one@alias.example")).isPresent();

    assertThat(searchesFor("one@alias.example")).isEqualTo(1);
    assertThat(searchesFor("one@example.com")).isEqualTo(1);
  }

  @Test
  void theInfoCacheTtlEndsWhenTheSourceEntryEnds() {
    directory.byId(ONE);
    now.set(TimeUnit.SECONDS.toNanos(600));

    UserEntry entry = directory.byId(ONE).orElseThrow();

    assertThat(entry.cacheTtl()).isEqualTo(Duration.ofSeconds(300));
    assertThat(entry.aliases()).containsExactly("first@example.com");
  }

  @Test
  void aReloadStartsAFreshTtlBecauseTheDataIsFresh() {
    directory.byId(ONE);
    now.set(TimeUnit.SECONDS.toNanos(600));
    cached.reloadSessionAccount(ONE, null, false);

    assertThat(directory.byId(ONE).orElseThrow().cacheTtl()).isEqualTo(Duration.ofSeconds(900));
  }

  @Test
  void anExpiredAccountIsReadAgain() {
    directory.byId(ONE);
    now.set(TimeUnit.SECONDS.toNanos(TTL_SECONDS + 1));
    counting.reset();

    directory.byId(ONE);

    assertThat(accountReads()).isEqualTo(1);
  }

  private LdapUserDirectory directoryWithTtl(long ttlSeconds) {
    CachedDirectory uncached =
        new CachedDirectory(
            new LdapDirectory(counting.ldap(), BASE),
            TestCacheSettings.of(ttlSeconds, now::get),
            now::get,
            LdapSettings.defaults());
    return new LdapUserDirectory(
        uncached,
        new AccountResolver(uncached),
        new AuthTokenVerifier(uncached, Clock.systemUTC()),
        Clock.systemUTC());
  }

  @Test
  void aTtlOfZeroOrLessMakesEveryRequestReadTheAccountAgain() {
    for (long ttl : new long[] {0, -1}) {
      LdapUserDirectory uncached = directoryWithTtl(ttl);
      counting.reset();

      uncached.byId(ONE);
      uncached.byId(ONE);
      uncached.byIds(List.of(ONE));
      uncached.byIds(List.of(ONE));
      uncached.byEmail("one@example.com");
      uncached.byEmail("one@example.com");
      uncached.byEmail("first@example.com");

      assertThat(accountReads()).as("ttl " + ttl + " account id reads").isEqualTo(4);
      assertThat(searchesFor("one@example.com")).as("ttl " + ttl + " address reads").isEqualTo(2);
      assertThat(searchesFor("first@example.com")).isEqualTo(1);
    }
  }
}
