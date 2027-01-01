package app.statedb.persistence.journal;

import app.statedb.persistence.pulumi.PulumiStateJson;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;

/**
 * Typed accessors over one raw journal entry JsonNode. The promoted fields (sequenceID, kind,
 * operationID, version, isRefresh, six index fields) become columns; everything else is preserved
 * in {@link #payload()} for replay.
 */
public final class JournalEntryView {

  // Kinds 0..7 per design/db-schema.md §Journal entry kinds (pinned to Pulumi v3.242.0).
  private static final int MIN_KIND = 0;
  private static final int MAX_KIND = 7;

  private static final List<String> OPTIONAL_LONG_FIELDS =
      List.of(
          "operationID",
          "removeOld",
          "removeNew",
          "deleteOld",
          "deleteNew",
          "pendingReplacementOld",
          "pendingReplacementNew");

  private static final Set<String> PROMOTED =
      Set.of(
          "sequenceID",
          "kind",
          "operationID",
          "version",
          "isRefresh",
          "removeOld",
          "removeNew",
          "deleteOld",
          "deleteNew",
          "pendingReplacementOld",
          "pendingReplacementNew");

  private final JsonNode raw;

  public JournalEntryView(JsonNode raw) {
    if (raw == null || raw.isNull()) {
      throw new IllegalArgumentException("journal entry is null");
    }
    if (!raw.isObject()) {
      throw new IllegalArgumentException(
          "journal entry must be a JSON object, got " + raw.getNodeType());
    }
    this.raw = raw;
  }

  public static JournalEntryView parseValidated(JsonNode raw) {
    JournalEntryView view = new JournalEntryView(raw);
    view.validate();
    return view;
  }

  public void validate() {
    long seq = sequenceId();
    if (seq <= 0) {
      throw new IllegalArgumentException("sequenceID must be positive, got " + seq);
    }
    short kind = kind();
    version();
    isRefresh();
    for (String field : OPTIONAL_LONG_FIELDS) {
      longOrNull(field);
    }
    switch (kind) {
      case 0 -> requireOptionalObject("operation");
      case 1, 3, 4 -> requireOptionalObject("state");
      case 5 -> requireObject("newSnapshot");
      case 6 -> requireOptionalObject("secretsProvider");
      default -> {}
    }
  }

  public long sequenceId() {
    JsonNode n = raw.get("sequenceID");
    if (n == null || n.isNull()) {
      throw new IllegalArgumentException("journal entry missing required field 'sequenceID'");
    }
    if (!n.isIntegralNumber() || !n.canConvertToLong()) {
      throw new IllegalArgumentException(
          "journal entry field 'sequenceID' must be a 64-bit integer");
    }
    return n.longValue();
  }

  public short kind() {
    JsonNode n = raw.get("kind");
    if (n == null || n.isNull()) {
      throw new IllegalArgumentException("journal entry missing required field 'kind'");
    }
    if (!n.isIntegralNumber() || !n.canConvertToInt()) {
      throw new IllegalArgumentException("journal entry field 'kind' must be an integer");
    }
    int value = n.intValue();
    if (value < MIN_KIND || value > MAX_KIND) {
      throw new IllegalArgumentException(
          "unknown journal entry kind " + value + " (supported: 0..7)");
    }
    return (short) value;
  }

  public Long operationId() {
    return longOrNull("operationID");
  }

  public int version() {
    JsonNode n = raw.get("version");
    if (n == null || n.isNull()) {
      return 1;
    }
    if (!n.isIntegralNumber() || !n.canConvertToInt()) {
      throw new IllegalArgumentException("journal entry field 'version' must be a 32-bit integer");
    }
    return n.intValue();
  }

  public boolean isRefresh() {
    JsonNode n = raw.get("isRefresh");
    if (n == null || n.isNull()) {
      return false;
    }
    if (!n.isBoolean()) {
      throw new IllegalArgumentException("journal entry field 'isRefresh' must be a boolean");
    }
    return n.booleanValue();
  }

  public Long removeOld() {
    return longOrNull("removeOld");
  }

  public Long removeNew() {
    return longOrNull("removeNew");
  }

  public Long deleteOld() {
    return longOrNull("deleteOld");
  }

  public Long deleteNew() {
    return longOrNull("deleteNew");
  }

  public Long pendingReplacementOld() {
    return longOrNull("pendingReplacementOld");
  }

  public Long pendingReplacementNew() {
    return longOrNull("pendingReplacementNew");
  }

  /** The original entry node minus promoted columns and bulky source stack traces. */
  public JsonNode payload() {
    ObjectNode copy = (ObjectNode) PulumiStateJson.withoutStackTraces(raw);
    for (String f : PROMOTED) {
      copy.remove(f);
    }
    return copy;
  }

  /**
   * Denormalized URN: kind 0 (Begin) reads from {@code operation.resource.urn}; kinds 1/3/4
   * (Success/RefreshSuccess/Outputs) read from {@code state.urn}; everything else returns null.
   */
  public String resourceUrn() {
    short k = kind();
    if (k == 0) {
      JsonNode op = raw.get("operation");
      if (op == null || !op.isObject()) return null;
      JsonNode res = op.get("resource");
      if (res == null || !res.isObject()) return null;
      JsonNode urn = res.get("urn");
      return (urn == null || urn.isNull()) ? null : urn.asText();
    }
    if (k == 1 || k == 3 || k == 4) {
      JsonNode state = raw.get("state");
      if (state == null || !state.isObject()) return null;
      JsonNode urn = state.get("urn");
      return (urn == null || urn.isNull()) ? null : urn.asText();
    }
    return null;
  }

  private void requireObject(String field) {
    JsonNode n = raw.get(field);
    if (n == null || !n.isObject()) {
      throw new IllegalArgumentException(
          "journal entry field '" + field + "' must be a JSON object");
    }
  }

  private void requireOptionalObject(String field) {
    JsonNode n = raw.get(field);
    if (n != null && !n.isNull() && !n.isObject()) {
      throw new IllegalArgumentException(
          "journal entry field '" + field + "' must be a JSON object");
    }
  }

  private Long longOrNull(String field) {
    JsonNode n = raw.get(field);
    if (n == null || n.isNull()) {
      return null;
    }
    if (!n.isIntegralNumber() || !n.canConvertToLong()) {
      throw new IllegalArgumentException(
          "journal entry field '" + field + "' must be a 64-bit integer");
    }
    return n.longValue();
  }
}
