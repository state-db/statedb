package app.statedb.persistence.audit;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Builds an event's detail from pairs, leaving out nulls; never pass secrets or state content. */
public final class AuditDetail {

  private AuditDetail() {}

  public static ObjectNode of(Object... pairs) {
    if (pairs.length % 2 != 0) {
      throw new IllegalArgumentException("detail takes key/value pairs");
    }
    ObjectNode detail = JsonNodeFactory.instance.objectNode();
    for (int i = 0; i < pairs.length; i += 2) {
      String key = (String) pairs[i];
      Object value = pairs[i + 1];
      switch (value) {
        case null -> {}
        case Boolean b -> detail.put(key, b);
        case Integer n -> detail.put(key, n);
        case Long n -> detail.put(key, n);
        default -> detail.put(key, value.toString());
      }
    }
    return detail;
  }
}
