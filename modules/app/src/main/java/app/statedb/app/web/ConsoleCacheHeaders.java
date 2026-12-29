package app.statedb.app.web;

import io.vertx.core.http.Cookie;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Keeps a browser from reusing console files that change between releases.
 *
 * <p>Quarkus serves every static file, the HTML shell and its rerouted deep links included, as
 * {@code public, immutable, max-age=86400}, so a tab can mix two releases for a day. Only files
 * whose name carries a content hash keep that header; the rest are sent {@code no-store} with no
 * validators, because {@code Last-Modified} follows process start and a 304 could otherwise vouch
 * for another release's copy after a rollback or from another pod.
 *
 * <p>Browsers that cached pre-0.3.0 HTML shells never revalidate those URLs for 24 hours, so {@code
 * Clear-Site-Data: "cache"} is sent once for uncached HTML shells and browser auth routes lacking
 * the {@code state-db-shell} marker cookie, and on console XHR requests missing {@code
 * X-StateDB-Console}.
 */
@ApplicationScoped
public class ConsoleCacheHeaders {

  private static final Pattern HASHED_NAME = Pattern.compile("-[a-z0-9]{8,}\\.[a-z0-9]+$");
  private static final String SHELL_COOKIE = "state-db-shell";
  private static final String SHELL_COOKIE_VALUE = "1";
  private static final int SHELL_COOKIE_MAX_AGE_SECONDS = 365 * 24 * 60 * 60;
  private static final String CONSOLE_HEADER = "X-StateDB-Console";
  private static final String CLEAR_SITE_DATA = "Clear-Site-Data";
  private static final String CLEAR_CACHE = "\"cache\"";

  void init(@Observes Router router) {
    router.route().order(Integer.MIN_VALUE).handler(this::handle);
  }

  private void handle(RoutingContext rc) {
    String path = rc.normalizedPath();
    if (path.equals("/api") || path.startsWith("/api/")) {
      boolean isConsoleFetch =
          "XMLHttpRequest".equalsIgnoreCase(rc.request().getHeader("X-Requested-With"));
      boolean hasConsoleMarker = hasNonBlankHeader(rc, CONSOLE_HEADER);
      if ((isConsoleFetch && !hasConsoleMarker)
          || (isBrowserAuthPath(path) && !hasConsoleMarker && !hasShellCookie(rc))) {
        rc.addHeadersEndHandler(
            ignored -> rc.response().headers().set(CLEAR_SITE_DATA, CLEAR_CACHE));
      }
      rc.next();
      return;
    }

    // Vert.x clears headersEndHandlers on reroute, so register on each pass.
    if ((rc.request().method() == HttpMethod.GET || rc.request().method() == HttpMethod.HEAD)
        && !SpaRouteFilter.isServerPath(path)
        && !HASHED_NAME.matcher(path).find()) {
      // Without a validator the static handler cannot answer 304.
      rc.request().headers().remove(HttpHeaders.IF_MODIFIED_SINCE);
      rc.request().headers().remove(HttpHeaders.IF_NONE_MATCH);
      rc.addHeadersEndHandler(
          ignored -> {
            var headers = rc.response().headers();
            String cacheControl = headers.get(HttpHeaders.CACHE_CONTROL);
            if (cacheControl != null && cacheControl.contains("immutable")) {
              headers.set(HttpHeaders.CACHE_CONTROL, "no-store");
              headers.remove(HttpHeaders.LAST_MODIFIED);
              headers.remove(HttpHeaders.ETAG);
              String contentType = headers.get(HttpHeaders.CONTENT_TYPE);
              if (contentType != null
                  && contentType.toLowerCase(Locale.ROOT).startsWith("text/html")
                  && !hasShellCookie(rc)) {
                headers.set(CLEAR_SITE_DATA, CLEAR_CACHE);
                headers.add(HttpHeaders.SET_COOKIE, shellCookieHeader(isHttps(rc)));
              }
            }
          });
    }
    rc.next();
  }

  private static boolean isBrowserAuthPath(String path) {
    return path.equals("/api/auth/login")
        || path.startsWith("/api/auth/login/")
        || path.startsWith("/api/auth/flow/")
        || path.equals("/api/auth/logout")
        || path.equals("/api/auth/local")
        || path.equals("/api/auth/cli-login");
  }

  private static boolean hasNonBlankHeader(RoutingContext rc, String name) {
    String value = rc.request().getHeader(name);
    return value != null && !value.isBlank();
  }

  private static boolean hasShellCookie(RoutingContext rc) {
    Cookie cookie = rc.request().getCookie(SHELL_COOKIE);
    return cookie != null && SHELL_COOKIE_VALUE.equals(cookie.getValue());
  }

  private static boolean isHttps(RoutingContext rc) {
    return rc.request().isSSL() || "https".equalsIgnoreCase(rc.request().scheme());
  }

  private static String shellCookieHeader(boolean secure) {
    return SHELL_COOKIE
        + "="
        + SHELL_COOKIE_VALUE
        + "; Path=/; HttpOnly; SameSite=Lax; Max-Age="
        + SHELL_COOKIE_MAX_AGE_SECONDS
        + (secure ? "; Secure" : "");
  }
}
