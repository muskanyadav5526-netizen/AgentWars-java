package strategy;

import client.Action;
import client.BoardState;
import client.StartInfo;
import client.TurnState;
import java.util.Arrays;

/**
 * Persistent per-match memory maintained across turns in {@code matchState}.
 *
 * <p>Tracks:
 * <ul>
 *   <li>Static obstacles (permanent; survive bomb blasts).</li>
 *   <li>Epistemic cell states ({@link CellKnowledge}) and per-cell staleness.</li>
 *   <li>Our own trails, active bombs (including {@code cd == null} and off-screen bombs),
 *       and 3x3 blast trail-clearing events.</li>
 *   <li>Opponent reachability belief ({@code oppPossible} / {@code oppProb}) updated with
 *       movement expansion, negative-visibility pruning, trail clues, and pickup inference.</li>
 *   <li>Reusable primitive scratch buffers to minimize per-turn heap allocations.</li>
 * </ul>
 */
public final class MatchMemory {

    public static final class ActiveBomb {
        public int row;
        public int col;
        public int placedTurn;
        public Integer knownCd;
        public boolean placedByUs;
        public int earliestDetTurn;
        public int latestDetTurn;
        public boolean detonated;
        public boolean trailsCleared;
        public boolean observedOutsideVision;

        public ActiveBomb(
            int row,
            int col,
            int placedTurn,
            Integer knownCd,
            boolean placedByUs,
            int earliestDetTurn,
            int latestDetTurn
        ) {
            this.row = row;
            this.col = col;
            this.placedTurn = placedTurn;
            this.knownCd = knownCd;
            this.placedByUs = placedByUs;
            this.earliestDetTurn = earliestDetTurn;
            this.latestDetTurn = latestDetTurn;
            this.detonated = false;
        }
    }

    public final int size;
    public final String you;
    public final String matchId;
    public final long turnTimeoutMs;
    public final int maxStrikes;

    /** Permanent obstacles initialized from StartInfo; never cleared by bomb blasts. */
    public final boolean[][] obstacles;

    public final CellKnowledge[][] epistemic;
    public final int[][] lastSeenTurn;
    public final boolean[][] everTrail;
    public final boolean[][] myTrails;
    public final int[][] lastClearedTurn;

    public final boolean[][] oppPossible;
    public final double[][] oppProb;
    public final double[][] nextOppThreat;
    public int[] lastOppPos;
    public int lastOppSeenTurn;
    public boolean oppHasBomb;

    public int lastTurn = -1;
    public int[] prevPos;
    public Action lastAction;
    public boolean prevPickup;
    public boolean prevHasBomb;

    public ActiveBomb activeBomb;
    public ActiveBomb myPendingBomb;
    private boolean oppJustPlacedBomb;
    private int oppPlacedBombR = -1;
    private int oppPlacedBombC = -1;
    private boolean placedFieldObservedGlobally;

    // Pre-allocated scratch buffers for zero-allocation BFS and belief propagation.
    public final int[] queueR;
    public final int[] queueC;
    public final int[][] dist;
    public final int[][] stamp;
    public int stampId = 1;

    public final int[][] oppDist;
    public final int[] escQueueR;
    public final int[] escQueueC;
    public final int[][] escDist;
    public final int[][] escStamp;
    public int escStampId = 1;

    private final boolean[][] oppNextPoss;
    private final double[][] oppNextProb;

    public MatchMemory(StartInfo start) {
        this.size = start.size > 0 ? start.size : 9;
        this.you = start.you;
        this.matchId = start.matchId;
        this.turnTimeoutMs = start.turnTimeoutMs > 0 ? start.turnTimeoutMs : 1500L;
        this.maxStrikes = start.maxStrikes > 0 ? start.maxStrikes : 3;

        this.obstacles = new boolean[size][size];
        this.epistemic = new CellKnowledge[size][size];
        this.lastSeenTurn = new int[size][size];
        this.everTrail = new boolean[size][size];
        this.myTrails = new boolean[size][size];
        this.lastClearedTurn = new int[size][size];

        this.oppPossible = new boolean[size][size];
        this.oppProb = new double[size][size];
        this.nextOppThreat = new double[size][size];

        int cap = size * size;
        this.queueR = new int[cap];
        this.queueC = new int[cap];
        this.dist = new int[size][size];
        this.stamp = new int[size][size];
        this.oppDist = new int[size][size];

        this.escQueueR = new int[cap];
        this.escQueueC = new int[cap];
        this.escDist = new int[size][size];
        this.escStamp = new int[size][size];

        this.oppNextPoss = new boolean[size][size];
        this.oppNextProb = new double[size][size];

        for (int r = 0; r < size; r++) {
            Arrays.fill(epistemic[r], CellKnowledge.UNSEEN);
            Arrays.fill(lastSeenTurn[r], -1);
            Arrays.fill(lastClearedTurn[r], -1);
            Arrays.fill(oppDist[r], Integer.MAX_VALUE);
        }

        if (start.obstacles != null) {
            for (int[] obs : start.obstacles) {
                if (obs != null && inBounds(obs[0], obs[1])) {
                    obstacles[obs[0]][obs[1]] = true;
                    epistemic[obs[0]][obs[1]] = CellKnowledge.OBSTACLE;
                }
            }
        }

        if (start.oppStart != null && inBounds(start.oppStart[0], start.oppStart[1])) {
            this.lastOppPos = start.oppStart.clone();
            this.lastOppSeenTurn = 0;
            this.oppPossible[start.oppStart[0]][start.oppStart[1]] = true;
            this.oppProb[start.oppStart[0]][start.oppStart[1]] = 1.0;
        } else {
            this.lastOppPos = null;
            this.lastOppSeenTurn = -1;
            initUniformOpponentPrior(start.pos);
        }
    }

    /**
     * Defensive reconstruction if {@code matchState} passed into {@code onTurn} was null or invalid.
     */
    public static MatchMemory reconstructFallback(TurnState state) {
        StartInfo synthetic = new StartInfo(
            "recovered",
            null,
            null,
            state.board != null ? state.board.size : 9,
            state.pos,
            state.opp,
            state.board != null ? state.board.getAllObstacles() : java.util.List.of(),
            1500L,
            3
        );
        MatchMemory mem = new MatchMemory(synthetic);
        if (state.board != null) {
            for (int r = 0; r < mem.size; r++) {
                for (int c = 0; c < mem.size; c++) {
                    if (state.board.isTrail(r, c)) {
                        mem.everTrail[r][c] = true;
                        mem.lastSeenTurn[r][c] = Math.max(0, state.t - 1);
                    } else if (state.board.isSeen(r, c)) {
                        mem.lastSeenTurn[r][c] = Math.max(0, state.t - 1);
                    }
                }
            }
        }
        return mem;
    }

    public boolean inBounds(int r, int c) {
        return r >= 0 && r < size && c >= 0 && c < size;
    }

    public int nextStamp() {
        stampId++;
        if (stampId == Integer.MAX_VALUE) {
            for (int r = 0; r < size; r++) {
                Arrays.fill(stamp[r], 0);
            }
            stampId = 1;
        }
        return stampId;
    }

    public int nextEscStamp() {
        escStampId++;
        if (escStampId == Integer.MAX_VALUE) {
            for (int r = 0; r < size; r++) {
                Arrays.fill(escStamp[r], 0);
            }
            escStampId = 1;
        }
        return escStampId;
    }

    /**
     * Synchronizes all memory layers with the current {@link TurnState}.
     */
    public void updateFromTurn(TurnState state) {
        int dt = (lastTurn < 0) ? 0 : Math.max(0, state.t - lastTurn);

        // 1. Record our own vacated tile when we moved.
        if (dt > 0 && prevPos != null && state.pos != null
                && (prevPos[0] != state.pos[0] || prevPos[1] != state.pos[1])) {
            if (lastAction == null || "MOVE".equals(lastAction.type)) {
                if (inBounds(prevPos[0], prevPos[1])) {
                    myTrails[prevPos[0]][prevPos[1]] = true;
                    everTrail[prevPos[0]][prevPos[1]] = true;
                }
            }
        }

        // 2. Sync active bomb state and detect detonations (clearing trails, never obstacles).
        oppJustPlacedBomb = false;
        oppPlacedBombR = -1;
        oppPlacedBombC = -1;
        syncBombs(state);

        // 3. Detect opponent bomb pickup via global state.pickup transition.
        int center = size / 2;
        boolean oppJustPickedUp = false;
        if (dt == 1 && prevPickup && !state.pickup && !state.hasBomb) {
            boolean weSteppedCenter = state.pos != null && state.pos[0] == center && state.pos[1] == center;
            if (!weSteppedCenter) {
                oppHasBomb = true;
                oppJustPickedUp = true;
            }
        }
        if (state.hasBomb) {
            oppHasBomb = false;
        }

        // 4. Sync 5x5 visible cells and track new trails left by opponent.
        int newTrailR = -1;
        int newTrailC = -1;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (state.board.isVisible(r, c)) {
                    boolean wasSeenOpen = lastSeenTurn[r][c] >= 0 && !everTrail[r][c] && !obstacles[r][c];
                    boolean isOurPrev = prevPos != null && prevPos[0] == r && prevPos[1] == c;

                    if (state.board.isObstacle(r, c)) {
                        obstacles[r][c] = true;
                    }
                    boolean visTrail = state.board.isTrail(r, c);
                    if (wasSeenOpen && visTrail && !isOurPrev) {
                        newTrailR = r;
                        newTrailC = c;
                    }

                    everTrail[r][c] = visTrail;
                    myTrails[r][c] = myTrails[r][c] && visTrail;
                    lastSeenTurn[r][c] = state.t;
                }
            }
        }

        // 5. Reclassify every cell's CellKnowledge.
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (obstacles[r][c]) {
                    epistemic[r][c] = CellKnowledge.OBSTACLE;
                } else if (state.board.isVisible(r, c)) {
                    epistemic[r][c] = everTrail[r][c]
                        ? CellKnowledge.CONFIRMED_TRAIL
                        : CellKnowledge.CONFIRMED_OPEN;
                } else if (lastSeenTurn[r][c] < 0) {
                    epistemic[r][c] = myTrails[r][c]
                        ? CellKnowledge.CONFIRMED_TRAIL
                        : CellKnowledge.UNSEEN;
                } else if (everTrail[r][c]) {
                    epistemic[r][c] = CellKnowledge.CONFIRMED_TRAIL;
                } else if (lastClearedTurn[r][c] > lastSeenTurn[r][c]) {
                    epistemic[r][c] = CellKnowledge.CLEARED_UNCERTAIN;
                } else {
                    epistemic[r][c] = CellKnowledge.STALE_OPEN;
                }
            }
        }

        // 6. Update opponent reachability belief and precompute oppDist & nextOppThreat.
        updateOpponentBelief(state, dt, oppJustPickedUp, newTrailR, newTrailC);
        computeOpponentDistanceGrid(state);
        computeNextOppThreat(state);
    }

    public void recordChosenAction(TurnState state, Action action) {
        this.lastTurn = state.t;
        this.prevPos = state.pos != null ? state.pos.clone() : null;
        this.lastAction = action;
        this.prevPickup = state.pickup;
        this.prevHasBomb = state.hasBomb;

        if (action != null && "BOMB".equals(action.type) && state.pos != null) {
            ActiveBomb own = new ActiveBomb(
                state.pos[0],
                state.pos[1],
                state.t,
                action.countdown,
                true,
                BombTiming.earliestOwnDetonationTurn(state.t, action.countdown),
                BombTiming.latestOwnDetonationTurn(state.t, action.countdown)
            );
            this.myPendingBomb = own;
            this.activeBomb = own;
        }
    }

    public boolean isActiveBombTile(int r, int c, TurnState state) {
        if (state.board.isPlacedBomb(r, c)) {
            return true;
        }
        return activeBomb != null
            && !activeBomb.detonated
            && activeBomb.row == r
            && activeBomb.col == c
            && state.t <= activeBomb.latestDetTurn;
    }

    private void syncBombs(TurnState state) {
        TurnState.PlacedBomb sp = state.placed;
        if (sp != null && sp.pos != null && inBounds(sp.pos[0], sp.pos[1])) {
            int br = sp.pos[0];
            int bc = sp.pos[1];
            int pt = sp.pt;

            boolean matchesOurs = myPendingBomb != null
                && !myPendingBomb.detonated
                && myPendingBomb.row == br
                && myPendingBomb.col == bc
                && Math.abs(myPendingBomb.placedTurn - pt) <= 1;

            Integer ownCd = matchesOurs ? myPendingBomb.knownCd : null;
            int earliest = BombTiming.earliestDetonationTurn(sp, state.t, ownCd);
            int latest = BombTiming.latestDetonationTurn(sp, state.t, ownCd);

            if (activeBomb != null && !activeBomb.detonated
                    && (activeBomb.row != br || activeBomb.col != bc || activeBomb.placedTurn != pt)) {
                applyBombClear(activeBomb, state.t);
                activeBomb.detonated = true;
            }

            if (activeBomb != null && !activeBomb.detonated
                    && activeBomb.row == br && activeBomb.col == bc && activeBomb.placedTurn == pt) {
                if (sp.cd != null) {
                    activeBomb.knownCd = sp.cd;
                    activeBomb.earliestDetTurn = earliest;
                    activeBomb.latestDetTurn = latest;
                } else {
                    activeBomb.earliestDetTurn = Math.min(activeBomb.earliestDetTurn, earliest);
                    activeBomb.latestDetTurn = Math.max(activeBomb.latestDetTurn, latest);
                }
            } else {
                activeBomb = new ActiveBomb(
                    br,
                    bc,
                    pt,
                    sp.cd != null ? sp.cd : ownCd,
                    matchesOurs,
                    earliest,
                    latest
                );
                if (!matchesOurs) {
                    oppJustPlacedBomb = true;
                    oppPlacedBombR = br;
                    oppPlacedBombC = bc;
                }
            }
            if (!state.board.isVisible(br, bc)) {
                activeBomb.observedOutsideVision = true;
                placedFieldObservedGlobally = true;
            }

            if (matchesOurs) {
                myPendingBomb = activeBomb;
            } else {
                oppHasBomb = false;
            }
            return;
        }

        // state.placed == null
        if (activeBomb != null && !activeBomb.detonated) {
            boolean bombTileVisible = state.board.isVisible(activeBomb.row, activeBomb.col);
            boolean vanishedGlobally = (activeBomb.observedOutsideVision || placedFieldObservedGlobally)
                && state.t >= activeBomb.earliestDetTurn;
            boolean trailClearedInView = state.t >= activeBomb.earliestDetTurn
                && hasVisibleBlastTrailClear(activeBomb, state);
            if (bombTileVisible || vanishedGlobally || trailClearedInView || state.t > activeBomb.latestDetTurn) {
                applyBombClear(activeBomb, state.t);
                activeBomb.detonated = true;
                if (myPendingBomb == activeBomb) {
                    myPendingBomb = null;
                }
            }
        }
    }

    private boolean hasVisibleBlastTrailClear(ActiveBomb bomb, TurnState state) {
        int rMin = Math.max(0, bomb.row - 1);
        int rMax = Math.min(size - 1, bomb.row + 1);
        int cMin = Math.max(0, bomb.col - 1);
        int cMax = Math.min(size - 1, bomb.col + 1);
        for (int r = rMin; r <= rMax; r++) {
            for (int c = cMin; c <= cMax; c++) {
                if (!obstacles[r][c] && everTrail[r][c]
                        && state.board.isVisible(r, c) && !state.board.isTrail(r, c)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void applyBombClear(ActiveBomb bomb, int turn) {
        if (bomb == null || bomb.trailsCleared) {
            return;
        }
        int rMin = Math.max(0, bomb.row - 1);
        int rMax = Math.min(size - 1, bomb.row + 1);
        int cMin = Math.max(0, bomb.col - 1);
        int cMax = Math.min(size - 1, bomb.col + 1);
        for (int r = rMin; r <= rMax; r++) {
            for (int c = cMin; c <= cMax; c++) {
                // Obstacles are permanent and NEVER cleared by bomb explosions.
                if (!obstacles[r][c]) {
                    everTrail[r][c] = false;
                    myTrails[r][c] = false;
                    lastClearedTurn[r][c] = turn;
                }
            }
        }
        bomb.trailsCleared = true;
    }

    private void initUniformOpponentPrior(int[] myStart) {
        int count = 0;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                boolean nearMe = myStart != null
                    && Math.abs(r - myStart[0]) <= 2
                    && Math.abs(c - myStart[1]) <= 2;
                if (!obstacles[r][c] && !nearMe) {
                    oppPossible[r][c] = true;
                    count++;
                }
            }
        }
        if (count > 0) {
            double p = 1.0 / count;
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (oppPossible[r][c]) {
                        oppProb[r][c] = p;
                    }
                }
            }
        }
    }

    private void updateOpponentBelief(
        TurnState state,
        int dt,
        boolean oppJustPickedUp,
        int newTrailR,
        int newTrailC
    ) {
        if (state.opp != null && inBounds(state.opp[0], state.opp[1])) {
            for (int r = 0; r < size; r++) {
                Arrays.fill(oppPossible[r], false);
                Arrays.fill(oppProb[r], 0.0);
            }
            oppPossible[state.opp[0]][state.opp[1]] = true;
            oppProb[state.opp[0]][state.opp[1]] = 1.0;
            lastOppPos = state.opp.clone();
            lastOppSeenTurn = state.t;
            return;
        }

        // If opponent just placed a bomb outside our 5x5 window, they are standing on that bomb tile now.
        if (oppJustPlacedBomb && oppPlacedBombR >= 0 && !state.board.isVisible(oppPlacedBombR, oppPlacedBombC)
                && !obstacles[oppPlacedBombR][oppPlacedBombC]) {
            for (int r = 0; r < size; r++) {
                Arrays.fill(oppPossible[r], false);
                Arrays.fill(oppProb[r], 0.0);
            }
            oppPossible[oppPlacedBombR][oppPlacedBombC] = true;
            oppProb[oppPlacedBombR][oppPlacedBombC] = 1.0;
            lastOppPos = new int[] { oppPlacedBombR, oppPlacedBombC };
            lastOppSeenTurn = state.t;
            return;
        }

        // If we observed a brand-new trail inside 5x5 not left by us, constrain around it if needed.
        if (oppJustPickedUp) {
            int center = size / 2;
            if (!state.board.isVisible(center, center) && !obstacles[center][center]) {
                for (int r = 0; r < size; r++) {
                    Arrays.fill(oppPossible[r], false);
                    Arrays.fill(oppProb[r], 0.0);
                }
                oppPossible[center][center] = true;
                oppProb[center][center] = 1.0;
                lastOppPos = new int[] { center, center };
                lastOppSeenTurn = state.t;
                return;
            }
        }

        int steps = Math.min(size, Math.max(0, dt));
        for (int s = 0; s < steps; s++) {
            for (int r = 0; r < size; r++) {
                Arrays.fill(oppNextPoss[r], false);
                Arrays.fill(oppNextProb[r], 0.0);
            }

            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (!oppPossible[r][c] || oppProb[r][c] <= 0.0) {
                        continue;
                    }
                    int choices = 0;
                    for (String dir : BoardState.DIRECTIONS) {
                        int[] d = BoardState.delta(dir);
                        int nr = r + d[0];
                        int nc = c + d[1];
                        if (isOppBeliefTraversable(nr, nc, state)) {
                            choices++;
                        }
                    }
                    boolean canStay = oppHasBomb && isOppBeliefTraversable(r, c, state);
                    if (canStay) {
                        choices++;
                    }
                    if (choices == 0) {
                        continue;
                    }
                    double share = oppProb[r][c] / choices;
                    for (String dir : BoardState.DIRECTIONS) {
                        int[] d = BoardState.delta(dir);
                        int nr = r + d[0];
                        int nc = c + d[1];
                        if (isOppBeliefTraversable(nr, nc, state)) {
                            oppNextPoss[nr][nc] = true;
                            oppNextProb[nr][nc] += share;
                        }
                    }
                    if (canStay) {
                        oppNextPoss[r][c] = true;
                        oppNextProb[r][c] += share;
                    }
                }
            }

            for (int r = 0; r < size; r++) {
                System.arraycopy(oppNextPoss[r], 0, oppPossible[r], 0, size);
                System.arraycopy(oppNextProb[r], 0, oppProb[r], 0, size);
            }
        }

        // Negative-visibility pruning: opponent cannot occupy any currently visible tile.
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (state.board.isVisible(r, c)) {
                    oppPossible[r][c] = false;
                    oppProb[r][c] = 0.0;
                }
            }
        }

        // Also seed around a newly observed opponent trail if pruning left nothing near it.
        normalizeOrFallbackOppBelief(state, newTrailR, newTrailC);
    }

    private boolean isOppBeliefTraversable(int r, int c, TurnState state) {
        if (!inBounds(r, c) || obstacles[r][c]) {
            return false;
        }
        if (epistemic[r][c] == CellKnowledge.CONFIRMED_TRAIL) {
            return false;
        }
        if (isActiveBombTile(r, c, state)) {
            return false;
        }
        return state.pos == null || r != state.pos[0] || c != state.pos[1];
    }

    private void normalizeOrFallbackOppBelief(TurnState state, int newTrailR, int newTrailC) {
        double sum = 0.0;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (oppPossible[r][c]) {
                    sum += oppProb[r][c];
                }
            }
        }
        if (sum > 1e-12) {
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (oppPossible[r][c]) {
                        oppProb[r][c] /= sum;
                    }
                }
            }
            return;
        }

        // Fallback: if a brand-new opponent trail was seen in 5x5, seed non-visible neighbors of it.
        int count = 0;
        if (newTrailR >= 0) {
            for (int dr = -2; dr <= 2; dr++) {
                for (int dc = -2; dc <= 2; dc++) {
                    int nr = newTrailR + dr;
                    int nc = newTrailC + dc;
                    if (inBounds(nr, nc) && !state.board.isVisible(nr, nc)
                            && !obstacles[nr][nc] && epistemic[nr][nc] != CellKnowledge.CONFIRMED_TRAIL) {
                        oppPossible[nr][nc] = true;
                        count++;
                    }
                }
            }
        }

        if (count == 0) {
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (!state.board.isVisible(r, c) && !obstacles[r][c]
                            && epistemic[r][c] != CellKnowledge.CONFIRMED_TRAIL
                            && !isActiveBombTile(r, c, state)) {
                        oppPossible[r][c] = true;
                        count++;
                    }
                }
            }
        }

        if (count > 0) {
            double p = 1.0 / count;
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    oppProb[r][c] = oppPossible[r][c] ? p : 0.0;
                }
            }
        }
    }

    private void computeOpponentDistanceGrid(TurnState state) {
        int sId = nextStamp();
        int head = 0;
        int tail = 0;
        for (int r = 0; r < size; r++) {
            Arrays.fill(oppDist[r], Integer.MAX_VALUE);
        }

        if (state.opp != null && inBounds(state.opp[0], state.opp[1])) {
            int or = state.opp[0];
            int oc = state.opp[1];
            stamp[or][oc] = sId;
            oppDist[or][oc] = 0;
            queueR[tail] = or;
            queueC[tail] = oc;
            tail++;
        } else {
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (oppPossible[r][c]) {
                        stamp[r][c] = sId;
                        oppDist[r][c] = 0;
                        queueR[tail] = r;
                        queueC[tail] = c;
                        tail++;
                    }
                }
            }
        }

        while (head < tail) {
            int r = queueR[head];
            int c = queueC[head];
            head++;
            int nd = oppDist[r][c] + 1;
            for (String dir : BoardState.DIRECTIONS) {
                int[] d = BoardState.delta(dir);
                int nr = r + d[0];
                int nc = c + d[1];
                if (!inBounds(nr, nc) || stamp[nr][nc] == sId) {
                    continue;
                }
                if (obstacles[nr][nc] || epistemic[nr][nc] == CellKnowledge.CONFIRMED_TRAIL
                        || isActiveBombTile(nr, nc, state)) {
                    continue;
                }
                stamp[nr][nc] = sId;
                oppDist[nr][nc] = nd;
                queueR[tail] = nr;
                queueC[tail] = nc;
                tail++;
            }
        }
    }

    private void computeNextOppThreat(TurnState state) {
        for (int r = 0; r < size; r++) {
            Arrays.fill(nextOppThreat[r], 0.0);
        }
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (!oppPossible[r][c] || oppProb[r][c] <= 0.0) {
                    continue;
                }
                int deg = 0;
                for (String dir : BoardState.DIRECTIONS) {
                    int[] d = BoardState.delta(dir);
                    int nr = r + d[0];
                    int nc = c + d[1];
                    if (inBounds(nr, nc) && !obstacles[nr][nc]
                            && epistemic[nr][nc] != CellKnowledge.CONFIRMED_TRAIL
                            && !isActiveBombTile(nr, nc, state)) {
                        deg++;
                    }
                }
                if (deg == 0) {
                    continue;
                }
                double share = oppProb[r][c] / deg;
                for (String dir : BoardState.DIRECTIONS) {
                    int[] d = BoardState.delta(dir);
                    int nr = r + d[0];
                    int nc = c + d[1];
                    if (inBounds(nr, nc) && !obstacles[nr][nc]
                            && epistemic[nr][nc] != CellKnowledge.CONFIRMED_TRAIL
                            && !isActiveBombTile(nr, nc, state)) {
                        nextOppThreat[nr][nc] += share;
                    }
                }
            }
        }
    }
}
