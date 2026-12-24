package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.FailoverServerSet;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPURL;
import com.unboundid.ldap.sdk.ServerSet;
import com.unboundid.ldap.sdk.SingleServerSet;
import com.unboundid.util.ssl.JVMDefaultTrustManager;
import com.unboundid.util.ssl.SSLUtil;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.net.SocketFactory;
import javax.net.ssl.SSLContext;

public final class LdapServers {

  private static final String LDAP = "ldap";
  private static final String LDAPS = "ldaps";

  private LdapServers() {}

  public static ServerSet from(String urls) {
    return from(urls, new LDAPConnectionOptions());
  }

  public static ServerSet from(String urls, LDAPConnectionOptions options) {
    return from(urls, options, LdapServers::resolve);
  }

  static ServerSet from(
      String urls, LDAPConnectionOptions options, Function<String, InetAddress[]> resolver) {
    if (urls == null || urls.isBlank()) {
      throw new IllegalArgumentException("No LDAP URL configured");
    }
    List<LDAPURL> parsed =
        Arrays.stream(urls.trim().split("[\\s,]+")).map(LdapServers::parse).toList();

    String scheme = parsed.getFirst().getScheme();
    if (parsed.stream().anyMatch(url -> !url.getScheme().equals(scheme))) {
      throw new IllegalArgumentException("LDAP URLs mix ldap and ldaps: " + urls);
    }

    SocketFactory socketFactory = socketFactory(scheme);
    // replicates carbonio-mailbox LdapServerPool.createServerSet
    Set<Map.Entry<String, Integer>> servers = new LinkedHashSet<>();
    for (LDAPURL url : parsed) {
      Set<String> addresses = new LinkedHashSet<>();
      for (InetAddress address : resolver.apply(url.getHost())) {
        addresses.add(address.getHostAddress());
      }
      if (addresses.size() > 1) {
        addresses.forEach(address -> servers.add(Map.entry(address, url.getPort())));
      } else {
        servers.add(Map.entry(url.getHost(), url.getPort()));
      }
    }

    if (servers.size() == 1) {
      Map.Entry<String, Integer> server = servers.iterator().next();
      return new SingleServerSet(server.getKey(), server.getValue(), socketFactory, options);
    }
    String[] hosts = servers.stream().map(Map.Entry::getKey).toArray(String[]::new);
    int[] ports = servers.stream().mapToInt(Map.Entry::getValue).toArray();
    FailoverServerSet failover = new FailoverServerSet(hosts, ports, socketFactory, options);
    failover.setReOrderOnFailover(true);
    return failover;
  }

  private static InetAddress[] resolve(String host) {
    try {
      return InetAddress.getAllByName(host);
    } catch (UnknownHostException e) {
      return new InetAddress[0];
    }
  }

  private static LDAPURL parse(String url) {
    try {
      LDAPURL parsed = new LDAPURL(url);
      if (!LDAP.equals(parsed.getScheme()) && !LDAPS.equals(parsed.getScheme())) {
        throw new IllegalArgumentException("Unsupported LDAP URL scheme: " + url);
      }
      if (!parsed.hostProvided()) {
        throw new IllegalArgumentException("LDAP URL without host: " + url);
      }
      return parsed;
    } catch (LDAPException e) {
      throw new IllegalArgumentException("Invalid LDAP URL: " + url, e);
    }
  }

  public static boolean isLdaps(String urls) {
    return LDAPS.equals(parse(urls.trim().split("[\\s,]+")[0]).getScheme());
  }

  public static SSLContext sslContext() {
    try {
      return new SSLUtil(JVMDefaultTrustManager.getInstance()).createSSLContext();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Cannot create the LDAP TLS context", e);
    }
  }

  private static SocketFactory socketFactory(String scheme) {
    if (!LDAPS.equals(scheme)) {
      return SocketFactory.getDefault();
    }
    return sslContext().getSocketFactory();
  }
}
