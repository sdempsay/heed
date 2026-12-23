package org.dempsay.heed;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.dempsay.heed.api.PresenceWindow;
import org.dempsay.heed.api.PromptPolicy;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Client for the chat API behind prompt phrasing and reply parsing
 * (PRD 5.2, FR-4, FR-5). Talks Ollama's native {@code /api/chat} by
 * default, or an OpenAI-compatible {@code /v1/chat/completions}
 * endpoint (LiteLLM and similar routers) when configured.
 *
 * <p>Every call carries a short connect and request timeout so a slow
 * model never delays a prompt. Phrasing falls back to a canned prompt
 * when the model is unreachable, slow, or degraded; parsing fails its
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

    /**
     * Default API style: Ollama native {@code /api/chat}.
     *
     * @since 1.0.0
     */
    public static final String DEFAULT_API = "ollama";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String chatUrl;
    private final String model;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final ApiStyle apiStyle;
    private final String apiKey;

    /**
     * Chat API dialect the client speaks.
     *
     * @since 1.0.0
     */
    public enum ApiStyle {
        /** Ollama native {@code POST /api/chat}. */
        OLLAMA,
        /** OpenAI-compatible {@code POST /v1/chat/completions}. */
        OPENAI
    }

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
        this(ollamaUrl, model, timeout, ApiStyle.OLLAMA, "");
    }

    /**
     * Creates a client for the given chat endpoint and API style.
     *
     * @param baseUrl chat server base URL, e.g. {@code http://host:11434}
     *     or {@code http://host:4000}
     * @param model chat model name to request
     * @param timeout short connect and request timeout for every call
     * @param apiStyle Ollama native or OpenAI-compatible dialect
     * @param apiKey optional Bearer token; blank means no Authorization
     *     header
     * @since 1.0.0
     */
    public OllamaClient(final String baseUrl, final String model,
            final Duration timeout, final ApiStyle apiStyle, final String apiKey) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(apiStyle, "apiStyle");
        Objects.requireNonNull(apiKey, "apiKey");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        this.chatUrl = chatUrl(baseUrl, apiStyle);
        this.model = model;
        this.timeout = timeout;
        this.apiStyle = apiStyle;
        this.apiKey = apiKey;
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * Resolves the API style from an explicit setting, falling back to
     * URL detection when the setting is blank. A URL whose path contains
     * {@code /v1} or {@code /chat/completions} is treated as
     * OpenAI-compatible; otherwise Ollama native is used.
     *
     * @param configured {@code ollama}, {@code openai},
     *     {@code openai-compatible}, or {@code litellm}; blank to detect
     * @param baseUrl configured chat base URL
     * @return the resolved API style
     * @throws IllegalArgumentException when {@code configured} is set
     *     but is not a recognised style
     * @since 1.0.0
     */
    public static ApiStyle resolveApiStyle(final String configured,
            final String baseUrl) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        if (Objects.nonNull(configured) && !configured.isBlank()) {
            final String normalized = configured.trim().toLowerCase(Locale.ROOT);
            if ("openai".equals(normalized) || "openai-compatible".equals(normalized)
                    || "litellm".equals(normalized)) {
                return ApiStyle.OPENAI;
            }
            if ("ollama".equals(normalized)) {
                return ApiStyle.OLLAMA;
            }
            throw new IllegalArgumentException(
                    "HEED_LLM_API must be ollama or openai");
        }
        return detectsOpenAi(baseUrl) ? ApiStyle.OPENAI : ApiStyle.OLLAMA;
    }

    /**
     * Phrases the check-in prompt from the current decision state via
     * the configured model. A down, slow, or degraded model never delays
     * or suppresses the prompt: any failure falls back to a canned
     * prompt (FR-5).
     *
     * @param policy prompt policy the phrasing serves
     * @param subTaskTitles open sub-task titles offered as context; may
     *     be empty
     * @param awayWindow away window the recovery question covers, or
     *     {@code null} when the policy is not away-recovery
     * @return the phrased prompt, canned on model failure; never a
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
     * Parses raw check-in notes into a structured record via the
     * configured model. The reply must be a single JSON object; a down,
     * slow, or degraded model — or a non-JSON reply — fails the
     * response so the caller stores the raw text with {@code parsed}
     * false and never drops the entry (FR-4, FR-5).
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
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(chatUrl))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        MAPPER.writeValueAsString(new ChatRequest(
                                model, List.of(new ChatMessage("user", instruction)),
                                false))));
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        final HttpResponse<String> response = httpClient.send(builder.build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "LLM responded with status " + response.statusCode());
        }
        final String content = contentOf(MAPPER.readTree(response.body()));
        if (content.isBlank()) {
            throw new IllegalStateException("LLM reply carried no content");
        }
        return content;
    }

    private String contentOf(final JsonNode body) {
        if (apiStyle == ApiStyle.OPENAI) {
            return body.path("choices").path(0).path("message").path("content")
                    .asText("");
        }
        return body.path("message").path("content").asText("");
    }

    static String chatUrl(final String baseUrl, final ApiStyle apiStyle) {
        final String trimmed = stripTrailingSlash(baseUrl);
        if (apiStyle == ApiStyle.OPENAI) {
            if (trimmed.endsWith("/v1/chat/completions")) {
                return trimmed;
            }
            if (trimmed.endsWith("/v1")) {
                return trimmed + "/chat/completions";
            }
            return trimmed + "/v1/chat/completions";
        }
        if (trimmed.endsWith("/api/chat")) {
            return trimmed;
        }
        return trimmed + "/api/chat";
    }

    private static boolean detectsOpenAi(final String baseUrl) {
        final String lower = baseUrl.toLowerCase(Locale.ROOT);
        return lower.contains("/v1") || lower.contains("/chat/completions");
    }

    private static String stripTrailingSlash(final String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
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
    // arrives in one JSON body. The same request body is valid for
    // Ollama /api/chat and OpenAI /v1/chat/completions.
    record ChatRequest(String model, List<ChatMessage> messages, boolean stream) {
    }

    record ChatMessage(String role, String content) {
    }
}
