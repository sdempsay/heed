package org.dempsay.heed;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.Decision;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.PresenceWindow;
import org.dempsay.heed.api.PromptPolicy;
import org.dempsay.heed.api.PromptReply;
import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.PresenceEventStore;
import org.dempsay.heed.core.port.PromptReplyStore;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.heed.core.service.Scheduler;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Handles {@code GET /state}: the current prompt policy plus the open
 * SP sub-tasks (PRD 5.2, 5.3).
 *
 * <p>The policy is decided by the {@link Scheduler} from the observed
 * events, check-in entries, and one-tap replies. The agent polls this
 * endpoint every {@link #POLL_INTERVAL}; while the service is
 * unreachable it backs off from {@link #BACKOFF_START}, doubling after
 * each failed poll up to {@link #BACKOFF_MAX}, and resumes the poll
 * interval once the service answers again.
 *
 * <p>When the policy is away-recovery, the response also carries the
 * away window the recovery question covers (FR-2); the field is omitted
 * otherwise.
 *
 * <p>Open sub-tasks come from the {@link SubTaskCatalog} port — a
 * read-only Jira client in production, a fake in tests — sorted by id
 * for a stable response. Jira is optional: a null catalog means Jira is
 * unconfigured, and the endpoint then falls back to the mapping-record
 * history. A configured-but-failing catalog never fails the state
 * poll: the last list read successfully is served, else the field is
 * omitted, and the failure is logged.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class StateEndpoint implements HttpHandler {

    /** Poll interval the agent uses while the service is reachable. */
    public static final Duration POLL_INTERVAL = Duration.ofSeconds(60);

    /** Backoff the agent starts from when the service is unreachable. */
    public static final Duration BACKOFF_START = Duration.ofSeconds(60);

    /** Upper bound of the backoff while the service stays unreachable. */
    public static final Duration BACKOFF_MAX = Duration.ofMinutes(10);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PresenceEventStore events;
    private final CheckInEntryStore entries;
    private final MappingRecordStore mappings;
    private final SubTaskCatalog catalog;
    private final PromptReplyStore replies;
    private final Scheduler scheduler;
    private final Clock clock;
    private final OllamaClient ollama;

    // The last list read successfully from the catalog, served while a
    // configured-but-failing Jira stays down.
    private final AtomicReference<List<SubTask>> lastGood = new AtomicReference<>();

    /**
     * Creates an endpoint reading through the given store ports.
     *
     * @param events presence-event store to read through
     * @param entries check-in entry store to read through
     * @param mappings mapping-record store to read through; also the
     *     sub-task source while Jira is unconfigured
     * @param catalog sub-task catalog to read the known sub-tasks from,
     *     or null when Jira is unconfigured
     * @param replies one-tap reply store to read through
     * @param runtime scheduler, clock, and Ollama collaborators
     * @since 1.0.0
     */
    public StateEndpoint(final PresenceEventStore events,
            final CheckInEntryStore entries,
            final MappingRecordStore mappings,
            final SubTaskCatalog catalog,
            final PromptReplyStore replies,
            final Runtime runtime) {
        this.events = Objects.requireNonNull(events, "events");
        this.entries = Objects.requireNonNull(entries, "entries");
        this.mappings = Objects.requireNonNull(mappings, "mappings");
        this.catalog = catalog;
        this.replies = Objects.requireNonNull(replies, "replies");
        final Runtime configured = Objects.requireNonNull(runtime, "runtime");
        this.scheduler = Objects.requireNonNull(configured.scheduler(), "scheduler");
        this.clock = Objects.requireNonNull(configured.clock(), "clock");
        this.ollama = Objects.requireNonNull(configured.ollama(), "ollama");
    }

    /** Runtime collaborators used by the state policy. */
    public record Runtime(Scheduler scheduler, Clock clock, OllamaClient ollama) {
    }

    @Override
    public void handle(final HttpExchange exchange) throws IOException {
        final ExceptionalResponse<List<PresenceEvent>> observed = events.findAll();
        if (observed.wasError()) {
            send(exchange, 500);
            return;
        }
        final ExceptionalResponse<List<CheckInEntry>> recorded = entries.findAll();
        if (recorded.wasError()) {
            send(exchange, 500);
            return;
        }
        final List<SubTask> subTasks;
        if (Objects.isNull(catalog)) {
            // Jira is unconfigured: the mapping history is the sub-task
            // source, as it was before the catalog existed.
            final ExceptionalResponse<List<MappingRecord>> mapped = mappings.findAll();
            if (mapped.wasError()) {
                send(exchange, 500);
                return;
            }
            subTasks = openMappedSubTasks(mapped.response());
        } else {
            final ExceptionalResponse<List<SubTask>> catalogued = catalog.findAll();
            if (catalogued.wasError()) {
                // A configured-but-failing Jira never fails the state
                // poll: serve the last good list, else omit the field.
                subTasks = lastGood.get();
            } else {
                lastGood.set(catalogued.response());
                subTasks = catalogued.response();
            }
        }
        final ExceptionalResponse<List<PromptReply>> replied = replies.findAll();
        if (replied.wasError()) {
            send(exchange, 500);
            return;
        }
        final ExceptionalResponse<byte[]> rendered = render(
                scheduler.decision(clock.instant(), observed.response(),
                        recorded.response(), replied.response()),
                subTasks, recorded.response());
        if (rendered.wasError()) {
            send(exchange, 500);
            return;
        }
        send(exchange, 200, rendered.response());
    }

    private ExceptionalResponse<byte[]> render(final Decision decision,
            final List<SubTask> subTasks, final List<CheckInEntry> entries) {
        final List<SubTask> sorted = Objects.isNull(subTasks)
                ? null
                : openSubTasks(subTasks);
        // Phrase the prompt only when one is due; Ollama falls back to a
        // canned prompt on any failure so a prompt is never suppressed.
        final String prompt = prompt(decision, sorted);
        final String latest = latestEntryText(entries);
        return ExceptionalSupplier.of(() -> MAPPER.writeValueAsBytes(
                new StateWire(decision.policy().wire(), awayWindow(decision),
                        prompt, latest, sorted))).execute();
    }

    private static String latestEntryText(final List<CheckInEntry> entries) {
        return entries.stream()
                .max(Comparator.comparing(CheckInEntry::timestamp))
                .map(CheckInEntry::notes)
                .orElse(null);
    }

    private String prompt(final Decision decision, final List<SubTask> subTasks) {
        if (decision.policy() == PromptPolicy.QUIET) {
            return null;
        }
        final List<String> titles = Objects.isNull(subTasks)
                ? List.of()
                : subTasks.stream().map(SubTask::title).toList();
        return ollama.phrasePrompt(decision.policy(), titles, decision.awayWindow())
                .response();
    }

    private static AwayWindowWire awayWindow(final Decision decision) {
        final PresenceWindow window = decision.awayWindow();
        return Objects.isNull(window)
                ? null
                : new AwayWindowWire(window.start().toString(), window.end().toString());
    }

    private static List<SubTask> openSubTasks(final List<SubTask> catalogued) {
        // The catalog is the source of truth; sort by id for a stable
        // response.
        return catalogued.stream()
                .sorted(Comparator.comparing(SubTask::id))
                .toList();
    }

    // The mapping-history fallback for an unconfigured Jira: snapshot
    // order is append order, so the latest record per sub-task id wins;
    // sorted by id for a stable response.
    private static List<SubTask> openMappedSubTasks(final List<MappingRecord> records) {
        final Map<String, MappingRecord> latest = new LinkedHashMap<>();
        for (final MappingRecord record : records) {
            final MappingRecord previous = latest.get(record.subTaskId());
            if (Objects.isNull(previous) || record.mappedAt().isAfter(previous.mappedAt())) {
                latest.put(record.subTaskId(), record);
            }
        }
        return latest.values().stream()
                .sorted(Comparator.comparing(MappingRecord::subTaskId))
                .map(record -> new SubTask(record.subTaskId(), record.subTaskTitle()))
                .toList();
    }

    private static void send(final HttpExchange exchange, final int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    private static void send(final HttpExchange exchange, final int status, final byte[] body)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        final OutputStream out = exchange.getResponseBody();
        out.write(body);
        out.close();
        exchange.close();
    }

    // Wire shape of the state response; component order is the JSON
    // field order. The away window is omitted unless the policy is
    // away-recovery (FR-2). The phrased prompt is omitted unless a
    // prompt is due (ask or away-recovery).
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record StateWire(String policy, AwayWindowWire awayWindow, String prompt,
            String latestCheckIn, List<SubTask> subTasks) {
    }

    record AwayWindowWire(String start, String end) {
    }
}
