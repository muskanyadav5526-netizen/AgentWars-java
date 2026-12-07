package strategy;

import client.BoardState;
import client.TurnState;

/**
 * Bounded, zero-allocation self-avoiding backtracking search (horizon up to 5 steps) to complement
 * static BFS territory metrics with path-dependent mobility, corridor-rail, bomb-evasion, pickup,
 * and opponent-confinement analysis.
 *
 * <p>Strictly enforces hard safety invariants:
 * <ul>
 *   <li>Permanent obstacles always block movement even across bomb blasts.</li>
 *   <li>{@link CellKnowledge#UNSEEN} and {@link CellKnowledge#CLEARED_UNCERTAIN} cells are NEVER
 *       counted as confirmed safe continuation steps.</li>
 *   <li>Never infers or estimates hidden opponent bomb countdowns; active-bomb avoidance relies
 *       exclusively on conservative {@link BombTiming} bounds.</li>
 * </ul>
 */
public final class FutureSearch {

    private static final int MAX_DEPTH = 5;
    private static final int MAX_NODES_PER_MOVE = 360;
    private static final int MAX_BRANCHES_PER_NODE = 6;
    private static final int OPP_POCKET_CAP = 15;

    public static final class LookaheadResult {
        public int maxConfirmedDepth;
        public int maxKnownDepth;
        public int bestInteriorSteps;
        public int bestEdgeSteps;
        public int bestHorizonExits;
        public double bestPathScore;
        public boolean isEdgeRailChute;
        public boolean adjacentToUnseen;
        public int minSafePickupSteps;
        public int worstCaseOppArea;
        public boolean oppMouthPinch;
        public int nodesExplored;
    }

    private FutureSearch() {}

    /**
     * Evaluates bounded self-avoiding future continuations starting from candidate tile {@code (nr, nc)}
     * reached on {@code state.t + 1}. Returns conservative defaults if board size exceeds 11x11 or
     * if {@code hardCutoffNano} has already elapsed.
     */
    public static LookaheadResult evaluateMove(
        int nr,
        int nc,
        TurnState state,
        MatchMemory mem,
        long hardCutoffNano
    ) {
        LookaheadResult res = new LookaheadResult();
        int n = mem.size;
        if (!mem.inBounds(nr, nc) || n > 11 || System.nanoTime() >= hardCutoffNano) {
            return res;
        }

        long hardLo = 0L;
        long hardHi = 0L;
        long confirmedLo = 0L;
        long confirmedHi = 0L;
        long knownLo = 0L;
        long knownHi = 0L;
        long unseenLo = 0L;
        long unseenHi = 0L;

        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                int idx = r * n + c;
                boolean blocked = mem.obstacles[r][c]
                    || mem.epistemic[r][c] == CellKnowledge.CONFIRMED_TRAIL
                    || mem.isActiveBombTile(r, c, state)
                    || (state.opp != null && r == state.opp[0] && c == state.opp[1])
                    || (state.pos != null && r == state.pos[0] && c == state.pos[1]);
                if (blocked) {
                    if (idx < 64) {
                        hardLo |= (1L << idx);
                    } else {
                        hardHi |= (1L << (idx - 64));
                    }
                    continue;
                }

                CellKnowledge k = mem.epistemic[r][c];
                if (k == CellKnowledge.CONFIRMED_OPEN
                        || (k == CellKnowledge.STALE_OPEN && mem.lastSeenTurn[r][c] >= 0
                            && (state.t - mem.lastSeenTurn[r][c]) <= 4
                            && !mem.oppPossible[r][c] && mem.oppDist[r][c] >= 3)) {
                    if (idx < 64) {
                        confirmedLo |= (1L << idx);
                        knownLo |= (1L << idx);
                    } else {
                        confirmedHi |= (1L << (idx - 64));
                        knownHi |= (1L << (idx - 64));
                    }
                } else if (k == CellKnowledge.STALE_OPEN) {
                    if (idx < 64) {
                        knownLo |= (1L << idx);
                    } else {
                        knownHi |= (1L << (idx - 64));
                    }
                } else {
                    // UNSEEN or CLEARED_UNCERTAIN: never treated as safe path cell.
                    if (idx < 64) {
                        unseenLo |= (1L << idx);
                    } else {
                        unseenHi |= (1L << (idx - 64));
                    }
                }
            }
        }

        int rootIdx = nr * n + nc;
        if (rootIdx < 64) {
            hardLo |= (1L << rootIdx);
        } else {
            hardHi |= (1L << (rootIdx - 64));
        }

        boolean rootOnEdge = isEdge(nr, nc, n);
        boolean rootConfirmed = isBitSet(confirmedLo, confirmedHi, rootIdx);
        int initInterior = rootOnEdge ? 0 : 1;
        int initEdge = rootOnEdge ? 1 : 0;
        int center = n / 2;

        res.maxKnownDepth = 1;
        res.maxConfirmedDepth = rootConfirmed ? 1 : 0;
        res.bestPathScore = Double.NEGATIVE_INFINITY;
        res.worstCaseOppArea = computeWorstCaseOppArea(nr, nc, state, mem);
        res.oppMouthPinch = isOppMouthPinch(nr, nc, state, mem);

        dfs(
            nr, nc,
            1,
            rootConfirmed ? 1 : 0,
            initInterior,
            initEdge,
            0.0,
            hardLo, hardHi,
            confirmedLo, confirmedHi,
            knownLo, knownHi,
            unseenLo, unseenHi,
            state, mem, n, center,
            hardCutoffNano,
            res
        );

        // Edge rail chute: stays trapped along perimeter boundary over horizon with weak exit branching.
        if (res.maxKnownDepth >= 2
                && res.bestInteriorSteps == 0
                && res.bestEdgeSteps >= 2
                && res.bestHorizonExits <= 1) {
            res.isEdgeRailChute = true;
        } else if (rootOnEdge && res.maxKnownDepth >= 3
                && res.bestEdgeSteps >= res.maxKnownDepth
                && res.bestHorizonExits <= 1) {
            res.isEdgeRailChute = true;
        }
        return res;
    }

    /**
     * Conservatively checks whether {@code state.opp} (when visible) is confined to a small board
     * pocket ({@code <= OPP_POCKET_CAP - 1} cells) if a bomb were placed at {@code (bombR, bombC)}.
     *
     * <p>Treats {@code UNSEEN} and {@code STALE_OPEN} cells as passable for the opponent so fogged
     * corridors are never falsely assumed closed.
     */
    public static boolean isOpponentPocketRestricted(
        TurnState state,
        MatchMemory mem,
        int bombR,
        int bombC
    ) {
        if (state.opp == null || !mem.inBounds(state.opp[0], state.opp[1])) {
            return false;
        }
        int oppR = state.opp[0];
        int oppC = state.opp[1];
        if (Math.max(Math.abs(oppR - bombR), Math.abs(oppC - bombC)) > 3) {
            return false;
        }

        int sId = mem.nextStamp();
        int head = 0;
        int tail = 0;
        mem.stamp[oppR][oppC] = sId;
        mem.queueR[tail] = oppR;
        mem.queueC[tail] = oppC;
        tail++;

        while (head < tail) {
            int r = mem.queueR[head];
            int c = mem.queueC[head];
            head++;
            if (tail >= OPP_POCKET_CAP) {
                return false;
            }
            for (String dir : BoardState.DIRECTIONS) {
                int[] d = BoardState.delta(dir);
                int nr = r + d[0];
                int nc = c + d[1];
                if (!mem.inBounds(nr, nc) || mem.stamp[nr][nc] == sId) {
                    continue;
                }
                if (mem.obstacles[nr][nc] || mem.epistemic[nr][nc] == CellKnowledge.CONFIRMED_TRAIL) {
                    continue;
                }
                if ((nr == bombR && nc == bombC) || mem.isActiveBombTile(nr, nc, state)) {
                    continue;
                }
                if (state.pos != null && nr == state.pos[0] && nc == state.pos[1]) {
                    continue;
                }
                mem.stamp[nr][nc] = sId;
                mem.queueR[tail] = nr;
                mem.queueC[tail] = nc;
                tail++;
                if (tail >= OPP_POCKET_CAP) {
                    return false;
                }
            }
        }
        return tail <= OPP_POCKET_CAP - 1;
    }

    /**
     * When {@code state.opp} is close enough (Chebyshev {@code <= 3}) to seal a corridor in 1 move,
     * computes our minimum non-colliding reachable cell count (capped at 20, conservatively allowing
     * {@code STALE_OPEN}/{@code UNSEEN} cells so fog never exaggerates risk). Returns 20 when no
     * nearby opponent cutoff threat exists.
     */
    public static int computeWorstCaseOppArea(
        int nr,
        int nc,
        TurnState state,
        MatchMemory mem
    ) {
        final int cap = 20;
        if (state.opp == null || state.pos == null || !mem.inBounds(nr, nc)) {
            return cap;
        }
        int oppR = state.opp[0];
        int oppC = state.opp[1];
        if (Math.max(Math.abs(oppR - nr), Math.abs(oppC - nc)) > 3) {
            return cap;
        }

        int worst = cap;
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
            if ((or2 == state.pos[0] && oc2 == state.pos[1]) || (or2 == nr && oc2 == nc)) {
                continue;
            }

            int sId = mem.nextStamp();
            int head = 0;
            int tail = 0;
            mem.stamp[nr][nc] = sId;
            mem.queueR[tail] = nr;
            mem.queueC[tail] = nc;
            tail++;

            while (head < tail && tail < cap) {
                int r = mem.queueR[head];
                int c = mem.queueC[head];
                head++;
                for (String md : BoardState.DIRECTIONS) {
                    int[] mDelta = BoardState.delta(md);
                    int mr = r + mDelta[0];
                    int mc = c + mDelta[1];
                    if (!mem.inBounds(mr, mc) || mem.stamp[mr][mc] == sId) {
                        continue;
                    }
                    if (mem.obstacles[mr][mc]
                            || mem.epistemic[mr][mc] == CellKnowledge.CONFIRMED_TRAIL
                            || mem.isActiveBombTile(mr, mc, state)) {
                        continue;
                    }
                    if ((mr == state.pos[0] && mc == state.pos[1])
                            || (mr == oppR && mc == oppC)
                            || (mr == or2 && mc == oc2)) {
                        continue;
                    }
                    mem.stamp[mr][mc] = sId;
                    mem.queueR[tail] = mr;
                    mem.queueC[tail] = mc;
                    tail++;
                    if (tail >= cap) {
                        break;
                    }
                }
            }
            if (tail < worst) {
                worst = tail;
            }
            if (worst <= 1) {
                return worst;
            }
        }
        return worst;
    }

    /**
     * Checks whether candidate {@code (nr, nc)} is bottled behind a tiny ({@code <= 4} cells)
     * region whose only exit mouth crosses squares reachable by visible {@code state.opp} in 1 step.
     */
    public static boolean isOppMouthPinch(
        int nr,
        int nc,
        TurnState state,
        MatchMemory mem
    ) {
        if (state.opp == null || state.pos == null || !mem.inBounds(nr, nc)) {
            return false;
        }
        int oppR = state.opp[0];
        int oppC = state.opp[1];
        if (Math.max(Math.abs(oppR - nr), Math.abs(oppC - nc)) > 3) {
            return false;
        }
        if (Math.max(Math.abs(oppR - nr), Math.abs(oppC - nc)) <= 1) {
            // Candidate itself is inside opp 1-step radius; handled separately by oppTrapRisk.
            return false;
        }

        int sId = mem.nextStamp();
        int head = 0;
        int tail = 0;
        mem.stamp[nr][nc] = sId;
        mem.queueR[tail] = nr;
        mem.queueC[tail] = nc;
        tail++;

        final int limit = 6;
        while (head < tail && tail < limit) {
            int r = mem.queueR[head];
            int c = mem.queueC[head];
            head++;
            for (String dir : BoardState.DIRECTIONS) {
                int[] d = BoardState.delta(dir);
                int mr = r + d[0];
                int mc = c + d[1];
                if (!mem.inBounds(mr, mc) || mem.stamp[mr][mc] == sId) {
                    continue;
                }
                if (mem.obstacles[mr][mc]
                        || mem.epistemic[mr][mc] == CellKnowledge.CONFIRMED_TRAIL
                        || mem.isActiveBombTile(mr, mc, state)
                        || (mr == state.pos[0] && mc == state.pos[1])) {
                    continue;
                }
                if (Math.max(Math.abs(mr - oppR), Math.abs(mc - oppC)) <= 1) {
                    // Requires crossing opponent's 1-step reach.
                    continue;
                }
                mem.stamp[mr][mc] = sId;
                mem.queueR[tail] = mr;
                mem.queueC[tail] = mc;
                tail++;
                if (tail >= limit) {
                    return false;
                }
            }
        }
        return tail <= 4;
    }

    private static void dfs(
        int r,
        int c,
        int depth,
        int confirmedSteps,
        int interiorSteps,
        int edgeSteps,
        double safetyPenaltySum,
        long hardLo,
        long hardHi,
        long confirmedLo,
        long confirmedHi,
        long knownLo,
        long knownHi,
        long unseenLo,
        long unseenHi,
        TurnState state,
        MatchMemory mem,
        int n,
        int center,
        long hardCutoffNano,
        LookaheadResult res
    ) {
        if (res.nodesExplored >= MAX_NODES_PER_MOVE || System.nanoTime() >= hardCutoffNano) {
            return;
        }
        res.nodesExplored++;

        if (depth > res.maxKnownDepth) {
            res.maxKnownDepth = depth;
        }
        if (confirmedSteps > res.maxConfirmedDepth) {
            res.maxConfirmedDepth = confirmedSteps;
        }

        // Gather onward neighbors in stack primitives (size <= 8) to avoid heap allocations.
        int[] candR = new int[8];
        int[] candC = new int[8];
        int[] candScore = new int[8];
        int[] candOnward = new int[8];
        boolean[] candIsConfirmed = new boolean[8];
        int candCount = 0;
        int confirmedOnwardCount = 0;
        int localUnseenCount = 0;

        int nextTurn = state.t + depth + 1;
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int nr = r + d[0];
            int nc = c + d[1];
            if (!mem.inBounds(nr, nc)) {
                continue;
            }
            int idx = nr * n + nc;
            if (isBitSet(hardLo, hardHi, idx)) {
                continue;
            }
            if (isBitSet(unseenLo, unseenHi, idx)) {
                res.adjacentToUnseen = true;
                localUnseenCount++;
                continue;
            }
            if (!isBitSet(knownLo, knownHi, idx)) {
                continue;
            }
            if (BombTiming.isPotentiallyLethalOnTurn(nr, nc, nextTurn, mem.activeBomb)) {
                continue;
            }

            boolean isConf = isBitSet(confirmedLo, confirmedHi, idx);
            if (isConf) {
                confirmedOnwardCount++;
            }

            int onward = countFutureKnownNeighbors(nr, nc, n, hardLo, hardHi, knownLo, knownHi);
            int heuristic = 0;
            if (isConf) {
                heuristic += 120;
            }
            if (!isEdge(nr, nc, n)) {
                heuristic += 65;
            } else if (isCorner(nr, nc, n)) {
                heuristic -= 60;
            } else {
                heuristic -= 20;
            }
            heuristic += onward * 22;
            heuristic -= (int) Math.round(mem.nextOppThreat[nr][nc] * 80.0);
            if (mem.oppDist[nr][nc] <= depth + 1) {
                heuristic -= 35;
            }
            if (state.pickup && !state.hasBomb && nr == center && nc == center && onward >= 2) {
                heuristic += 90;
                if (res.minSafePickupSteps == 0 || (depth + 1) < res.minSafePickupSteps) {
                    res.minSafePickupSteps = depth + 1;
                }
            }

            candR[candCount] = nr;
            candC[candCount] = nc;
            candScore[candCount] = heuristic;
            candOnward[candCount] = onward;
            candIsConfirmed[candCount] = isConf;
            candCount++;
        }

        // Check pickup if already standing on center at root (depth == 1).
        if (depth == 1 && state.pickup && !state.hasBomb && r == center && c == center && candCount >= 2) {
            res.minSafePickupSteps = 1;
        }

        // Update leaf/horizon evaluation either at max depth or terminal dead end.
        if (depth >= MAX_DEPTH || candCount == 0) {
            int horizonExits = (depth >= MAX_DEPTH) ? candCount : 0;
            if (depth >= MAX_DEPTH && confirmedOnwardCount > 0) {
                horizonExits = Math.max(horizonExits, confirmedOnwardCount);
            }
            double pathScore = depth * 30.0
                + confirmedSteps * 18.0
                + interiorSteps * 24.0
                - edgeSteps * 22.0
                + horizonExits * 26.0
                - safetyPenaltySum;
            if (candCount == 0 && depth < MAX_DEPTH) {
                if (localUnseenCount == 0) {
                    // Proven dead-end within horizon with zero frontier exits.
                    pathScore -= (MAX_DEPTH - depth) * 75.0;
                } else {
                    // Unexplored frontier: never count UNSEEN as safe, apply mild caution only.
                    pathScore -= 10.0;
                }
            }
            if (edgeSteps >= depth && interiorSteps == 0 && horizonExits <= 1) {
                pathScore -= 85.0;
            }

            if (pathScore > res.bestPathScore) {
                res.bestPathScore = pathScore;
                res.bestInteriorSteps = interiorSteps;
                res.bestEdgeSteps = edgeSteps;
                res.bestHorizonExits = horizonExits;
            }
            return;
        }

        // Insertion sort small array (size <= 8) descending by heuristic.
        for (int i = 1; i < candCount; i++) {
            int kr = candR[i], kc = candC[i], ks = candScore[i], ko = candOnward[i];
            boolean kconf = candIsConfirmed[i];
            int j = i - 1;
            while (j >= 0 && candScore[j] < ks) {
                candR[j + 1] = candR[j];
                candC[j + 1] = candC[j];
                candScore[j + 1] = candScore[j];
                candOnward[j + 1] = candOnward[j];
                candIsConfirmed[j + 1] = candIsConfirmed[j];
                j--;
            }
            candR[j + 1] = kr;
            candC[j + 1] = kc;
            candScore[j + 1] = ks;
            candOnward[j + 1] = ko;
            candIsConfirmed[j + 1] = kconf;
        }

        int limit = Math.min(candCount, MAX_BRANCHES_PER_NODE);
        for (int i = 0; i < limit; i++) {
            int nr = candR[i];
            int nc = candC[i];
            int idx = nr * n + nc;
            long nextHardLo = idx < 64 ? (hardLo | (1L << idx)) : hardLo;
            long nextHardHi = idx >= 64 ? (hardHi | (1L << (idx - 64))) : hardHi;

            boolean onEdge = isEdge(nr, nc, n);
            int nextConfSteps = candIsConfirmed[i] ? (confirmedSteps + 1) : confirmedSteps;
            double stepPenalty = candIsConfirmed[i] ? 0.0 : 12.0;
            if (mem.oppPossible[nr][nc]) {
                stepPenalty += 14.0;
            }
            if (mem.oppDist[nr][nc] <= depth + 1) {
                stepPenalty += 16.0;
            }
            stepPenalty += mem.nextOppThreat[nr][nc] * 25.0;

            dfs(
                nr, nc,
                depth + 1,
                nextConfSteps,
                interiorSteps + (onEdge ? 0 : 1),
                edgeSteps + (onEdge ? 1 : 0),
                safetyPenaltySum + stepPenalty,
                nextHardLo, nextHardHi,
                confirmedLo, confirmedHi,
                knownLo, knownHi,
                unseenLo, unseenHi,
                state, mem, n, center,
                hardCutoffNano,
                res
            );
            if (res.nodesExplored >= MAX_NODES_PER_MOVE || System.nanoTime() >= hardCutoffNano) {
                break;
            }
        }
    }

    private static int countFutureKnownNeighbors(
        int r,
        int c,
        int n,
        long hardLo,
        long hardHi,
        long knownLo,
        long knownHi
    ) {
        int deg = 0;
        for (String dir : BoardState.DIRECTIONS) {
            int[] d = BoardState.delta(dir);
            int nr = r + d[0];
            int nc = c + d[1];
            if (nr < 0 || nr >= n || nc < 0 || nc >= n) {
                continue;
            }
            int idx = nr * n + nc;
            if (!isBitSet(hardLo, hardHi, idx) && isBitSet(knownLo, knownHi, idx)) {
                deg++;
            }
        }
        return deg;
    }

    private static boolean isBitSet(long lo, long hi, int idx) {
        return idx < 64 ? ((lo & (1L << idx)) != 0L) : ((hi & (1L << (idx - 64))) != 0L);
    }

    private static boolean isEdge(int r, int c, int n) {
        return r == 0 || r == n - 1 || c == 0 || c == n - 1;
    }

    private static boolean isCorner(int r, int c, int n) {
        return (r == 0 || r == n - 1) && (c == 0 || c == n - 1);
    }
}
