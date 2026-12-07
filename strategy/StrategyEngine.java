package strategy;

import client.Action;
import client.BoardState;
import client.TurnState;
import java.util.List;

/**
 * Anytime survival-first decision engine for AgentWars (9x9 Isolation Arena).
 *
 * <p>Execution stages inside each turn:
 * <ol>
 *   <li>Update persistent {@link MatchMemory} (epistemic map, opponent beliefs, bombs).</li>
 *   <li>Compute a fast (< 0.1 ms) baseline safe fallback move (or legal bomb/deterministic
 *       handling when {@code legalMoves()} is empty).</li>
 *   <li>Iteratively score move candidates using confirmed-safe BFS, weighted epistemic BFS,
 *       Voronoi control, escape-route checks, dead-end detection, 1-ply opponent trap risk,
 *       and safety-gated bomb pickup attraction — checking the deadline cutoff before each step.</li>
 *   <li>If holding a bomb and time remains, evaluate {@code placeBomb(cd)} strictly gated by
 *       confirmed-cell escape validation and conservative timing margins.</li>
 * </ol>
 */
public final class StrategyEngine {

    private static final long NETWORK_AND_JSON_RESERVE_MS = 220L;
    private static final long SOFT_SEARCH_CAP_MS = 280L;
    private static final long MIN_BUDGET_MS = 20L;

    private StrategyEngine() {}

    public static Action chooseAction(TurnState state, MatchMemory mem) {
        long entryNano = System.nanoTime();
        long hardCutoffNano = computeHardCutoffNano(state, mem, entryNano);

        mem.updateFromTurn(state);

        List<String> legal = state.board.legalMoves(state.pos, state.opp);
        if (legal.isEmpty()) {
            Action noMoveAction = handleNoLegalMoves(state, mem);
            mem.recordChosenAction(state, noMoveAction);
            return noMoveAction;
        }

        // Stage 1: Immediate safe baseline (< 0.1 ms) so we always have a valid anytime fallback.
        String baselineDir = pickImmediateBaselineMove(legal, state, mem);
        Action bestAction = Action.move(baselineDir);
        int bestTier = -1;
        double bestScore = Double.NEGATIVE_INFINITY;
        SpaceEvaluator.SpaceMetrics bestMoveMetrics = null;

        int center = mem.size / 2;
        int currDistToCenter = state.pos != null
            ? Math.max(Math.abs(state.pos[0] - center), Math.abs(state.pos[1] - center))
            : 0;

        // Stage 2: Deep survival evaluation across legal moves.
        for (String dir : legal) {
            if (System.nanoTime() >= hardCutoffNano) {
                break;
            }

            int[] next = BoardState.simulateMove(state.pos, dir);
            int nr = next[0];
            int nc = next[1];

            boolean immediateBlastDanger = BombTiming.isImmediateBlastDanger(nr, nc, state.t, mem.activeBomb);
            boolean activeBombEscapable = true;
            boolean trustedEscapeOnly = false;
            if (mem.activeBomb != null && !mem.activeBomb.detonated
                    && BombTiming.isInBlastArea(nr, nc, mem.activeBomb.row, mem.activeBomb.col)) {
                int maxRem = Math.max(0, mem.activeBomb.earliestDetTurn - (state.t + 1));
                SpaceEvaluator.EscapeResult esc = SpaceEvaluator.validateConfirmedBombEscape(
                    mem.activeBomb.row, mem.activeBomb.col,
                    nr, nc,
                    state.pos[0], state.pos[1],
                    1, maxRem,
                    state, mem
                );
                activeBombEscapable = esc.escapable;
                if (!activeBombEscapable) {
                    trustedEscapeOnly = SpaceEvaluator.canEscapeExistingBombTrusted(
                        mem.activeBomb.row, mem.activeBomb.col,
                        nr, nc, state.pos[0], state.pos[1], maxRem, state, mem
                    );
                }
            }

            SpaceEvaluator.SpaceMetrics metrics = SpaceEvaluator.evaluatePosition(
                nr, nc,
                state.pos[0], state.pos[1],
                -1, -1,
                1,
                state, mem
            );

            FutureSearch.LookaheadResult lookahead = FutureSearch.evaluateMove(
                nr, nc, state, mem, hardCutoffNano
            );

            boolean oppTrapRisk = SpaceEvaluator.isOpponentTrapRisk(nr, nc, state, mem);
            boolean oppCutoffRisk = (lookahead.worstCaseOppArea <= 8 && metrics.reachableTotal > 8)
                || lookahead.oppMouthPinch;
            int maxIdx = mem.size - 1;
            boolean onEdge = nr == 0 || nr == maxIdx || nc == 0 || nc == maxIdx;
            boolean pinchedEdgeHub = onEdge && metrics.maxExitBranching <= 1 && !metrics.entersSmallChamber;
            boolean severeEdgeTrap = (lookahead.isEdgeRailChute || pinchedEdgeHub)
                && (metrics.immediateExits <= 1
                    || metrics.confirmedSafeArea <= 4
                    || lookahead.maxConfirmedDepth <= 3);

            int tier;
            if (immediateBlastDanger || (!activeBombEscapable && !trustedEscapeOnly)) {
                tier = 1;
            } else if (metrics.immediateExits == 0 || !activeBombEscapable) {
                tier = 2;
            } else if (metrics.entersDeadEnd || metrics.entersSmallChamber || oppTrapRisk || oppCutoffRisk
                    || (lookahead.isEdgeRailChute && !lookahead.adjacentToUnseen && metrics.reachableTotal <= 18)) {
                tier = 3;
            } else if (metrics.immediateExits == 1 || severeEdgeTrap) {
                tier = 4;
            } else {
                tier = 5;
            }

            double score = scoreMoveMetrics(
                nr, nc, state, mem, metrics, lookahead, oppTrapRisk, currDistToCenter, center, tier
            );

            if (tier > bestTier || (tier == bestTier && score > bestScore)) {
                bestTier = tier;
                bestScore = score;
                bestAction = Action.move(dir);
                bestMoveMetrics = metrics;
            }
        }

        // Stage 3: Evaluate bomb placement if we hold a bomb, no bomb is active, and time remains.
        if (state.hasBomb
                && (mem.activeBomb == null || mem.activeBomb.detonated)
                && System.nanoTime() < hardCutoffNano
                && state.pos != null
                && bestMoveMetrics != null) {
            Action bombCandidate = evaluateConservativeBombPlacement(
                state, mem, legal.size(), bestTier, bestMoveMetrics, hardCutoffNano
            );
            if (bombCandidate != null) {
                bestAction = bombCandidate;
            }
        }

        mem.recordChosenAction(state, bestAction);
        return bestAction;
    }

    private static double scoreMoveMetrics(
        int nr,
        int nc,
        TurnState state,
        MatchMemory mem,
        SpaceEvaluator.SpaceMetrics m,
        FutureSearch.LookaheadResult lookahead,
        boolean oppTrapRisk,
        int currDistToCenter,
        int center,
        int tier
    ) {
        double score = 0.0;

        // Territory evaluation: confirmed 5x5 safety dominates, balanced with global epistemic space.
        score += m.confirmedSafeArea * 105.0;
        score += m.trustedArea * 10.0;
        score += m.weightedArea * 12.0;
        score += m.reachableInterior * 5.0;
        score += m.confirmedVoronoi * 14.0;
        score += m.weightedVoronoi * 4.0;

        // Escape-route, dead-end, and future branching quality.
        if (m.immediateExits == 0) {
            score -= 1800.0;
        } else if (m.immediateExits == 1) {
            boolean safeOpenDoorway = !oppTrapRisk
                && mem.nextOppThreat[nr][nc] < 0.25
                && lookahead.maxConfirmedDepth >= 4
                && lookahead.bestInteriorSteps >= 3
                && lookahead.bestHorizonExits >= 3;
            score -= safeOpenDoorway ? 55.0 : 280.0;
            if (m.entersDeadEnd) {
                score -= 260.0;
                score += m.deadEndCapacity * 24.0;
            }
        } else {
            score += 70.0 + Math.min(m.immediateExits, 5) * 30.0;
        }
        if (m.entersSmallChamber) {
            score -= 320.0;
        }
        score += m.twoStepReachable * 12.0;
        score += m.futureBranchingSum * 9.0;
        if (m.maxExitBranching <= 1 && m.immediateExits >= 1) {
            score -= 90.0;
        }

        // Bounded multi-turn self-avoiding backtracking lookahead (depth up to 5).
        if (lookahead.bestPathScore > Double.NEGATIVE_INFINITY) {
            score += lookahead.bestPathScore * 1.6;
        }
        if (lookahead.isEdgeRailChute) {
            score -= 160.0;
        }
        if (lookahead.bestInteriorSteps >= 2 && lookahead.bestHorizonExits >= 2) {
            score += 60.0;
        }

        // Anti-corner and mild anti-edge bias (prefer interior hubs without blocking open edge escapes).
        int maxIdx = mem.size - 1;
        boolean onEdge = nr == 0 || nr == maxIdx || nc == 0 || nc == maxIdx;
        boolean inCorner = (nr == 0 || nr == maxIdx) && (nc == 0 || nc == maxIdx);
        boolean currOnEdge = state.pos != null
            && (state.pos[0] == 0 || state.pos[0] == maxIdx || state.pos[1] == 0 || state.pos[1] == maxIdx);
        if (inCorner) {
            score -= 85.0;
        } else if (onEdge) {
            score -= 24.0;
        } else if (currOnEdge) {
            score += 20.0;
        }

        // Opponent collision & cutoff avoidance.
        score -= mem.nextOppThreat[nr][nc] * 95.0;
        if (oppTrapRisk) {
            score -= 280.0;
        }
        int cappedTotal = Math.min(m.reachableTotal, 20);
        if (lookahead.worstCaseOppArea < cappedTotal && lookahead.worstCaseOppArea <= 14) {
            score -= (cappedTotal - lookahead.worstCaseOppArea) * 32.0;
            if (lookahead.worstCaseOppArea <= 6) {
                score -= 260.0;
            }
        }
        if (lookahead.oppMouthPinch) {
            score -= 240.0;
        }
        if (state.opp != null) {
            int oppDist = Math.max(Math.abs(state.opp[0] - nr), Math.abs(state.opp[1] - nc));
            if (oppDist == 1) {
                score -= 65.0;
            }
        }

        // Bomb pickup attraction, strictly gated by confirmed survival & bounded lookahead safety.
        if (state.pickup && !state.hasBomb && tier >= 4
                && !oppTrapRisk && m.reachableTotal >= 14
                && (m.confirmedSafeArea >= 5 || (lookahead.maxConfirmedDepth >= 4 && lookahead.bestHorizonExits >= 3))) {
            int nextDist = Math.max(Math.abs(nr - center), Math.abs(nc - center));
            int oppCenterDist = mem.oppDist[center][center];
            boolean safeCenterRace = oppCenterDist >= nextDist && (state.opp == null || oppCenterDist >= 2);
            if (nr == center && nc == center
                    && m.confirmedSafeArea >= 5
                    && m.immediateExits >= 2
                    && lookahead.maxKnownDepth >= 3 && lookahead.bestHorizonExits >= 2) {
                score += (lookahead.maxConfirmedDepth >= 4 && lookahead.bestHorizonExits >= 3)
                    ? 460.0
                    : 320.0;
            } else if (nextDist < currDistToCenter
                    && tier >= 5 && safeCenterRace
                    && mem.nextOppThreat[nr][nc] < 0.25
                    && m.immediateExits >= 2
                    && m.reachableTotal >= 24
                    && m.confirmedSafeArea >= 7) {
                if (lookahead.minSafePickupSteps > 0 && lookahead.minSafePickupSteps <= 4
                        && lookahead.bestHorizonExits >= 2) {
                    if (lookahead.minSafePickupSteps == 2) {
                        score += 225.0;
                    } else if (lookahead.minSafePickupSteps == 3) {
                        score += 155.0;
                    } else {
                        score += 105.0;
                    }
                } else if (nextDist <= 2 && m.confirmedSafeArea >= 8 && m.reachableTotal >= 32) {
                    score += 135.0;
                } else {
                    score += 85.0;
                }
            } else if (nextDist < currDistToCenter
                    && lookahead.minSafePickupSteps > 0 && lookahead.minSafePickupSteps <= 4
                    && lookahead.bestHorizonExits >= 2) {
                score += 180.0 / lookahead.minSafePickupSteps;
            } else if (nextDist < currDistToCenter && m.immediateExits >= 2) {
                score += 65.0;
            }
        }

        // Center control & cautious scouting tie-breakers.
        int centerScore = 4 - Math.max(Math.abs(nr - center), Math.abs(nc - center));
        score += centerScore * 6.0;
        double scoutWeight = (m.confirmedSafeArea <= 4) ? 10.0 : 2.5;
        score += m.newlySeenCells * scoutWeight;

        return score;
    }

    private static Action evaluateConservativeBombPlacement(
        TurnState state,
        MatchMemory mem,
        int legalCount,
        int bestMoveTier,
        SpaceEvaluator.SpaceMetrics bestMoveMetrics,
        long hardCutoffNano
    ) {
        int pr = state.pos[0];
        int pc = state.pos[1];
        int trailsInBlast = SpaceEvaluator.countTrailsInBlastArea(pr, pc, mem);

        // First find minimum confirmed moves needed to leave 3x3 from (pr, pc) with verified safe followup.
        int maxPossibleBudget = BombTiming.maxSafeEscapeMovesForCountdown(BombTiming.MAX_COUNTDOWN);
        SpaceEvaluator.EscapeResult maxEsc = SpaceEvaluator.validateConfirmedBombEscape(
            pr, pc, pr, pc, pr, pc, 1, maxPossibleBudget, false, state, mem
        );
        if (!maxEsc.escapable || maxEsc.opponentCanBlockSoleExit) {
            // Last-chance rescue when already cornered into <= 2 legal moves with tiny confirmed space:
            // exit the 3x3 blast on confirmed cells if a non-blocked stale/unseen onward step exists,
            // rather than dying in 1-2 moves still holding an unplaced bomb.
            boolean doomedNoBomb = legalCount <= 2
                && trailsInBlast >= 3
                && (bestMoveMetrics.confirmedSafeArea <= 3 || bestMoveMetrics.reachableTotal <= 8);
            if (doomedNoBomb && System.nanoTime() < hardCutoffNano) {
                SpaceEvaluator.EscapeResult rescueEsc = SpaceEvaluator.validateConfirmedBombEscape(
                    pr, pc, pr, pc, pr, pc, 1, maxPossibleBudget, true, state, mem
                );
                if (rescueEsc.escapable && !rescueEsc.opponentCanBlockSoleExit) {
                    int rescueCd = BombTiming.chooseConservativeCountdown(rescueEsc.minMovesToExit, true);
                    if (rescueCd >= BombTiming.MIN_COUNTDOWN && rescueCd <= BombTiming.MAX_COUNTDOWN) {
                        int rescueAllowed = BombTiming.maxSafeEscapeMovesForCountdown(rescueCd);
                        if (!SpaceEvaluator.canOpponentBlockBombEscape(pr, pc, rescueAllowed, state, mem)) {
                            return Action.placeBomb(rescueCd);
                        }
                    }
                }
            }
            return null;
        }
        boolean oppInBlast = state.opp != null
            && BombTiming.isInBlastArea(state.opp[0], state.opp[1], pr, pc);
        boolean oppNearBlast = state.opp != null
            && Math.max(Math.abs(state.opp[0] - pr), Math.abs(state.opp[1] - pc)) <= 2;

        // Use shortest conservatively validated countdown (e.g. cd=4 for 2-move escape) so rescue
        // and attack bombs detonate sooner while preserving OWN_BOMB_TIMING_MARGIN.
        int chosenCd = BombTiming.chooseConservativeCountdown(maxEsc.minMovesToExit, true);
        if (chosenCd < BombTiming.MIN_COUNTDOWN || chosenCd > BombTiming.MAX_COUNTDOWN) {
            return null;
        }

        // Re-validate escape specifically against the chosen countdown's conservative move cap.
        int allowedMoves = BombTiming.maxSafeEscapeMovesForCountdown(chosenCd);
        SpaceEvaluator.EscapeResult chosenEsc = SpaceEvaluator.validateConfirmedBombEscape(
            pr, pc, pr, pc, pr, pc, 1, allowedMoves, state, mem
        );
        if (!chosenEsc.escapable || chosenEsc.opponentCanBlockSoleExit || chosenEsc.postEscapeExits < 1
                || SpaceEvaluator.canOpponentBlockBombEscape(pr, pc, allowedMoves, state, mem)) {
            return null;
        }

        if (System.nanoTime() >= hardCutoffNano) {
            return null;
        }

        // Simulate post-detonation territory (trails in 3x3 cleared; obstacles preserved).
        SpaceEvaluator.SpaceMetrics postBlast = SpaceEvaluator.evaluatePosition(
            pr, pc, pr, pc, pr, pc, 1, state, mem
        );

        // Trigger 1: Self-rescue / breaking out of cramped, small-chamber, or trail-walled space.
        boolean cramped = bestMoveTier <= 3
            || bestMoveMetrics.immediateExits <= 1
            || bestMoveMetrics.entersDeadEnd
            || bestMoveMetrics.entersSmallChamber
            || bestMoveMetrics.confirmedSafeArea <= 4
            || (bestMoveMetrics.confirmedSafeArea <= 7
                && (bestMoveMetrics.reachableTotal <= 22 || trailsInBlast >= 5))
            || bestMoveMetrics.reachableTotal <= 14;
        boolean worthBombTempo = trailsInBlast >= 3
            || bestMoveMetrics.reachableTotal < 20
            || chosenEsc.distinctFirstSteps >= 2
            || chosenEsc.postEscapeExits >= 2;
        boolean clearsMeaningfulSpace = trailsInBlast >= 2
            && worthBombTempo
            && (postBlast.confirmedSafeArea >= bestMoveMetrics.confirmedSafeArea + 2
                || postBlast.weightedArea >= bestMoveMetrics.weightedArea + 3.5);
        if (cramped && clearsMeaningfulSpace) {
            return Action.placeBomb(chosenCd);
        }

        // Trigger 2: Tactical offensive attack when opponent is inside or constrained near the 3x3
        // blast area (or pocket-restricted) and our escape path is confirmed safe with healthy room.
        if (state.opp != null && bestMoveTier >= 3 && bestMoveMetrics.reachableTotal >= 8) {
            // Use full legalMoves from opp's tile (including unseen/stale neighbors) so we never
            // underestimate opponent escape options near the 5x5 boundary.
            int oppPotentialExits = state.board.legalMoves(state.opp, state.pos).size();
            if (oppInBlast && (chosenEsc.distinctFirstSteps >= 2 || chosenEsc.postEscapeExits >= 2)
                    && oppPotentialExits <= 4) {
                return Action.placeBomb(chosenCd);
            }
            if (oppNearBlast && chosenEsc.distinctFirstSteps >= 2 && chosenEsc.postEscapeExits >= 2
                    && bestMoveMetrics.reachableTotal >= 12
                    && (oppPotentialExits <= 3
                        || FutureSearch.isOpponentPocketRestricted(state, mem, pr, pc))) {
                return Action.placeBomb(chosenCd);
            }
        }

        return null;
    }

    private static String pickImmediateBaselineMove(
        List<String> legal,
        TurnState state,
        MatchMemory mem
    ) {
        String bestDir = legal.get(0);
        int bestRank = Integer.MIN_VALUE;
        int center = mem.size / 2;

        for (String dir : legal) {
            int[] next = BoardState.simulateMove(state.pos, dir);
            int nr = next[0];
            int nc = next[1];

            int rank = 0;
            if (!BombTiming.isImmediateBlastDanger(nr, nc, state.t, mem.activeBomb)) {
                rank += 10000;
            }
            if (mem.activeBomb != null && !mem.activeBomb.detonated
                    && BombTiming.isInBlastArea(nr, nc, mem.activeBomb.row, mem.activeBomb.col)) {
                rank -= 500;
            }
            int exits = SpaceEvaluator.countConfirmedExits(
                nr, nc, state.pos[0], state.pos[1], state.t + 2, state, mem
            );
            rank += exits * 100;
            rank += (4 - Math.max(Math.abs(nr - center), Math.abs(nc - center))) * 5;

            if (rank > bestRank) {
                bestRank = rank;
                bestDir = dir;
            }
        }
        return bestDir;
    }

    /**
     * Handles {@code legalMoves().isEmpty()} strictly according to the SDK/server contract:
     * <ul>
     *   <li>If holding a bomb ({@code state.hasBomb == true}), placing a bomb stays on the current
     *       tile without leaving a trail and is a valid legal SDK {@link Action}.</li>
     *   <li>Otherwise, {@link Action} provides only {@code move(dir)} (and {@code AgentClient}
     *       defaults {@code null} to {@code Action.move("N")}). Select deterministically by
     *       least-invalid priority (cell occupied only by {@code state.opp}, then an in-bounds cell
     *       whose trail is clearing on an imminent blast, then in-bounds non-obstacle, then
     *       in-bounds, and finally {@code "N"} matching {@code AgentClient}).</li>
     * </ul>
     */
    private static Action handleNoLegalMoves(TurnState state, MatchMemory mem) {
        if (state.hasBomb && state.placed == null
                && (mem.activeBomb == null || mem.activeBomb.detonated)) {
            return Action.placeBomb(BombTiming.MIN_COUNTDOWN);
        }

        String oppBlockedDir = null;
        String blastClearingDir = null;
        String inBoundsNonObsDir = null;
        String inBoundsDir = null;

        for (String dir : BoardState.DIRECTIONS) {
            int[] next = BoardState.simulateMove(state.pos, dir);
            int nr = next[0];
            int nc = next[1];
            if (!state.board.inBounds(nr, nc)) {
                continue;
            }
            if (inBoundsDir == null) {
                inBoundsDir = dir;
            }
            if (!state.board.isBlocked(nr, nc)
                    && state.opp != null && state.opp[0] == nr && state.opp[1] == nc) {
                oppBlockedDir = dir;
                break;
            }
            if (!state.board.isObstacle(nr, nc)) {
                if (inBoundsNonObsDir == null) {
                    inBoundsNonObsDir = dir;
                }
                if (blastClearingDir == null
                        && BombTiming.isImmediateBlastDanger(nr, nc, state.t, mem.activeBomb)) {
                    blastClearingDir = dir;
                }
            }
        }

        if (oppBlockedDir != null) {
            return Action.move(oppBlockedDir);
        }
        if (blastClearingDir != null) {
            return Action.move(blastClearingDir);
        }
        if (inBoundsNonObsDir != null) {
            return Action.move(inBoundsNonObsDir);
        }
        if (inBoundsDir != null) {
            return Action.move(inBoundsDir);
        }
        return Action.move("N");
    }

    private static long computeHardCutoffNano(TurnState state, MatchMemory mem, long entryNano) {
        long timeoutMs = mem.turnTimeoutMs > 0 ? mem.turnTimeoutMs : 1500L;
        long budgetMs = Math.min(SOFT_SEARCH_CAP_MS, Math.max(MIN_BUDGET_MS, timeoutMs - NETWORK_AND_JSON_RESERVE_MS));

        if (state.deadlineMs > 0L) {
            long nowEpoch = System.currentTimeMillis();
            long remainingWallMs = state.deadlineMs - nowEpoch;
            // Only tighten using deadlineMs if it appears synchronized with local wall clock.
            if (remainingWallMs > 0L && remainingWallMs <= timeoutMs * 2L) {
                long safeRemaining = remainingWallMs - NETWORK_AND_JSON_RESERVE_MS;
                if (safeRemaining <= 0L) {
                    return entryNano;
                }
                budgetMs = Math.min(budgetMs, Math.max(MIN_BUDGET_MS, safeRemaining));
            }
        }
        return entryNano + budgetMs * 1_000_000L;
    }
}
