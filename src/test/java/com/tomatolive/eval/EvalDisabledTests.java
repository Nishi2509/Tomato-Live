package com.tomatolive.eval;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "app.eval.enabled=false")
class EvalDisabledTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Test
    void routeDoesNotExistWhenFlagIsOff() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        var res = given().contentType(ContentType.JSON)
                .body(Map.of("riders", 1, "near", Map.of("lat", 12.9, "lng", 77.5)))
                .post("/api/eval/actors");
        assertThat(res.statusCode()).isEqualTo(404);
    }
}
