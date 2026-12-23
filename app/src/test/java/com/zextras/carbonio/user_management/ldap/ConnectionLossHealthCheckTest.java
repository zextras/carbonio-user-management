package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConnectionLossHealthCheckTest {

  private final ConnectionLossHealthCheck check = new ConnectionLossHealthCheck(10_000);

  @Test
  void aLostConnectionIsReportedAsInvalid() {
    for (ResultCode code :
        List.of(
            ResultCode.SERVER_DOWN,
            ResultCode.CONNECT_ERROR,
            ResultCode.LOCAL_ERROR,
            ResultCode.DECODING_ERROR,
            ResultCode.ENCODING_ERROR,
            ResultCode.PROTOCOL_ERROR)) {
      LDAPException failure = new LDAPException(code);
      assertThatThrownBy(() -> check.ensureConnectionValidAfterException(null, failure))
          .isSameAs(failure);
    }
  }

  @Test
  void aSlowOrOverloadedServerDoesNotInvalidateTheConnection() {
    for (ResultCode code :
        List.of(
            ResultCode.TIMEOUT,
            ResultCode.BUSY,
            ResultCode.UNAVAILABLE,
            ResultCode.OTHER,
            ResultCode.OPERATIONS_ERROR)) {
      assertThatCode(() -> check.ensureConnectionValidAfterException(null, new LDAPException(code)))
          .doesNotThrowAnyException();
    }
  }

  @Test
  void aRootDseReadSlowerThanTheLimitReplacesTheConnectionAsAHalfOpenOne() throws Exception {
    InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("dc=root");
    config.setSchema(null);
    config.addInMemoryOperationInterceptor(
        new InMemoryOperationInterceptor() {
          @Override
          public void processSearchRequest(InMemoryInterceptedSearchRequest request) {
            try {
              Thread.sleep(700);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        });
    InMemoryDirectoryServer server = new InMemoryDirectoryServer(config);
    server.startListening();
    try (LDAPConnection connection = server.getConnection()) {
      assertThatCode(
              () ->
                  new ConnectionLossHealthCheck(5_000)
                      .ensureConnectionValidForContinuedUse(connection))
          .doesNotThrowAnyException();
      assertThatThrownBy(
              () ->
                  new ConnectionLossHealthCheck(200)
                      .ensureConnectionValidForContinuedUse(connection))
          .isInstanceOfSatisfying(
              LDAPException.class,
              e -> assertThat(e.getResultCode()).isEqualTo(ResultCode.SERVER_DOWN));
    } finally {
      server.shutDown(true);
    }
  }
}
