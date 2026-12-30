package io.github.softdev179.llmgateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.softdev179.llmgateway.core.Provider;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The public free-tier deployment profile: only free providers exist, every route ends in the
 * mock so a Groq rate limit never breaks the demo, and the browser UI can read gateway headers.
 * Groq is played by the fake OpenAI-compatible upstream.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("render")
class RenderProfileTest {

    static final FakeUpstreams UPSTREAMS;

    static {
        try {
            UPSTREAMS = new FakeUpstreams();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final String PUBLIC = "Bearer public-demo-key-0000000001";
    static final String RESTRICTED = "Bearer restricted-demo-key-00000002";
    static final String UI = "https://ai-portfolio.onrender.com";

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry r) {
        r.add("gateway.providers.groq.base-url", () -> UPSTREAMS.baseUrl() + "/openai");
        r.add("gateway.providers.groq.api-key", () -> "gsk-test");
    }

    @AfterAll
    static void stop() {
        UPSTREAMS.server.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired List<Provider> providers;

    @BeforeEach
    void reset() {
        UPSTREAMS.openAiStatus.set(200);
        UPSTREAMS.received.clear();
    }

    static String chat(String model) {
        return """
                {"model":"%s","messages":[{"role":"user","content":"hi"}],"temperature":0.2}""".formatted(model);
    }

    @Test
    void onlyFreeProvidersAreBuilt() {
        assertThat(providers.stream().map(Provider::name)).containsExactlyInAnyOrder("mock", "groq");
    }

    @Test
    void everyRouteUsesOnlyFreeProvidersAndEndsInTheMock() throws Exception {
        String body = mvc.perform(get("/v1/status").header("Authorization", PUBLIC))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode routes = mapper.readTree(body).get("routes");
        assertThat(routes.size()).isEqualTo(3);
        routes.fields().forEachRemaining(route -> {
            List<String> targets = mapper.convertValue(route.getValue(), List.class);
            assertThat(targets).allMatch(t -> t.startsWith("groq:") || t.startsWith("mock:"));
            assertThat(targets.get(targets.size() - 1)).isEqualTo("mock:echo-1");
        });
    }

    @Test
    void servesFromGroqWithNotionalCost() throws Exception {
        mvc.perform(post("/v1/chat/completions").header("Authorization", PUBLIC)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Provider", "groq"))
                .andExpect(header().string("X-Gateway-Upstream-Model", "openai/gpt-oss-120b"))
                .andExpect(header().string("X-Gateway-Cost-Usd", "0.000360"));  // 1200*0.15/1e6 + 300*0.60/1e6
        assertThat(UPSTREAMS.received.get(0).headers().get("Authorization")).containsExactly("Bearer gsk-test");
    }

    @Test
    void groqRateLimitFallsBackThroughSecondModelToMock() throws Exception {
        UPSTREAMS.openAiStatus.set(429);
        mvc.perform(post("/v1/chat/completions").header("Authorization", PUBLIC)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Provider", "mock"))
                .andExpect(header().string("X-Gateway-Attempts",
                        "groq:openai/gpt-oss-120b=error_429, groq:openai/gpt-oss-20b=error_429, mock:echo-1=ok"));
    }

    @Test
    void restrictedTeamCannotUseDefaultRoute() throws Exception {
        mvc.perform(post("/v1/chat/completions").header("Authorization", RESTRICTED)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/v1/chat/completions").header("Authorization", RESTRICTED)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("demo")))
                .andExpect(status().isOk());
    }

    @Test
    void browserCanPollHealth() throws Exception {
        // Regression: actuator has its own CORS config, separate from WebMvcConfigurer.
        mvc.perform(get("/actuator/health").header("Origin", "https://ai-portfolio.onrender.com"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Access-Control-Allow-Origin"));
    }

    @Test
    void rootDescribesTheServiceInsteadOf404() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("spring-llm-gateway"))
                .andExpect(jsonPath("$.try_it").exists());
    }

    @Test
    void browserPreflightIsAllowed() throws Exception {
        mvc.perform(options("/v1/chat/completions").header("Origin", UI)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Access-Control-Allow-Origin"));
    }

    @Test
    void browserCanReadGatewayHeaders() throws Exception {
        String exposed = mvc.perform(post("/v1/chat/completions").header("Origin", UI)
                        .header("Authorization", PUBLIC).contentType(MediaType.APPLICATION_JSON).content(chat("demo")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.choices[0].message.content").exists())
                .andReturn().getResponse().getHeader("Access-Control-Expose-Headers");
        assertThat(exposed).contains("X-Gateway-Provider", "X-Gateway-Attempts", "X-Gateway-Cost-Usd");
    }
}
