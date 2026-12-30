package com.example.ticketing.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springdoc.core.providers.ObjectMapperProvider;
import org.springdoc.webmvc.ui.SwaggerIndexPageTransformer;
import org.springdoc.webmvc.ui.SwaggerIndexTransformer;
import org.springdoc.webmvc.ui.SwaggerWelcomeCommon;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.TransformedResource;

/**
 * Inlines our stylesheet into the Swagger UI page.
 *
 * springdoc's own transformer does the real work (swagger config, OAuth
 * settings); this
 * bean wraps it and is used instead because springdoc's default is
 * {@code @ConditionalOnMissingBean}. The CSS lives in
 * {@code src/main/resources/swagger-ui/custom.css} and is inlined as a
 * {@code <style>}
 * element, so the page needs no extra HTTP request and the security config
 * needs no extra
 * permitted path.
 */
@Configuration
public class SwaggerUiStyleConfig {

    private static final String STYLESHEET = "swagger-ui/custom.css";

    private static final String INDEX_PAGE = "index.html";

    private static final String HEAD_END = "</head>";

    @Bean
    SwaggerIndexTransformer swaggerIndexTransformer(SwaggerUiConfigProperties configProperties,
            SwaggerUiOAuthProperties oauthProperties, SwaggerWelcomeCommon welcomeCommon,
            ObjectMapperProvider objectMapperProvider) {
        SwaggerIndexPageTransformer delegate = new SwaggerIndexPageTransformer(configProperties, oauthProperties,
                welcomeCommon, objectMapperProvider);
        String css = readStylesheet();
        return (request, resource, chain) -> injectStyles(delegate.transform(request, resource, chain), resource, css);
    }

    private static Resource injectStyles(Resource transformed, Resource original, String css) throws IOException {
        if (!isIndexPage(transformed, original)) {
            return transformed;
        }
        String html = new String(transformed.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!html.contains(HEAD_END)) {
            return transformed;
        }
        String styled = html.replace(HEAD_END, "<style>\n" + css + "</style>\n" + HEAD_END);
        return new TransformedResource(transformed, styled.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isIndexPage(Resource transformed, Resource original) {
        return INDEX_PAGE.equals(transformed.getFilename()) || INDEX_PAGE.equals(original.getFilename());
    }

    private static String readStylesheet() {
        try {
            return new ClassPathResource(STYLESHEET).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Missing Swagger UI stylesheet " + STYLESHEET, ex);
        }
    }

}
