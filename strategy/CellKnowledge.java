package strategy;

/**
 * Epistemic knowledge classification for each cell on the 9x9 arena.
 */
public enum CellKnowledge {
    /** Permanent obstacle from StartInfo; survives bomb explosions. */
    OBSTACLE,
    /** Known trail (seen directly, laid by us, or remembered without a subsequent blast). */
    CONFIRMED_TRAIL,
    /** Currently inside our 5x5 visibility window and open (no obstacle, trail, bomb, or opponent). */
    CONFIRMED_OPEN,
    /** Previously observed open, now outside our 5x5 visibility window. */
    STALE_OPEN,
    /** Previously a trail outside our 5x5 window whose 3x3 area was hit by a tracked bomb detonation. */
    CLEARED_UNCERTAIN,
    /** Never observed within our 5x5 visibility window. Never treated as confirmed safe. */
    UNSEEN
}
