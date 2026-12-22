package com.toolrent.backend.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Seguridad de la API: 401 sin token, 403 con el rol equivocado y 200 con el correcto.
 *
 * Las pruebas de cada controlador usan standaloneSetup, que no pasa por la seguridad. Aquí la
 * petición recorre los filtros de Spring Security y los @PreAuthorize reales. Lo único simulado
 * es la validación de la firma del token, que en producción se hace con las claves de Keycloak.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        // El texto del token es el rol: "Bearer employee" equivale a un token de Keycloak con ese rol de realm
        when(jwtDecoder.decode(anyString())).thenAnswer(call -> {
            String role = call.getArgument(0);
            return Jwt.withTokenValue(role)
                    .header("alg", "RS256")
                    .subject("usuario-de-prueba")
                    .claim("realm_access", Map.of("roles", List.of("offline_access", role)))
                    .build();
        });
    }

    // ========== 401: sin token o con un token que no es válido ==========

    @Test
    void everyEndpoint_ShouldRequireTokenAndDeclareARole() throws Exception {
        int checked = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> endpoint : handlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod handler = endpoint.getValue();
            if (!handler.getBeanType().getName().startsWith("com.toolrent.")) {
                continue; // /error es de Spring Boot
            }
            assertTrue(handler.hasMethodAnnotation(PreAuthorize.class)
                    || handler.getBeanType().isAnnotationPresent(PreAuthorize.class), "Sin rol: " + handler);

            for (String pattern : endpoint.getKey().getPatternValues()) {
                String path = pattern.replaceAll("\\{[^}]+}", "1");
                for (RequestMethod method : endpoint.getKey().getMethodsCondition().getMethods()) {
                    mockMvc.perform(request(HttpMethod.valueOf(method.name()), path))
                            .andExpect(status().isUnauthorized());
                    checked++;
                }
            }
        }
        assertTrue(checked > 0, "No se encontró ningún endpoint");
    }

    @Test
    void invalidToken_ShouldReturn401() throws Exception {
        doThrow(new BadJwtException("Firma no válida")).when(jwtDecoder).decode("alterado");

        mockMvc.perform(get("/api/v1/tools/").header("Authorization", "Bearer alterado"))
                .andExpect(status().isUnauthorized());
    }

    // ========== 403: con token, pero con el rol equivocado ==========

    @ParameterizedTest
    @CsvSource({
            "DELETE, /api/v1/loans/1",
            "PUT, /api/v1/fines/1/cancel",
            "DELETE, /api/v1/clients/1",
            "DELETE, /api/v1/tools/1",
            "DELETE, /api/v1/categories/1",
            "PUT, /api/tool-instances/1/decommission",
            "DELETE, /api/v1/rates/1",
            "GET, /api/damages/stats/by-tool",
            "GET, /api/kardex-movements"
    })
    void adminOnlyEndpoint_ShouldReturn403ToEmployee(String method, String path) throws Exception {
        mockMvc.perform(request(HttpMethod.valueOf(method), path).header("Authorization", "Bearer employee"))
                .andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"uma_authorization", "admin", "empleado", "ADMINISTRATOR", "EMPLOYEE"})
    void otherRoleNames_ShouldReturn403(String role) throws Exception {
        mockMvc.perform(get("/api/v1/tools/").header("Authorization", "Bearer " + role))
                .andExpect(status().isForbidden());
    }

    // ========== 200: con el rol correcto ==========

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/loans/",
            "/api/v1/fines/",
            "/api/v1/clients/",
            "/api/v1/tools/",
            "/api/v1/categories/",
            "/api/tool-instances/loaned",
            "/api/v1/rates/current/rental",
            "/api/damages",
            "/api/v1/reports/summary"
    })
    void sharedEndpoint_ShouldReturn200ToBothRoles(String path) throws Exception {
        mockMvc.perform(get(path).header("Authorization", "Bearer employee")).andExpect(status().isOk());
        mockMvc.perform(get(path).header("Authorization", "Bearer administrator")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/damages/stats/by-tool", "/api/kardex-movements"})
    void adminOnlyEndpoint_ShouldReturn200ToAdministrator(String path) throws Exception {
        mockMvc.perform(get(path).header("Authorization", "Bearer administrator")).andExpect(status().isOk());
    }

    @Test
    void createCategory_ShouldDependOnTheRole() throws Exception {
        String category = "{\"name\": \"Corte\", \"description\": \"Sierras\"}";

        mockMvc.perform(post("/api/v1/categories/").contentType(MediaType.APPLICATION_JSON).content(category)
                        .header("Authorization", "Bearer employee"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/categories/").contentType(MediaType.APPLICATION_JSON).content(category)
                        .header("Authorization", "Bearer administrator"))
                .andExpect(status().isOk());
    }

    // ========== CORS: la consulta previa del navegador no lleva token ==========

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:5173", "http://localhost:8070"})
    void preflight_ShouldAcceptConfiguredOrigins(String origin) throws Exception {
        mockMvc.perform(options("/api/v1/tools/")
                        .header("Origin", origin)
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", origin));
    }

    @Test
    void preflight_ShouldRejectOtherOrigins() throws Exception {
        mockMvc.perform(options("/api/v1/tools/")
                        .header("Origin", "http://otro-sitio.test")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "authorization"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }
}
