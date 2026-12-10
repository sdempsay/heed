package org.dempsay.heed;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.dempsay.heed.api.PresenceWindow;
import org.dempsay.heed.api.PromptPolicy;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Client for the Ollama chat API behind prompt phrasing and reply
 * parsing (PRD 5.2, FR-4, FR-5).
 *
 * <p>Every call carries a short connect and request timeout so a slow
 * model never delays a prompt. Phrasing falls back to a canned prompt
 * when Ollama is unreachable, slow, or degraded; parsing fails its
 * response in those cases so the caller stores the raw text with
 * {@code parsed} false and never drops the entry.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class OllamaClient {

    /**
     * Short default timeout keeping a slow model from ever delaying a
     * prompt (PRD 5.2).
     *
     * @since 1.0.0
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(3);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String chatUrl;
    private final String model;
    private final Duration timeout;
    private final HttpClient httpClient;

    /**
     * Creates a client for the Ollama server at the given URL.
     *
     * @param ollamaUrl Ollama base URL, e.g. {@code http://host:11434}
     * @param model chat model name to request
     * @param timeout short connect and request timeout for every call
     * @since 1.0.0
     */
    public OllamaClient(final String ollamaUrl, final String model,
            final Duration timeout) {
        Objects.requireNonNull(ollamaUrl, "ollamaUrl");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        this.chatUrl = ollamaUrl.endsWith("/")
                ? ollamaUrl + "api/chat"
                : ollamaUrl + "/api/chat";
        this.model = model;
        this.timeout = timeout;
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * Phrases the check-in prompt from the current decision state via
     * Ollama. A down, slow, or degraded model never delays or suppresses
     * the prompt: any failure falls back to a canned prompt (FR-5).
     *
     * @param policy prompt policy the phrasing serves
     * @param subTaskTitles open sub-task titles offered as context; may
     *     be empty
     * @param awayWindow away window the recovery question covers, or
     *     {@code null} when the policy is not away-recovery
     * @return the phrased prompt, canned on Ollama failure; never a
     *     failure response
     * @since 1.0.0
     */
    public ExceptionalResponse<String> phrasePrompt(final PromptPolicy policy,
            final List<String> subTaskTitles, final PresenceWindow awayWindow) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(subTaskTitles, "subTaskTitles");
        final ExceptionalResponse<String> phrased = ExceptionalSupplier
                .of(() -> chat(phrasingInstruction(policy, subTaskTitles, awayWindow)))
                .execute();
        return phrased.wasNoError()
                ? phrased
                : ExceptionalResponse.success(cannedPrompt(policy, awayWindow));
    }

    /**
     * Parses raw check-in notes into a structured record via Ollama. The
     * reply must be a single JSON object; a down, slow, or degraded
     * model — or a non-JSON reply — fails the response so the caller
     * stores the raw text with {@code parsed} false and never drops the
     * entry (FR-4, FR-5).
     *
     * @param notes raw check-in notes to structure
     * @return the structured record as JSON text, or a failure response
     * @since 1.0.0
     */
    public ExceptionalResponse<String> parseReply(final String notes) {
        Objects.requireNonNull(notes, "notes");
        return ExceptionalSupplier.of(() -> {
            final String content = chat(parseInstruction(notes));
            final JsonNode structured = MAPPER.readTree(content);
            if (!structured.isObject()) {
                throw new IllegalArgumentException("reply is not a structured record");
            }
            return content;
        }).execute();
    }

    private String chat(final String instruction)
            throws IOException, InterruptedException {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(chatUrl))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        MAPPER.writeValueAsString(new ChatRequest(
                                model, List.of(new ChatMessage("user", instruction)),
                                false))))
                .build();
        final HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Ollama responded with status " + response.statusCode());
        }
        final String content = MAPPER.readTree(response.body())
                .path("message").path("content").asText("");
        if (content.isBlank()) {
            throw new IllegalStateException("Ollama reply carried no content");
        }
        return content;
    }

    private static String cannedPrompt(final PromptPolicy policy,
            final PresenceWindow awayWindow) {
        if (policy == PromptPolicy.AWAY_RECOVERY && Objects.nonNull(awayWindow)) {
            return "You were away from " + awayWindow.start() + " to "
                    + awayWindow.end()
                    + ". What did you work on during that window?";
        }
        return "Check-in time: what have you been working on?";
    }

    private static String phrasingInstruction(final PromptPolicy policy,
            final List<String> subTaskTitles, final PresenceWindow awayWindow) {
        final StringBuilder instruction = new StringBuilder(
                "Write one short check-in prompt for a developer. Policy: ")
                .append(policy.wire()).append(".");
        if (!subTaskTitles.isEmpty()) {
            instruction.append(" Open sub-tasks: ")
                    .append(String.join(", ", subTaskTitles)).append(".");
        }
        if (Objects.nonNull(awayWindow)) {
            instruction.append(" The prompt covers the away window ")
                    .append(awayWindow.start()).append(" to ")
                    .append(awayWindow.end()).append(".");
        }
        return instruction.append(" Respond with the prompt text only.").toString();
    }

    private static String parseInstruction(final String notes) {
        return "Structure this check-in note as a single JSON object. "
                + "Respond with the JSON only. Note: " + notes;
    }

    // Chat-completion wire shapes; stream is false so the whole reply
    // arrives in one JSON body.
    record ChatRequest(String model, List<ChatMessage> messages, boolean stream) {
    }

    record ChatMessage(String role, String content) {
    }
}