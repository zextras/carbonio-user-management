package com.zextras.carbonio.user_management.ldap;

public class AmbiguousMatchException extends RuntimeException {

  public AmbiguousMatchException(String message) {
    super(message);
  }
}
