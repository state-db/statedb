package app.statedb.persistence.report;

import app.statedb.persistence.events.StoredEvent;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Masks engine events for the console's raw feed so a hidden value never reaches the browser. */
public final class EventPayloadMasker {

  private static final List<String> STEP_KINDS =
      List.of("resourcePre", "resOutputs", "resOpFailed");
  private static final List<String> SIDES = List.of("old", "new");
  private static final List<String> VALUES = List.of("inputs", "outputs");

  private EventPayloadMasker() {}

  /** Masks {@code events}; {@code declaring} is the whole run, wider than a paged window. */
  public static List<StoredEvent> mask(
      List<StoredEvent> events, List<StoredEvent> declaring, int maxSecretScanDepth) {
    Map<String, Set<String>> hiddenByUrn = new HashMap<>();
    for (StoredEvent event : declaring) {
      JsonNode metadata = metadata(event);
      if (metadata != null) {
        hiddenByUrn
            .computeIfAbsent(metadata.path("urn").asText(""), urn -> new LinkedHashSet<>())
            .addAll(RunChangeDeriver.hiddenPaths(metadata));
      }
    }
    Map<String, List<List<Object>>> segmentsByUrn = new HashMap<>();
    hiddenByUrn.forEach(
        (urn, paths) -> {
          List<List<Object>> parsed = new ArrayList<>();
          for (String path : paths) {
            PropertyPath hidden = PropertyPath.parse(path);
            if (hidden != null) {
              parsed.add(hidden.segments());
            }
          }
          segmentsByUrn.put(urn, parsed);
        });
    List<StoredEvent> masked = new ArrayList<>(events.size());
    for (StoredEvent event : events) {
      JsonNode payload = SecretSentinel.redact(event.payload(), maxSecretScanDepth);
      JsonNode metadata =
          metadata(new StoredEvent(event.sequence(), event.kind(), event.severity(), payload));
      if (metadata != null) {
        for (List<Object> hidden :
            segmentsByUrn.getOrDefault(metadata.path("urn").asText(""), List.of())) {
          for (String side : SIDES) {
            for (String values : VALUES) {
              RunChangeDeriver.maskBelow(metadata.path(side).path(values), hidden);
            }
          }
        }
      }
      masked.add(new StoredEvent(event.sequence(), event.kind(), event.severity(), payload));
    }
    return masked;
  }

  private static JsonNode metadata(StoredEvent event) {
    if (event.payload() == null || !STEP_KINDS.contains(event.kind())) {
      return null;
    }
    JsonNode metadata = event.payload().path(event.kind() + "Event").path("metadata");
    return metadata.isObject() ? metadata : null;
  }
}
