package app.statedb.consoleapi.provider;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Reserved name of the env-bootstrapped OIDC provider, if configured. */
@ApplicationScoped
public class BootstrapOidcProviderName {

  @ConfigProperty(name = "statedb.oidc.bootstrap.name")
  Optional<String> configured;

  public static BootstrapOidcProviderName of(Optional<String> configured) {
    BootstrapOidcProviderName bean = new BootstrapOidcProviderName();
    bean.configured = configured;
    return bean;
  }

  public boolean matches(String name) {
    return configured.map(String::trim).filter(s -> !s.isEmpty()).map(name::equals).orElse(false);
  }
}
