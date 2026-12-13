package org.matsim.agentic;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Writes artifacts under the supplied output directory. Line streams (.jsonl and .csv)
 * are appended line-by-line, optionally through a bounded-buffer GZIP stream;
 * single-document files (manifest, roster, progress, status, api-usage) are replaced
 * atomically. Simulation archives use grouped subdirectories under {@code agentic/};
 * standalone tool/unit writers keep flat paths. Thread-safe.
 */
public final class OutputWriter implements AutoCloseable {

    public static final String ARCHIVE_DIR = "agentic";
    public static final String MANIFEST = "manifest.json";
    public static final String ROSTER = "roster.json";
    public static final String ATTEMPTS = "attempts.jsonl";
    public static final String DECISIONS = "decisions.jsonl";
    public static final String EXPERIENCES = "experiences.jsonl";
    public static final String POLICIES = "policies.jsonl";
    public static final String TOLL_OBSERVATIONS = "toll-observations.jsonl";
    public static final String METRICS = "metrics.jsonl";
    public static final String TRIP_PANEL = "trip-panel.csv";
    public static final String PROGRESS = "progress.json";
    public static final String STATUS = "status.json";
    public static final String API_USAGE = "api-usage.json";
    public static final String INTEGRITY = "integrity.json";
    public static final String PROMPT_TEMPLATES = "prompt-templates.json";

    private static final Set<String> ROOT_DOCS = Set.of(
            MANIFEST, ROSTER, PROGRESS, STATUS, API_USAGE, INTEGRITY, PROMPT_TEMPLATES);

    private static final Map<String, String> ARCHIVE_PATHS;
    static {
        var map = new LinkedHashMap<String, String>();
        // summary/
        map.put("metrics.jsonl", "summary/metrics.jsonl");
        map.put("link-hours.jsonl", "summary/link-hours.jsonl");
        map.put("entry-queues.jsonl", "summary/entry-queues.jsonl");
        // panel/
        map.put("trip-panel.csv", "panel/trip-panel.csv");
        // traveler/
        for (String name : List.of(
                "cohort.jsonl", "profiles.jsonl", "information-groups.jsonl",
                "candidates.jsonl", "candidate-quality.jsonl",
                "decision-contexts.jsonl", "context-samples.jsonl",
                "attempts.jsonl", "llm-results.jsonl", "decisions.jsonl",
                "choice-transitions.jsonl", "executed-route-checks.jsonl", "experiences.jsonl",
                "memory-contexts.jsonl", "memory-attempts.jsonl", "memory-updates.jsonl", "memory-final.jsonl",
                "route-use.jsonl", "payment-memory-final.jsonl",
                "ledger-views.jsonl",
                "navigation-observations.jsonl", "navigation-predictions.jsonl", "navigation-fifo-adjustments.jsonl",
                "baseline-parameters.json", "baseline-contexts.jsonl", "baseline-choices.jsonl")) {
            map.put(name, "traveler/" + name);
        }
        // manager/
        for (String name : List.of(
                "policies.jsonl", "policy-applications.jsonl", "fixed-toll-policy.json",
                "manager-public-environment.json", "manager-contexts.jsonl", "manager-contexts-full.jsonl",
                "manager-input-sizes.jsonl", "manager-attempts.jsonl", "manager-decisions.jsonl",
                "manager-fallbacks.jsonl", "manager-policy-evaluations.jsonl",
                "manager-memory-contexts.jsonl", "manager-memory-attempts.jsonl",
                "manager-memory-updates.jsonl", "manager-memory-fallbacks.jsonl",
                "toll-payments.jsonl", "person-payments.jsonl", "toll-observations.jsonl")) {
            map.put(name, "manager/" + name);
        }
        ARCHIVE_PATHS = Collections.unmodifiableMap(map);
    }

    private final Path dir;
    private final boolean compressStreams;
    private final boolean groupedArchive;
    private final Map<String, BufferedWriter> lines = new HashMap<>();
    private final Map<String, Long> lineCounts = new TreeMap<>();
    private final Map<String, Map<String, String>> promptTemplates = new LinkedHashMap<>();
    private boolean closed;

    public OutputWriter(Path agenticDir) throws IOException {
        this(agenticDir, false, false);
    }

    /** Compression changes only the physical suffix (.gz), never row contents. */
    public OutputWriter(Path agenticDir, boolean compressStreams) throws IOException {
        this(agenticDir, compressStreams, false);
    }

    public OutputWriter(Path agenticDir, boolean compressStreams, boolean groupedArchive) throws IOException {
        this.dir = agenticDir;
        this.compressStreams = compressStreams;
        this.groupedArchive = groupedArchive;
        Files.createDirectories(agenticDir);
        // A reused directory must never retain a previous run's successful status.
        atomicDoc(STATUS, Map.of("complete", false, "integrityVerified", false, "phase", "running"));
    }

    /** Creates the grouped simulation archive writer under {@code <output>/agentic/}. */
    public static OutputWriter groupedArchive(Path agenticDir) throws IOException {
        return new OutputWriter(agenticDir, true, true);
    }

    /** Resolves a logical filename to its canonical path inside a grouped simulation archive. */
    public static String resolveArchivePath(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Output name cannot be blank");
        if (ROOT_DOCS.contains(name)) return name;
        String mapped = ARCHIVE_PATHS.get(name);
        if (mapped != null) return mapped;
        if (ARCHIVE_PATHS.containsValue(name)) return name;
        throw new IllegalArgumentException("Unmapped archive output file: " + name);
    }

    public String resolvePath(String name) {
        if (!groupedArchive) return name;
        return resolveArchivePath(name);
    }

    private static boolean compressibleStream(String logicalPath) {
        return logicalPath.endsWith(".jsonl") || logicalPath.endsWith(".csv");
    }

    private BufferedWriter lineWriter(String logicalPath) throws IOException {
        BufferedWriter w = lines.get(logicalPath);
        if (w == null) {
            boolean gzip = compressStreams && compressibleStream(logicalPath);
            Path file = dir.resolve(gzip ? logicalPath + ".gz" : logicalPath);
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            if (gzip) {
                var stream = new BufferedOutputStream(Files.newOutputStream(file,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE), 65536);
                try {
                    // syncFlush makes each explicit flush visible without closing/reopening
                    // the compressor or collecting a day's records in memory.
                    w = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(stream, 65536, true),
                            StandardCharsets.UTF_8), 16384);
                } catch (IOException | RuntimeException error) {
                    try { stream.close(); } catch (IOException closeError) { error.addSuppressed(closeError); }
                    throw error;
                }
            } else w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            lines.put(logicalPath, w);
        }
        return w;
    }

    public void appendLine(String name, Object json) {
        appendRawJsonLine(name, Json.write(json));
    }

    /** Write a pre-serialized single-line JSON record without re-serializing under the writer lock. */
    public void appendRawJsonLine(String name, String rawJson) {
        if (rawJson == null || rawJson.indexOf('\n') >= 0 || rawJson.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("JSONL record must be a single line: " + name);
        }
        appendRawLine(name, rawJson);
    }

    /** Append one RFC-4180 single-line CSV row, normalizing embedded line breaks inside text cells. */
    public void appendCsvRow(String name, List<?> cells) {
        appendRawLine(name, formatCsvRow(cells));
    }

    private void appendRawLine(String name, String singleLine) {
        String logical = resolvePath(name);
        synchronized (this) {
            requireOpen();
            try {
                BufferedWriter w = lineWriter(logical);
                w.write(singleLine);
                w.newLine();
                lineCounts.merge(logical, 1L, Long::sum);
            } catch (IOException e) {
                throw new LlmException("write failed: " + logical, e);
            }
        }
    }

    static String formatCsvRow(List<?> cells) {
        var sb = new StringBuilder(cells.size() * 16);
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append(',');
            Object cell = cells.get(i);
            if (cell == null) continue;
            if (cell instanceof Number || cell instanceof Boolean) {
                sb.append(cell);
                continue;
            }
            String text = sanitizeCsvText(cell.toString());
            boolean quote = text.indexOf(',') >= 0 || text.indexOf('"') >= 0
                    || (!text.isEmpty() && (Character.isWhitespace(text.charAt(0))
                    || Character.isWhitespace(text.charAt(text.length() - 1))));
            if (!quote) {
                sb.append(text);
            } else {
                sb.append('"');
                for (int k = 0; k < text.length(); k++) {
                    char ch = text.charAt(k);
                    if (ch == '"') sb.append("\"\"");
                    else sb.append(ch);
                }
                sb.append('"');
            }
        }
        return sb.toString();
    }

    private static String sanitizeCsvText(String raw) {
        if (raw.indexOf('\n') < 0 && raw.indexOf('\r') < 0) return raw;
        var sb = new StringBuilder(raw.length());
        boolean lastWasBreak = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\r' || ch == '\n') {
                if (!lastWasBreak) sb.append(' ');
                lastWasBreak = true;
            } else {
                sb.append(ch);
                lastWasBreak = false;
            }
        }
        return sb.toString();
    }

    public void writeDoc(String name, Object json) {
        String raw = Json.write(json);
        String logical = resolvePath(name);
        synchronized (this) {
            requireOpen();
            try {
                atomicDocRaw(logical, raw);
            } catch (IOException e) {
                throw new LlmException("write failed: " + logical, e);
            }
        }
    }

    public synchronized void flush() {
        requireOpen();
        for (var entry : lines.entrySet()) {
            try {
                entry.getValue().flush();
            } catch (IOException error) {
                throw new LlmException("flush failed: " + entry.getKey(), error);
            }
        }
    }

    public void manifest(Object j) { writeDoc(MANIFEST, j); }
    public void roster(Object j) { writeDoc(ROSTER, j); }
    public void attempt(Object j) { appendLine(ATTEMPTS, j); }
    public void decision(Object j) { appendLine(DECISIONS, j); }
    public void experience(Object j) { appendLine(EXPERIENCES, j); }
    public void policy(Object j) { appendLine(POLICIES, j); }
    public void tollObservation(Object j) { appendLine(TOLL_OBSERVATIONS, j); }
    public void metric(Object j) { appendLine(METRICS, j); }
    public void progress(Object j) { writeDoc(PROGRESS, j); }
    public void status(Object j) { writeDoc(STATUS, j); }
    public void apiUsage(Object j) { writeDoc(API_USAGE, j); }

    /** Register a system prompt once by SHA-256 hash and persist prompt-templates.json on new entries. */
    public String registerPromptTemplate(String role, String systemPrompt) {
        String hash = TravelerPromptRenderer.hash(systemPrompt);
        String snapshot = null;
        synchronized (this) {
            requireOpen();
            if (!promptTemplates.containsKey(hash)) {
                var entry = new LinkedHashMap<String, String>();
                entry.put("role", role);
                entry.put("system", systemPrompt);
                promptTemplates.put(hash, entry);
                snapshot = Json.write(promptTemplates);
            }
            if (snapshot != null) {
                try {
                    atomicDocRaw(resolvePath(PROMPT_TEMPLATES), snapshot);
                } catch (IOException e) {
                    throw new LlmException("write failed: " + PROMPT_TEMPLATES, e);
                }
            }
        }
        return hash;
    }

    /** Close all streams, verify the stored bytes and row-count contract, then publish status last. */
    public synchronized void sealAndVerify(Map<String, Object> status, Map<String, Long> expectedRows) {
        requireOpen();
        try {
            close();
            var normalizedExpected = new TreeMap<String, Long>();
            for (var entry : expectedRows.entrySet()) {
                normalizedExpected.put(resolvePath(entry.getKey()), entry.getValue());
            }
            var files = new ArrayList<Map<String, Object>>();
            for (var entry : lineCounts.entrySet()) {
                String logical = entry.getKey();
                boolean gzip = compressStreams && compressibleStream(logical);
                String physical = gzip ? logical + ".gz" : logical;
                var checked = inspectJsonl(dir.resolve(physical), gzip);
                if (((Number) checked.get("records")).longValue() != entry.getValue())
                    throw new IOException("Record count differs for " + physical);
                var row = new LinkedHashMap<String, Object>(checked);
                row.put("name", physical); row.put("logicalName", logical); row.put("writtenRecords", entry.getValue());
                files.add(row);
            }
            for (var expected : normalizedExpected.entrySet()) {
                long actual = lineCounts.getOrDefault(expected.getKey(), 0L);
                if (actual != expected.getValue()) throw new IOException("Expected " + expected.getValue() + " records in "
                        + expected.getKey() + ", found " + actual);
            }
            var integrity = new LinkedHashMap<String, Object>();
            integrity.put("schemaVersion", 1); integrity.put("verified", true);
            integrity.put("scope", "All writer-produced line streams (.jsonl and .csv): full gzip CRC/trailer, newline and written-row count; SHA-256 covers stored bytes. Expected counts do not prove unique identities or semantic correctness.");
            integrity.put("expectedRows", normalizedExpected); integrity.put("files", files);
            atomicDoc(resolvePath(INTEGRITY), integrity);
            var finalStatus = new LinkedHashMap<>(status);
            finalStatus.put("integrityVerified", true); finalStatus.put("integrityFile", INTEGRITY);
            atomicDoc(resolvePath(STATUS), finalStatus);
        } catch (Exception failure) {
            var failed = new LinkedHashMap<>(status);
            if (failed.containsKey("complete")) failed.put("complete", false);
            if (failed.containsKey("validated")) failed.put("validated", false);
            failed.put("integrityVerified", false); failed.put("integrityError", failure.toString());
            try { atomicDoc(resolvePath(STATUS), failed); } catch (Exception writeFailure) { failure.addSuppressed(writeFailure); }
            throw new LlmException("Output integrity verification failed: " + dir, failure);
        }
    }

    static Map<String, Object> inspectJsonl(Path file, boolean gzip) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        long records = 0, uncompressedBytes = 0;
        int last = -1;
        try (var raw = new DigestInputStream(new BufferedInputStream(Files.newInputStream(file), 65536), digest);
             var data = gzip ? new GZIPInputStream(raw, 65536) : raw) {
            byte[] buffer = new byte[65536]; int n;
            while ((n = data.read(buffer)) != -1) {
                for (int i = 0; i < n; i++) if (buffer[i] == '\n') records++;
                if (n > 0) last = buffer[n - 1] & 0xff;
                uncompressedBytes += n;
            }
            // Digest the entire physical file, including any trailing bytes not consumed by the decoder.
            if (gzip) while (raw.read(buffer) != -1) { /* drain */ }
        }
        if (uncompressedBytes > 0 && last != '\n') throw new IOException("Line stream is missing its final newline: " + file);
        return Map.of("compressed", gzip, "bytes", Files.size(file), "uncompressedBytes", uncompressedBytes,
                "records", records, "sha256", HexFormat.of().formatHex(digest.digest()));
    }

    private void atomicDoc(String logicalPath, Object value) throws IOException {
        atomicDocRaw(logicalPath, Json.write(value));
    }

    private void atomicDocRaw(String logicalPath, String rawJson) throws IOException {
        Path target = dir.resolve(logicalPath);
        Path parent = target.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tempDir = parent != null ? parent : dir;
        Path temp = Files.createTempFile(tempDir, "." + target.getFileName() + "-", ".tmp");
        try {
            Files.writeString(temp, rawJson, StandardCharsets.UTF_8);
            try { Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        IOException failure = null;
        for (BufferedWriter w : lines.values()) {
            try { w.close(); } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        lines.clear();
        if (failure != null) throw new LlmException("close failed: " + dir, failure);
    }

    private void requireOpen() {
        if (closed) throw new LlmException("output writer is closed: " + dir);
    }
}
