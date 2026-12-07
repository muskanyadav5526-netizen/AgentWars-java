package strategy;

import client.TurnState;

/**
 * Isolates all bomb detonation timing assumptions and conservative safety margins.
 *
 * <p>Verified from SDK:
 * <ul>
 *   <li>Allowed bomb countdowns are 2, 3, 4, or 5 ({@code Action.placeBomb}).</li>
 *   <li>Blast radius is a 3x3 square centered on the bomb tile ({@code |dr| <= 1 && |dc| <= 1}).</li>
 *   <li>Bombs destroy agents and trails in the 3x3 blast area; obstacles survive.</li>
 * </ul>
 *
 * <p>Unverified timing details handled conservatively here:
 * <ul>
 *   <li>Whether {@code cd} detonates at {@code pt + cd} or {@code pt + cd - 1}, and whether
 *       detonation resolves before or after movement on the detonation turn.</li>
 *   <li>Exact final {@code cd} value shown right before detonation ({@code 1} vs {@code 0}).</li>
 *   <li>Whether {@code state.placed} is omitted when outside the 5x5 vision window.</li>
 * </ul>
 */
public final class BombTiming {

    public static final int MIN_COUNTDOWN = 2;
    public static final int MAX_COUNTDOWN = 5;

    /**
     * Extra turn margin subtracted from observed active-bomb countdowns so we never remain
     * inside a 3x3 blast zone on a potentially lethal turn.
     */
    public static final int ACTIVE_BOMB_DANGER_BUFFER = 1;

    /**
     * Conservative offsets relative to {@code pt} when a bomb's {@code cd} is null (hidden).
     */
    public static final int UNKNOWN_CD_MIN_OFFSET = 1;
    public static final int UNKNOWN_CD_MAX_OFFSET = 6;

    /**
     * Margin required when placing our own bomb: leaving a 3x3 centered on {@code pos} always
     * takes at least 2 moves, and we require {@code cd >= minEscapeMoves + OWN_BOMB_TIMING_MARGIN}
     * so both placement-turn consumption and pre-move resolution are safely survived.
     */
    public static final int OWN_BOMB_TIMING_MARGIN = 2;

    private BombTiming() {}

    public static boolean isInBlastArea(int r, int c, int bombR, int bombC) {
        return Math.abs(r - bombR) <= 1 && Math.abs(c - bombC) <= 1;
    }

    /**
     * Conservative earliest turn on which an observed bomb might detonate.
     */
    public static int earliestDetonationTurn(
        TurnState.PlacedBomb bomb,
        int currentTurn,
        Integer rememberedOwnCd
    ) {
        if (bomb == null) {
            return Integer.MAX_VALUE;
        }
        if (bomb.cd != null) {
            int safeOffset = Math.max(0, bomb.cd - ACTIVE_BOMB_DANGER_BUFFER);
            int byRemaining = currentTurn + safeOffset;
            // Live server keeps bomb.cd static (initial fuse); bound by pt + cd so blast never drifts forward.
            int byInitial = bomb.pt + Math.max(1, bomb.cd - ACTIVE_BOMB_DANGER_BUFFER);
            return Math.min(byRemaining, byInitial);
        }
        if (rememberedOwnCd != null) {
            return bomb.pt + Math.max(1, rememberedOwnCd - ACTIVE_BOMB_DANGER_BUFFER);
        }
        return bomb.pt + UNKNOWN_CD_MIN_OFFSET;
    }

    /**
     * Conservative latest turn on which an observed bomb might still be armed before clearing.
     */
    public static int latestDetonationTurn(
        TurnState.PlacedBomb bomb,
        int currentTurn,
        Integer rememberedOwnCd
    ) {
        if (bomb == null) {
            return -1;
        }
        if (bomb.cd != null) {
            return currentTurn + Math.max(0, bomb.cd + 1);
        }
        if (rememberedOwnCd != null) {
            return bomb.pt + rememberedOwnCd + 1;
        }
        return bomb.pt + UNKNOWN_CD_MAX_OFFSET;
    }

    /**
     * Conservative earliest detonation turn when we place a bomb on {@code currentTurn} with {@code cd}.
     */
    public static int earliestOwnDetonationTurn(int placedTurn, int cd) {
        return placedTurn + Math.max(1, cd - ACTIVE_BOMB_DANGER_BUFFER);
    }

    /**
     * Conservative latest detonation turn when we place a bomb on {@code currentTurn} with {@code cd}.
     */
    public static int latestOwnDetonationTurn(int placedTurn, int cd) {
        return placedTurn + cd + 1;
    }

    /**
     * Maximum number of post-placement movement turns conservatively guaranteed before detonation.
     */
    public static int maxSafeEscapeMovesForCountdown(int cd) {
        return Math.max(0, cd - OWN_BOMB_TIMING_MARGIN);
    }

    /**
     * Returns whether stepping onto or remaining at {@code (r, c)} on {@code turn} could fall
     * inside an active bomb's blast window.
     */
    public static boolean isPotentiallyLethalOnTurn(
        int r,
        int c,
        int turn,
        MatchMemory.ActiveBomb bomb
    ) {
        if (bomb == null || bomb.detonated) {
            return false;
        }
        if (!isInBlastArea(r, c, bomb.row, bomb.col)) {
            return false;
        }
        return turn >= bomb.earliestDetTurn;
    }

    /**
     * Returns whether an active bomb has known exact countdown {@code <= 1} or conservative
     * earliest detonation on the upcoming move transition ({@code turn + 1}).
     */
    public static boolean isImmediateBlastDanger(
        int r,
        int c,
        int currentTurn,
        MatchMemory.ActiveBomb bomb
    ) {
        if (bomb == null || bomb.detonated) {
            return false;
        }
        if (!isInBlastArea(r, c, bomb.row, bomb.col)) {
            return false;
        }
        return currentTurn + 1 >= bomb.earliestDetTurn;
    }

    /**
     * Picks the safest conservative countdown in {@code 2..5} for placing a bomb given the
     * minimum confirmed moves required to reach outside its 3x3 blast zone, or {@code -1} if none
     * meets the conservative timing margin.
     */
    public static int chooseConservativeCountdown(int minConfirmedEscapeMoves, boolean preferShortestSafe) {
        if (preferShortestSafe) {
            for (int cd = MIN_COUNTDOWN; cd <= MAX_COUNTDOWN; cd++) {
                if (maxSafeEscapeMovesForCountdown(cd) >= minConfirmedEscapeMoves) {
                    return cd;
                }
            }
            return -1;
        }
        for (int cd = MAX_COUNTDOWN; cd >= MIN_COUNTDOWN; cd--) {
            if (maxSafeEscapeMovesForCountdown(cd) >= minConfirmedEscapeMoves) {
                return cd;
            }
        }
        return -1;
    }
}
