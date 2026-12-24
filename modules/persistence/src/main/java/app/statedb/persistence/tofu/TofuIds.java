package app.statedb.persistence.tofu;

import java.util.Optional;
import java.util.UUID;

/** HCP Terraform-style ids: a type prefix on the row's primary key, opaque to the CLI. */
public final class TofuIds {

  private static final String WORKSPACE = "ws-";
  private static final String STATE_VERSION = "sv-";
  private static final String PROJECT = "prj-";
  private static final String OUTPUT = "wsout-";
  private static final int UUID_LENGTH = 36;

  private TofuIds() {}

  public static String workspace(UUID stackId) {
    return WORKSPACE + stackId;
  }

  public static String stateVersion(UUID id) {
    return STATE_VERSION + id;
  }

  public static String project(UUID projectId) {
    return PROJECT + projectId;
  }

  public static String output(UUID stateVersionId, String name) {
    return OUTPUT + stateVersionId + "_" + name;
  }

  public static Optional<UUID> parseWorkspace(String id) {
    return parse(WORKSPACE, id);
  }

  public static Optional<UUID> parseStateVersion(String id) {
    return parse(STATE_VERSION, id);
  }

  public static Optional<UUID> parseProject(String id) {
    return parse(PROJECT, id);
  }

  public static Optional<OutputId> parseOutput(String id) {
    if (id == null
        || !id.startsWith(OUTPUT)
        || id.length() < OUTPUT.length() + UUID_LENGTH + 2
        || id.charAt(OUTPUT.length() + UUID_LENGTH) != '_') {
      return Optional.empty();
    }
    return parse("", id.substring(OUTPUT.length(), OUTPUT.length() + UUID_LENGTH))
        .map(sv -> new OutputId(sv, id.substring(OUTPUT.length() + UUID_LENGTH + 1)));
  }

  private static Optional<UUID> parse(String prefix, String id) {
    if (id == null || !id.startsWith(prefix)) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(id.substring(prefix.length())));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  public record OutputId(UUID stateVersionId, String name) {}
}
