package app.statedb.persistence.auth;

import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * The single definition of how a raw API token maps to its stored {@code api_tokens.token_hash}.
 *
 * <p>Both the mint path ({@link CliTokenMinter}) and the verify path ({@code TokenAuthFilter}) must
 * agree byte-for-byte, so the algorithm lives in one place. Raw tokens are high-entropy random
 * strings, so a fast unsalted SHA-256 is sufficient — there is nothing to brute-force and no need
 * for a slow KDF (unlike a password).
 *
 * <p>Release 0.2.0 looks a token up by the bare digest and ignores stack scope and the preview
 * profile. A preview-only or stack-limited token is stored under {@link #RESTRICTED_PREFIX} plus
 * its digest, which 0.2.0 never computes, so 0.2.0 refuses it. The {@code api_tokens} CHECK
 * constraints enforce that this prefix and restriction always agree.
 */
@ApplicationScoped
public class ApiTokenHasher {

  public static final String RESTRICTED_PREFIX = "restricted:";

  public String hash(String rawToken) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  /** The {@code token_hash} to store for a token minted with this authority. */
  public String storedHash(
      String rawToken, ApiToken.AccessProfile accessProfile, StackScope stackScope) {
    boolean restricted =
        accessProfile == ApiToken.AccessProfile.preview || stackScope.mode() != StackScope.Mode.all;
    return (restricted ? RESTRICTED_PREFIX : "") + hash(rawToken);
  }

  /** Every stored form a raw token's digest can take. */
  public static List<String> storedForms(String hash) {
    return List.of(hash, RESTRICTED_PREFIX + hash);
  }
}
