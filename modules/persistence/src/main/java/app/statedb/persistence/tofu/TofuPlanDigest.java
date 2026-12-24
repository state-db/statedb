package app.statedb.persistence.tofu;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Keyed digests of plan changes, so plans compare without keeping their sensitive values. */
@ApplicationScoped
public class TofuPlanDigest {

  private static final String LABEL = "state-db:tofu-plan-digest";

  @Inject EntityManager em;

  private volatile SecretKeySpec key;

  /** The hex HMAC-SHA256 of {@code plan}'s canonical changes. */
  public String of(TofuPlan plan) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(key());
      return HexFormat.of().formatHex(mac.doFinal(plan.canonicalChanges()));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA256 is not available", e);
    }
  }

  private SecretKeySpec key() throws GeneralSecurityException {
    SecretKeySpec local = key;
    if (local == null) {
      // A purpose-bound subkey: HMAC(keyset material, label).
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(material(), "HmacSHA256"));
      local = new SecretKeySpec(mac.doFinal(LABEL.getBytes(StandardCharsets.UTF_8)), "HmacSHA256");
      key = local;
    }
    return local;
  }

  // Called inside the recording transaction.
  private byte[] material() {
    return (byte[])
        em.createNativeQuery("SELECT key_material FROM service_secrets_keyset WHERE id = 1")
            .getSingleResult();
  }
}
