package com.zextras.carbonio.user_management.ldap;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
}
