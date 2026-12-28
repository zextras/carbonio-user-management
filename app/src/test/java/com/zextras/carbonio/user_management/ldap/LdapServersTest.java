package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.sdk.FailoverServerSet;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.ServerSet;
import com.unboundid.ldap.sdk.SingleServerSet;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class LdapServersTest {

  @ParameterizedTest
  @CsvSource({
    "ldap://ldap.example.com:389, ldap.example.com, 389, false",
    "ldap://ldap.example.com, ldap.example.com, 389, false",
    "ldaps://ldap.example.com, ldap.example.com, 636, true"
  })
  void aSingleUrlGivesOneServerWithItsPortAndTls(String url, String host, int port, boolean tls) {
    ServerSet set = LdapServers.from(url);

    assertThat(set).isInstanceOf(SingleServerSet.class);
    SingleServerSet single = (SingleServerSet) set;
    assertThat(single.getAddress()).isEqualTo(host);
    assertThat(single.getPort()).isEqualTo(port);
    if (tls) {
      assertThat(single.getSocketFactory()).isInstanceOf(SSLSocketFactory.class);
    } else {
      assertThat(single.getSocketFactory()).isEqualTo(SocketFactory.getDefault());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ldap://a.example.com:389 ldap://b.example.com:1389",
        "ldap://a.example.com:389,ldap://b.example.com:1389",
        "  ldap://a.example.com:389   ldap://b.example.com:1389  "
      })
  void severalUrlsFailOverInOrder(String urls) {
    ServerSet set = LdapServers.from(urls);

    assertThat(set).isInstanceOf(FailoverServerSet.class);
    assertThat(((FailoverServerSet) set).reOrderOnFailover()).isTrue();
    ServerSet[] servers = ((FailoverServerSet) set).getServerSets();
    assertThat(servers).hasSize(2);
    assertThat(((SingleServerSet) servers[0]).getAddress()).isEqualTo("a.example.com");
    assertThat(((SingleServerSet) servers[1]).getAddress()).isEqualTo("b.example.com");
    assertThat(((SingleServerSet) servers[1]).getPort()).isEqualTo(1389);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "   ",
        "http://ldap.example.com",
        "ldap://",
        "not a url",
        "ldap://a.example.com ldaps://b.example.com"
      })
  void rejectsInvalidInput(String urls) {
    assertThatThrownBy(() -> LdapServers.from(urls)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void detectsLdapsFromTheFirstUrl() {
    assertThat(LdapServers.isLdaps("ldaps://a.example.com:636 ldaps://b.example.com")).isTrue();
    assertThat(LdapServers.isLdaps("ldap://a.example.com,ldap://b.example.com")).isFalse();
  }

  private static InetAddress[] addresses(String... ips) {
    try {
      InetAddress[] result = new InetAddress[ips.length];
      for (int i = 0; i < ips.length; i++) {
        result[i] = InetAddress.getByName(ips[i]);
      }
      return result;
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }

  private static ServerSet from(String urls, Function<String, InetAddress[]> resolver) {
    return LdapServers.from(urls, new LDAPConnectionOptions(), resolver);
  }

  record Expansion(String urls, Function<String, InetAddress[]> resolver, List<String> servers) {
    @Override
    public String toString() {
      return urls + " -> " + servers;
    }
  }

  static Stream<Expansion> hostsThatCannotExpand() {
    return Stream.of(
        new Expansion(
            "ldap://ldap.example.com", host -> addresses("10.0.0.1"), List.of("ldap.example.com")),
        new Expansion(
            "ldap://ldap.example.com", host -> new InetAddress[0], List.of("ldap.example.com")),
        new Expansion(
            "ldap://ldap.example.com",
            host -> addresses("10.0.0.1", "10.0.0.1"),
            List.of("ldap.example.com")),
        new Expansion(
            "ldap://a.example.com ldap://a.example.com",
            host -> addresses("10.0.0.1"),
            List.of("a.example.com")));
  }

  @ParameterizedTest
  @MethodSource("hostsThatCannotExpand")
  void aHostThatCannotExpandStaysOneNamedServer(Expansion expansion) {
    ServerSet set = from(expansion.urls(), expansion.resolver());

    assertThat(set).isInstanceOf(SingleServerSet.class);
    assertThat(((SingleServerSet) set).getAddress()).isEqualTo(expansion.servers().getFirst());
  }

  static Stream<Expansion> multiAddressHosts() {
    return Stream.of(
        new Expansion(
            "ldap://ldap.example.com:1389",
            host -> addresses("10.0.0.2", "10.0.0.1", "10.0.0.2"),
            List.of("10.0.0.2:1389", "10.0.0.1:1389")),
        new Expansion(
            "ldap://a.example.com ldap://b.example.com",
            host ->
                host.startsWith("a") ? addresses("10.0.0.1", "10.0.0.3") : addresses("10.0.0.2"),
            List.of("10.0.0.1:389", "10.0.0.3:389", "b.example.com:389")));
  }

  @ParameterizedTest
  @MethodSource("multiAddressHosts")
  void multiAddressHostsAreExpandedInDnsOrder(Expansion expansion) {
    ServerSet set = from(expansion.urls(), expansion.resolver());

    assertThat(set).isInstanceOf(FailoverServerSet.class);
    assertThat(
            Stream.of(((FailoverServerSet) set).getServerSets())
                .map(SingleServerSet.class::cast)
                .map(server -> server.getAddress() + ":" + server.getPort()))
        .containsExactlyElementsOf(expansion.servers());
  }
}
