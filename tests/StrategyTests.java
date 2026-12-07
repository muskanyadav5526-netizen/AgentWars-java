import client.Action;
import client.BoardState;
import client.EndInfo;
import client.StartInfo;
import client.TurnState;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import strategy.BombTiming;
import strategy.CellKnowledge;
import strategy.MatchMemory;
import strategy.SpaceEvaluator;

/**
 * Deterministic Java verification tests for long-term mobility, anti-edge/corner behavior,
 * conservative bomb timing, offensive/rescue bomb decisions, and fog/safety invariants.
 */
public final class StrategyTests {

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("TEST FAILED: " + msg);
        }
    }

    private static TurnState makeTurn(
        int t,
        int[] pos,
        int[] opp,
        List<int[]> visTrails,
        boolean pickup,
        boolean hasBomb,
        TurnState.PlacedBomb placed,
        BoardState board
    ) {
        board.syncTurn(pos, opp, visTrails, placed);
        return new TurnState(
            t, pos, opp, visTrails, pickup, hasBomb, placed, 0,
            System.currentTimeMillis() + 1500L, board.copy()
        );
    }

    public static void main(String[] args) {
        testAvoidsCornerPocketInFavorOfLongTermSpace();
        testReplay33bd69ffAvoidsEdgeTrap();
        testStaticServerCountdownDoesNotDriftForward();
        testFreshStaleFollowupAllowsConfirmedBombEscapeWhileUnseenDoesNot();
        testOffensiveBombAttackWhenOppInBlastWithConfirmedEscape();
        testRejectsBombWhenOppCanBlockEscape();
        testPermanentObstaclesAndUnseenSafetyInvariant();
        testReplay2d314d03AvoidsEdgeRailAndPursuesCenter();
        testReplayD79ab28fAvoidsTopBoundarySlide();
        testReplay5bc455eaCapturesSafeCenterPickup();
        testDoesNotWasteBombInWideOpenCorner55b55c5e();
        testReplayDdf439d5AvoidsCornerCutoff();
        testReplay283d1566AvoidsSpiralOppPinch();
        testDoomedCorridorLastChanceBombRescue();
        testFutureSearchOppPocketAndUnseenSafety();
        testVisibleBlastClearClearsPhantomBombAfterLeavingVision();
        testRejectsBombEscapeIntoSmallBlastReentryChamber0a41e2db();
        testDoesNotDemoteStrongOpenEdgeEscapeBelowShallowPocket0cb512f7();
        testAvoidsSingleExit2TrailTempoWasteAndPursuesSafeDist2Pickup();
        System.out.println("ALL_STRATEGY_UNIT_TESTS_PASSED");
    }

    private static void testAvoidsCornerPocketInFavorOfLongTermSpace() {
        // Agent at [2,6]. NE -> [1,7] leads to an open 2x2 corner pocket ([0,7],[0,8],[1,8],[1,7])
        // walled off below by trails, while SW -> [3,5] opens into the huge interior (already seen open earlier).
        StartInfo start = new StartInfo("t1", "tok", "A", 9, new int[] { 5, 4 }, new int[] { 8, 0 }, List.of(), 1500L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        // First walk through interior [5,4] -> [4,4] -> [3,4] -> [3,5] -> [2,6] so interior is STALE_OPEN.
        int[][] path = { { 5, 4 }, { 4, 4 }, { 3, 5 } };
        for (int i = 0; i < path.length; i++) {
            TurnState ts = makeTurn(i, path[i], null, List.of(), false, false, null, board);
            mem.updateFromTurn(ts);
            mem.recordChosenAction(ts, Action.move("NE"));
        }

        // Now at [2,6]: trails wall off top-right pocket except [1,7] (NE), while SW -> [3,5] has trails on [3,6],[2,5]
        // leaving a 1-tile doorway [3,5] back into the 30+ cell interior.
        List<int[]> trails = List.of(
            new int[] { 0, 6 }, new int[] { 1, 6 }, new int[] { 2, 7 }, new int[] { 2, 8 },
            new int[] { 3, 6 }, new int[] { 2, 5 }
        );
        TurnState cur = makeTurn(3, new int[] { 2, 6 }, null, trails, false, false, null, board);
        Action chosen = Play.onTurn(cur, mem, new LinkedHashMap<>());
        assertTrue("MOVE".equals(chosen.type), "Expected MOVE, got " + chosen);
        int[] next = BoardState.simulateMove(cur.pos, chosen.direction);
        assertTrue(!(next[0] == 1 && next[1] == 7),
            "Must NOT enter trapped top-right corner pocket [1,7] when interior route exists, chose " + chosen);
    }

    private static void testReplay33bd69ffAvoidsEdgeTrap() {
        // Replay exact moves from 33bd69ff up to t=15 where previous strategy at [2,8] stepped NW into
        // the 8-cell top-right coffin ([1,7] -> [0,7] -> [0,3] NO_MOVES) instead of S ([3,8]) into the 50-cell south.
        List<int[]> obs = List.of(new int[] { 2, 6 }, new int[] { 3, 4 }, new int[] { 5, 4 }, new int[] { 6, 2 });
        StartInfo start = new StartInfo("33bd-sim", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] seq = {
            {4,3}, {3,3}, {3,2}, {3,1}, {2,1}, {1,2}, {1,1}, {0,2}, {1,3}, {1,4}, {1,5}, {1,6}, {2,7}, {3,7}, {2,8}
        };
        List<int[]> oppKnownTrails = List.of(new int[] { 4, 5 }, new int[] { 4, 6 }, new int[] { 4, 7 }, new int[] { 5, 7 });
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();

        for (int t = 1; t <= 15; t++) {
            int[] pos = seq[t - 1];
            if (t >= 2) {
                allTrails.add(seq[t - 2]);
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            for (int[] otr : oppKnownTrails) {
                if (t >= 13 && Math.abs(otr[0] - pos[0]) <= 2 && Math.abs(otr[1] - pos[1]) <= 2) {
                    vis.add(otr);
                }
            }
            TurnState ts = makeTurn(t, pos, t == 1 ? new int[] { 4, 5 } : null, vis, t >= 12, false, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 15) {
                assertTrue("MOVE".equals(act.type) && "S".equals(act.direction),
                    "At t=15 [2,8], must choose S ([3,8]) into open 50-cell arena rather than trapped pocket NW/N, chose " + act);
            }
        }
    }

    private static void testStaticServerCountdownDoesNotDriftForward() {
        StartInfo start = new StartInfo("t-cd", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 8, 8 }, List.of(), 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        // Live server sends static placed.cd=5 every turn while pt=13.
        TurnState.PlacedBomb bomb = new TurnState.PlacedBomb(new int[] { 4, 3 }, 13, 5);
        TurnState t14 = makeTurn(14, new int[] { 4, 3 }, null, List.of(), false, false, bomb, board);
        mem.updateFromTurn(t14);
        assertTrue(mem.activeBomb.earliestDetTurn == 17, "At t=14 earliestDetTurn should be 17, got " + mem.activeBomb.earliestDetTurn);

        TurnState t18 = makeTurn(18, new int[] { 5, 2 }, null, List.of(), false, false, bomb, board);
        mem.updateFromTurn(t18);
        assertTrue(mem.activeBomb.earliestDetTurn == 17, "At t=18 earliestDetTurn must NOT drift past 17, got " + mem.activeBomb.earliestDetTurn);
        assertTrue(BombTiming.isImmediateBlastDanger(4, 3, 18, mem.activeBomb),
            "Blast at [4,3] must be treated as immediate danger on t=18");
    }

    private static void testFreshStaleFollowupAllowsConfirmedBombEscapeWhileUnseenDoesNot() {
        // Agent at [4,4] holding bomb. Trails block all neighbors except W ([4,3]).
        // [4,2] is CONFIRMED_OPEN (in 5x5), [3,2] and [5,2] are trails, [4,1] was seen open at t=0 from [3,1] (STALE_OPEN).
        StartInfo start = new StartInfo("t-esc", "tok", "A", 9, new int[] { 3, 1 }, new int[] { 8, 8 }, List.of(), 1500L, 3);
        BoardState boardEsc = new BoardState(start);
        MatchMemory memEsc = new MatchMemory(start);
        TurnState s0 = makeTurn(0, new int[] { 3, 1 }, null, List.of(), false, true, null, boardEsc);
        memEsc.updateFromTurn(s0);
        memEsc.recordChosenAction(s0, Action.move("E"));
        List<int[]> trails = List.of(
            new int[] { 3, 4 }, new int[] { 3, 5 }, new int[] { 4, 5 },
            new int[] { 5, 5 }, new int[] { 5, 4 }, new int[] { 5, 3 }, new int[] { 3, 3 },
            new int[] { 3, 2 }, new int[] { 5, 2 }
        );
        TurnState t2 = makeTurn(2, new int[] { 4, 4 }, null, trails, false, true, null, boardEsc);
        memEsc.updateFromTurn(t2);
        assertTrue(memEsc.epistemic[4][1] == CellKnowledge.STALE_OPEN, "[4,1] should be STALE_OPEN");

        SpaceEvaluator.EscapeResult escWithFresh = SpaceEvaluator.validateConfirmedBombEscape(
            4, 4, 4, 4, 4, 4, 1, BombTiming.maxSafeEscapeMovesForCountdown(4), t2, memEsc
        );
        assertTrue(escWithFresh.escapable && escWithFresh.minMovesToExit == 2,
            "Confirmed escape [4,4]->[4,3]->[4,2] with fresh STALE_OPEN followup [4,1] should succeed");

        // Now verify that if [4,1] was NEVER seen (UNSEEN), escape is rejected.
        StartInfo startUnseen = new StartInfo("t-esc2", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 8, 8 }, List.of(), 1500L, 3);
        BoardState board2 = new BoardState(startUnseen);
        MatchMemory mem2 = new MatchMemory(startUnseen);
        TurnState tUnseen = makeTurn(0, new int[] { 4, 4 }, null, trails, false, true, null, board2);
        mem2.updateFromTurn(tUnseen);
        assertTrue(mem2.epistemic[4][1] == CellKnowledge.UNSEEN, "[4,1] must be UNSEEN");
        SpaceEvaluator.EscapeResult escUnseen = SpaceEvaluator.validateConfirmedBombEscape(
            4, 4, 4, 4, 4, 4, 1, BombTiming.maxSafeEscapeMovesForCountdown(4), tUnseen, mem2
        );
        assertTrue(!escUnseen.escapable, "UNSEEN followup [4,1] must NEVER be treated as confirmed safe");
    }

    private static void testOffensiveBombAttackWhenOppInBlastWithConfirmedEscape() {
        // Agent at [4,4] holding bomb; opponent adjacent at [4,5] with trails behind opp [3,6],[4,6],[5,6]
        // while our agent has wide-open confirmed escapes N, NW, W, SW.
        StartInfo start = new StartInfo("t-atk", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 4, 5 }, List.of(), 1500L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);
        List<int[]> trails = List.of(
            new int[] { 3, 6 }, new int[] { 4, 6 }, new int[] { 5, 6 }, new int[] { 5, 5 }
        );
        TurnState t0 = makeTurn(0, new int[] { 4, 4 }, new int[] { 4, 5 }, trails, false, true, null, board);
        Action act = Play.onTurn(t0, mem, new LinkedHashMap<>());
        assertTrue("BOMB".equals(act.type) && act.countdown >= 4,
            "Should place offensive bomb (cd>=4) when opp is in 3x3 with constrained exits and we have safe multi-exit escape, got " + act);
    }

    private static void testRejectsBombWhenOppCanBlockEscape() {
        StartInfo start = new StartInfo("t-blk", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 3, 2 }, List.of(), 1500L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);
        List<int[]> trails = List.of(
            new int[] { 3, 4 }, new int[] { 3, 5 }, new int[] { 4, 5 },
            new int[] { 5, 5 }, new int[] { 5, 4 }, new int[] { 5, 3 }, new int[] { 3, 3 },
            new int[] { 2, 2 }, new int[] { 2, 3 }, new int[] { 2, 4 },
            new int[] { 6, 2 }, new int[] { 6, 3 }, new int[] { 6, 4 },
            new int[] { 5, 2 }, new int[] { 3, 1 }
        );
        TurnState t0 = makeTurn(0, new int[] { 4, 4 }, new int[] { 3, 2 }, trails, false, true, null, board);
        Action act = Play.onTurn(t0, mem, new LinkedHashMap<>());
        assertTrue("MOVE".equals(act.type),
            "Must reject bomb when opp at [3,2] can block sole step-2 escape [4,2], got " + act);
    }

    private static void testPermanentObstaclesAndUnseenSafetyInvariant() {
        List<int[]> obs = List.of(new int[] { 1, 1 });
        StartInfo start = new StartInfo("t-inv", "tok", "A", 9, new int[] { 0, 0 }, new int[] { 8, 8 }, obs, 1500L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        TurnState t0 = makeTurn(0, new int[] { 0, 0 }, null, List.of(), true, false, null, board);
        mem.updateFromTurn(t0);
        SpaceEvaluator.SpaceMetrics sm = SpaceEvaluator.evaluatePosition(0, 1, 0, 0, -1, -1, 1, t0, mem);
        assertTrue(sm.confirmedSafeArea <= 7, "UNSEEN cells must never count in confirmedSafeArea, got " + sm.confirmedSafeArea);

        TurnState.PlacedBomb bomb = new TurnState.PlacedBomb(new int[] { 1, 2 }, 1, null);
        mem.updateFromTurn(makeTurn(1, new int[] { 7, 7 }, null, List.of(), false, false, bomb, board));
        mem.updateFromTurn(makeTurn(9, new int[] { 7, 7 }, null, List.of(), false, false, null, board));
        assertTrue(mem.epistemic[1][1] == CellKnowledge.OBSTACLE, "Obstacle must remain OBSTACLE after bomb");
        Play.onMatchEnd(new EndInfo("A", "OPP_NO_MOVES", 9, null), mem, new LinkedHashMap<>());
    }

    private static void testReplay2d314d03AvoidsEdgeRailAndPursuesCenter() {
        List<int[]> obs = List.of(new int[] { 3, 1 }, new int[] { 3, 7 }, new int[] { 5, 1 }, new int[] { 5, 7 });
        StartInfo start = new StartInfo("2d31-sim", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] selfSeq = { {4,3}, {4,2}, {4,1}, {3,2}, {2,1}, {1,0}, {1,1} };
        int[][] oppTrails = { {4,5}, {3,4}, {2,4}, {2,3}, {1,2}, {1,3} };
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();

        for (int t = 1; t <= 7; t++) {
            int[] pos = selfSeq[t - 1];
            if (t >= 2) {
                allTrails.add(selfSeq[t - 2]);
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            for (int[] tr : oppTrails) {
                if (t >= 4 && Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            int[] opp = t == 1 ? new int[] { 4, 5 } : (t == 4 ? new int[] { 2, 3 } : (t == 5 ? new int[] { 1, 2 } : null));
            TurnState ts = makeTurn(t, pos, opp, vis, t >= 7, false, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 7) {
                assertTrue("MOVE".equals(act.type) && "SE".equals(act.direction),
                    "At t=7 [1,1], must choose SE [2,2] into interior toward pickup rather than NE [0,2] edge rail, got " + act);
            }
        }
    }

    private static void testReplayD79ab28fAvoidsTopBoundarySlide() {
        List<int[]> obs = List.of(new int[] { 1, 8 }, new int[] { 2, 4 }, new int[] { 6, 4 }, new int[] { 7, 0 });
        StartInfo start = new StartInfo("d79a-sim", "tok", "A", 9, new int[] { 3, 4 }, new int[] { 5, 4 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] selfSeq = { {3,4}, {3,5}, {2,6}, {2,7}, {1,7}, {1,6}, {1,5}, {2,5}, {1,4} };
        int[][] oppTrails = { {5,4}, {4,4}, {4,3}, {2,2}, {1,3}, {1,2} };
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();

        for (int t = 1; t <= 9; t++) {
            int[] pos = selfSeq[t - 1];
            if (t >= 2) {
                allTrails.add(selfSeq[t - 2]);
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            for (int[] tr : oppTrails) {
                int minT = (tr[0] == 5) ? 2 : (tr[0] == 4 && tr[1] == 4 ? 3 : (tr[0] == 4 || (tr[0] == 1 && tr[1] == 3) ? 8 : 9));
                if (t >= minT && Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            int[] opp = t == 1 ? new int[] { 5, 4 } : (t == 2 ? new int[] { 4, 4 } : (t == 7 ? new int[] { 1, 3 } : null));
            TurnState ts = makeTurn(t, pos, opp, vis, false, false, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 9) {
                assertTrue("MOVE".equals(act.type) && "SW".equals(act.direction),
                    "At t=9 [1,4], must choose SW [2,3] into open interior rather than NW [0,3] edge chute, got " + act);
            }
        }
    }

    private static void testReplay5bc455eaCapturesSafeCenterPickup() {
        List<int[]> obs = List.of(new int[] { 1, 4 }, new int[] { 1, 6 }, new int[] { 3, 2 }, new int[] { 5, 6 }, new int[] { 7, 2 }, new int[] { 7, 4 });
        StartInfo start = new StartInfo("5bc4-sim", "tok", "A", 9, new int[] { 3, 4 }, new int[] { 5, 4 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] selfSeq = { {3,4}, {3,3}, {2,2}, {2,1}, {1,1}, {1,2}, {1,3}, {2,4}, {3,5} };
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();
        for (int t = 1; t <= 9; t++) {
            int[] pos = selfSeq[t - 1];
            if (t >= 2) {
                allTrails.add(selfSeq[t - 2]);
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            TurnState ts = makeTurn(t, pos, t == 1 ? new int[] { 5, 4 } : null, vis, t >= 3, false, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 9) {
                assertTrue("MOVE".equals(act.type) && "SW".equals(act.direction),
                    "At t=9 [3,5] with pickup=true, must capture bomb at SW [4,4] when safe, got " + act);
            }
        }
    }

    private static void testDoesNotWasteBombInWideOpenCorner55b55c5e() {
        // From replay 55b55c5e t=16 at [7,3] with hasBomb=true and open 50+ cell east/north board,
        // agent must retain the bomb and step N [6,3] rather than wasting it in an open corner.
        List<int[]> obs = List.of(new int[] { 0, 1 }, new int[] { 2, 8 }, new int[] { 6, 0 }, new int[] { 8, 7 });
        StartInfo start = new StartInfo("55b5-sim", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] seq = {
            {4,3}, {3,3}, {2,3}, {2,4}, {1,5}, {1,6}, {2,6}, {3,6}, {3,5}, {3,4}, {4,4}, {5,3}, {6,2}, {6,1}, {7,2}, {7,3}
        };
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();
        allTrails.add(new int[] { 4, 5 });
        allTrails.add(new int[] { 5, 5 });
        for (int t = 1; t <= 16; t++) {
            int[] pos = seq[t - 1];
            if (t >= 2) {
                allTrails.add(seq[t - 2]);
            }
            if (t == 8) {
                allTrails.add(new int[] { 5, 7 });
            } else if (t == 11) {
                allTrails.add(new int[] { 6, 4 });
                allTrails.add(new int[] { 6, 6 });
            } else if (t == 12) {
                allTrails.add(new int[] { 7, 4 });
                allTrails.add(new int[] { 7, 5 });
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            int[] opp = t == 1 ? new int[] { 4, 5 } : (t == 2 ? new int[] { 5, 5 } : (t == 8 ? new int[] { 5, 7 } : (t == 9 ? new int[] { 4, 7 } : null)));
            TurnState ts = makeTurn(t, pos, opp, vis, t == 10, t >= 11, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 16) {
                assertTrue("MOVE".equals(act.type) && "N".equals(act.direction),
                    "At t=16 [7,3] with 50+ open cells, should retain bomb and move N [6,3], got " + act);
            }
        }
    }

    private static void testReplayDdf439d5AvoidsCornerCutoff() {
        List<int[]> obs = List.of(new int[] { 1, 0 }, new int[] { 7, 8 });
        StartInfo start = new StartInfo("ddf4-sim", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] seq = { {4,3}, {4,2}, {4,1}, {5,1}, {6,1}, {7,0} };
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();
        allTrails.add(new int[] { 4, 5 });
        for (int t = 1; t <= 6; t++) {
            int[] pos = seq[t - 1];
            if (t >= 2) {
                allTrails.add(seq[t - 2]);
            }
            if (t == 5) {
                allTrails.add(new int[] { 6, 3 });
            } else if (t == 6) {
                allTrails.add(new int[] { 7, 2 });
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            int[] opp = switch (t) {
                case 1 -> new int[] { 4, 5 };
                case 4 -> new int[] { 6, 3 };
                case 5 -> new int[] { 7, 2 };
                case 6 -> new int[] { 7, 1 };
                default -> null;
            };
            TurnState ts = makeTurn(t, pos, opp, vis, false, false, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 6) {
                assertTrue("MOVE".equals(act.type) && "N".equals(act.direction),
                    "At t=6 [7,0] with opp=[7,1], must escape N [6,0] instead of SE [8,1] corner cutoff, got " + act);
            }
        }
    }

    private static void testReplay283d1566AvoidsSpiralOppPinch() {
        List<int[]> obs = List.of(new int[] { 3, 3 }, new int[] { 5, 5 });
        StartInfo start = new StartInfo("283d-sim", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        int[][] seq = { {4,3}, {5,3}, {6,3}, {7,3}, {7,2}, {7,1}, {6,1}, {5,1} };
        java.util.ArrayList<int[]> allTrails = new java.util.ArrayList<>();
        allTrails.add(new int[] { 4, 5 });
        for (int t = 1; t <= 8; t++) {
            int[] pos = seq[t - 1];
            if (t >= 2) {
                allTrails.add(seq[t - 2]);
            }
            java.util.ArrayList<int[]> vis = new java.util.ArrayList<>();
            for (int[] tr : allTrails) {
                if (Math.abs(tr[0] - pos[0]) <= 2 && Math.abs(tr[1] - pos[1]) <= 2) {
                    vis.add(tr);
                }
            }
            int[] opp = (t == 1) ? new int[] { 4, 5 } : (t == 2 ? new int[] { 3, 5 } : (t == 8 ? new int[] { 3, 1 } : null));
            TurnState ts = makeTurn(t, pos, opp, vis, t >= 8, false, null, board);
            Action act = Play.onTurn(ts, mem, new LinkedHashMap<>());
            if (t == 8) {
                assertTrue("MOVE".equals(act.type)
                        && !"E".equals(act.direction) && !"NE".equals(act.direction) && !"SE".equals(act.direction),
                    "At t=8 [5,1] with opp=[3,1], must NOT step inside coil [5,2]/[4,2]/[6,2] where opp seals in 1 step, got " + act);
            }
        }
    }

    private static void testFutureSearchOppPocketAndUnseenSafety() {
        // Confined opponent pocket near [0,0] walled off by trails & obstacle at [2,2].
        List<int[]> obs = List.of(new int[] { 2, 2 });
        StartInfo start = new StartInfo("fs-1", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 0, 0 }, obs, 1500L, 3);
        BoardState b1 = new BoardState(start);
        MatchMemory m1 = new MatchMemory(start);
        List<int[]> trails = List.of(new int[] { 0, 2 }, new int[] { 1, 2 }, new int[] { 2, 1 }, new int[] { 2, 0 });
        TurnState t1 = makeTurn(0, new int[] { 1, 1 }, new int[] { 0, 0 }, trails, false, true, null, b1);
        m1.updateFromTurn(t1);
        assertTrue(strategy.FutureSearch.isOpponentPocketRestricted(t1, m1, 1, 1),
            "Sealed 4-cell corner pocket around opp [0,0] must be detected");

        // If wall has UNSEEN gap outside 5x5 on far side, must NOT falsely think opp is trapped.
        StartInfo openStart = new StartInfo("fs-2", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 7, 7 }, List.of(), 1500L, 3);
        BoardState b2 = new BoardState(openStart);
        MatchMemory m2 = new MatchMemory(openStart);
        TurnState t2 = makeTurn(0, new int[] { 5, 5 }, new int[] { 7, 7 }, List.of(), false, true, null, b2);
        m2.updateFromTurn(t2);
        assertTrue(!strategy.FutureSearch.isOpponentPocketRestricted(t2, m2, 5, 5),
            "Open/unseen opponent board must NEVER be classified as pocket-restricted");

        // FutureSearch must NEVER count UNSEEN cells as confirmed steps.
        StartInfo fogStart = new StartInfo("fs-3", "tok", "A", 9, new int[] { 0, 0 }, new int[] { 8, 8 }, List.of(), 1500L, 3);
        BoardState b3 = new BoardState(fogStart);
        MatchMemory m3 = new MatchMemory(fogStart);
        TurnState t3 = makeTurn(0, new int[] { 0, 0 }, null, List.of(), false, false, null, b3);
        m3.updateFromTurn(t3);
        strategy.FutureSearch.LookaheadResult lk = strategy.FutureSearch.evaluateMove(0, 2, t3, m3, System.nanoTime() + 50_000_000L);
        assertTrue(lk.maxConfirmedDepth <= 5 && lk.maxKnownDepth <= 5 && lk.adjacentToUnseen,
            "Lookahead must stop cleanly at UNSEEN frontier without counting unseen cells");
    }

    private static void testDoomedCorridorLastChanceBombRescue() {
        // Reproduces 5668ad70-style tunnel at [4,4] holding hasBomb=true with only W([4,3])->SW([5,2])
        // confirmed before touching UNSEEN [5,1]. Without a bomb we risk dying holding it; with doomed
        // rescue we place BOMB(4) while we still have 2 confirmed moves to exit [3..5, 3..5] onto [5,2].
        List<int[]> obs = List.of(new int[] { 3, 3 }, new int[] { 5, 5 }, new int[] { 6, 1 });
        StartInfo start = new StartInfo("rescue-1", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 0, 0 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);
        List<int[]> trails = List.of(
            new int[] { 3, 2 }, new int[] { 3, 4 }, new int[] { 3, 5 },
            new int[] { 4, 1 }, new int[] { 4, 2 }, new int[] { 4, 5 },
            new int[] { 5, 3 }, new int[] { 5, 4 },
            new int[] { 6, 2 }, new int[] { 6, 3 }
        );
        TurnState t0 = makeTurn(10, new int[] { 4, 4 }, null, trails, false, true, null, board);
        Action act = Play.onTurn(t0, mem, new LinkedHashMap<>());
        assertTrue("BOMB".equals(act.type) && act.countdown == 4,
            "Doomed single-exit tunnel with trailsInBlast>=3 and confirmed exit to [5,2] must place BOMB(4), got " + act);

        // Verify strict safety on healthy open boards stays unchanged: UNSEEN followup must still be rejected
        // when not doomed (open alternative exists).
        StartInfo healthy = new StartInfo("rescue-2", "tok", "A", 9, new int[] { 4, 4 }, new int[] { 0, 0 }, List.of(), 3000L, 3);
        BoardState b2 = new BoardState(healthy);
        MatchMemory m2 = new MatchMemory(healthy);
        TurnState th = makeTurn(0, new int[] { 4, 4 }, null, List.of(), false, true, null, b2);
        Action actH = Play.onTurn(th, m2, new LinkedHashMap<>());
        assertTrue("MOVE".equals(actH.type),
            "Healthy open position must NOT trigger doomed bomb rescue, got " + actH);
    }

    private static void testVisibleBlastClearClearsPhantomBombAfterLeavingVision() {
        // Reproduces bfa3ea13 t=17..19: opp bomb at [3,6] was visible at t=17..18 with trails at
        // [2,6] and [2,7]. When moving to [0,7] on t=19 ([3,6] just outside 5x5) and placed==null
        // while [2,6],[2,7] are visibly cleared inside 5x5, [3,6] must be marked detonated.
        List<int[]> obs = List.of(
            new int[] { 0, 3 }, new int[] { 0, 4 }, new int[] { 2, 1 },
            new int[] { 6, 7 }, new int[] { 8, 4 }, new int[] { 8, 5 }
        );
        StartInfo start = new StartInfo("bfa3-sim", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        TurnState.PlacedBomb oppBomb = new TurnState.PlacedBomb(new int[] { 3, 6 }, 16, null);
        List<int[]> vis17 = List.of(new int[] { 2, 6 }, new int[] { 2, 7 }, new int[] { 3, 5 }, new int[] { 3, 7 });
        TurnState t17 = makeTurn(17, new int[] { 1, 7 }, new int[] { 3, 6 }, vis17, false, false, oppBomb, board);
        Play.onTurn(t17, mem, new LinkedHashMap<>());

        List<int[]> vis18 = List.of(new int[] { 1, 7 }, new int[] { 2, 4 }, new int[] { 2, 6 }, new int[] { 2, 7 }, new int[] { 3, 5 }, new int[] { 3, 7 });
        TurnState t18 = makeTurn(18, new int[] { 1, 6 }, new int[] { 2, 5 }, vis18, false, false, oppBomb, board);
        Play.onTurn(t18, mem, new LinkedHashMap<>());
        assertTrue(mem.activeBomb != null && !mem.activeBomb.detonated, "Active bomb should still be armed at t=18");

        List<int[]> vis19 = List.of(new int[] { 1, 6 }, new int[] { 1, 7 });
        TurnState t19 = makeTurn(19, new int[] { 0, 7 }, null, vis19, false, false, null, board);
        Action act19 = Play.onTurn(t19, mem, new LinkedHashMap<>());
        assertTrue(mem.activeBomb.detonated && mem.activeBomb.trailsCleared,
            "Visible clearing of [2,6]/[2,7] with placed==null must mark [3,6] bomb detonated");
        assertTrue("MOVE".equals(act19.type) && "SE".equals(act19.direction),
            "Once [3,6] clears cleanly, [0,7] should escape SE [1,8] instead of walking into opp threat W [0,6], got " + act19);
    }

    private static void testRejectsBombEscapeIntoSmallBlastReentryChamber0a41e2db() {
        // Reproduces 0a41e2db t=20..21: at [4,4], W [4,3] leads to open 38-cell west while NE [3,5]
        // and E [4,5] enter a small 6-cell multi-stub pocket ([3,5]->[3,6]->[4,6] and [2,4]->[2,3])
        // with max non-blast survival path depth 3 (< cd=4).
        List<int[]> obs = List.of(
            new int[] { 1, 0 }, new int[] { 1, 5 }, new int[] { 3, 2 },
            new int[] { 5, 6 }, new int[] { 7, 3 }, new int[] { 7, 8 }
        );
        StartInfo start = new StartInfo("0a41-sim", "tok", "A", 9, new int[] { 3, 4 }, new int[] { 5, 4 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        List<int[]> trails = List.of(
            new int[] { 1, 2 }, new int[] { 1, 3 }, new int[] { 1, 4 }, new int[] { 1, 6 }, new int[] { 1, 7 },
            new int[] { 2, 2 }, new int[] { 2, 5 }, new int[] { 2, 6 }, new int[] { 2, 7 },
            new int[] { 3, 3 }, new int[] { 3, 4 }, new int[] { 3, 7 },
            new int[] { 4, 1 }, new int[] { 4, 7 },
            new int[] { 5, 1 }, new int[] { 5, 2 }, new int[] { 5, 3 }, new int[] { 5, 4 }, new int[] { 5, 5 }, new int[] { 5, 7 },
            new int[] { 6, 3 }, new int[] { 6, 4 }, new int[] { 6, 6 },
            new int[] { 7, 4 }, new int[] { 7, 5 }, new int[] { 7, 6 }
        );
        // Observe row 1..2 trails earlier (matching t=5..7 sweep) before arriving at [4,4] at t=20.
        TurnState t5 = makeTurn(5, new int[] { 1, 3 }, null, trails, false, false, null, board);
        Play.onTurn(t5, mem, new LinkedHashMap<>());
        TurnState t20 = makeTurn(20, new int[] { 4, 4 }, null, trails, false, true, null, board);
        Action act20 = Play.onTurn(t20, mem, new LinkedHashMap<>());
        assertTrue("MOVE".equals(act20.type) && "W".equals(act20.direction),
            "Must NOT place BOMB(4) when only confirmed escape NE/E is a depth-3 suicide chamber; must move W, got " + act20);

        // Even if a bomb is already active at [4,4] (pt=20, cd=4), t=21 must prefer open W over sealed NE.
        TurnState.PlacedBomb active = new TurnState.PlacedBomb(new int[] { 4, 4 }, 20, 4);
        TurnState t21 = makeTurn(21, new int[] { 4, 4 }, null, trails, false, false, active, board);
        Action act21 = Play.onTurn(t21, mem, new LinkedHashMap<>());
        assertTrue("MOVE".equals(act21.type) && "W".equals(act21.direction),
            "With active cd=4 bomb at [4,4], Stage 2 must pick open W [4,3] over 5-cell dead pocket NE [3,5], got " + act21);
    }

    private static void testDoesNotDemoteStrongOpenEdgeEscapeBelowShallowPocket0cb512f7() {
        // Reproduces 0cb512f7 t=20 at [7,6]: S [8,6]/SE [8,7]/SW [8,5] have 8 confirmed open cells
        // and depth 5 along the south edge, while NW [6,5] has only 3 confirmed open cells and
        // depth 3 before hitting hidden opponent trails.
        List<int[]> obs = List.of(new int[] { 1, 7 }, new int[] { 7, 1 });
        StartInfo start = new StartInfo("0cb5-sim", "tok", "A", 9, new int[] { 3, 4 }, new int[] { 5, 4 }, obs, 3000L, 3);
        BoardState board = new BoardState(start);
        MatchMemory mem = new MatchMemory(start);

        List<int[]> trails = List.of(
            new int[] { 5, 4 }, new int[] { 5, 6 }, new int[] { 5, 7 },
            new int[] { 6, 6 }, new int[] { 6, 7 },
            new int[] { 7, 4 }, new int[] { 7, 5 }, new int[] { 7, 7 }
        );
        TurnState t20 = makeTurn(20, new int[] { 7, 6 }, null, trails, false, false, null, board);
        Action act20 = Play.onTurn(t20, mem, new LinkedHashMap<>());
        assertTrue("MOVE".equals(act20.type) && !"NW".equals(act20.direction),
            "Healthy 8-cell depth-5 edge escape must NOT be demoted below c3/dep3 NW pocket, got " + act20);
    }

    private static void testAvoidsSingleExit2TrailTempoWasteAndPursuesSafeDist2Pickup() {
        // 1. Single-exit edge bomb clearing only 2 trails with 29 reachable cells must preserve tempo.
        List<int[]> obs = List.of(new int[] { 0, 2 }, new int[] { 1, 1 }, new int[] { 7, 7 }, new int[] { 8, 6 });
        StartInfo s1 = new StartInfo("tempo-1", "tok", "A", 9, new int[] { 4, 3 }, new int[] { 4, 5 }, obs, 3000L, 3);
        BoardState b1 = new BoardState(s1);
        MatchMemory m1 = new MatchMemory(s1);
        List<int[]> tr1 = List.of(new int[] { 5, 6 }, new int[] { 6, 6 }, new int[] { 6, 7 }, new int[] { 7, 6 }, new int[] { 8, 7 });
        TurnState t20 = makeTurn(20, new int[] { 7, 8 }, null, tr1, false, true, null, b1);
        Action act1 = Play.onTurn(t20, m1, new LinkedHashMap<>());
        assertTrue("MOVE".equals(act1.type) && "N".equals(act1.direction),
            "Single-exit edge cell [7,8] with only 2 trails in blast and 29 reachable cells should move N instead of burning tempo, got " + act1);

        // 2. Safe dC=2 pickup attraction should step toward center when opp is not winning center race.
        StartInfo s2 = new StartInfo("pkp-d2", "tok", "A", 9, new int[] { 4, 6 }, new int[] { 4, 0 }, List.of(), 3000L, 3);
        BoardState b2 = new BoardState(s2);
        MatchMemory m2 = new MatchMemory(s2);
        List<int[]> tr2 = List.of(new int[] { 3, 6 }, new int[] { 3, 7 }, new int[] { 4, 7 }, new int[] { 5, 7 });
        TurnState tPkp = makeTurn(6, new int[] { 4, 6 }, null, tr2, true, false, null, b2);
        Action act2 = Play.onTurn(tPkp, m2, new LinkedHashMap<>());
        int[] nxt = BoardState.simulateMove(tPkp.pos, act2.direction);
        int newDc = Math.max(Math.abs(nxt[0] - 4), Math.abs(nxt[1] - 4));
        assertTrue("MOVE".equals(act2.type) && newDc == 1,
            "Safe dC=2 board with pickup=true should step closer to center [4,4] (dC=1), got " + act2);

        // 3. Do NOT rush dC=2 -> dC=1 into center if opponent is already adjacent to [4,4] and can seal/trap.
        StartInfo s3 = new StartInfo("pkp-risk", "tok", "A", 9, new int[] { 3, 5 }, new int[] { 5, 3 }, List.of(), 3000L, 3);
        BoardState b3 = new BoardState(s3);
        MatchMemory m3 = new MatchMemory(s3);
        TurnState tRisk = makeTurn(11, new int[] { 3, 5 }, new int[] { 5, 3 }, List.of(), true, false, null, b3);
        Action act3 = Play.onTurn(tRisk, m3, new LinkedHashMap<>());
        assertTrue("MOVE".equals(act3.type) && !"SW".equals(act3.direction),
            "Must NOT recklessly step SW directly onto [4,4] adjacent to opp [5,3] when opp trap risk exists, got " + act3);
    }
}
