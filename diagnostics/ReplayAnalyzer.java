package diagnostics;

import client.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads saved JSONL replay files and generates visibility-safe turn-by-turn diagnostic summaries.
 *
 * <p>Enforces the hidden-information rule: opponent bomb countdowns are always represented as
 * {@code null} / {@code "UNKNOWN"} and never inferred or reconstructed.
 */
public final class ReplayAnalyzer {

    public static final class ParsedReplay {
        public final Map<String, Object> matchStart;
        public final List<Map<String, Object>> turns;
        public final Map<String, Object> matchEnd;

        public ParsedReplay(
            Map<String, Object> matchStart,
            List<Map<String, Object>> turns,
            Map<String, Object> matchEnd
        ) {
            this.matchStart = matchStart;
            this.turns = turns;
            this.matchEnd = matchEnd;
        }
    }

    private ReplayAnalyzer() {}

    public static ParsedReplay load(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Map<String, Object> start = null;
        List<Map<String, Object>> turns = new ArrayList<>();
        Map<String, Object> end = null;

        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            Map<String, Object> obj = Json.parseObject(line);
            String type = Json.asString(obj, "type", "");
            switch (type) {
                case "match_start" -> start = obj;
                case "turn" -> {
                    sanitizeTurnBombVisibility(obj);
                    turns.add(obj);
                }
                case "match_end" -> end = obj;
                default -> {
                    // Ignore unknown line types forward-compatibly.
                }
            }
        }
        return new ParsedReplay(start, turns, end);
    }

    /**
     * Ensures no opponent or unestablished bomb countdown is ever exposed, even when reading
     * an external or modified replay file.
     */
    private static void sanitizeTurnBombVisibility(Map<String, Object> turnObj) {
        Map<String, Object> bomb = Json.asObject(turnObj.get("placedBomb"));
        if (bomb == null) {
            return;
        }
        String owner = Json.asString(bomb, "owner", "OPPONENT_OR_UNKNOWN");
        if (!"SELF".equals(owner)) {
            Map<String, Object> clean = new LinkedHashMap<>(bomb);
            clean.put("pt", null);
            clean.put("cd", null);
            turnObj.put("placedBomb", clean);
        }
    }

    /**
     * Formats an evidence-based diagnostic report using only SDK-visible fields recorded in the replay.
     */
    public static String formatDiagnosticReport(Path file) throws IOException {
        ParsedReplay replay = load(file);
        StringBuilder sb = new StringBuilder();
        sb.append("=== Replay Diagnostic Report ===\n");
        sb.append("File: ").append(file.getFileName()).append('\n');

        if (replay.matchStart != null) {
            sb.append("Match ID: ").append(Json.asString(replay.matchStart, "matchId", "-"))
              .append(" | Seat: ").append(Json.asString(replay.matchStart, "you", "-"))
              .append(" | Size: ").append(Json.asInt(replay.matchStart, "size", 9)).append('\n');
            sb.append("Start Pos: ").append(formatCoord(replay.matchStart.get("startPos")))
              .append(" | Opp Start: ").append(formatCoord(replay.matchStart.get("oppStart")))
              .append(" | Obstacles: ").append(Json.asCoordList(replay.matchStart.get("obstacles")).size())
              .append('\n');
        }

        sb.append("\n--- Turn-by-Turn SDK Evidence ---\n");
        for (Map<String, Object> turn : replay.turns) {
            int t = Json.asInt(turn, "t", -1);
            String pos = formatCoord(turn.get("pos"));
            String opp = turn.get("opp") != null ? formatCoord(turn.get("opp")) : "IN_FOG";
            List<Object> legal = Json.asArray(turn.get("legalMoves"));
            boolean hasBomb = Json.asBoolean(turn, "hasBomb", false);
            boolean pickup = Json.asBoolean(turn, "pickup", false);
            int strikes = Json.asInt(turn, "strikes", 0);
            Map<String, Object> act = Json.asObject(turn.get("action"));
            String actDesc = formatAction(act);
            boolean sdkValid = isActionValidPerRecordedState(act, legal, hasBomb);

            sb.append("t=").append(t)
              .append(" pos=").append(pos)
              .append(" opp=").append(opp)
              .append(" legal=").append(legal != null ? legal : List.of())
              .append(" action=").append(actDesc)
              .append(" validPerSdk=").append(sdkValid)
              .append(" hasBomb=").append(hasBomb)
              .append(" pickup=").append(pickup)
              .append(" strikes=").append(strikes);

            Map<String, Object> bomb = Json.asObject(turn.get("placedBomb"));
            if (bomb != null) {
                String owner = Json.asString(bomb, "owner", "OPPONENT_OR_UNKNOWN");
                Object cdVal = "SELF".equals(owner) ? bomb.get("cd") : null;
                String cdStr = cdVal != null ? String.valueOf(cdVal) : "UNKNOWN";
                sb.append(" placedBomb={pos=").append(formatCoord(bomb.get("pos")))
                  .append(", owner=").append(owner)
                  .append(", cd=").append(cdStr).append('}');
            }
            sb.append('\n');
        }

        if (replay.matchEnd != null) {
            sb.append("\n--- Match Result ---\n");
            sb.append("Result: ").append(Json.asString(replay.matchEnd, "result", "-"))
              .append(" | Winner: ").append(Json.asString(replay.matchEnd, "winner", "DRAW"))
              .append(" | Reason: ").append(Json.asString(replay.matchEnd, "reason", "UNKNOWN"))
              .append(" | Final Turn: ").append(Json.asInt(replay.matchEnd, "t", 0))
              .append('\n');
            Map<String, Object> finalPos = Json.asObject(replay.matchEnd.get("finalPositions"));
            if (finalPos != null) {
                sb.append("Final Positions: A=").append(formatCoord(finalPos.get("A")))
                  .append(" B=").append(formatCoord(finalPos.get("B"))).append('\n');
            }
        }
        return sb.toString();
    }

    private static boolean isActionValidPerRecordedState(
        Map<String, Object> act,
        List<Object> legalMoves,
        boolean hasBomb
    ) {
        if (act == null) {
            return false;
        }
        String type = Json.asString(act, "type", "");
        if ("MOVE".equals(type)) {
            String dir = Json.asString(act, "direction", "");
            return legalMoves != null && legalMoves.contains(dir);
        }
        if ("BOMB".equals(type)) {
            int cd = Json.asInt(act, "countdown", 0);
            return hasBomb && cd >= 2 && cd <= 5;
        }
        return false;
    }

    private static String formatAction(Map<String, Object> act) {
        if (act == null) {
            return "null";
        }
        String type = Json.asString(act, "type", "");
        if ("MOVE".equals(type)) {
            return "MOVE(" + Json.asString(act, "direction", "?") + ")";
        }
        if ("BOMB".equals(type)) {
            return "BOMB(cd=" + act.get("countdown") + ")";
        }
        return type;
    }

    private static String formatCoord(Object val) {
        if (val == null) {
            return "null";
        }
        try {
            int[] c = Json.asCoord(val);
            return "[" + c[0] + "," + c[1] + "]";
        } catch (RuntimeException e) {
            return String.valueOf(val);
        }
    }
}
