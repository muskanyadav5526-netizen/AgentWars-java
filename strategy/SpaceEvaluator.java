package strategy;

import client.BoardState;
import client.TurnState;

/**
 * Zero-allocation BFS evaluators for confirmed reachable space, conservative weighted epistemic
 * space, immediate escape routes, dead-end corridors, 1-ply opponent cutoff traps, and bomb escapes.
 */
public final class SpaceEvaluator {

    public static final class SpaceMetrics {
        public int confirmedSafeArea;
        public int trustedArea;
        public double weightedArea;
        public int confirmedVoronoi;
        public double weightedVoronoi;
        public int immediateExits;
        public int twoStepReachable;
        public int futureBranchingSum;
        public int maxExitBranching;
        public int reachableTotal;
        public int reachableInterior;
        public boolean entersDeadEnd;
        public int deadEndCapacity;
        public boolean entersSmallChamber;
        public int newlySeenCells;
    }

    public static final class EscapeResult {
        public boolean escapable;
        public int minMovesToExit;
        public int distinctFirstSteps;
        public int postEscapeExits;
        public boolean opponentCanBlockSoleExit;
    }

    private SpaceEvaluator() {}

    /**
     * Evaluates a post-action position {@code (startR, startC)} at {@code startTurnOffset} turns
     * after {@code state.t} (typically {@code 1} for a move or {@code 1} after placing a bomb).
     *
     * <p>Note: {@code (extraBlockedR, extraBlockedC)} marks our vacated {@code state.pos} tile as a
     * trail when evaluating a move, or marks the placed bomb tile blocked.
     * Optionally {@code (blastClearR, blastClearC)} simulates trails cleared inside a 3x3 blast
     * while preserving all permanent obstacles.
     */
    public static SpaceMetrics evaluatePosition(
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int blastClearR,
        int blastClearC,
        int startTurnOffset,
        TurnState state,
        MatchMemory mem
    ) {
        SpaceMetrics m = new SpaceMetrics();
        if (!mem.inBounds(startR, startC)) {
            return m;
        }

        // 1. Immediate confirmed-safe exits, 2-step reachability, and exit-branching health.
        m.immediateExits = countConfirmedExits(
            startR, startC, extraBlockedR, extraBlockedC, state.t + startTurnOffset + 1, state, mem
        );
        m.twoStepReachable = countTwoStepConfirmed(
            startR, startC, extraBlockedR, extraBlockedC, state.t + startTurnOffset, state, mem
        );
        computeExitBranching(
            startR, startC, extraBlockedR, extraBlockedC, state.t + startTurnOffset + 1, state, mem, m
        );

        // 2. Confirmed-only BFS (strictly CellKnowledge.CONFIRMED_OPEN; NEVER counts UNSEEN cells).
        runConfirmedBfs(
            startR, startC, extraBlockedR, extraBlockedC, blastClearR, blastClearC,
            startTurnOffset, state, mem, m
        );

        // 3. Epistemic weighted BFS (adds conservative discounted value for STALE_OPEN / UNSEEN).
        runWeightedBfs(
            startR, startC, extraBlockedR, extraBlockedC, blastClearR, blastClearC,
            startTurnOffset, state, mem, m
        );

        // 4. Dead-end / narrow corridor / small-chamber bottleneck evaluation.
        if (m.immediateExits == 1) {
            evaluateCorridor(startR, startC, extraBlockedR, extraBlockedC, state, mem, m);
        }
        if (m.reachableTotal > 0 && m.reachableTotal <= 12 && m.weightedArea <= 11.0) {
            m.entersSmallChamber = true;
        }

        // 5. Count newly revealed or stale cells inside the new 5x5 window centered at (startR, startC).
        int rMin = Math.max(0, startR - 2);
        int rMax = Math.min(mem.size - 1, startR + 2);
        int cMin = Math.max(0, startC - 2);
        int cMax = Math.min(mem.size - 1, startC + 2);
        int newlySeen = 0;
        for (int r = rMin; r <= rMax; r++) {
            for (int c = cMin; c <= cMax; c++) {
                if (mem.obstacles[r][c]) {
                    continue;
                }
                if (mem.lastSeenTurn[r][c] < 0) {
                    newlySeen += 2;
                } else if (state.t - mem.lastSeenTurn[r][c] >= 5) {
                    newlySeen += 1;
                }
            }
        }
        m.newlySeenCells = newlySeen;
        return m;
    }

    /**
     * Checks whether moving to or staying at {@code (startR, startC)} can escape the 3x3 blast zone
     * centered on {@code (bombR, bombC)} using ONLY {@link CellKnowledge#CONFIRMED_OPEN} cells
     * within {@code maxMovesFromStart} steps.
     */
    public static EscapeResult validateConfirmedBombEscape(
        int bombR,
        int bombC,
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int startTurnOffset,
        int maxMovesFromStart,
        TurnState state,
        MatchMemory mem
    ) {
        return validateConfirmedBombEscape(
            bombR, bombC, startR, startC, extraBlockedR, extraBlockedC,
            startTurnOffset, maxMovesFromStart, false, state, mem
        );
    }

    /**
     * Checks bomb blast escape strictly on confirmed open cells inside the 3x3 zone, optionally
     * allowing non-blocked stale/unseen post-exit neighbors when evaluating last-chance rescue
     * from an otherwise doomed pocket.
     */
    public static EscapeResult validateConfirmedBombEscape(
        int bombR,
        int bombC,
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int startTurnOffset,
        int maxMovesFromStart,
        boolean allowPlausiblePostExitOnRescue,
        TurnState state,
        MatchMemory mem
    ) {
        EscapeResult res = new EscapeResult();
        res.minMovesToExit = Integer.MAX_VALUE;
        if (!mem.inBounds(startR, startC) || maxMovesFromStart < 0) {
            return res;
        }

        // If already outside the 3x3 blast area and not lethal on start turn, check post-escape mobility.
        if (!BombTiming.isInBlastArea(startR, startC, bombR, bombC)) {
            int exits = countConfirmedExits(
                startR, startC, extraBlockedR, extraBlockedC, state.t + startTurnOffset + 1, state, mem
            );
            if (exits >= 1) {
                res.escapable = true;
                res.minMovesToExit = 0;
                res.distinctFirstSteps = exits;
                res.postEscapeExits = exits;
            }
            return res;
        }

        if (maxMovesFromStart == 0) {
            return res;
        }

        // Test each valid first step out of (startR, startC) independently so we also know how many
        // distinct first moves lead to a safe escape (for opponent-blocking checks).
        int firstStepCandidateR = -1;
        int firstStepCandidateC = -1;

        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int fr = startR + d[0];
            int fc = startC + d[1];
            if (!isStrictlyConfirmedCell(fr, fc, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                continue;
            }
            if (fr == bombR && fc == bombC) {
                continue;
            }
            int firstTurn = state.t + startTurnOffset + 1;
            if (BombTiming.isPotentiallyLethalOnTurn(fr, fc, firstTurn, mem.activeBomb)) {
                continue;
            }

            // BFS from this first step (fr, fc) without re-entering (startR, startC) or (extraBlockedR, extraBlockedC).
            int bestFromFirst = bfsEscapeFromFirstStep(
                fr, fc, bombR, bombC, startR, startC, extraBlockedR, extraBlockedC,
                startTurnOffset + 1, maxMovesFromStart - 1, allowPlausiblePostExitOnRescue, state, mem, res
            );
            if (bestFromFirst != Integer.MAX_VALUE && !allowPlausiblePostExitOnRescue) {
                int requiredSurvivalCells = computeRequiredEscapeSurvivalCells(
                    bombR, bombC, startR, startC, maxMovesFromStart, state, mem
                );
                if (!hasSurvivablePostEscapePath(
                        fr, fc, bombR, bombC, startR, startC, extraBlockedR, extraBlockedC,
                        maxMovesFromStart, requiredSurvivalCells, state, mem)) {
                    bestFromFirst = Integer.MAX_VALUE;
                }
            }
            if (bestFromFirst != Integer.MAX_VALUE) {
                res.escapable = true;
                res.distinctFirstSteps++;
                int totalMoves = 1 + bestFromFirst;
                if (totalMoves < res.minMovesToExit) {
                    res.minMovesToExit = totalMoves;
                }
                firstStepCandidateR = fr;
                firstStepCandidateC = fc;
            }
        }

        if (res.escapable && res.distinctFirstSteps == 1 && state.opp != null) {
            int dOpp = Math.max(
                Math.abs(state.opp[0] - firstStepCandidateR),
                Math.abs(state.opp[1] - firstStepCandidateC)
            );
            if (dOpp <= 1) {
                res.opponentCanBlockSoleExit = true;
            }
        }
        return res;
    }

    /**
     * Checks whether an active bomb centered at {@code (bombR, bombC)} can be escaped from
     * {@code (startR, startC)} using confirmed open cells or fresh unreached {@code STALE_OPEN}
     * cells (never {@code UNSEEN} cells). Used only as a secondary fallback when avoiding an
     * existing active bomb.
     */
    public static boolean canEscapeExistingBombTrusted(
        int bombR,
        int bombC,
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int maxMovesFromStart,
        TurnState state,
        MatchMemory mem
    ) {
        if (!mem.inBounds(startR, startC) || maxMovesFromStart < 0) {
            return false;
        }
        if (!BombTiming.isInBlastArea(startR, startC, bombR, bombC)) {
            return true;
        }
        if (maxMovesFromStart == 0) {
            return false;
        }
        int sId = mem.nextEscStamp();
        int head = 0;
        int tail = 0;
        mem.escStamp[startR][startC] = sId;
        mem.escDist[startR][startC] = 0;
        mem.escQueueR[tail] = startR;
        mem.escQueueC[tail] = startC;
        tail++;

        while (head < tail) {
            int r = mem.escQueueR[head];
            int c = mem.escQueueC[head];
            head++;
            int d = mem.escDist[r][c];
            if (d >= maxMovesFromStart) {
                continue;
            }
            int nd = d + 1;
            int arrivalTurn = state.t + 1 + nd;
            for (String dir : BoardState.DIRECTIONS) {
                int[] delta = BoardState.delta(dir);
                int nr = r + delta[0];
                int nc = c + delta[1];
                if (!mem.inBounds(nr, nc) || mem.escStamp[nr][nc] == sId) {
                    continue;
                }
                if (nr == bombR && nc == bombC) {
                    continue;
                }
                if (!isConfirmedOrFreshStaleCell(nr, nc, extraBlockedR, extraBlockedC, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, arrivalTurn, mem.activeBomb)) {
                    continue;
                }
                if (!BombTiming.isInBlastArea(nr, nc, bombR, bombC)) {
                    int requiredSurvivalCells = computeRequiredEscapeSurvivalCells(
                        bombR, bombC, startR, startC, maxMovesFromStart, state, mem
                    );
                    if (hasSurvivablePostEscapePath(
                            nr, nc, bombR, bombC, startR, startC, extraBlockedR, extraBlockedC,
                            Math.max(1, maxMovesFromStart - nd + 1),
                            Math.max(1, requiredSurvivalCells - nd),
                            state, mem)) {
                        return true;
                    }
                    continue;
                }
                mem.escStamp[nr][nc] = sId;
                mem.escDist[nr][nc] = nd;
                mem.escQueueR[tail] = nr;
                mem.escQueueC[tail] = nc;
                tail++;
            }
        }
        return false;
    }

    /**
     * Checks whether any legal 1-step move by {@code state.opp} (when visible near the blast)
     * could block all confirmed escape routes out of {@code (bombR, bombC)} within {@code allowedMoves}.
     */
    public static boolean canOpponentBlockBombEscape(
        int bombR,
        int bombC,
        int allowedMoves,
        TurnState state,
        MatchMemory mem
    ) {
        if (state.opp == null) {
            return false;
        }
        int distToBomb = Math.max(Math.abs(state.opp[0] - bombR), Math.abs(state.opp[1] - bombC));
        if (distToBomb > 3) {
            return false;
        }

        int oppR = state.opp[0];
        int oppC = state.opp[1];
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int or2 = oppR + d[0];
            int oc2 = oppC + d[1];
            if (!mem.inBounds(or2, oc2) || mem.obstacles[or2][oc2]) {
                continue;
            }
            if (mem.epistemic[or2][oc2] == CellKnowledge.CONFIRMED_TRAIL
                    || mem.isActiveBombTile(or2, oc2, state)
                    || (or2 == bombR && oc2 == bombC)) {
                continue;
            }
            // When opponent is at dist == 3, they can only reach dist == 2 cells on turn t+1,
            // so don't treat opp's old tile (dist 3) as blocking step-1 cells.
            int blockOldOppR = (distToBomb <= 2) ? oppR : -1;
            int blockOldOppC = (distToBomb <= 2) ? oppC : -1;
            EscapeResult esc = validateConfirmedBombEscapeWithBlockedOpp(
                bombR, bombC, bombR, bombC, bombR, bombC,
                allowedMoves, or2, oc2, blockOldOppR, blockOldOppC, state, mem
            );
            if (!esc.escapable || esc.postEscapeExits < 1) {
                return true;
            }
        }
        return false;
    }

    private static EscapeResult validateConfirmedBombEscapeWithBlockedOpp(
        int bombR,
        int bombC,
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int maxMovesFromStart,
        int oppNextR,
        int oppNextC,
        int oppTrailR,
        int oppTrailC,
        TurnState state,
        MatchMemory mem
    ) {
        EscapeResult res = new EscapeResult();
        res.minMovesToExit = Integer.MAX_VALUE;
        if (maxMovesFromStart <= 0) {
            return res;
        }
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int fr = startR + d[0];
            int fc = startC + d[1];
            if ((fr == oppNextR && fc == oppNextC) || (fr == oppTrailR && fc == oppTrailC)) {
                continue;
            }
            if (!isStrictlyConfirmedCell(fr, fc, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                continue;
            }
            if (fr == bombR && fc == bombC) {
                continue;
            }
            int sId = mem.nextEscStamp();
            int head = 0;
            int tail = 0;
            mem.escStamp[fr][fc] = sId;
            mem.escDist[fr][fc] = 0;
            mem.escQueueR[tail] = fr;
            mem.escQueueC[tail] = fc;
            tail++;

            while (head < tail) {
                int r = mem.escQueueR[head];
                int c = mem.escQueueC[head];
                head++;
                int dist = mem.escDist[r][c];
                if (!BombTiming.isInBlastArea(r, c, bombR, bombC)) {
                    int exits = 0;
                    for (String ed : BoardState.DIRECTIONS) {
                        int[] edd = BoardState.delta(ed);
                        int er = r + edd[0];
                        int ec = c + edd[1];
                        if ((er == oppNextR && ec == oppNextC) || (er == oppTrailR && ec == oppTrailC)
                                || (er == bombR && ec == bombC)) {
                            continue;
                        }
                        if (isConfirmedOrFreshStaleCell(er, ec, extraBlockedR, extraBlockedC, state, mem)
                                && !BombTiming.isInBlastArea(er, ec, bombR, bombC)) {
                            exits++;
                        }
                    }
                    if (exits >= 1) {
                        res.escapable = true;
                        res.postEscapeExits = Math.max(res.postEscapeExits, exits);
                        res.minMovesToExit = Math.min(res.minMovesToExit, 1 + dist);
                        return res;
                    }
                }
                if (1 + dist >= maxMovesFromStart) {
                    continue;
                }
                for (String ndir : BoardState.DIRECTIONS) {
                    int[] ndd = BoardState.delta(ndir);
                    int nr = r + ndd[0];
                    int nc = c + ndd[1];
                    if (!mem.inBounds(nr, nc) || mem.escStamp[nr][nc] == sId) {
                        continue;
                    }
                    if ((nr == startR && nc == startC) || (nr == bombR && nc == bombC)
                            || (nr == oppNextR && nc == oppNextC) || (nr == oppTrailR && nc == oppTrailC)) {
                        continue;
                    }
                    if (!isStrictlyConfirmedCell(nr, nc, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                        continue;
                    }
                    mem.escStamp[nr][nc] = sId;
                    mem.escDist[nr][nc] = dist + 1;
                    mem.escQueueR[tail] = nr;
                    mem.escQueueC[tail] = nc;
                    tail++;
                }
            }
        }
        return res;
    }

    /**
     * Checks 1-ply adversarial trap risk: when {@code state.opp} is close enough to step adjacent
     * on the current turn, can the opponent eliminate all confirmed exits from {@code (nr, nc)}?
     */
    public static boolean isOpponentTrapRisk(int nr, int nc, TurnState state, MatchMemory mem) {
        if (state.opp == null || state.pos == null) {
            return false;
        }
        int distToCand = Math.max(Math.abs(state.opp[0] - nr), Math.abs(state.opp[1] - nc));
        if (distToCand > 2) {
            return false;
        }

        int myBaseExits = countConfirmedExits(
            nr, nc, state.pos[0], state.pos[1], state.t + 2, state, mem
        );
        if (myBaseExits == 0) {
            return true;
        }

        int oppR = state.opp[0];
        int oppC = state.opp[1];
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int or2 = oppR + d[0];
            int oc2 = oppC + d[1];
            if (!mem.inBounds(or2, oc2) || mem.obstacles[or2][oc2]) {
                continue;
            }
            if (mem.epistemic[or2][oc2] == CellKnowledge.CONFIRMED_TRAIL
                    || mem.isActiveBombTile(or2, oc2, state)) {
                continue;
            }
            if (or2 == state.pos[0] && oc2 == state.pos[1]) {
                continue;
            }
            if (or2 == nr && oc2 == nc) {
                // Head-on collision risk if opponent steps into our target cell.
                return true;
            }

            // Count remaining confirmed exits from (nr, nc) if opponent moves to (or2, oc2)
            // and leaves a trail at (oppR, oppC).
            int remaining = 0;
            for (String myDir : BoardState.DIRECTIONS) {
                int[] md = BoardState.delta(myDir);
                int mr = nr + md[0];
                int mc = nc + md[1];
                if ((mr == or2 && mc == oc2) || (mr == oppR && mc == oppC)) {
                    continue;
                }
                if (!isStrictlyConfirmedCell(mr, mc, state.pos[0], state.pos[1], -1, -1, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(mr, mc, state.t + 2, mem.activeBomb)) {
                    continue;
                }
                remaining++;
            }
            if (remaining == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Counts known trails inside the 3x3 area centered at {@code (br, bc)} (excluding permanent obstacles).
     */
    public static int countTrailsInBlastArea(int br, int bc, MatchMemory mem) {
        int count = 0;
        int rMin = Math.max(0, br - 1);
        int rMax = Math.min(mem.size - 1, br + 1);
        int cMin = Math.max(0, bc - 1);
        int cMax = Math.min(mem.size - 1, bc + 1);
        for (int r = rMin; r <= rMax; r++) {
            for (int c = cMin; c <= cMax; c++) {
                if (!mem.obstacles[r][c] && mem.epistemic[r][c] == CellKnowledge.CONFIRMED_TRAIL) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int bfsEscapeFromFirstStep(
        int fr,
        int fc,
        int bombR,
        int bombC,
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int firstStepOffset,
        int remainingBudget,
        boolean allowPlausiblePostExitOnRescue,
        TurnState state,
        MatchMemory mem,
        EscapeResult res
    ) {
        // Immediate check: did the very first step leave the 3x3 blast box?
        if (!BombTiming.isInBlastArea(fr, fc, bombR, bombC)) {
            int postExits = countEscapeFollowupExits(
                fr, fc, startR, startC, extraBlockedR, extraBlockedC, bombR, bombC,
                state.t + firstStepOffset + 1, allowPlausiblePostExitOnRescue, state, mem
            );
            if (postExits >= 1) {
                if (postExits > res.postEscapeExits) {
                    res.postEscapeExits = postExits;
                }
                return 0;
            }
        }
        if (remainingBudget <= 0) {
            return Integer.MAX_VALUE;
        }

        int sId = mem.nextEscStamp();
        int head = 0;
        int tail = 0;
        mem.escStamp[fr][fc] = sId;
        mem.escDist[fr][fc] = 0;
        mem.escQueueR[tail] = fr;
        mem.escQueueC[tail] = fc;
        tail++;

        while (head < tail) {
            int r = mem.escQueueR[head];
            int c = mem.escQueueC[head];
            head++;
            int d = mem.escDist[r][c];
            if (d >= remainingBudget) {
                continue;
            }
            int nd = d + 1;
            int arrivalTurn = state.t + firstStepOffset + nd;

            for (String dir : BoardState.DIRECTIONS) {
                int[] delta = BoardState.delta(dir);
                int nr = r + delta[0];
                int nc = c + delta[1];
                if (!mem.inBounds(nr, nc) || mem.escStamp[nr][nc] == sId) {
                    continue;
                }
                if ((nr == startR && nc == startC) || (nr == bombR && nc == bombC)) {
                    continue;
                }
                if (!isStrictlyConfirmedCell(nr, nc, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, arrivalTurn, mem.activeBomb)) {
                    continue;
                }

                mem.escStamp[nr][nc] = sId;
                mem.escDist[nr][nc] = nd;
                if (!BombTiming.isInBlastArea(nr, nc, bombR, bombC)) {
                    int postExits = countEscapeFollowupExits(
                        nr, nc, r, c, extraBlockedR, extraBlockedC, bombR, bombC,
                        arrivalTurn + 1, allowPlausiblePostExitOnRescue, state, mem
                    );
                    if (postExits >= 1) {
                        if (postExits > res.postEscapeExits) {
                            res.postEscapeExits = postExits;
                        }
                        return nd;
                    }
                }
                mem.escQueueR[tail] = nr;
                mem.escQueueC[tail] = nc;
                tail++;
            }
        }
        return Integer.MAX_VALUE;
    }

    private static int countEscapeFollowupExits(
        int er,
        int ec,
        int prevR,
        int prevC,
        int extraBlockedR,
        int extraBlockedC,
        int bombR,
        int bombC,
        int turn,
        boolean allowPlausiblePostExitOnRescue,
        TurnState state,
        MatchMemory mem
    ) {
        int exits = 0;
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int nr = er + d[0];
            int nc = ec + d[1];
            if ((nr == prevR && nc == prevC) || (nr == bombR && nc == bombC)) {
                continue;
            }
            boolean traversable = allowPlausiblePostExitOnRescue
                ? isWeightedTraversableCell(nr, nc, extraBlockedR, extraBlockedC, -1, -1, state, mem)
                : isConfirmedOrFreshStaleCell(nr, nc, extraBlockedR, extraBlockedC, state, mem);
            if (!traversable) {
                continue;
            }
            if (BombTiming.isInBlastArea(nr, nc, bombR, bombC)) {
                continue;
            }
            if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, turn, mem.activeBomb)) {
                continue;
            }
            exits++;
        }
        return exits;
    }

    private static int computeRequiredEscapeSurvivalCells(
        int bombR,
        int bombC,
        int startR,
        int startC,
        int maxMovesFromStart,
        TurnState state,
        MatchMemory mem
    ) {
        if (bombR == startR && bombC == startC) {
            // Placing a bomb with budget maxMovesFromStart (= cd - 2) requires surviving at least
            // cd post-placement turns (including fr as turn t+1) without re-entering the 3x3 blast.
            return Math.max(4, maxMovesFromStart + 2);
        }
        if (mem.activeBomb != null && !mem.activeBomb.detonated
                && mem.activeBomb.row == bombR && mem.activeBomb.col == bombC
                && mem.activeBomb.knownCd != null) {
            int clearAfterTurn = mem.activeBomb.placedTurn + mem.activeBomb.knownCd;
            return Math.max(2, clearAfterTurn - state.t);
        }
        return Math.max(2, maxMovesFromStart + 1);
    }

    /**
     * Checks that escaping via {@code (fr, fc)} can survive at least {@code requiredCells} turns
     * along a single self-avoiding path without re-entering the 3x3 blast zone after exiting it
     * (preventing suicide escapes into sealed multi-stub pockets that dead-end before detonation).
     */
    private static boolean hasSurvivablePostEscapePath(
        int fr,
        int fc,
        int bombR,
        int bombC,
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int maxMovesFromStart,
        int requiredCells,
        TurnState state,
        MatchMemory mem
    ) {
        if (requiredCells <= 1) {
            return true;
        }
        int n = mem.size;
        if (n > 11) {
            return true;
        }
        long visLo = 0L;
        long visHi = 0L;
        int startIdx = startR * n + startC;
        if (startIdx < 64) {
            visLo |= (1L << startIdx);
        } else {
            visHi |= (1L << (startIdx - 64));
        }
        int bombIdx = bombR * n + bombC;
        if (bombIdx < 64) {
            visLo |= (1L << bombIdx);
        } else {
            visHi |= (1L << (bombIdx - 64));
        }
        int frIdx = fr * n + fc;
        if (frIdx < 64) {
            visLo |= (1L << frIdx);
        } else {
            visHi |= (1L << (frIdx - 64));
        }
        int[] budget = { 128 };
        return dfsSurvivableEscape(
            fr, fc, 1, bombR, bombC, extraBlockedR, extraBlockedC,
            maxMovesFromStart, requiredCells, visLo, visHi, n, state, mem, budget
        );
    }

    private static boolean dfsSurvivableEscape(
        int r,
        int c,
        int stepCount,
        int bombR,
        int bombC,
        int extraBlockedR,
        int extraBlockedC,
        int maxMovesFromStart,
        int requiredCells,
        long visLo,
        long visHi,
        int n,
        TurnState state,
        MatchMemory mem,
        int[] budget
    ) {
        if (stepCount >= requiredCells) {
            return true;
        }
        if (budget[0] <= 0) {
            // Budget exhausted only in spacious branching spaces (not tiny enclosed pockets).
            return true;
        }
        budget[0]--;

        boolean currentlyInBlast = BombTiming.isInBlastArea(r, c, bombR, bombC);
        boolean mayStayInBlastNext = currentlyInBlast && (stepCount < maxMovesFromStart - 1);

        for (String dir : BoardState.DIRECTIONS) {
            int[] delta = BoardState.delta(dir);
            int nr = r + delta[0];
            int nc = c + delta[1];
            if (!mem.inBounds(nr, nc)) {
                continue;
            }
            int idx = nr * n + nc;
            boolean seen = idx < 64 ? ((visLo & (1L << idx)) != 0L) : ((visHi & (1L << (idx - 64))) != 0L);
            if (seen) {
                continue;
            }
            if (!isWeightedTraversableCell(nr, nc, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                continue;
            }
            if (BombTiming.isInBlastArea(nr, nc, bombR, bombC) && !mayStayInBlastNext) {
                continue;
            }
            if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, state.t + 1 + stepCount, mem.activeBomb)) {
                continue;
            }
            long nextLo = idx < 64 ? (visLo | (1L << idx)) : visLo;
            long nextHi = idx >= 64 ? (visHi | (1L << (idx - 64))) : visHi;
            if (dfsSurvivableEscape(
                    nr, nc, stepCount + 1, bombR, bombC, extraBlockedR, extraBlockedC,
                    maxMovesFromStart, requiredCells, nextLo, nextHi, n, state, mem, budget)) {
                return true;
            }
        }
        return false;
    }

    private static void runConfirmedBfs(
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int blastClearR,
        int blastClearC,
        int startTurnOffset,
        TurnState state,
        MatchMemory mem,
        SpaceMetrics m
    ) {
        int sId = mem.nextStamp();
        int head = 0;
        int tail = 0;

        mem.stamp[startR][startC] = sId;
        mem.dist[startR][startC] = startTurnOffset;
        mem.queueR[tail] = startR;
        mem.queueC[tail] = startC;
        tail++;

        int area = 0;
        int voronoi = 0;

        while (head < tail) {
            int r = mem.queueR[head];
            int c = mem.queueC[head];
            head++;
            int d = mem.dist[r][c];
            area++;
            if (d < mem.oppDist[r][c]) {
                voronoi++;
            }

            int nd = d + 1;
            int arrivalTurn = state.t + nd;
            for (String dir : BoardState.DIRECTIONS) {
                int[] delta = BoardState.delta(dir);
                int nr = r + delta[0];
                int nc = c + delta[1];
                if (!mem.inBounds(nr, nc) || mem.stamp[nr][nc] == sId) {
                    continue;
                }
                if (!isStrictlyConfirmedCell(
                        nr, nc, extraBlockedR, extraBlockedC, blastClearR, blastClearC, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, arrivalTurn, mem.activeBomb)) {
                    continue;
                }
                mem.stamp[nr][nc] = sId;
                mem.dist[nr][nc] = nd;
                mem.queueR[tail] = nr;
                mem.queueC[tail] = nc;
                tail++;
            }
        }
        m.confirmedSafeArea = area;
        m.confirmedVoronoi = voronoi;
    }

    private static void runWeightedBfs(
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int blastClearR,
        int blastClearC,
        int startTurnOffset,
        TurnState state,
        MatchMemory mem,
        SpaceMetrics m
    ) {
        int sId = mem.nextStamp();
        int head = 0;
        int tail = 0;

        mem.stamp[startR][startC] = sId;
        mem.dist[startR][startC] = startTurnOffset;
        mem.queueR[tail] = startR;
        mem.queueC[tail] = startC;
        tail++;

        int totalCells = 0;
        int interiorCells = 0;
        int trusted = 0;
        double weighted = 0.0;
        double wVoronoi = 0.0;

        while (head < tail) {
            int r = mem.queueR[head];
            int c = mem.queueC[head];
            head++;
            int d = mem.dist[r][c];

            totalCells++;
            if (r > 0 && r < mem.size - 1 && c > 0 && c < mem.size - 1) {
                interiorCells++;
            }
            double w = cellEpistemicWeight(r, c, blastClearR, blastClearC, state, mem);
            if (mem.epistemic[r][c] == CellKnowledge.CONFIRMED_OPEN
                    || mem.epistemic[r][c] == CellKnowledge.STALE_OPEN) {
                trusted++;
            }
            weighted += w;
            if (d < mem.oppDist[r][c]) {
                wVoronoi += w;
            }

            int nd = d + 1;
            int arrivalTurn = state.t + nd;
            for (String dir : BoardState.DIRECTIONS) {
                int[] delta = BoardState.delta(dir);
                int nr = r + delta[0];
                int nc = c + delta[1];
                if (!mem.inBounds(nr, nc) || mem.stamp[nr][nc] == sId) {
                    continue;
                }
                if (!isWeightedTraversableCell(
                        nr, nc, extraBlockedR, extraBlockedC, blastClearR, blastClearC, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, arrivalTurn, mem.activeBomb)) {
                    continue;
                }
                mem.stamp[nr][nc] = sId;
                mem.dist[nr][nc] = nd;
                mem.queueR[tail] = nr;
                mem.queueC[tail] = nc;
                tail++;
            }
        }
        m.reachableTotal = totalCells;
        m.reachableInterior = interiorCells;
        m.trustedArea = trusted;
        m.weightedArea = weighted;
        m.weightedVoronoi = wVoronoi;
    }

    private static void evaluateCorridor(
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        TurnState state,
        MatchMemory mem,
        SpaceMetrics m
    ) {
        // Walk from the single confirmed exit to check if it stays a dead-end pocket or branches out.
        int sId = mem.nextStamp();
        int currR = startR;
        int currC = startC;
        mem.stamp[currR][currC] = sId;
        int steps = 0;

        while (steps < 16) {
            int nextR = -1;
            int nextC = -1;
            int openExits = 0;

            for (String dir : BoardState.DIRECTIONS) {
                int[] d = BoardState.delta(dir);
                int nr = currR + d[0];
                int nc = currC + d[1];
                if (!mem.inBounds(nr, nc) || mem.stamp[nr][nc] == sId) {
                    continue;
                }
                if (!isWeightedTraversableCell(nr, nc, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                    continue;
                }
                if (mem.epistemic[nr][nc] == CellKnowledge.UNSEEN) {
                    // Opening into unseen space may branch; do not mark as a proven dead end.
                    return;
                }
                openExits++;
                nextR = nr;
                nextC = nc;
            }

            if (openExits == 0) {
                m.entersDeadEnd = true;
                m.deadEndCapacity = steps;
                return;
            }
            if (openExits >= 2) {
                m.entersDeadEnd = false;
                return;
            }
            mem.stamp[nextR][nextC] = sId;
            currR = nextR;
            currC = nextC;
            steps++;
        }
    }

    public static int countConfirmedExits(
        int r,
        int c,
        int extraBlockedR,
        int extraBlockedC,
        int exitTurn,
        TurnState state,
        MatchMemory mem
    ) {
        int count = 0;
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int nr = r + d[0];
            int nc = c + d[1];
            if (!isConfirmedOrFreshStaleCell(nr, nc, extraBlockedR, extraBlockedC, state, mem)) {
                continue;
            }
            if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, exitTurn, mem.activeBomb)) {
                continue;
            }
            count++;
        }
        return count;
    }

    private static int countTwoStepConfirmed(
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int turnAtStart,
        TurnState state,
        MatchMemory mem
    ) {
        int sId = mem.nextStamp();
        mem.stamp[startR][startC] = sId;
        int count = 0;

        for (String d1 : BoardState.DIRECTIONS) {
            int[] dd1 = BoardState.delta(d1);
            int r1 = startR + dd1[0];
            int c1 = startC + dd1[1];
            if (!isStrictlyConfirmedCell(r1, c1, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                continue;
            }
            if (BombTiming.isPotentiallyLethalOnTurn(r1, c1, turnAtStart + 1, mem.activeBomb)) {
                continue;
            }
            if (mem.stamp[r1][c1] != sId) {
                mem.stamp[r1][c1] = sId;
                count++;
            }
            for (String d2 : BoardState.DIRECTIONS) {
                int[] dd2 = BoardState.delta(d2);
                int r2 = r1 + dd2[0];
                int c2 = c1 + dd2[1];
                if (!isStrictlyConfirmedCell(r2, c2, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(r2, c2, turnAtStart + 2, mem.activeBomb)) {
                    continue;
                }
                if (mem.stamp[r2][c2] != sId) {
                    mem.stamp[r2][c2] = sId;
                    count++;
                }
            }
        }
        return count;
    }

    private static void computeExitBranching(
        int startR,
        int startC,
        int extraBlockedR,
        int extraBlockedC,
        int firstExitTurn,
        TurnState state,
        MatchMemory mem,
        SpaceMetrics m
    ) {
        int branchSum = 0;
        int maxBranch = 0;
        for (String d1 : BoardState.DIRECTIONS) {
            int[] dd1 = BoardState.delta(d1);
            int r1 = startR + dd1[0];
            int c1 = startC + dd1[1];
            if (!isStrictlyConfirmedCell(r1, c1, extraBlockedR, extraBlockedC, -1, -1, state, mem)) {
                continue;
            }
            if (BombTiming.isPotentiallyLethalOnTurn(r1, c1, firstExitTurn, mem.activeBomb)) {
                continue;
            }
            int subExits = 0;
            for (String d2 : BoardState.DIRECTIONS) {
                int[] dd2 = BoardState.delta(d2);
                int r2 = r1 + dd2[0];
                int c2 = c1 + dd2[1];
                if ((r2 == startR && c2 == startC) || (r2 == extraBlockedR && c2 == extraBlockedC)) {
                    continue;
                }
                if (!isConfirmedOrFreshStaleCell(r2, c2, extraBlockedR, extraBlockedC, state, mem)) {
                    continue;
                }
                if (BombTiming.isPotentiallyLethalOnTurn(r2, c2, firstExitTurn + 1, mem.activeBomb)) {
                    continue;
                }
                subExits++;
            }
            branchSum += subExits;
            if (subExits > maxBranch) {
                maxBranch = subExits;
            }
        }
        m.futureBranchingSum = branchSum;
        m.maxExitBranching = maxBranch;
    }

    /**
     * Returns true for {@link CellKnowledge#CONFIRMED_OPEN} cells, or recently observed
     * {@link CellKnowledge#STALE_OPEN} cells that the opponent could not have reached since
     * last observation. Never treats {@link CellKnowledge#UNSEEN} cells as safe.
     */
    private static boolean isConfirmedOrFreshStaleCell(
        int r,
        int c,
        int extraBlockedR,
        int extraBlockedC,
        TurnState state,
        MatchMemory mem
    ) {
        if (!mem.inBounds(r, c) || mem.obstacles[r][c]) {
            return false;
        }
        if (r == extraBlockedR && c == extraBlockedC) {
            return false;
        }
        if (state.opp != null && r == state.opp[0] && c == state.opp[1]) {
            return false;
        }
        if (mem.isActiveBombTile(r, c, state)) {
            return false;
        }
        CellKnowledge k = mem.epistemic[r][c];
        if (k == CellKnowledge.CONFIRMED_OPEN) {
            return true;
        }
        if (k == CellKnowledge.STALE_OPEN && mem.lastSeenTurn[r][c] >= 0) {
            int age = state.t - mem.lastSeenTurn[r][c];
            return age <= 4 && !mem.oppPossible[r][c] && mem.oppDist[r][c] >= 3;
        }
        return false;
    }

    private static boolean isStrictlyConfirmedCell(
        int r,
        int c,
        int extraBlockedR,
        int extraBlockedC,
        int blastClearR,
        int blastClearC,
        TurnState state,
        MatchMemory mem
    ) {
        if (!mem.inBounds(r, c) || mem.obstacles[r][c]) {
            return false;
        }
        if (r == extraBlockedR && c == extraBlockedC) {
            return false;
        }
        if (state.opp != null && r == state.opp[0] && c == state.opp[1]) {
            return false;
        }
        boolean simulatedCleared = blastClearR >= 0
            && BombTiming.isInBlastArea(r, c, blastClearR, blastClearC);
        if (simulatedCleared) {
            // In post-detonation evaluation, visible non-obstacle cells inside 3x3 become clear.
            return state.board.isVisible(r, c);
        }
        if (mem.isActiveBombTile(r, c, state)) {
            return false;
        }
        return mem.epistemic[r][c] == CellKnowledge.CONFIRMED_OPEN;
    }

    private static boolean isWeightedTraversableCell(
        int r,
        int c,
        int extraBlockedR,
        int extraBlockedC,
        int blastClearR,
        int blastClearC,
        TurnState state,
        MatchMemory mem
    ) {
        if (!mem.inBounds(r, c) || mem.obstacles[r][c]) {
            return false;
        }
        if (r == extraBlockedR && c == extraBlockedC) {
            return false;
        }
        if (state.opp != null && r == state.opp[0] && c == state.opp[1]) {
            return false;
        }
        boolean simulatedCleared = blastClearR >= 0
            && BombTiming.isInBlastArea(r, c, blastClearR, blastClearC);
        if (simulatedCleared) {
            return true;
        }
        if (mem.isActiveBombTile(r, c, state)) {
            return false;
        }
        return mem.epistemic[r][c] != CellKnowledge.CONFIRMED_TRAIL;
    }

    private static double cellEpistemicWeight(
        int r,
        int c,
        int blastClearR,
        int blastClearC,
        TurnState state,
        MatchMemory mem
    ) {
        if (mem.obstacles[r][c]) {
            return 0.0;
        }
        if (blastClearR >= 0 && BombTiming.isInBlastArea(r, c, blastClearR, blastClearC)) {
            return state.board.isVisible(r, c) ? 1.0 : 0.35;
        }
        CellKnowledge k = mem.epistemic[r][c];
        switch (k) {
            case CONFIRMED_OPEN:
                return 1.0;
            case STALE_OPEN: {
                int age = Math.max(1, state.t - mem.lastSeenTurn[r][c]);
                double freshness = Math.max(0.20, 1.0 - 0.11 * age);
                double oppDiscount = mem.oppPossible[r][c] ? 0.45 : 1.0;
                return freshness * oppDiscount;
            }
            case CLEARED_UNCERTAIN:
                return 0.30;
            case UNSEEN:
                // Never treat unseen cells as confirmed safe; keep strictly low exploratory credit.
                return 0.18 * (1.0 - 0.65 * Math.min(1.0, mem.oppProb[r][c] * 4.0));
            case CONFIRMED_TRAIL:
            case OBSTACLE:
            default:
                return 0.0;
        }
    }
}
