package app.statedb.app.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;

/** The shell and unhashed files are never reused; content-hashed bundles stay immutable. */
@QuarkusTest
class ConsoleCacheHeadersTest {

  private static final String FUTURE = "Fri, 01 Jan 2100 00:00:00 GMT";
  private static final String SHELL_COOKIE = "state-db-shell";

  @Test
  void theShellIsNeverStoredOnDirectRequestsOrDeepLinks() {
    for (String path : new String[] {"/", "/index.html", "/login", "/acme", "/acme/shop/dev"}) {
      page(path)
          .then()
          .statusCode(200)
          .header("Cache-Control", equalTo("no-store"))
          .header("Last-Modified", nullValue())
          .header("ETag", nullValue())
          .body(containsString("<div id=\"root\">"));
    }
  }

  @Test
  void firstShellLoadClearsStaleCacheAndSetsMarkerCookie() {
    page("/console")
        .then()
        .statusCode(200)
        .header("Cache-Control", equalTo("no-store"))
        .header("Clear-Site-Data", equalTo("\"cache\""))
        .header(
            "Set-Cookie",
            allOf(
                containsString("state-db-shell=1"),
                containsString("Path=/"),
                containsString("HttpOnly"),
                containsString("SameSite=Lax")))
        .body(containsString("<div id=\"root\">"));
  }

  @Test
  void shellLoadWithMarkerCookieSkipsCacheClearAndSetCookie() {
    given()
        .accept("text/html")
        .cookie(SHELL_COOKIE, "1")
        .when()
        .get("/console")
        .then()
        .statusCode(200)
        .header("Cache-Control", equalTo("no-store"))
        .header("Clear-Site-Data", nullValue())
        .header("Set-Cookie", nullValue())
        .body(containsString("<div id=\"root\">"));
  }

  @Test
  void aDottedConsolePathGetsTheShellWhileAMissingAssetIsNotFound() {
    page("/console/acme/shop/dev.us")
        .then()
        .statusCode(200)
        .header("Cache-Control", equalTo("no-store"))
        .body(containsString("<div id=\"root\">"));
    page("/console/acme/app/prod-abcd1234.us")
        .then()
        .statusCode(200)
        .header("Cache-Control", equalTo("no-store"))
        .body(containsString("<div id=\"root\">"));
    page("/assets/nonexistent.js").then().statusCode(404);
  }

  @Test
  void aConditionalRequestForTheShellGetsTheCurrentCopy() {
    for (String path : new String[] {"/", "/index.html", "/acme"}) {
      given()
          .header("If-Modified-Since", FUTURE)
          .header("If-None-Match", "*")
          .accept("text/html")
          .when()
          .get(path)
          .then()
          .statusCode(200)
          .header("Cache-Control", equalTo("no-store"))
          .body(containsString("<div id=\"root\">"));
    }
  }

  @Test
  void staleConsoleFetchClearsCacheWhileCurrentBundleDoesNot() {
    given()
        .header("X-Requested-With", "XMLHttpRequest")
        .when()
        .get("/api/auth/providers")
        .then()
        .statusCode(200)
        .header("Clear-Site-Data", equalTo("\"cache\""))
        .header("Set-Cookie", nullValue());

    given()
        .header("X-Requested-With", "XMLHttpRequest")
        .header("X-StateDB-Console", "1")
        .when()
        .get("/api/auth/providers")
        .then()
        .statusCode(200)
        .header("Clear-Site-Data", nullValue())
        .header("Set-Cookie", nullValue());

    given()
        .when()
        .get("/api/auth/providers")
        .then()
        .statusCode(200)
        .header("Clear-Site-Data", nullValue())
        .header("Set-Cookie", nullValue());
  }

  @Test
  void browserAuthRouteClearsCacheUntilShellCookieIsPresent() {
    given()
        .redirects()
        .follow(false)
        .when()
        .get("/api/auth/logout")
        .then()
        .statusCode(303)
        .header("Clear-Site-Data", equalTo("\"cache\""))
        .header("Set-Cookie", nullValue());

    given()
        .redirects()
        .follow(false)
        .cookie(SHELL_COOKIE, "1")
        .when()
        .get("/api/auth/logout")
        .then()
        .statusCode(303)
        .header("Clear-Site-Data", nullValue())
        .header("Set-Cookie", nullValue());
  }

  @Test
  void aFileWithoutAHashInItsNameIsNotStored() {
    page("/THIRD-PARTY-NOTICES.txt")
        .then()
        .statusCode(200)
        .header("Cache-Control", equalTo("no-store"))
        .header("Clear-Site-Data", nullValue())
        .header("Set-Cookie", nullValue());
  }

  @Test
  void aHashedBundleKeepsItsImmutableCaching() {
    page("/chunk-abcd1234.js")
        .then()
        .statusCode(200)
        .header("Cache-Control", containsString("immutable"))
        .header("Cache-Control", not(containsString("no-store")))
        .header("Clear-Site-Data", nullValue())
        .header("Set-Cookie", nullValue());
  }

  @Test
  void apiAndTerraformResponsesAreLeftAlone() {
    for (String path :
        new String[] {"/.well-known/terraform.json", "/tfe/api/v2/ping", "/api/v2/ping"}) {
      given()
          .when()
          .get(path)
          .then()
          .statusCode(anyOf(equalTo(200), equalTo(204)))
          .header("Cache-Control", not(equalTo("no-store")))
          .header("Clear-Site-Data", nullValue())
          .header("Set-Cookie", nullValue())
          .body(not(containsString("<div id=\"root\">")));
    }
  }

  private static Response page(String path) {
    return given().accept("text/html").when().get(path);
  }
}
