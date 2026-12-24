package com.zextras.carbonio.user_management.ldap;

import static com.zextras.carbonio.user_management.testsupport.ZimbraLdap.BASE;
import static org.assertj.core.api.Assertions.assertThat;

import com.zextras.carbonio.user_management.auth.AuthTokenVerifier;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import com.zextras.carbonio.user_management.service.UserDirectory.UserEntry;
import com.zextras.carbonio.user_management.testsupport.CountingLdap;
import com.zextras.carbonio.user_management.testsupport.FakeTime;
import com.zextras.carbonio.user_management.testsupport.ZimbraLdap;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class CachedAccountsTest {

  private static final String DOMAIN_ID = "d0000000-0000-0000-0000-000000000001";
  private static final String ALIAS_DOMAIN_ID = "d0000000-0000-0000-0000-000000000002";
  private static final String ONE = "a0000000-0000-0000-0000-000000000001";
  private static final String TWO = "a0000000-0000-0000-0000-000000000002";
  private static final String THREE = "a0000000-0000-0000-0000-000000000003";
  private static final long TTL_SECONDS = 900;

  @RegisterExtension
  final ZimbraLdap zimbra =
      ZimbraLdap.standard("zimbraDefaultDomainName: example.com");
  private CountingLdap counting;
  private final FakeTime time = new FakeTime();
  private CachedDirectory cached;
  private LdapUserDirectory directory;

  @BeforeEach
  void setUp() throws Exception {
    zimbra.domain("example.com", DOMAIN_ID);
    zimbra.domain(
        "alias.example",
        ALIAS_DOMAIN_ID,
        "zimbraDomainType: alias",
        "zimbraDomainAliasTargetId: " + DOMAIN_ID);
    zimbra.cos("default", "cos-1");
    zimbra.account(
        "one",
        ONE,
        "zimbraMailDeliveryAddress: one@example.com",
        "zimbraMailAlias: first@example.com");
    zimbra.account(
        "two",
        TWO,
        "zimbraMailDeliveryAddress: two@example.com",
        "zimbraOldMailAddress: older@example.com");
    zimbra.account(
        "three", THREE, "zimbraMailDeliveryAddress: three@example.com", "displayName: Three");
    counting = zimbra.counting();
    cached =
        new CachedDirectory(
            new LdapDirectory(counting.ldap(), BASE),
            TestCacheSettings.of(TTL_SECONDS, time.ticker()),
            time.ticker(),
            LdapSettings.defaults());
    directory =
        new LdapUserDirectory(
            cached,
            new AccountResolver(cached),
            new AuthTokenVerifier(cached, Clock.systemUTC()),
            Clock.systemUTC());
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
    time.setNanos(TimeUnit.SECONDS.toNanos(600));

    UserEntry entry = directory.byId(ONE).orElseThrow();

    assertThat(entry.cacheTtl()).isEqualTo(Duration.ofSeconds(300));
    assertThat(entry.aliases()).containsExactly("first@example.com");
  }

  @Test
  void aReloadStartsAFreshTtlBecauseTheDataIsFresh() {
    directory.byId(ONE);
    time.setNanos(TimeUnit.SECONDS.toNanos(600));
    cached.reloadSessionAccount(ONE);

    assertThat(directory.byId(ONE).orElseThrow().cacheTtl()).isEqualTo(Duration.ofSeconds(900));
  }

  @Test
  void anExpiredAccountIsReadAgain() {
    directory.byId(ONE);
    time.setNanos(TimeUnit.SECONDS.toNanos(TTL_SECONDS + 1));
    counting.reset();

    directory.byId(ONE);

    assertThat(accountReads()).isEqualTo(1);
  }

  private LdapUserDirectory directoryWithTtl(long ttlSeconds) {
    CachedDirectory uncached =
        new CachedDirectory(
            new LdapDirectory(counting.ldap(), BASE),
            TestCacheSettings.of(ttlSeconds, time.ticker()),
            time.ticker(),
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
