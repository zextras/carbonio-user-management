package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.zextras.carbonio.user_management.cache.TestCacheSettings;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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
        now::get);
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
    assertThat(directory.reloadConfig().getAttributeValue("zimbraLocale")).isEqualTo("es");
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
    directory.reloadConfig();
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
}
