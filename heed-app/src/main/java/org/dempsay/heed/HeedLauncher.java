package org.dempsay.heed;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.CountDownLatch;

import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.store.fs.FileSystemAetherResourceStore;
import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.DailySummary;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.PromptReply;
import org.dempsay.heed.api.StructuredRecord;
import org.dempsay.heed.api.UnmatchedPost;
import org.dempsay.heed.api.WorkingHours;
import org.dempsay.heed.core.config.HeedConfig;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.heed.core.service.DailySummarizer;
import org.dempsay.heed.core.service.Scheduler;
import org.dempsay.heed.core.service.WeeklyRollup;

/** Production entry point for the container and foreground service. */
public final class HeedLauncher {
    private static final CountDownLatch STOP = new CountDownLatch(1);

    private HeedLauncher() {
    }

    public static void main(final String[] arguments) throws Exception {
        final HeedConfig config = configuration();
        Files.createDirectories(config.dataDirectory());
        final Clock clock = Clock.systemUTC();
        final AetherPresenceEventStore events = new AetherPresenceEventStore(
                fs(config, PresenceEvent.class, "presence-events"));
        final AetherCheckInEntryStore entries = new AetherCheckInEntryStore(
                fs(config, CheckInEntry.class, "entries"));
        final AetherMappingRecordStore mappings = new AetherMappingRecordStore(
                fs(config, MappingRecord.class, "mappings"));
        final AetherPromptReplyStore replies = new AetherPromptReplyStore(
                fs(config, PromptReply.class, "replies"));
        final AetherDailySummaryStore summaries = new AetherDailySummaryStore(
                fs(config, DailySummary.class, "summaries"));
        final AetherStructuredRecordStore structured = new AetherStructuredRecordStore(
                fs(config, StructuredRecord.class, "structured"));
        final AetherUnmatchedPostStore posts = new AetherUnmatchedPostStore(
                fs(config, UnmatchedPost.class, "unmatched-posts"));
        final SubTaskCatalog catalog = JiraSubTaskCatalog.fromEnvironment();
        final SubTaskCatalog rollupCatalog = catalog == null
                ? () -> org.dempsay.utils.exceptional.api.ExceptionalResponse.success(
                        java.util.List.of()) : catalog;
        final OllamaClient ollama = new OllamaClient(config.ollamaUrl(),
                config.ollamaModel(), OllamaClient.DEFAULT_TIMEOUT);
        final DailySummarizer summarizer = new DailySummarizer(entries, mappings,
                catalog, summaries, posts, config.workingHours(), clock);
        final HttpAdapter adapter = HttpAdapter.start(config).response();
        final StateEndpoint state = new StateEndpoint(events, entries, mappings,
                catalog, replies, new StateEndpoint.Runtime(
                        new Scheduler(config.workingHours(), config.inputLull()), clock, ollama));
        adapter.createUnauthenticatedContext("/health", new HealthEndpoint());
        adapter.createContext("/state", state);
        adapter.createContext("/events", new PresenceEventsEndpoint(events, clock,
                config.maxClockSkew(), summarizer));
        adapter.createContext("/entries", new CheckInEntriesEndpoint(entries, events,
                clock, config.maxClockSkew(), ollama));
        adapter.createContext("/replies", new PromptRepliesEndpoint(replies, clock,
                config.maxClockSkew()));
        adapter.createContext("/week", new WeekEndpoint(new WeeklyRollup(entries,
                mappings, rollupCatalog, config.workingHours(), clock)));
        Runtime.getRuntime().addShutdownHook(new Thread(STOP::countDown));
        STOP.await();
        adapter.close();
    }

    private static <T> AetherResourceStore<T> fs(final HeedConfig config,
            final Class<T> type, final String name) {
        return new FileSystemAetherResourceStore<>(config.dataDirectory().resolve(name), type);
    }

    private static HeedConfig configuration() throws IOException {
        final String keyFile = env("HEED_API_KEY_FILE", "/run/secrets/heed_api_key");
        final String key = Files.readString(Path.of(keyFile)).trim();
        if (key.isBlank()) {
            throw new IllegalArgumentException("HEED_API_KEY_FILE is empty");
        }
        final InetAddress bind = InetAddress.getByName(env("HEED_BIND_ADDRESS", "127.0.0.1"));
        final int port = Integer.parseInt(env("HEED_PORT", "18765"));
        final Path data = Path.of(env("HEED_DATA_DIR", "/data"));
        final String ollama = env("HEED_OLLAMA_URL", "http://host.docker.internal:11434");
        final String model = env("HEED_OLLAMA_MODEL", HeedConfig.DEFAULT_OLLAMA_MODEL);
        final String zone = env("HEED_TIME_ZONE", "America/Chicago");
        final WorkingHours hours = new WorkingHours(WorkingHours.defaults().days(),
                WorkingHours.defaults().start(), WorkingHours.defaults().end(),
                java.time.ZoneId.of(zone));
        return new HeedConfig(bind, port, data, hours, ollama, model, key,
                HeedConfig.DEFAULT_IDLE_THRESHOLD, HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                HeedConfig.DEFAULT_INPUT_LULL);
    }

    private static String env(final String name, final String fallback) {
        final String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
