package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPInterface;
import com.unboundid.ldap.sdk.ResultCode;
import com.zextras.carbonio.quarkus.extensions.bootstrap.ApplicationConfigService;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ApplicationConfig;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraObjectClasses;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@ApplicationScoped
public class LdapAccessCheck {

  static final String DEFAULT_COS_DN =
      "cn=" + ZimbraObjectClasses.DEFAULT_COS_NAME + ",cn=cos,cn=zimbra";

  private static final Logger logger = LoggerFactory.getLogger(LdapAccessCheck.class);

  private final LDAPInterface ldap;
  private final LDAPInterface master;
  private final String bindDn;

  @Inject
  public LdapAccessCheck(
      LDAPConnectionPool pool,
      @LdapMaster LDAPConnectionPool master,
      ApplicationConfigService configService) {
    this(pool, master, configService.get(ApplicationConfig.LDAP_USERNAME).orElse(""));
  }

  public LdapAccessCheck(LDAPInterface ldap, String bindDn) {
    this(ldap, ldap, bindDn);
  }

  public LdapAccessCheck(LDAPInterface ldap, LDAPInterface master, String bindDn) {
    this.ldap = ldap;
    this.master = master;
    this.bindDn = bindDn;
  }

  void onStart(@Observes @Priority(Interceptor.Priority.APPLICATION) StartupEvent event) {
    try {
      verify();
    } catch (IllegalStateException e) {
      logger.error(e.getMessage());
      throw e;
    }
  }

  public void verify() {
    verify(new Source(ldap, "LDAP", "the LDAP server", false));
    if (master != ldap) {
      try {
        verify(new Source(master, "LDAP master", "the LDAP master", true));
      } catch (MasterUnreachableException e) {
        logger.error(
            "The LDAP master is unreachable at startup ({}): starting on ldap_url, registration"
                + " reloads fail with 424 until the master answers",
            ((LDAPException) e.getCause()).getResultCode().getName());
      }
    }
  }

  private record Source(LDAPInterface ldap, String name, String subject, boolean mayBeDown) {}

  // mailbox starts on the replica when the master is down (UBIDLdapPoolConfig), but never retries it
  private static final class MasterUnreachableException extends RuntimeException {
    MasterUnreachableException(LDAPException cause) {
      super(cause);
    }
  }

  private void verify(Source source) {
    requireReadable(source, LdapDirectory.CONFIG_DN, ZimbraAttributes.AUTH_TOKEN_KEY);
    requireReadable(source, DEFAULT_COS_DN, ZimbraAttributes.ID);
  }

  private void requireReadable(Source source, String dn, String attribute) {
    Entry entry;
    try {
      entry = source.ldap().getEntry(dn, attribute);
    } catch (LDAPException e) {
      if (e.getResultCode() == ResultCode.INVALID_CREDENTIALS) {
        throw new IllegalStateException(
            source.name()
                + " rejected the password of "
                + bindDn
                + ": run /usr/libexec/carbonio-user-management/ldap-credentials as root",
            e);
      }
      if (source.mayBeDown()
          && (ConnectionLossHealthCheck.isLost(e.getResultCode())
              || e.getResultCode() == ResultCode.TIMEOUT)) {
        throw new MasterUnreachableException(e);
      }
      throw new IllegalStateException(
          "Cannot read " + dn + " from " + source.name() + " as " + bindDn + ": " + e.getMessage(),
          e);
    }
    if (entry == null || !entry.hasAttribute(attribute)) {
      throw new IllegalStateException(
          bindDn
              + " cannot read "
              + attribute
              + " of "
              + dn
              + ": "
              + source.subject()
              + " lacks the carbonio-user-management access rules of"
              + " carbonio-directory-server");
    }
  }
}
