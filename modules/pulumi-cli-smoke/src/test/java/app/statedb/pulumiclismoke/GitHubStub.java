package app.statedb.pulumiclismoke;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The GitHub REST calls the Terraform Action makes for {@code acme/infra}. */
final class GitHubStub implements AutoCloseable {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String REPO = "/repos/acme/infra/";
  private static final Pattern PULL = Pattern.compile(REPO + "pulls/(\\d+)");
  private static final Pattern COMMENTS = Pattern.compile(REPO + "issues/(\\d+)/comments");
  private static final Pattern COMMENT = Pattern.compile(REPO + "issues/comments/(\\d+)");
  // A move to this value merges the pull request instead of moving its head.
  private static final String MERGED = "merged";

  private final HttpServer server;
  private final Map<Integer, ObjectNode> pulls = new ConcurrentHashMap<>();
  // Comment id to its issue number and body.
  private final Map<Long, Map.Entry<Integer, String>> comments = new ConcurrentHashMap<>();
  private final AtomicLong ids = new AtomicLong();
  // Pull request number to the reads left before its head moves, and the head it moves to.
  private final Map<Integer, Map.Entry<Integer, String>> moves = new ConcurrentHashMap<>();

  private GitHubStub(HttpServer server) {
    this.server = server;
  }

  static GitHubStub start() {
    // Without this, a small response waits on the client's delayed ACK.
    System.setProperty("sun.net.httpserver.nodelay", "true");
    try {
      GitHubStub stub = new GitHubStub(HttpServer.create(new InetSocketAddress(0), 0));
      stub.server.createContext("/", stub::handle);
      stub.server.start();
      return stub;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  int port() {
    return server.getAddress().getPort();
  }

  /** An open pull request whose head is {@code head} in {@code headRepository}. */
  void pullRequest(int number, String head, String headRepository) {
    ObjectNode pull = JSON.createObjectNode();
    pull.put("number", number);
    pull.put("state", "open");
    pull.put("merged", false);
    pull.putObject("head").put("sha", head).putObject("repo").put("full_name", headRepository);
    pull.putObject("base").putObject("repo").put("full_name", "acme/infra");
    pulls.put(number, pull);
  }

  /** Moves the pull request's head to {@code head} after it is read {@code reads} more times. */
  void moveHeadAfter(int number, int reads, String head) {
    moves.put(number, Map.entry(reads, head));
  }

  /** Merges the pull request after it is read {@code reads} more times. */
  void mergeAfter(int number, int reads) {
    moves.put(number, Map.entry(reads, MERGED));
  }

  /** Closes the pull request without merging it. */
  void close(int number) {
    pulls.get(number).put("state", "closed");
  }

  /** Merges the pull request. */
  void merge(int number) {
    pulls.get(number).put("state", "closed").put("merged", true);
  }

  /** Adds {@code count} comments from other people to the pull request. */
  void otherComments(int number, int count) {
    for (int i = 0; i < count; i++) {
      comments.put(ids.incrementAndGet(), Map.entry(number, "looks good " + i));
    }
  }

  /** How many comments the pull request has. */
  long commentCount(int number) {
    return comments.values().stream().filter(e -> e.getKey() == number).count();
  }

  /** The body of the newest comment on the pull request, or an empty string. */
  String comment(int number) {
    return comments.entrySet().stream()
        .filter(e -> e.getValue().getKey() == number)
        .max(Map.Entry.comparingByKey())
        .map(e -> e.getValue().getValue())
        .orElse("");
  }

  private void handle(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    String method = exchange.getRequestMethod();
    Matcher pull = PULL.matcher(path);
    Matcher list = COMMENTS.matcher(path);
    Matcher edit = COMMENT.matcher(path);
    if (method.equals("GET") && pull.matches() && pulls.containsKey(number(pull))) {
      ObjectNode read = pulls.get(number(pull));
      respond(exchange, 200, read);
      moves.computeIfPresent(
          number(pull),
          (number, move) -> {
            if (move.getKey() > 1) {
              return Map.entry(move.getKey() - 1, move.getValue());
            }
            if (move.getValue().equals(MERGED)) {
              read.put("state", "closed").put("merged", true);
            } else {
              ((ObjectNode) read.get("head")).put("sha", move.getValue());
            }
            return null;
          });
    } else if (method.equals("GET") && list.matches()) {
      ArrayNode body = JSON.createArrayNode();
      int perPage = query(exchange, "per_page", 30);
      comments.entrySet().stream()
          .filter(e -> e.getValue().getKey() == number(list))
          .sorted(Map.Entry.comparingByKey())
          .skip((long) (query(exchange, "page", 1) - 1) * perPage)
          .limit(perPage)
          .forEach(
              e -> body.addObject().put("id", e.getKey()).put("body", e.getValue().getValue()));
      respond(exchange, 200, body);
    } else if (method.equals("POST") && list.matches()) {
      long id = ids.incrementAndGet();
      comments.put(id, Map.entry(number(list), body(exchange)));
      respond(exchange, 201, JSON.createObjectNode().put("id", id));
    } else if (method.equals("PATCH") && edit.matches()) {
      long id = Long.parseLong(edit.group(1));
      Map.Entry<Integer, String> existing = comments.get(id);
      if (existing == null) {
        respond(exchange, 404, JSON.createObjectNode().put("message", "Not Found"));
        return;
      }
      comments.put(id, Map.entry(existing.getKey(), body(exchange)));
      respond(exchange, 200, JSON.createObjectNode().put("id", id));
    } else {
      respond(exchange, 404, JSON.createObjectNode().put("message", "Not Found"));
    }
  }

  private static int query(HttpExchange exchange, String name, int fallback) {
    String query = exchange.getRequestURI().getRawQuery();
    if (query != null) {
      for (String pair : query.split("&")) {
        if (pair.startsWith(name + "=")) {
          return Integer.parseInt(pair.substring(name.length() + 1));
        }
      }
    }
    return fallback;
  }

  private static int number(Matcher matcher) {
    return Integer.parseInt(matcher.group(1));
  }

  private static String body(HttpExchange exchange) throws IOException {
    JsonNode request = JSON.readTree(exchange.getRequestBody());
    return request.path("body").asText();
  }

  private static void respond(HttpExchange exchange, int status, JsonNode body) throws IOException {
    byte[] bytes = JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
