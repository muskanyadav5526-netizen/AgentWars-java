package diagnostics;

import client.Action;
import client.EndInfo;
import client.Json;
import client.StartInfo;
import client.TurnState;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Records per-match JSONL replay logs containing only information legitimately available to our
 * agent via the SDK.
 *
 * <p>Security & visibility guarantees:
 * <ul>
 *   <li>Never logs {@code resumeToken}, {@code TEAM_TOKEN}, or other credentials.</li>
 *   <li>Never reconstructs or exposes opponent bomb countdowns (always {@code null} / UNKNOWN).</li>
 *   <li>Only records our own bomb countdown when both ownership is established from observed
 *       actions/state and {@code state.placed.cd} is explicitly exposed by the SDK.</li>
 *   <li>All I/O errors are caught safely so logging never interrupts or breaks {@code Play}.</li>
 * </ul>
 */
public final class MatchLogger {

    private static final DateTimeFormatter FILE_TS_FMT =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);
    private static final AtomicLong SEQ = new AtomicLong(0L);

    private final Path replayFile;
    private final String you;
    private BufferedWriter writer;
    private boolean disabled;
    private boolean warnedOnce;

    // Ownership tracking for bombs legitimately placed by our own agent.
    private int[] pendingOwnBombPos;
    private int pendingOwnBombTurn = -1;
    private boolean ownBombConfirmedInState;

    public MatchLogger(StartInfo start) {
        this(start, resolveDefaultReplayDir());
    }

    public MatchLogger(StartInfo start, Path replayDir) {
        this.you = start != null ? start.you : null;
        Path target = null;
        try {
            Path dir = replayDir != null ? replayDir : Path.of("replays");
            Files.createDirectories(dir);
            String ts = FILE_TS_FMT.format(Instant.now());
            String safeMatchId = sanitizeId(start != null ? start.matchId : null);
            String seat = sanitizeId(this.you != null ? this.you : "X");
            long seq = SEQ.incrementAndGet();
            target = dir.resolve("match-" + ts + "-" + safeMatchId + "-seat" + seat + "-" + seq + ".jsonl");
            this.writer = Files.newBufferedWriter(
                target,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            );
            writeMatchStart(start);
        } catch (Throwable t) {
            this.disabled = true;
            closeQuietly();
            warnOnce("Failed to initialize replay file: " + t.getMessage());
            target = null;
        }
        this.replayFile = target;
    }

    public Path getReplayFile() {
        return replayFile;
    }

    public boolean isDisabled() {
        return disabled;
    }

    public void safeLogTurn(TurnState state, Action chosenAction) {
        if (disabled || state == null) {
            return;
        }
        try {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("type", "turn");
            record.put("ts", Instant.now().toString());
            record.put("t", state.t);
            record.put("pos", copyCoord(state.pos));
            record.put("opp", copyCoord(state.opp));

            List<String> legalMoves = (state.board != null && state.pos != null)
                ? state.board.legalMoves(state.pos, state.opp)
                : List.of();
            record.put("legalMoves", legalMoves);
            record.put("visibleTrails", copyCoordList(state.trails));
            record.put("knownTrails", state.board != null ? copyCoordList(state.board.getAllKnownTrails()) : List.of());
            record.put("pickup", state.pickup);
            record.put("hasBomb", state.hasBomb);
            record.put("strikes", state.strikes);
            record.put("placedBomb", buildPlacedBombRecord(state));
            record.put("action", buildActionRecord(chosenAction));

            writeLine(Json.stringify(record));

            // After recording turn t, track if our agent chose to place its held bomb on this turn.
            if (chosenAction != null && "BOMB".equals(chosenAction.type) && state.hasBomb && state.pos != null) {
                pendingOwnBombPos = copyCoord(state.pos);
                pendingOwnBombTurn = state.t;
                ownBombConfirmedInState = false;
            } else if (state.hasBomb) {
                // Holding a new/unplaced bomb clears any prior placed-bomb ownership tracking.
                pendingOwnBombPos = null;
                pendingOwnBombTurn = -1;
                ownBombConfirmedInState = false;
            }
        } catch (Throwable t) {
            disableOnError("Failed to log turn: " + t.getMessage());
        }
    }

    public void safeLogMatchEnd(EndInfo end) {
        if (disabled) {
            return;
        }
        try {
            if (end != null) {
                Map<String, Object> record = new LinkedHashMap<>();
                record.put("type", "match_end");
                record.put("ts", Instant.now().toString());
                record.put("winner", end.winner);
                record.put("you", you);
                String result = end.isDraw() ? "DRAW" : (end.didWin(you) ? "WIN" : "LOSS");
                record.put("result", result);
                record.put("reason", end.reason);
                record.put("t", end.t);

                Map<String, Object> finalPositions = extractFinalPositions(end.finalBoard);
                record.put("finalPositions", finalPositions);
                writeLine(Json.stringify(record));
            }
        } catch (Throwable t) {
            warnOnce("Failed to log match end: " + t.getMessage());
        } finally {
            closeQuietly();
        }
    }

    private void writeMatchStart(StartInfo start) throws IOException {
        if (start == null) {
            return;
        }
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("type", "match_start");
        record.put("ts", Instant.now().toString());
        record.put("matchId", start.matchId);
        // Never record start.resumeToken or TEAM_TOKEN.
        record.put("you", start.you);
        record.put("size", start.size);
        record.put("startPos", copyCoord(start.pos));
        record.put("oppStart", copyCoord(start.oppStart));
        record.put("obstacles", copyCoordList(start.obstacles));
        record.put("turnTimeoutMs", start.turnTimeoutMs);
        record.put("maxStrikes", start.maxStrikes);
        writeLine(Json.stringify(record));
    }

    private Map<String, Object> buildPlacedBombRecord(TurnState state) {
        TurnState.PlacedBomb placed = state.placed;
        if (placed == null || placed.pos == null) {
            if (ownBombConfirmedInState) {
                pendingOwnBombPos = null;
                pendingOwnBombTurn = -1;
                ownBombConfirmedInState = false;
            }
            return null;
        }

        boolean matchesOwnPending = pendingOwnBombPos != null
            && !state.hasBomb
            && placed.pos[0] == pendingOwnBombPos[0]
            && placed.pos[1] == pendingOwnBombPos[1]
            && Math.abs(placed.pt - pendingOwnBombTurn) <= 1;

        if (matchesOwnPending) {
            ownBombConfirmedInState = true;
        } else {
            // Either an opponent bomb or unestablished ownership: clear pending own marker if pos differs.
            if (pendingOwnBombPos != null
                    && (placed.pos[0] != pendingOwnBombPos[0] || placed.pos[1] != pendingOwnBombPos[1])) {
                pendingOwnBombPos = null;
                pendingOwnBombTurn = -1;
                ownBombConfirmedInState = false;
            }
        }

        Map<String, Object> bombObj = new LinkedHashMap<>();
        bombObj.put("pos", copyCoord(placed.pos));
        if (matchesOwnPending) {
            bombObj.put("owner", "SELF");
            bombObj.put("pt", placed.pt);
            // Record countdown ONLY when the SDK actually exposes it.
            bombObj.put("cd", placed.cd);
        } else {
            // Opponent / unestablished bomb: countdown MUST remain null (UNKNOWN).
            bombObj.put("owner", "OPPONENT_OR_UNKNOWN");
            bombObj.put("pt", null);
            bombObj.put("cd", null);
        }
        return bombObj;
    }

    private static Map<String, Object> buildActionRecord(Action action) {
        if (action == null) {
            return null;
        }
        Map<String, Object> act = new LinkedHashMap<>();
        act.put("type", action.type);
        act.put("direction", action.direction);
        act.put("countdown", "BOMB".equals(action.type) ? action.countdown : null);
        return act;
    }

    private static Map<String, Object> extractFinalPositions(Map<String, Object> finalBoard) {
        if (finalBoard == null) {
            return null;
        }
        Map<String, Object> positions = new LinkedHashMap<>();
        if (finalBoard.containsKey("posA")) {
            positions.put("A", safeCoord(finalBoard.get("posA")));
        }
        if (finalBoard.containsKey("posB")) {
            positions.put("B", safeCoord(finalBoard.get("posB")));
        }
        return positions.isEmpty() ? null : positions;
    }

    private static int[] safeCoord(Object val) {
        if (val instanceof int[] arr && arr.length >= 2) {
            return new int[] { arr[0], arr[1] };
        }
        try {
            return Json.asCoord(val);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void writeLine(String jsonLine) throws IOException {
        if (writer == null) {
            return;
        }
        writer.write(jsonLine);
        writer.newLine();
        writer.flush();
    }

    private void disableOnError(String message) {
        disabled = true;
        warnOnce(message);
        closeQuietly();
    }

    private void closeQuietly() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // Ignore close failures.
            } finally {
                writer = null;
            }
        }
    }

    private void warnOnce(String message) {
        if (!warnedOnce) {
            warnedOnce = true;
            System.err.println("[MatchLogger] " + message);
        }
    }

    private static Path resolveDefaultReplayDir() {
        String env = System.getenv("REPLAY_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env.trim());
        }
        return Path.of("replays");
    }

    private static String sanitizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < 40; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() == 0 ? "unknown" : sb.toString();
    }

    private static int[] copyCoord(int[] c) {
        return c != null && c.length >= 2 ? new int[] { c[0], c[1] } : null;
    }

    private static List<int[]> copyCoordList(List<int[]> list) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<int[]> out = new ArrayList<>(list.size());
        for (int[] c : list) {
            int[] copy = copyCoord(c);
            if (copy != null) {
                out.add(copy);
            }
        }
        return out;
    }
}
