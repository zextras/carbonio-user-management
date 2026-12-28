// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldif.LDIFException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

public final class ZimbraLdap implements BeforeEachCallback, AfterEachCallback {

  public static final String BASE = "dc=root";
  public static final String ACCOUNT_ID = "11111111-2222-3333-4444-555555555555";
  public static final String KEY_HEX =
      "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
  public static final String AUTH_TOKEN_KEY = "zimbraAuthTokenKey: 0:1600000000000:" + KEY_HEX;

  @FunctionalInterface
  public interface ConfigCustomizer {
    void apply(InMemoryDirectoryServerConfig config) throws Exception;
  }

  private final boolean zimbraTree;
  private final List<String> configAttributes;
  private final List<InMemoryOperationInterceptor> interceptors = new ArrayList<>();
  private final List<ConfigCustomizer> customizers = new ArrayList<>();
  private InMemoryDirectoryServer server;

  private ZimbraLdap(boolean zimbraTree, List<String> configAttributes) {
    this.zimbraTree = zimbraTree;
    this.configAttributes = configAttributes;
  }

  /**
   * Server with {@code dc=root}, {@code cn=zimbra} and the global config entry carrying the given
   * extra attributes (full {@code "name: value"} lines).
   */
  public static ZimbraLdap standard(String... configAttributes) {
    return new ZimbraLdap(true, List.of(configAttributes));
  }

  /** Server with only the {@code dc=root} entry. */
  public static ZimbraLdap rootOnly() {
    return new ZimbraLdap(false, List.of());
  }

  public ZimbraLdap interceptor(InMemoryOperationInterceptor interceptor) {
    interceptors.add(interceptor);
    return this;
  }

  public ZimbraLdap configure(ConfigCustomizer customizer) {
    customizers.add(customizer);
    return this;
  }

  @Override
  public void beforeEach(ExtensionContext context) throws Exception {
    InMemoryDirectoryServerConfig config =
        zimbraTree
            ? new InMemoryDirectoryServerConfig(BASE, "cn=zimbra")
            : new InMemoryDirectoryServerConfig(BASE);
    config.setSchema(null);
    interceptors.forEach(config::addInMemoryOperationInterceptor);
    for (ConfigCustomizer customizer : customizers) {
      customizer.apply(config);
    }
    server = new InMemoryDirectoryServer(config);
    server.startListening();
    server.add("dn: " + BASE, "objectClass: domain", "dc: root");
    if (zimbraTree) {
      server.add("dn: cn=zimbra", "objectClass: organizationalRole", "cn: zimbra");
      List<String> lines =
          new ArrayList<>(
              List.of("dn: cn=config,cn=zimbra", "objectClass: zimbraGlobalConfig", "cn: config"));
      lines.addAll(configAttributes);
      server.add(lines.toArray(String[]::new));
    }
  }

  @Override
  public void afterEach(ExtensionContext context) {
    if (server != null) {
      server.shutDown(true);
    }
  }

  public InMemoryDirectoryServer server() {
    return server;
  }

  public int port() {
    return server.getListenPort();
  }

  public LDAPConnectionPool pool(int size) {
    try {
      return server.getConnectionPool(size);
    } catch (LDAPException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Read counter over a fresh single-connection pool. */
  public CountingLdap counting() {
    return new CountingLdap(pool(1));
  }

  /** A second read counter over its own pool, for the master handle of {@code LdapDirectory}. */
  public CountingLdap master() {
    return new CountingLdap(pool(1));
  }

  public void add(String... ldif) {
    try {
      server.add(ldif);
    } catch (LDAPException | LDIFException e) {
      throw new IllegalStateException(e);
    }
  }

  public void modify(String dn, Modification... modifications) {
    modify(dn, List.of(modifications));
  }

  public void modify(String dn, List<Modification> modifications) {
    try {
      server.modify(dn, modifications);
    } catch (LDAPException e) {
      throw new IllegalStateException(e);
    }
  }

  public void delete(String dn) {
    try {
      server.delete(dn);
    } catch (LDAPException e) {
      throw new IllegalStateException(e);
    }
  }

  public void account(String uid, String id, String... attributes) {
    add(
        entry(
            "uid=" + uid, "zimbraAccount", List.of("uid: " + uid, "zimbraId: " + id), attributes));
  }

  public void cos(String name, String id, String... attributes) {
    add(entry("cn=" + name, "zimbraCOS", List.of("cn: " + name, "zimbraId: " + id), attributes));
  }

  public void domain(String name, String id, String... attributes) {
    add(
        entry(
            "zimbraDomainName=" + name,
            "zimbraDomain",
            List.of("zimbraDomainName: " + name, "zimbraId: " + id),
            attributes));
  }

  public void server(String name, String... attributes) {
    add(entry("cn=" + name, "zimbraServer", List.of("cn: " + name), attributes));
  }

  private static String[] entry(
      String rdn, String objectClass, List<String> identity, String[] attributes) {
    List<String> lines = new ArrayList<>();
    lines.add("dn: " + rdn + "," + BASE);
    lines.add("objectClass: " + objectClass);
    lines.addAll(identity);
    lines.addAll(List.of(attributes));
    return lines.toArray(String[]::new);
  }
}
