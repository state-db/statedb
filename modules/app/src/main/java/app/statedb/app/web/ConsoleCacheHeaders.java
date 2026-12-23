package app.statedb.app.web;

import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.regex.Pattern;

/**
 * Keeps a browser from reusing console files that change between releases.
 *
 * <p>Quarkus serves every static file, the HTML shell and its rerouted deep links included, as
 * {@code public, immutable, max-age=86400}, so a tab can mix two releases for a day. Only files
 * whose name carries a content hash keep that header; the rest are sent {@code no-store} with no
 * validators, because {@code Last-Modified} follows process start and a 304 could otherwise vouch
 * for another release's copy after a rollback or from another pod.
 */
@ApplicationScoped
public class ConsoleCacheHeaders {

  private static final Pattern HASHED_NAME = Pattern.compile("-[a-z0-9]{8,}\\.[a-z0-9]+$");

  void init(@Observes Router router) {
    router.route().order(Integer.MIN_VALUE).handler(this::handle);
  }

  private void handle(RoutingContext rc) {
    if (rc.request().method() == HttpMethod.GET || rc.request().method() == HttpMethod.HEAD) {
      String path = rc.normalizedPath();
      if (!SpaRouteFilter.isServerPath(path) && !HASHED_NAME.matcher(path).find()) {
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
              }
            });
      }
    }
    rc.next();
  }
}
