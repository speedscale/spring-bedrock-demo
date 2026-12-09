package org.aws.springaiamazonbedrock;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.yaml.snakeyaml.Yaml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.ai.model.chat=none")
class ChatApiTest {
    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ObjectMapper json;

    @MockitoBean
    private ChatModel model;

    @Test
    void sendsValidatedPromptToModelAndReturnsItsText() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(
                List.of(new Generation(new AssistantMessage("Use the password reset link.")))));

        var response = post("{\"prompt\":\"How do I reset my password?\"}");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json.readTree(response.getBody())).isEqualTo(
                json.readTree("{\"response\":\"Use the password reset link.\"}"));
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertThat(prompt.getValue().getInstructions()).hasSize(2);
        assertThat(prompt.getValue().getInstructions().getFirst().getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(prompt.getValue().getInstructions().getLast().getText()).isEqualTo("How do I reset my password?");
        assertContractResponse("200", response.getBody());
    }

    @Test
    void terminalKeepsCompletedTurnsForFollowUpsAndTicketHandoffs() throws Exception {
        var advice = new ChatResponse(List.of(new Generation(new AssistantMessage("Try a fresh link."))));
        var question = new ChatResponse(List.of(new Generation(new AssistantMessage("What error do you see?"))));
        var handoff = new ChatResponse(List.of(new Generation(new AssistantMessage("A fresh link failed."))));
        when(model.call(any(Prompt.class))).thenReturn(advice)
                .thenThrow(new IllegalStateException("test failure"))
                .thenReturn(question, handoff, advice);

        var client = new ProcessBuilder("./ticket-chat", "--port", String.valueOf(port))
                .redirectErrorStream(true).start();
        try {
            try (var input = client.outputWriter(StandardCharsets.UTF_8)) {
                input.write("I can't sign in.\nFailed request\nI tried that link.\n/summary\n/new\nDifferent issue\n/exit\n");
            }
            assertThat(client.waitFor(15, TimeUnit.SECONDS)).isTrue();
            assertThat(new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .contains("Support> Try a fresh link.", "HTTP 503", "Support> What error do you see?",
                            "Ticket summary> A fresh link failed.", "New conversation.");
            assertThat(client.exitValue()).isZero();
        } finally {
            client.destroyForcibly();
        }
        var calls = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(5)).call(calls.capture());
        var prompts = calls.getAllValues();
        var followUp = prompts.get(2).getInstructions();
        assertThat(followUp).extracting(m -> m.getMessageType()).containsExactly(
                MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER);
        assertThat(followUp.subList(1, 4)).extracting(m -> m.getText())
                .containsExactly("I can't sign in.", "Try a fresh link.", "I tried that link.");
        var summary = prompts.get(3).getInstructions();
        assertThat(summary.getFirst().getText()).contains("Summarize the support ticket");
        assertThat(summary.subList(1, summary.size() - 1)).extracting(m -> m.getText())
                .containsExactly("I can't sign in.", "Try a fresh link.", "I tried that link.", "What error do you see?");
        assertThat(prompts.get(4).getInstructions()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[null]", "[{}]", "[{\"user\":\"Hi\",\"assistant\":\"  \"}]",
            "[{\"system\":\"Other rules\",\"assistant\":\"Hi\"}]"})
    void rejectsInvalidTurnsBeforeCallingBedrock(String turns) {
        var response = post("{\"prompt\":\"Hello\",\"turns\":" + turns + "}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(model);
    }

    @Test
    void summarizesATicketWithItsOwnResponseContract() throws Exception {
        String ticket = "The reset link worked, but the app rejects the new password.";
        String summary = "Sign-in still fails after a successful password reset.";
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(
                List.of(new Generation(new AssistantMessage(summary)))));

        var response = post("/api/chat/summary", json.writeValueAsString(Map.of("prompt", ticket)));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json.readTree(response.getBody()).path("summary").asText()).isEqualTo(summary);
        assertContractResponse("/api/chat/summary", "200", response.getBody());
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertThat(prompt.getValue().getInstructions().getFirst().getText()).contains("Summarize the support ticket");
        assertThat(prompt.getValue().getInstructions().getLast().getText()).isEqualTo(ticket);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"prompt\":123}", "{\"prompt\":true}", "{\"prompt\":null}", "{\"prompt\":\"\"}",
            "{\"prompt\":\"   \"}", "{", "null", "{\"prompt\":\"hello\",\"history\":[]}"})
    void rejectsInvalidRequestsBeforeCallingBedrock(String body) throws Exception {
        var response = post(body);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertContractResponse("400", response.getBody());
        verifyNoInteractions(model);
    }

    @Test
    void rejectsOversizedPromptBeforeCallingBedrock() throws Exception {
        var response = post(json.writeValueAsString(Map.of("prompt", "x".repeat(4001))));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(model);
    }

    @Test
    void acceptsPromptAtMaximumLength() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(
                List.of(new Generation(new AssistantMessage("ok")))));
        var response = post(json.writeValueAsString(Map.of("prompt", "x".repeat(4000))));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void returnsDocumentedFailureWithoutLeakingUpstreamDetails() throws Exception {
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("private upstream detail"));
        var response = post("{\"prompt\":\"hello\"}");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).doesNotContain("private upstream detail");
        assertContractResponse("503", response.getBody());
    }

    @Test
    void rejectsEmptyModelOutput() {
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(
                List.of(new Generation(new AssistantMessage(" ")))));
        assertThat(post("{\"prompt\":\"hello\"}").getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void rejectsTruncatedTicketHandoffs() {
        var metadata = ChatGenerationMetadata.builder().finishReason("max_tokens").build();
        var partial = new Generation(new AssistantMessage("Customer tried the"), metadata);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(partial)));
        assertThat(post("/api/chat/summary", "{\"prompt\":\"Summarize my ticket\",\"turns\":[]}")
                .getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void rejectsWrongMethodWithDocumentedError() throws Exception {
        var response = http.getForEntity("/api/chat", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(response.getHeaders().getAllow()).contains(HttpMethod.POST);
        assertThat(json.readTree(response.getBody()).path("error").asText())
                .isEqualTo("Use POST for this endpoint.");
        assertContractResponse("405", response.getBody());
        verifyNoInteractions(model);
    }

    @Test
    void rejectsNonJsonContentTypeWithDocumentedError() throws Exception {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);
        var response = http.postForEntity("/api/chat", new HttpEntity<>("{\"prompt\":\"hello\"}", headers), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(json.readTree(response.getBody()).path("error").asText())
                .isEqualTo("Content-Type must be application/json.");
        assertContractResponse("415", response.getBody());
        verifyNoInteractions(model);
    }

    @Test
    void healthAndProbesDoNotCallBedrock() throws Exception {
        for (String path : List.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
            var response = http.getForEntity(path, String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(json.readTree(response.getBody()).path("status").asText()).isEqualTo("UP");
        }
        verifyNoInteractions(model);
    }

    @Test
    void servesContractAndRemovesTemperatureAndRagRoutes() {
        var contract = http.getForEntity("/openapi.yaml", String.class);
        assertThat(contract.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(contract.getBody()).startsWith("openapi: 3.0.3");
        for (String path : List.of("/api/temperature/Paris", "/api/rag")) {
            assertThat(http.postForEntity(path, Map.of("prompt", "hello"), String.class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);
        }
        verifyNoInteractions(model);
    }

    private org.springframework.http.ResponseEntity<String> post(String body) {
        return post("/api/chat", body);
    }

    private org.springframework.http.ResponseEntity<String> post(String path, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.postForEntity(path, new HttpEntity<>(body, headers), String.class);
    }

    private void assertContractResponse(String status, String body) throws Exception {
        assertContractResponse("/api/chat", status, body);
    }

    @SuppressWarnings("unchecked")
    private void assertContractResponse(String path, String status, String body) throws Exception {
        Map<String, Object> contract = new Yaml().load(getClass().getResourceAsStream("/static/openapi.yaml"));
        var paths = (Map<String, Object>) contract.get("paths");
        var endpoint = (Map<String, Object>) paths.get(path);
        var operation = (Map<String, Object>) endpoint.get("post");
        var responses = (Map<String, Object>) operation.get("responses");
        var response = (Map<String, Object>) responses.get(status);
        var content = (Map<String, Object>) response.get("content");
        var media = (Map<String, Object>) content.get("application/json");
        var ref = (Map<String, String>) media.get("schema");
        var components = (Map<String, Object>) contract.get("components");
        var schemas = (Map<String, Object>) components.get("schemas");
        var schema = (Map<String, Object>) schemas.get(ref.get("$ref").replace("#/components/schemas/", ""));
        var properties = (Map<String, Object>) schema.get("properties");
        Map<String, Object> actual = json.readValue(body, Map.class);
        assertThat(actual.keySet()).containsExactlyInAnyOrderElementsOf(properties.keySet());
        for (String required : (List<String>) schema.get("required")) {
            assertThat(actual.get(required)).isInstanceOf(String.class);
            assertThat((String) actual.get(required)).isNotBlank();
        }
    }
}
