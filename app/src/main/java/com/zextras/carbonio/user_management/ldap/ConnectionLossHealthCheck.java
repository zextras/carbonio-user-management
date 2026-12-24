package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.GetEntryLDAPConnectionPoolHealthCheck;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionPoolHealthCheck;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import java.util.Set;

public class ConnectionLossHealthCheck extends LDAPConnectionPoolHealthCheck {

  private static final Set<ResultCode> LOST =
      Set.of(
          ResultCode.SERVER_DOWN,
          ResultCode.CONNECT_ERROR,
          ResultCode.LOCAL_ERROR,
          ResultCode.DECODING_ERROR,
          ResultCode.ENCODING_ERROR,
          ResultCode.PROTOCOL_ERROR);

  static boolean isLost(ResultCode code) {
    return LOST.contains(code);
  }

  private final GetEntryLDAPConnectionPoolHealthCheck rootDseCheck;
  private final long maxResponseTimeMillis;

  public ConnectionLossHealthCheck(long maxResponseTimeMillis) {
    this.maxResponseTimeMillis = maxResponseTimeMillis;
    this.rootDseCheck =
        new GetEntryLDAPConnectionPoolHealthCheck(
            null, maxResponseTimeMillis, false, false, false, true, false);
  }

  long maxResponseTimeMillis() {
    return maxResponseTimeMillis;
  }

  @Override
  public void ensureConnectionValidForContinuedUse(LDAPConnection connection) throws LDAPException {
    rootDseCheck.ensureConnectionValidForContinuedUse(connection);
  }

  @Override
  public void ensureConnectionValidAfterException(
      LDAPConnection connection, LDAPException exception) throws LDAPException {
    if (isLost(exception.getResultCode())) {
      throw exception;
    }
  }
}
