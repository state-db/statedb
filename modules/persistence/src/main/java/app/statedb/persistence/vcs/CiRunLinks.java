package app.statedb.persistence.vcs;

import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Links a run to the CI run that recorded it. */
@ApplicationScoped
public class CiRunLinks {

  public static final String URL = "ci.build.url";
  public static final String SYSTEM = "ci.system";
  public static final String WORKFLOW = "ci.workflow";
  public static final String JOB = "ci.job";

  /** The longest run URL accepted. */
  public static final int MAX_URL = 512;

  private static final int MAX_LABEL = 200;
  private static final String DEFAULT_HOST = "github.com";
  private static final Pattern RUN =
      Pattern.compile(
          "/([A-Za-z0-9-]{1,39})/([A-Za-z0-9._-]{1,100})/actions/runs/([0-9]{1,20})"
              + "(/attempts/[0-9]{1,6})?");
  private static final Pattern CLIENT_HOST = Pattern.compile("[a-z0-9.-]{1,253}(:[0-9]{1,5})?");

  /** A CI run as the console and reports show it; labels are null when the client sent none. */
  public record CiRun(String url, String system, String workflow, String job) {}

  public static Map<String, String> source(Map<String, Object> metadata) {
    if (metadata == null || !(metadata.get("environment") instanceof Map<?, ?> env)) {
      return Map.of();
    }
    Map<String, String> source = new HashMap<>();
    for (String key : List.of("ci.pr.number", "git.head", "ci.pr.headSHA")) {
      if (env.get(key) instanceof String value && value.length() <= 40) {
        source.put(key, value);
      }
    }
    return source;
  }

  /** Use the repository recorded at run time, even if the workspace has since moved. */
  public static String githubRepository(Map<String, Object> tags, Map<String, Object> metadata) {
    Map<?, ?> env =
        metadata != null && metadata.get("environment") instanceof Map<?, ?> map ? map : Map.of();
    Map<?, ?> vcs = tags == null ? Map.of() : tags;
    return githubRepository(
        label(vcs.get("vcs:kind")),
        label(vcs.get("vcs:owner")),
        label(vcs.get("vcs:repo")),
        label(vcs.get("gitHub:owner")),
        label(vcs.get("gitHub:repo")),
        env.get(URL) instanceof String url ? url : null);
  }

  public static String githubRepository(
      String host, String owner, String repo, String legacyOwner, String legacyRepo, String ciUrl) {
    if (host != null && !DEFAULT_HOST.equalsIgnoreCase(host)) {
      return null;
    }
    if (host == null || owner == null || repo == null) {
      owner = legacyOwner;
      repo = legacyRepo;
    }
    if (owner == null || repo == null) {
      return parse(ciUrl, Set.of(DEFAULT_HOST))
          .map(uri -> uri.getPath().substring(1, uri.getPath().indexOf("/actions/runs/")))
          .orElse(null);
    }
    return owner.matches("[A-Za-z0-9-]{1,39}")
            && repo.matches("[A-Za-z0-9._-]{1,100}")
            && !repo.equals(".")
            && !repo.equals("..")
        ? owner + "/" + repo
        : null;
  }

  /** The CI run recorded in {@code environment}, when its URL is acceptable for the org. */
  public Optional<CiRun> read(UUID orgId, Map<String, Object> environment) {
    if (!(environment.get(URL) instanceof String raw)) {
      return Optional.empty();
    }
    return accept(orgId, raw)
        .map(
            url ->
                new CiRun(
                    url.toASCIIString(),
                    label(environment.get(SYSTEM)),
                    label(environment.get(WORKFLOW)),
                    label(environment.get(JOB))));
  }

  /** The run a CI upload names, or null when its URL is not acceptable and is dropped. */
  public CiRun fromClient(UUID orgId, String url, String workflow, String job) {
    return accept(orgId, url)
        .map(u -> new CiRun(u.toASCIIString(), null, label(workflow), label(job)))
        .orElse(null);
  }

  /** {@code raw} rebuilt as a run link, or empty when it is not one on the org's VCS hosts. */
  public Optional<URI> accept(UUID orgId, String raw) {
    return parse(raw, hosts(orgId));
  }

  /** {@code raw} as an organization VCS host ({@code github.com} if blank), else empty. */
  public Optional<String> host(UUID orgId, String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.of(DEFAULT_HOST);
    }
    String host = raw.strip().toLowerCase(Locale.ROOT);
    return hosts(orgId).contains(host) ? Optional.of(host) : Optional.empty();
  }

  /** The host a client names ({@code github.com} when blank); empty when it is not a host name. */
  public static Optional<String> clientHost(String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.of(DEFAULT_HOST);
    }
    String host = raw.strip().toLowerCase(Locale.ROOT);
    return CLIENT_HOST.matcher(host).matches() ? Optional.of(host) : Optional.empty();
  }

  /** The GitHub Actions run {@code raw} names on {@code host}, without its attempt; else null. */
  public static String run(String raw, String host) {
    return runOn(raw)
        .filter(run -> run.authority().equals(host))
        .map(run -> "https://" + run.authority() + run.path())
        .orElse(null);
  }

  /** A workflow or job name as stored: trimmed, bounded, and null when blank. */
  public static String label(Object value) {
    if (!(value instanceof String text) || text.isBlank()) {
      return null;
    }
    String trimmed = text.strip();
    return trimmed.length() > MAX_LABEL ? trimmed.substring(0, MAX_LABEL) : trimmed;
  }

  /** {@code raw} rebuilt as a run link when it is a GitHub Actions run on one of {@code hosts}. */
  public static Optional<URI> parse(String raw, Set<String> hosts) {
    return runOn(raw)
        .filter(run -> hosts.contains(run.authority()))
        .map(run -> URI.create("https://" + run.authority() + run.path() + run.attempt()));
  }

  // A GitHub Actions run: its host (with a port other than 443), path, and attempt suffix.
  private record Run(String authority, String path, String attempt) {}

  private static Optional<Run> runOn(String raw) {
    if (raw == null || raw.length() > MAX_URL) {
      return Optional.empty();
    }
    URI uri;
    try {
      uri = new URI(raw);
    } catch (URISyntaxException e) {
      return Optional.empty();
    }
    if (!"https".equalsIgnoreCase(uri.getScheme())
        || uri.getHost() == null
        || uri.getRawUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null
        || uri.getRawPath() == null) {
      return Optional.empty();
    }
    Matcher run = RUN.matcher(uri.getRawPath());
    // A dot segment would resolve to another page once a browser normalizes the path.
    if (!run.matches() || run.group(2).matches("\\.{1,2}")) {
      return Optional.empty();
    }
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    String authority =
        uri.getPort() == -1 || uri.getPort() == 443 ? host : host + ":" + uri.getPort();
    String path = "/" + run.group(1) + "/" + run.group(2) + "/actions/runs/" + run.group(3);
    return Optional.of(new Run(authority, path, run.group(4) == null ? "" : run.group(4)));
  }

  private static Set<String> hosts(UUID orgId) {
    return Stream.concat(
            Stream.of(DEFAULT_HOST),
            VcsConnection.<VcsConnection>list("orgId = ?1 and enabled = true", orgId).stream()
                .map(c -> c.host.toLowerCase(Locale.ROOT)))
        .collect(Collectors.toSet());
  }
}
