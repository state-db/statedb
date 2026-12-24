package app.statedb.persistence.audit;

/** The client of the current HTTP request. */
public interface AuditClient {

  record Info(String ip, String userAgent) {
    public static final Info NONE = new Info(null, null);
  }

  /** The current request's client, or {@link Info#NONE} outside a request. */
  Info current();
}
