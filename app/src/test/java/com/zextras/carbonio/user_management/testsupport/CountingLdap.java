// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.testsupport;

import com.unboundid.ldap.sdk.LDAPInterface;
import com.unboundid.ldap.sdk.SearchRequest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class CountingLdap {

  private final List<String> reads = Collections.synchronizedList(new ArrayList<>());
  private final LDAPInterface proxy;

  public CountingLdap(LDAPInterface delegate) {
    this.proxy =
        (LDAPInterface)
            Proxy.newProxyInstance(
                LDAPInterface.class.getClassLoader(),
                new Class<?>[] {LDAPInterface.class},
                (p, method, args) -> {
                  if (method.getName().equals("search") && args[0] instanceof SearchRequest r) {
                    reads.add(r.getFilter().toString());
                  } else if (method.getName().equals("getEntry")) {
                    reads.add(String.valueOf(args[0]));
                  }
                  try {
                    return method.invoke(delegate, args);
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });
  }

  public LDAPInterface ldap() {
    return proxy;
  }

  public List<String> reads() {
    return reads;
  }

  public long reads(String fragment) {
    synchronized (reads) {
      return reads.stream().filter(r -> r.contains(fragment)).count();
    }
  }

  public void reset() {
    reads.clear();
  }
}
