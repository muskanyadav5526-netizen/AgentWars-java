import client.Action;
import client.AgentClient;
import client.EndInfo;
import client.StartInfo;
import client.TurnState;
import diagnostics.MatchLogger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import strategy.MatchMemory;
import strategy.StrategyEngine;

/**
 * AgentWars Java entry point implementing survival-first Isolation Arena play.
 */
public class Play {

    // Persistent state shared across all matches in a standard AgentClient.run session.
    private static final Map<String, Object> TOURNAMENT_STATE = new LinkedHashMap<>();
    // Per-match logger registry keyed by MatchMemory identity so MatchMemory and tournamentState remain untouched.
    private static final Map<MatchMemory, MatchLogger> MATCH_LOGGERS =
        Collections.synchronizedMap(new WeakHashMap<>());

    public static void main(String[] args) {
        AgentClient.run(Play::setupMatch, Play::onTurn, Play::onMatchEnd, TOURNAMENT_STATE);
    }

    /**
     * Called once at the beginning of each match.
     */
    public static Object setupMatch(StartInfo start, Map<String, Object> tournamentState) {
        MatchMemory memory = new MatchMemory(start);
        try {
            MATCH_LOGGERS.put(memory, new MatchLogger(start));
        } catch (Throwable ignored) {
            // Diagnostics must never interrupt match initialization.
        }
        return memory;
    }

    /**
     * Called on every turn. Returns a safe {@code move(direction)} or {@code placeBomb(countdown)}
     * comfortably before {@code state.deadlineMs}.
     */
    public static Action onTurn(
        TurnState state,
        Object matchState,
        Map<String, Object> tournamentState
    ) {
        MatchMemory mem = (matchState instanceof MatchMemory m
                && (state.board == null || m.size == state.board.size))
            ? m
            : MatchMemory.reconstructFallback(state);

        Action chosen = StrategyEngine.chooseAction(state, mem);
        MatchLogger logger = (matchState instanceof MatchMemory m) ? MATCH_LOGGERS.get(m) : null;
        if (logger != null) {
            try {
                logger.safeLogTurn(state, chosen);
            } catch (Throwable ignored) {
                // Logging failures must never prevent returning an action.
            }
        }
        return chosen;
    }

    /**
     * Called when a match finishes. Updates {@code tournamentState} cleanly across both
     * {@link Play#main} and {@link client.Profile}.
     */
    @SuppressWarnings("unchecked")
    public static void onMatchEnd(
        EndInfo end,
        Object matchState,
        Map<String, Object> tournamentState
    ) {
        MatchMemory mem = (matchState instanceof MatchMemory m) ? m : null;
        MatchLogger logger = (mem != null) ? MATCH_LOGGERS.remove(mem) : null;
        if (logger != null) {
            try {
                logger.safeLogMatchEnd(end);
            } catch (Throwable ignored) {
                // Logging failures must never interrupt match end handling.
            }
        }

        if (end == null || tournamentState == null) {
            return;
        }
        String you = (mem != null) ? mem.you : null;

        int played = asInt(tournamentState.get("played")) + 1;
        int wins = asInt(tournamentState.get("wins")) + (end.didWin(you) ? 1 : 0);
        int draws = asInt(tournamentState.get("draws")) + (end.isDraw() ? 1 : 0);
        int losses = asInt(tournamentState.get("losses"))
            + (!end.isDraw() && !end.didWin(you) ? 1 : 0);
        int totalTurns = asInt(tournamentState.get("totalTurns")) + end.t;

        tournamentState.put("played", played);
        tournamentState.put("wins", wins);
        tournamentState.put("draws", draws);
        tournamentState.put("losses", losses);
        tournamentState.put("totalTurns", totalTurns);
        tournamentState.put("lastWinner", end.winner);
        tournamentState.put("lastReason", end.reason);

        Object reasonsObj = tournamentState.get("reasonCounts");
        Map<String, Integer> reasonCounts;
        if (reasonsObj instanceof Map<?, ?> existing) {
            reasonCounts = (Map<String, Integer>) existing;
        } else {
            reasonCounts = new LinkedHashMap<>();
            tournamentState.put("reasonCounts", reasonCounts);
        }
        String reasonKey = end.reason != null ? end.reason : "UNKNOWN";
        reasonCounts.put(reasonKey, reasonCounts.getOrDefault(reasonKey, 0) + 1);

        System.out.println(
            "[Stats] played=" + played + " W=" + wins + " D=" + draws + " L=" + losses
                + " reason=" + reasonKey + " t=" + end.t
        );
    }

    private static int asInt(Object val) {
        return (val instanceof Number n) ? n.intValue() : 0;
    }
}
