package org.dempsay.pulse;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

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
 * <p>Open sub-tasks are those the service knows about: mapping records
 * snapshot the sub-task id and title at mapping time (FR-7), so the list
 * dedupes by sub-task id — the latest snapshot wins — and sorts by id for
 * a stable response. A store read failure answers 500.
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
    private final PromptReplyStore replies;
    private final Scheduler scheduler;
    private final Clock clock;
    private final OllamaClient ollama;

    /**
     * Creates an endpoint reading through the given store ports.
     *
     * @param events presence-event store to read through
     * @param entries check-in entry store to read through
     * @param mappings mapping-record store to read through
     * @param replies one-tap reply store to read through
     * @param scheduler policy scheduler deciding the prompt policy
     * @param clock clock supplying the current instant
     * @param ollama client phrasing the prompt when one is due
     * @since 1.0.0
     */
    public StateEndpoint(final PresenceEventStore events,
            final CheckInEntryStore entries,
            final MappingRecordStore mappings,
            final PromptReplyStore replies,
            final Scheduler scheduler,
            final Clock clock,
            final OllamaClient ollama) {
        this.events = Objects.requireNonNull(events, "events");
        this.entries = Objects.requireNonNull(entries, "entries");
        this.mappings = Objects.requireNonNull(mappings, "mappings");
        this.replies = Objects.requireNonNull(replies, "replies");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ollama = Objects.requireNonNull(ollama, "ollama");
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
        final ExceptionalResponse<List<MappingRecord>> mapped = mappings.findAll();
        if (mapped.wasError()) {
            send(exchange, 500);
            return;
        }
        final ExceptionalResponse<List<PromptReply>> replied = replies.findAll();
        if (replied.wasError()) {
            send(exchange, 500);
            return;
        }
        final ExceptionalResponse<byte[]> rendered = render(
                scheduler.decision(clock.instant(), observed.response(),
                        recorded.response(), replied.response()),
                mapped.response());
        if (rendered.wasError()) {
            send(exchange, 500);
            return;
        }
        send(exchange, 200, rendered.response());
    }

    private ExceptionalResponse<byte[]> render(final Decision decision,
            final List<MappingRecord> records) {
        final List<SubTaskWire> subTasks = openSubTasks(records);
        // Phrase the prompt only when one is due; Ollama falls back to a
        // canned prompt on any failure so a prompt is never suppressed.
        final String prompt = prompt(decision, subTasks);
        return ExceptionalSupplier.of(() -> MAPPER.writeValueAsBytes(
                new StateWire(decision.policy().wire(), awayWindow(decision),
                        prompt, subTasks))).execute();
    }

    private String prompt(final Decision decision, final List<SubTaskWire> subTasks) {
        if (decision.policy() == PromptPolicy.QUIET) {
            return null;
        }
        final List<String> titles = subTasks.stream().map(SubTaskWire::title).toList();
        return ollama.phrasePrompt(decision.policy(), titles, decision.awayWindow())
                .response();
    }

    private static AwayWindowWire awayWindow(final Decision decision) {
        final PresenceWindow window = decision.awayWindow();
        return Objects.isNull(window)
                ? null
                : new AwayWindowWire(window.start().toString(), window.end().toString());
    }

    private static List<SubTaskWire> openSubTasks(final List<MappingRecord> records) {
        // Append order is the snapshot order: for a repeated sub-task id
        // the latest record wins.
        final Map<String, String> latest = new LinkedHashMap<>();
        for (final MappingRecord record : records) {
            latest.put(record.subTaskId(), record.subTaskTitle());
        }
        return latest.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new SubTaskWire(entry.getKey(), entry.getValue()))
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
            List<SubTaskWire> subTasks) {
    }

    record AwayWindowWire(String start, String end) {
    }

    record SubTaskWire(String id, String title) {
    }
}