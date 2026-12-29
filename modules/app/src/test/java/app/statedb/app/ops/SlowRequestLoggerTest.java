package app.statedb.app.ops;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agroal.api.AgroalDataSource;
import io.agroal.api.AgroalDataSourceMetrics;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.ext.web.Router;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.jboss.logmanager.formatters.PatternFormatter;
import org.junit.jupiter.api.Test;

class SlowRequestLoggerTest {

  @Test
  void reroutedRequestLogsOnceWithOriginalPath() throws Exception {
    BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    PatternFormatter formatter = new PatternFormatter("%s");
    Handler capture =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            lines.add(formatter.format(record));
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Logger category = Logger.getLogger("slow-request");
    category.addHandler(capture);
    Vertx vertx = Vertx.vertx();
    try (HttpClient client = HttpClient.newHttpClient()) {
      SlowRequestLogger logger = new SlowRequestLogger();
      logger.dataSource = idleDataSource();
      logger.threshold = Duration.ZERO;
      Router router = Router.router(vertx);
      logger.init(router);
      router.route("/stacks").handler(rc -> rc.reroute("/index.html"));
      router.route("/index.html").handler(rc -> rc.response().end());
      HttpServer server =
          vertx
              .createHttpServer()
              .requestHandler(router)
              .listen(0, "127.0.0.1")
              .toCompletionStage()
              .toCompletableFuture()
              .get(10, TimeUnit.SECONDS);

      client.send(
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.actualPort() + "/stacks"))
              .build(),
          HttpResponse.BodyHandlers.discarding());

      String line = lines.poll(10, TimeUnit.SECONDS);
      assertNotNull(line);
      assertTrue(line.contains(" path=/stacks "), line);
      assertNull(lines.poll(200, TimeUnit.MILLISECONDS));
    } finally {
      category.removeHandler(capture);
      vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
  }

  private static AgroalDataSource idleDataSource() {
    AgroalDataSourceMetrics metrics =
        stub(
            AgroalDataSourceMetrics.class,
            method -> method.equals("blockingTimeMax") ? Duration.ZERO : 0L);
    return stub(AgroalDataSource.class, method -> metrics);
  }

  private static <T> T stub(Class<T> type, Function<String, Object> result) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, args) -> result.apply(method.getName())));
  }
}
