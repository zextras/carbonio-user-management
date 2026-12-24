package com.zextras.carbonio.user_management.ldap;

import com.unboundid.ldap.sdk.Entry;
import com.zextras.carbonio.user_management.UserManagementServiceConfig.ZimbraAttributes;
import java.util.Optional;
import java.util.function.Supplier;

public record ResolvedAccount(
    CompactAccount account,
    Optional<Entry> domain,
    Optional<Entry> cos,
    Supplier<Entry> configSource) {

  public Entry config() {
    return configSource.get();
  }

  public String id() {
    return account.id();
  }

  public String name() {
    return account.name();
  }

  public String domainName() {
    return account.domainName();
  }

  public Optional<String> domainId() {
    return domain.map(d -> d.getAttributeValue(ZimbraAttributes.ID));
  }

  public String cosId() {
    String explicit = account.cosId();
    if (explicit != null) {
      return explicit;
    }
    return cos.map(c -> c.getAttributeValue(ZimbraAttributes.ID)).orElse(null);
  }

  public boolean isExternalVirtual() {
    return account.externalVirtual();
  }

  public boolean isGlobalAdmin() {
    return account.globalAdmin();
  }

  public String accountOrCos(String own, String attribute) {
    if (own != null) {
      return own;
    }
    return cos.map(c -> c.getAttributeValue(attribute)).orElse(null);
  }
}
