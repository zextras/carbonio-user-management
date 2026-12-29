// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.user_management.rest;

import com.zextras.carbonio.quarkus.extensions.metrics.core.UnexpectedExceptions;
import io.micrometer.core.instrument.MeterRegistry;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.impl.HttpServerRequestInternal;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import java.util.Set;
import org.jboss.resteasy.reactive.server.core.CurrentRequestManager;
import org.jboss.resteasy.reactive.server.core.ResteasyReactiveRequestContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** More specific mappers (Jackson, validation, security) still win over this Throwable mapper. */
@Provider
public class UnexpectedExceptionMapper implements ExceptionMapper<Throwable> {

  private static final Logger logger = LoggerFactory.getLogger(UnexpectedExceptionMapper.class);

  private static final String URL_PATH_TEMPLATE = "UrlPathTemplate";

  private static final String UNKNOWN = "UNKNOWN";

  private static final Set<String> METHODS =
      Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

  @Inject MeterRegistry registry;

  @Override
  public Response toResponse(Throwable exception) {
    if (exception instanceof WebApplicationException wae) {
      return wae.getResponse();
    }

    Throwable cause = exception.getCause() == null ? exception : exception.getCause();
    logger.error("Unhandled exception while serving a request", exception);
    try {
      UnexpectedExceptions.record(registry, "rest", call(), cause);
    } catch (RuntimeException e) {
      logger.warn("Unable to count an unexpected exception", e);
    }
    return Response.serverError().build();
  }

  HttpServerRequest currentRequest() {
    ResteasyReactiveRequestContext context = CurrentRequestManager.get();
    return context == null ? null : context.unwrap(HttpServerRequest.class);
  }

  String call() {
    if (!(currentRequest() instanceof HttpServerRequestInternal internal)) {
      return UNKNOWN;
    }
    HttpServerRequest request = internal;
    String method = request.method().name();
    Object template = internal.context().getLocal(URL_PATH_TEMPLATE);
    if (!METHODS.contains(method) || !(template instanceof String path) || path.isBlank()) {
      return UNKNOWN;
    }
    String normalized = path.startsWith("/") ? path : "/" + path;
    if (normalized.length() > 1 && normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    return method + " " + normalized;
  }
}
