package app.statedb.tofuapi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;

/** JSON:API documents in the shape go-tfe decodes. */
public final class JsonApi {

  public static final String MEDIA_TYPE = "application/vnd.api+json";

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private JsonApi() {}

  /** A resource object with empty attributes and relationships. */
  public static ObjectNode resource(String type, String id) {
    ObjectNode node = NODES.objectNode();
    node.put("id", id);
    node.put("type", type);
    node.putObject("attributes");
    node.putObject("relationships");
    return node;
  }

  public static ObjectNode attributes(ObjectNode resource) {
    return (ObjectNode) resource.get("attributes");
  }

  public static void relate(ObjectNode resource, String name, String type, String id) {
    ObjectNode data =
        ((ObjectNode) resource.get("relationships")).putObject(name).putObject("data");
    data.put("id", id);
    data.put("type", type);
  }

  public static void timestamp(ObjectNode attributes, String name, Instant value) {
    if (value != null) {
      attributes.put(name, value.toString());
    }
  }

  public static Response document(ObjectNode data) {
    return document(Response.Status.OK.getStatusCode(), data);
  }

  public static Response document(int status, ObjectNode data) {
    return document(status, data, List.of());
  }

  /** A document with the related resources an {@code include} query asked for. */
  public static Response document(int status, ObjectNode data, List<ObjectNode> included) {
    ObjectNode document = NODES.objectNode();
    document.set("data", data);
    if (!included.isEmpty()) {
      ArrayNode array = document.putArray("included");
      included.forEach(array::add);
    }
    return write(status, document);
  }

  /** Relates {@code resource} to many resources of one type. */
  public static void relateAll(ObjectNode resource, String name, List<ObjectNode> related) {
    ArrayNode data = ((ObjectNode) resource.get("relationships")).putObject(name).putArray("data");
    related.forEach(
        r -> data.addObject().put("id", r.get("id").asText()).put("type", r.get("type").asText()));
  }

  /** An HCP Terraform feature state-db does not model; go-tfe would read a 404 as deleted. */
  public static WebApplicationException unsupported(String feature) {
    return failure(
        422,
        "not supported by state-db",
        feature + " is not supported: state-db stores state and runs no plans or applies");
  }

  /** A list document with the pagination meta go-tfe reads to stop paging. */
  public static Response list(List<ObjectNode> items, int page, int pageSize, long total) {
    ObjectNode document = NODES.objectNode();
    ArrayNode data = document.putArray("data");
    items.forEach(data::add);
    long pages = Math.max(1, (total + pageSize - 1) / pageSize);
    ObjectNode pagination = document.putObject("meta").putObject("pagination");
    pagination.put("current-page", page);
    pagination.put("page-size", pageSize);
    pagination.put("total-count", total);
    pagination.put("total-pages", pages);
    if (page > 1) {
      pagination.put("prev-page", page - 1);
    } else {
      pagination.putNull("prev-page");
    }
    if (page < pages) {
      pagination.put("next-page", page + 1);
    } else {
      pagination.putNull("next-page");
    }
    return write(Response.Status.OK.getStatusCode(), document);
  }

  /** An error document. go-tfe shows {@code title} to the user and matches on it for 409s. */
  public static Response error(int status, String title, String detail) {
    ObjectNode document = NODES.objectNode();
    ObjectNode error = document.putArray("errors").addObject();
    error.put("status", Integer.toString(status));
    error.put("title", title);
    if (detail != null) {
      error.put("detail", detail);
    }
    return write(status, document);
  }

  public static WebApplicationException failure(int status, String title, String detail) {
    return new WebApplicationException(error(status, title, detail));
  }

  /** Parses a request body; anything that is not a JSON object is a 422. */
  public static JsonNode read(String body) {
    try {
      JsonNode node = body == null || body.isBlank() ? null : JSON.readTree(body);
      if (node == null || !node.isObject()) {
        throw failure(422, "invalid request body", "expected a JSON:API document");
      }
      return node;
    } catch (JsonProcessingException e) {
      throw failure(422, "invalid request body", "the body is not valid JSON");
    }
  }

  private static Response write(int status, ObjectNode document) {
    try {
      return Response.status(status)
          .type(MEDIA_TYPE)
          .entity(JSON.writeValueAsString(document))
          .build();
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}
