/** The addresses CLI setup commands point at. */
export interface CliEndpoints {
  /** The `pulumi login` URL. */
  pulumiUrl: string;
  /** The host for `terraform login`, the `cloud` block and `PULUMI_CONSOLE_DOMAIN`. */
  host: string;
}

/**
 * Prefers the server's configured public base URL, since the browser may reach the console through
 * an address the CLI cannot, such as a port-forward or an internal proxy.
 */
export function cliEndpoints(
  publicBaseUrl: string | null | undefined,
  location: { origin: string; host: string } = window.location,
): CliEndpoints {
  if (!publicBaseUrl) {
    return { pulumiUrl: `${location.origin}/pulumi`, host: location.host };
  }
  const base = new URL(publicBaseUrl.endsWith("/") ? publicBaseUrl : `${publicBaseUrl}/`);
  return { pulumiUrl: new URL("pulumi", base).toString(), host: base.host };
}
