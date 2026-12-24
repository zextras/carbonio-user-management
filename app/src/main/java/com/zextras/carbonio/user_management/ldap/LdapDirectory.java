package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPInterface;
import com.unboundid.ldap.sdk.LDAPSearchException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchScope;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraObjectClasses;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.IDN;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

@ApplicationScoped
public class LdapDirectory {

  static final String CONFIG_DN = "cn=config,cn=zimbra";
  static final List<String> CONFIG_ATTRIBUTES =
      List.of(
          ZimbraAttributes.DEFAULT_DOMAIN_NAME,
          ZimbraAttributes.LOCALE,
          ZimbraAttributes.PUBLIC_SERVICE_HOSTNAME,
          ZimbraAttributes.PUBLIC_SERVICE_PROTOCOL,
          ZimbraAttributes.AUTH_TOKEN_KEY,
          ZimbraAttributes.EPHEMERAL_BACKEND_URL,
          ZimbraAttributes.SSDB_RESOURCE_POOL_SIZE,
          ZimbraAttributes.SSDB_RESOURCE_POOL_TIMEOUT);
  static final List<String> DOMAIN_ATTRIBUTES =
      List.of(
          ZimbraAttributes.ID,
          ZimbraAttributes.DOMAIN_NAME,
          ZimbraAttributes.DOMAIN_TYPE,
          ZimbraAttributes.DOMAIN_ALIAS_TARGET_ID,
          ZimbraAttributes.DOMAIN_DEFAULT_COS_ID,
          ZimbraAttributes.DOMAIN_DEFAULT_EXTERNAL_COS_ID,
          ZimbraAttributes.PUBLIC_SERVICE_HOSTNAME,
          ZimbraAttributes.PUBLIC_SERVICE_PROTOCOL,
          ZimbraAttributes.LOCALE);
  static final List<String> SERVER_ATTRIBUTES = List.of(ZimbraAttributes.LOCALE);
  public static final List<String> ACCOUNT_INFO_ATTRIBUTES =
      List.of(
          ZimbraAttributes.ID,
          ZimbraAttributes.MAIL_DELIVERY_ADDRESS,
          ZimbraAttributes.DISPLAY_NAME,
          ZimbraAttributes.ACCOUNT_STATUS,
          ZimbraAttributes.IS_EXTERNAL_VIRTUAL_ACCOUNT,
          ZimbraAttributes.COS_ID,
          ZimbraAttributes.IS_ADMIN_ACCOUNT,
          ZimbraAttributes.MAIL_ALIAS,
          ZimbraAttributes.OLD_MAIL_ADDRESS);
  public static final List<String> ACCOUNT_MYSELF_ATTRIBUTES =
      concat(
          ACCOUNT_INFO_ATTRIBUTES,
          List.of(
              ZimbraAttributes.PREF_LOCALE, ZimbraAttributes.LOCALE, ZimbraAttributes.MAIL_HOST),
          UserMapper.SETTING_ATTRIBUTES);
  public static final List<String> ACCOUNT_TOKEN_ATTRIBUTES =
      List.of(ZimbraAttributes.AUTH_TOKENS, ZimbraObjectClasses.OBJECT_CLASS);
  public static final List<String> ACCOUNT_SESSION_ATTRIBUTES =
      concat(ACCOUNT_MYSELF_ATTRIBUTES, ACCOUNT_TOKEN_ATTRIBUTES);
  public static final List<String> ACCOUNT_ATTRIBUTES =
      concat(ACCOUNT_INFO_ATTRIBUTES, ACCOUNT_SESSION_ATTRIBUTES);
  static final List<String> COS_ATTRIBUTES =
      concat(
          List.of(ZimbraAttributes.ID, ZimbraAttributes.PREF_LOCALE, ZimbraAttributes.LOCALE),
          UserMapper.SETTING_ATTRIBUTES);

  private final LDAPInterface ldap;
  private final LDAPInterface master;
  private final String baseDn;

  @Inject
  public LdapDirectory(
      LDAPConnectionPool pool,
      @LdapMaster LDAPConnectionPool master,
      ApplicationConfigService configService) {
    this(pool, master, configService.get(ApplicationConfig.LDAP_BASE_DN).orElse(""));
  }

  public LdapDirectory(LDAPInterface ldap, String baseDn) {
    this(ldap, ldap, baseDn);
  }

  public LdapDirectory(LDAPInterface ldap, LDAPInterface master, String baseDn) {
    this.ldap = ldap;
    this.master = master;
    this.baseDn = baseDn;
  }

  public Optional<Entry> accountById(String id) {
    return accountById(ldap, id);
  }

  public Optional<Entry> accountByIdFromMaster(String id) {
    return accountById(master, id);
  }

  private Optional<Entry> accountById(LDAPInterface source, String id) {
    return searchOne(
        source,
        Filter.createANDFilter(
            Filter.createEqualityFilter(ZimbraAttributes.ID, id), accountClass()),
        ACCOUNT_ATTRIBUTES,
        "account " + id);
  }

  public List<Entry> accountsByIds(Collection<String> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    Filter anyId =
        Filter.createORFilter(
            ids.stream().map(id -> Filter.createEqualityFilter(ZimbraAttributes.ID, id)).toList());
    List<Entry> entries =
        search(
            ldap,
            Filter.createANDFilter(anyId, accountClass()),
            ACCOUNT_ATTRIBUTES,
            ids.size(),
            "accounts by ids");
    Set<String> returned = new HashSet<>();
    for (Entry entry : entries) {
      if (!returned.add(entry.getAttributeValue(ZimbraAttributes.ID))) {
        throw new AmbiguousMatchException(
            "More than one entry has the same " + ZimbraAttributes.ID + " in accounts by ids");
      }
    }
    return entries;
  }

  public Optional<Entry> domainByName(String name) {
    String ascii = toAsciiDomain(name);
    return searchOne(
        Filter.createANDFilter(
            Filter.createEqualityFilter(ZimbraAttributes.DOMAIN_NAME, ascii),
            Filter.createEqualityFilter(
                ZimbraObjectClasses.OBJECT_CLASS, ZimbraObjectClasses.DOMAIN)),
        DOMAIN_ATTRIBUTES,
        "domain " + ascii);
  }

  public Optional<Entry> domainById(String id) {
    return searchOne(
        Filter.createANDFilter(
            Filter.createEqualityFilter(ZimbraAttributes.ID, id),
            Filter.createEqualityFilter(
                ZimbraObjectClasses.OBJECT_CLASS, ZimbraObjectClasses.DOMAIN)),
        DOMAIN_ATTRIBUTES,
        "domain " + id);
  }

  public Optional<Entry> cosById(String id) {
    return searchOne(
        Filter.createANDFilter(
            Filter.createEqualityFilter(ZimbraAttributes.ID, id),
            Filter.createEqualityFilter(ZimbraObjectClasses.OBJECT_CLASS, ZimbraObjectClasses.COS)),
        COS_ATTRIBUTES,
        "cos " + id);
  }

  public Optional<Entry> cosByName(String name) {
    return searchOne(
        Filter.createANDFilter(
            Filter.createEqualityFilter(ZimbraAttributes.COMMON_NAME, name),
            Filter.createEqualityFilter(ZimbraObjectClasses.OBJECT_CLASS, ZimbraObjectClasses.COS)),
        COS_ATTRIBUTES,
        "cos " + name);
  }

  public Optional<Entry> serverByName(String name) {
    return searchOne(
        Filter.createANDFilter(
            Filter.createEqualityFilter(ZimbraAttributes.COMMON_NAME, name),
            Filter.createEqualityFilter(
                ZimbraObjectClasses.OBJECT_CLASS, ZimbraObjectClasses.SERVER)),
        SERVER_ATTRIBUTES,
        "server " + name);
  }

  public Entry config() {
    return entryByDn(CONFIG_DN, CONFIG_ATTRIBUTES)
        .orElseThrow(() -> new DirectoryException("Global config entry not found", null));
  }

  Optional<Entry> accountByAddress(String address) {
    Filter byAddress =
        Filter.createORFilter(
            Filter.createEqualityFilter(ZimbraAttributes.MAIL_DELIVERY_ADDRESS, address),
            Filter.createEqualityFilter(ZimbraAttributes.MAIL_ALIAS, address),
            Filter.createEqualityFilter(ZimbraAttributes.OLD_MAIL_ADDRESS, address));
    return searchOne(
        ldap,
        Filter.createANDFilter(byAddress, accountClass()),
        ACCOUNT_ATTRIBUTES,
        "account by address");
  }

  static String toAsciiDomain(String domain) {
    try {
      return IDN.toASCII(domain);
    } catch (IllegalArgumentException e) {
      return domain;
    }
  }

  private static Filter accountClass() {
    return Filter.createEqualityFilter(
        ZimbraObjectClasses.OBJECT_CLASS, ZimbraObjectClasses.ACCOUNT);
  }

  private Optional<Entry> entryByDn(String dn, List<String> attributes) {
    try {
      return Optional.ofNullable(
          execute(ldap, source -> source.getEntry(dn, attributes.toArray(String[]::new))));
    } catch (LDAPException e) {
      throw failure("LDAP read failed for " + dn, e);
    }
  }

  private Optional<Entry> searchOne(Filter filter, List<String> attributes, String what) {
    return searchOne(ldap, filter, attributes, what);
  }

  private Optional<Entry> searchOne(
      LDAPInterface source, Filter filter, List<String> attributes, String what) {
    List<Entry> entries = search(source, filter, attributes, 2, what);
    if (entries.size() > 1) {
      throw new AmbiguousMatchException("More than one entry matches " + what);
    }
    return entries.stream().findFirst();
  }

  private List<Entry> search(
      LDAPInterface source, Filter filter, List<String> attributes, int sizeLimit, String what) {
    try {
      SearchRequest request =
          new SearchRequest(baseDn, SearchScope.SUB, filter, attributes.toArray(String[]::new));
      request.setSizeLimit(sizeLimit);
      return execute(source, connection -> connection.search(request)).getSearchEntries().stream()
          .map(Entry.class::cast)
          .toList();
    } catch (LDAPSearchException e) {
      if (e.getResultCode() == ResultCode.SIZE_LIMIT_EXCEEDED) {
        throw new AmbiguousMatchException("More than " + sizeLimit + " entries match " + what);
      }
      throw failure("LDAP search failed: " + what, e);
    } catch (LDAPException e) {
      throw failure("LDAP search failed: " + what, e);
    }
  }

  @FunctionalInterface
  interface Operation<T> {
    T run(LDAPInterface ldap) throws LDAPException;
  }

  // mailbox ZLdapContext also drops a timed-out connection, but replaces it synchronously
  static <T> T execute(LDAPInterface source, Operation<T> operation) throws LDAPException {
    if (!(source instanceof LDAPConnectionPool pool)) {
      return operation.run(source);
    }
    LDAPConnection connection = pool.getConnection();
    boolean retried = false;
    while (true) {
      try {
        T result = operation.run(connection);
        pool.releaseConnection(connection);
        return result;
      } catch (LDAPException e) {
        ResultCode code = e.getResultCode();
        if (ConnectionLossHealthCheck.isLost(code) && !retried) {
          retried = true;
          connection = pool.replaceDefunctConnection(connection);
        } else if (code == ResultCode.TIMEOUT) {
          pool.discardConnection(connection);
          throw e;
        } else if (ConnectionLossHealthCheck.isLost(code)) {
          pool.releaseDefunctConnection(connection);
          throw e;
        } else {
          pool.releaseConnection(connection);
          throw e;
        }
      } catch (RuntimeException | Error e) {
        pool.releaseDefunctConnection(connection);
        throw e;
      }
    }
  }

  private static DirectoryException failure(String message, LDAPException e) {
    LDAPException redacted = new LDAPException(e.getResultCode(), e.getResultCode().getName());
    redacted.setStackTrace(e.getStackTrace());
    return new DirectoryException(message, redacted);
  }

  @SafeVarargs
  static List<String> concat(List<String>... lists) {
    return Stream.of(lists).flatMap(List::stream).distinct().toList();
  }
}
