package app.statedb.app.console;

import static io.restassured.RestAssured.given;

import io.restassured.response.ValidatableResponse;

final class LocalGlassTestSupport {
  static final String PASSWORD = "glass-recovery-pw";
  static final String COOKIE = "state-db-glass";

  static ValidatableResponse login(String password) {
    return given()
        .contentType("application/x-www-form-urlencoded")
        .formParam("username", "admin")
        .formParam("password", password)
        .redirects()
        .follow(false)
        .when()
        .post("/api/auth/local")
        .then();
  }

  private LocalGlassTestSupport() {}
}
