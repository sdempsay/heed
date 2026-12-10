package org.dempsay.heed;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Read-only Jira client behind the {@link SubTaskCatalog} port (TODO
 * item 19, PRD 4): lists the SP project's open sub-tasks so the daily
 * job and {@code /state} know which sub-tasks exist.
 *
 * <p>Every call is a GET of the sub-task search; this client never
 * writes to Jira. Credentials come from the constructor or
 * {@link #fromEnvironment()} — never from committed configuration.
 * Tests run against a fake, so no test depends on Jira being
 * reachable.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class JiraSubTaskCatalog implements SubTaskCatalog {

    /**
     * Short default timeout keeping a slow Jira from ever delaying a
     * summarization pass or a state poll.
     *
     * @since 1.0.0
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // The open SP sub-tasks, on the current search endpoint (the
    // deprecated /search was removed on Jira Cloud, CHANGE-2046): one
    // page of the search is enough for a personal-scale project.
    private static final String SEARCH_JQL =
            "project = SP AND issuetype = \"Sub-task\" AND statusCategory != Done";

    private final String searchUrl;
    private final String authorization;
    private final Duration timeout;
    private final HttpClient httpClient;

    /**
     * Creates a catalog for the Jira site at the given URL.
     *
     * @param baseUrl Jira base URL, e.g. {@code https://you.atlassian.net}
     * @param user Jira account email
     * @param apiToken Jira API token
     * @param timeout short connect and request timeout for every call
     * @since 1.0.0
     */
    public JiraSubTaskCatalog(final String baseUrl, final String user,
            final String apiToken, final Duration timeout) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(apiToken, "apiToken");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        this.searchUrl = (baseUrl.endsWith("/") ? baseUrl : baseUrl + "/")
                + "rest/api/3/search/jql?jql="
                + URLEncoder.encode(SEARCH_JQL, StandardCharsets.UTF_8)
                + "&fields=key,summary";
        this.authorization = "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + apiToken).getBytes(StandardCharsets.UTF_8));
        this.timeout = timeout;
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * Creates a catalog from the environment. The credentials come from
     * {@code HEED_JIRA_BASE_URL}, {@code HEED_JIRA_USER}, and
     * {@code HEED_JIRA_API_TOKEN}; they are never committed.
     *
     * <p>Jira is optional: when all three variables are unset there is
     * no Jira configuration at all and the method returns
     * {@code null}, so callers skip the catalog entirely. A partial
     * configuration is a misconfiguration, not an absence.
     *
     * @return the catalog, or null when Jira is unconfigured
     * @throws IllegalArgumentException when only some of the variables
     *     are set
     * @since 1.0.0
     */
    public static JiraSubTaskCatalog fromEnvironment() {
        final String baseUrl = System.getenv("HEED_JIRA_BASE_URL");
        final String user = System.getenv("HEED_JIRA_USER");
        final String apiToken = System.getenv("HEED_JIRA_API_TOKEN");
        if (Objects.isNull(baseUrl) && Objects.isNull(user) && Objects.isNull(apiToken)) {
            // Unconfigured: callers run without a catalog.
            return null;
        }
        if (Objects.isNull(baseUrl) || Objects.isNull(user) || Objects.isNull(apiToken)) {
            throw new IllegalArgumentException(
                    "HEED_JIRA_BASE_URL, HEED_JIRA_USER, and HEED_JIRA_API_TOKEN"
                    + " must all be set or all be unset");
        }
        return new JiraSubTaskCatalog(baseUrl, user, apiToken, DEFAULT_TIMEOUT);
    }

    @Override
    public ExceptionalResponse<List<SubTask>> findAll() {
        return ExceptionalSupplier.of(() -> search()).execute();
    }

    private List<SubTask> search() throws IOException, InterruptedException {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(searchUrl))
                .timeout(timeout)
                .header("Authorization", authorization)
                .GET()
                .build();
        final HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Jira responded with status " + response.statusCode());
        }
        final List<SubTask> subTasks = new ArrayList<>();
        for (final JsonNode issue : MAPPER.readTree(response.body()).path("issues")) {
            subTasks.add(new SubTask(issue.path("key").asText(),
                    issue.path("fields").path("summary").asText("")));
        }
        return subTasks;
    }
}
