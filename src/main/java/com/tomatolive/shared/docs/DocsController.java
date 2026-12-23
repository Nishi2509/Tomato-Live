package com.tomatolive.shared.docs;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /docs} answers 200 (never a redirect): Swagger UI for browsers, the OpenAPI JSON when the
 * client asks for application/json. Springdoc's own {@code /swagger-ui.html} redirect is unused.
 */
@Hidden
@RestController
class DocsController {

    private static final String API_DOCS = "/v3/api-docs";

    // Assets are absolute because /docs has no trailing slash for relative links to resolve against.
    private static final String UI_HTML = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8">
              <title>Tomato Live API</title>
              <link rel="stylesheet" href="/swagger-ui/swagger-ui.css">
            </head>
            <body>
              <div id="swagger-ui"></div>
              <script src="/swagger-ui/swagger-ui-bundle.js"></script>
              <script>
                window.onload = function () {
                  window.ui = SwaggerUIBundle({
                    url: "/v3/api-docs",
                    dom_id: "#swagger-ui",
                    persistAuthorization: true
                  });
                };
              </script>
            </body>
            </html>
            """;

    @GetMapping("/docs")
    void docs(HttpServletRequest request, HttpServletResponse response) throws Exception {
        if (wantsJson(request)) {
            request.getRequestDispatcher(API_DOCS).forward(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.TEXT_HTML_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(UI_HTML);
    }

    @GetMapping("/docs/openapi.json")
    void openApiJson(HttpServletRequest request, HttpServletResponse response) throws Exception {
        request.getRequestDispatcher(API_DOCS).forward(request, response);
    }

    /** True when the best acceptable type is JSON; no Accept, a browser or {@code *&#47;*} gets HTML. */
    static boolean wantsJson(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        if (accept == null || accept.isBlank()) {
            return false;
        }
        List<MediaType> types;
        try {
            types = MediaType.parseMediaTypes(accept);
        } catch (RuntimeException e) {
            return false;
        }
        types = types.stream()
                .sorted(Comparator.comparingDouble(MediaType::getQualityValue).reversed())
                .toList();
        for (MediaType type : types) {
            if (type.isCompatibleWith(MediaType.TEXT_HTML)) {
                return false;
            }
            if (type.isCompatibleWith(MediaType.APPLICATION_JSON)) {
                return true;
            }
        }
        return false;
    }
}
