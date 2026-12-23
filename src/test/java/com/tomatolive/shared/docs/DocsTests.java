package com.tomatolive.shared.docs;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.shared.ApiSliceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** /docs without a database: springdoc is wired explicitly into the web slice. */
@ApiSliceTest
@ImportAutoConfiguration({
    org.springdoc.core.configuration.SpringDocConfiguration.class,
    org.springdoc.core.properties.SpringDocConfigProperties.class,
    org.springdoc.core.configuration.SpringDocSpecPropertiesConfiguration.class,
    org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration.class,
    org.springdoc.webmvc.ui.SwaggerConfig.class,
    org.springdoc.core.properties.SwaggerUiConfigProperties.class,
    org.springdoc.core.properties.SwaggerUiOAuthProperties.class
})
@org.springframework.context.annotation.Import({DocsController.class, OpenApiConfig.class})
class DocsTests {

    @Autowired
    MockMvc mvc;

    @Test
    void docsServesSwaggerUiWith200AndNoRedirect() throws Exception {
        mvc.perform(get("/docs").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("SwaggerUIBundle")));
    }

    @Test
    void docsWithoutAcceptHeaderOrWildcardAlsoServesHtml() throws Exception {
        mvc.perform(get("/docs")).andExpect(status().isOk()).andExpect(content().string(containsString("swagger-ui")));
        mvc.perform(get("/docs").accept(MediaType.ALL))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("swagger-ui")));
    }

    @Test
    void docsWithJsonAcceptForwardsToOpenApiJson() throws Exception {
        // MockMvc records a forward instead of executing it; the target is asserted separately below
        mvc.perform(get("/docs").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/v3/api-docs"));
    }

    @Test
    void openApiSpecIsPublicWithBearerScheme() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.openapi").exists())
                .andExpect(jsonPath("$.info.title").value("Tomato Live API"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme")
                        .value("bearer"));
    }

    @Test
    void openApiJsonAliasForwardsWithoutAuth() throws Exception {
        mvc.perform(get("/docs/openapi.json")).andExpect(status().isOk()).andExpect(forwardedUrl("/v3/api-docs"));
    }
}
