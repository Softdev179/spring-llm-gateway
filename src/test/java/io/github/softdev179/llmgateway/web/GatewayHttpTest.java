package io.github.softdev179.llmgateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The full Spring application against fake upstream servers: authentication, the OpenAI and
 * Anthropic adapters, fallback, PII masking on the wire, error format, usage and status endpoints.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GatewayHttpTest {

    static final FakeUpstreams UPSTREAMS;

    static {
        try {
            UPSTREAMS = new FakeUpstreams();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final String KEY = "Bearer test-key-0000000000000001";
    static final String LIMITED_KEY = "Bearer test-key-0000000000000002";

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry r) {
        r.add("gateway.providers.openai.base-url", () -> UPSTREAMS.baseUrl() + "/openai");
        r.add("gateway.providers.openai.api-key", () -> "sk-test-openai");
        r.add("gateway.providers.anthropic.base-url", () -> UPSTREAMS.baseUrl() + "/anthropic");
        r.add("gateway.providers.anthropic.api-key", () -> "sk-ant-test");
        r.add("gateway.providers.ollama.base-url", () -> "http://127.0.0.1:1");  // nothing listens here
        r.add("gateway.providers.ollama.timeout-seconds", () -> "2");
        // Lists aren't merged across property sources, so each team is defined in full here.
        r.add("gateway.teams[0].name", () -> "demo");
        r.add("gateway.teams[0].api-key", () -> KEY.substring(7));
        r.add("gateway.teams[0].requests-per-minute", () -> "100");
        r.add("gateway.teams[0].daily-budget-usd", () -> "5");
        r.add("gateway.teams[1].name", () -> "analytics");
        r.add("gateway.teams[1].api-key", () -> LIMITED_KEY.substring(7));
        r.add("gateway.teams[1].requests-per-minute", () -> "20");
        r.add("gateway.teams[1].daily-budget-usd", () -> "0.5");
        r.add("gateway.teams[1].allowed-routes[0]", () -> "cheap");
        r.add("gateway.teams[1].allowed-routes[1]", () -> "demo");
    }

    @AfterAll
    static void stop() {
        UPSTREAMS.server.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void reset() {
        UPSTREAMS.openAiStatus.set(200);
        UPSTREAMS.received.clear();
    }

    static String chat(String model, String userText) {
        return """
                {"model":"%s","messages":[{"role":"system","content":"Be brief."},
                 {"role":"user","content":"%s"}],"temperature":0.2}""".formatted(model, userText);
    }

    @Test
    void rejectsMissingOrWrongKeyInOpenAiErrorFormat() throws Exception {
        mvc.perform(post("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).content(chat("default", "hi")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.type").value("authentication_error"));
        mvc.perform(post("/v1/chat/completions").header("Authorization", "Bearer wrong-key-000000000000")
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default", "hi")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void servesThroughOpenAiAdapterWithCostHeaders() throws Exception {
        mvc.perform(post("/v1/chat/completions").header("Authorization", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default", "hi")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Provider", "openai"))
                .andExpect(header().string("X-Gateway-Upstream-Model", "gpt-4o-mini"))
                .andExpect(header().string("X-Gateway-Cost-Usd", "0.000360"))   // 1200*0.15/1e6 + 300*0.60/1e6
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.model").value("default"))
                .andExpect(jsonPath("$.choices[0].message.content").value("Hello from OpenAI"))
                .andExpect(jsonPath("$.choices[0].finish_reason").value("stop"))
                .andExpect(jsonPath("$.usage.total_tokens").value(1500));

        FakeUpstreams.Received sent = UPSTREAMS.received.get(0);
        assertThat(sent.headers().get("Authorization")).containsExactly("Bearer sk-test-openai");
        JsonNode body = mapper.readTree(sent.body());
        assertThat(body.get("model").asText()).isEqualTo("gpt-4o-mini");
        assertThat(body.get("messages")).hasSize(2);
    }

    @Test
    void fallsBackToAnthropicAndTranslatesTheFormat() throws Exception {
        UPSTREAMS.openAiStatus.set(503);
        mvc.perform(post("/v1/chat/completions").header("Authorization", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default", "hi")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Provider", "anthropic"))
                .andExpect(header().string("X-Gateway-Attempts",
                        "openai:gpt-4o-mini=error_503, anthropic:claude-3-5-haiku-latest=ok"))
                .andExpect(jsonPath("$.choices[0].message.content").value("Hello from Claude"))
                .andExpect(jsonPath("$.usage.prompt_tokens").value(1000));

        FakeUpstreams.Received sent = UPSTREAMS.received.stream()
                .filter(r -> r.path().endsWith("/v1/messages")).findFirst().orElseThrow();
        assertThat(sent.headers().get("X-api-key")).containsExactly("sk-ant-test");
        assertThat(sent.headers().get("Anthropic-version")).containsExactly("2023-06-01");
        JsonNode body = mapper.readTree(sent.body());
        assertThat(body.get("system").asText()).isEqualTo("Be brief.");        // system moved out of messages
        assertThat(body.get("messages")).hasSize(1);
        assertThat(body.get("max_tokens").asInt()).isEqualTo(1024);             // Anthropic requires it
    }

    @Test
    void masksPiiOnTheWire() throws Exception {
        mvc.perform(post("/v1/chat/completions").header("Authorization", KEY).contentType(MediaType.APPLICATION_JSON)
                        .content(chat("default", "Customer PAN ABCDE1234F, phone 9876543210")))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Pii-Masked", org.hamcrest.Matchers.containsString("PAN=1")));
        String wire = UPSTREAMS.received.get(0).body();
        assertThat(wire).contains("<PAN>").contains("<PHONE>").doesNotContain("ABCDE1234F").doesNotContain("9876543210");
    }

    @Test
    void routePermissionsModelsUsageAndStatus() throws Exception {
        mvc.perform(post("/v1/chat/completions").header("Authorization", LIMITED_KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("default", "hi")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/v1/chat/completions").header("Authorization", LIMITED_KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("demo", "ping")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.choices[0].message.content").value("[mock echo-1] You said: ping"));
        mvc.perform(get("/v1/models").header("Authorization", LIMITED_KEY))
                .andExpect(jsonPath("$.data[*].id").value(org.hamcrest.Matchers.containsInAnyOrder("cheap", "demo")));
        mvc.perform(get("/v1/usage").header("Authorization", LIMITED_KEY))
                .andExpect(jsonPath("$.team").value("analytics"))
                .andExpect(jsonPath("$.requests").value(1));
        mvc.perform(get("/v1/status").header("Authorization", KEY))
                .andExpect(jsonPath("$.routes.default[0]").value("openai:gpt-4o-mini"))
                .andExpect(jsonPath("$.circuit_breakers.openai").exists());
    }

    @Test
    void badRequestsAreRejectedClearly() throws Exception {
        mvc.perform(post("/v1/chat/completions").header("Authorization", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.type").value("invalid_request_error"));
        mvc.perform(post("/v1/chat/completions").header("Authorization", KEY)
                        .contentType(MediaType.APPLICATION_JSON).content(chat("gpt-99", "hi")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.type").value("model_not_found"));
        mvc.perform(get("/v1/nothing-here").header("Authorization", KEY))
                .andExpect(status().isNotFound());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }
}
