# Phase 1 Replay-Based Strategy Analysis Report

## 1. Overall Match Statistics

This report analyzes all **12** recorded live JSONL match replays in `replays/` (Seat A, 9×9 Isolation Arena, total **296 logged turns**). All observations respect fog of war (5×5 visibility around our agent) and hidden opponent bomb countdowns (`cd = null / UNKNOWN`). No replay files were modified or deleted.

| Match File | Result | Reason | Turns | Start Pos | Opp Start | Final Self | Final Opp | Obstacles | Own Bomb | Opp Bomb Turns | Opp Visible Turns |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `match-20261207-071314-148-c58fce03-d724-4f94-af18-7b583cad4475-seatA-1.jsonl` | DRAW | `DRAW_NO_MOVES` | 31 | `[3,4]` | `[5,4]` | `[2,0]` | `[3,6]` | 4 | t=13 `[4,3]` `cd=5` | 0 | 3 |
| `match-20261207-073526-178-55b55c5e-81a0-417b-8cc3-91d0845588ed-seatA-1.jsonl` | LOSS | `NO_MOVES` | 21 | `[4,3]` | `[4,5]` | `[7,0]` | `[4,2]` | 4 | t=16 `[7,3]` `cd=5` | 0 | 4 |
| `match-20261207-074504-924-9b99d34f-9891-459a-a049-07a89da9a3f3-seatA-1.jsonl` | WIN | `NO_MOVES` | 27 | `[3,4]` | `[5,4]` | `[5,1]` | `[8,2]` | 2 | t=23 `[4,4]` `cd=5` | 0 | 1 |
| `match-20261207-074631-891-43ea99b8-6245-4026-a424-2baf2bf4fc17-seatA-1.jsonl` | WIN | `NO_MOVES` | 28 | `[4,3]` | `[4,5]` | `[6,3]` | `[8,8]` | 6 | t=26 `[4,4]` `cd=5` | 0 | 6 |
| `match-20261207-074645-438-9d7fc766-2187-4e42-903e-a0d459070a7f-seatA-1.jsonl` | WIN | `NO_MOVES` | 15 | `[3,4]` | `[5,4]` | `[5,8]` | `[4,8]` | 4 | 0 | 0 | 5 |
| `match-20261207-074708-832-d2189edb-ebda-427d-bb67-13f5a65378ec-seatA-1.jsonl` | DRAW | `DRAW_NO_MOVES` | 19 | `[3,4]` | `[5,4]` | `[7,2]` | `[7,3]` | 4 | 0 | 0 | 4 |
| `match-20261207-074722-423-d79ab28f-6577-431e-88d4-a7ec01ae45ec-seatA-1.jsonl` | DRAW | `DRAW_NO_MOVES` | 27 | `[3,4]` | `[5,4]` | `[8,6]` | `[8,8]` | 4 | 0 | 0 | 6 |
| `match-20261207-074740-566-2d314d03-3229-4928-95b8-66c7c3cd8187-seatA-1.jsonl` | LOSS | `NO_MOVES` | 29 | `[4,3]` | `[4,5]` | `[8,5]` | `[7,0]` | 4 | 0 | 2 (`[6,0]`) | 6 |
| `match-20261207-074759-051-7cb3e693-b9fc-4609-a0e2-0e2ffc389cb8-seatA-1.jsonl` | WIN | `NO_MOVES` | 27 | `[3,4]` | `[5,4]` | `[6,3]` | `[8,0]` | 4 | 0 | 2 (`[3,1]`) | 10 |
| `match-20261207-074828-886-5bc455ea-f3b3-47c3-a6e0-5fbb10d6d8dd-seatA-1.jsonl` | DRAW | `DRAW_NO_MOVES` | 25 | `[3,4]` | `[5,4]` | `[3,0]` | `[2,8]` | 6 | 0 | 1 (`[2,7]`) | 3 |
| `match-20261207-074912-490-33bd69ff-8443-4d38-ab2c-56916ef77117-seatA-1.jsonl` | LOSS | `NO_MOVES` | 20 | `[4,3]` | `[4,5]` | `[0,3]` | `[7,6]` | 4 | 0 | 0 | 1 |
| `match-20261207-074929-051-bb6ae254-40c5-4dd3-8de0-503822a7ceeb-seatA-1.jsonl` | LOSS | `NO_MOVES` | 27 | `[3,4]` | `[5,4]` | `[0,8]` | `[8,6]` | 4 | 0 | 2 (`[3,3]`) | 8 |

### Key Aggregate Facts
- Every match (`12 / 12`, `100%`) ended via `NO_MOVES` (`8`) or `DRAW_NO_MOVES` (`4`).
- The opponent was visible inside our 5×5 window on only **`59 / 296` turns (`19.9%`)** (Chebyshev `dist == 1`: `17` turns; `dist == 2`: `42` turns) and was in fog (`opp == null`) on **`237 / 296` turns (`80.1%`)**.
- Center bomb pickup availability (`pickup = true`) appeared in **all 12 matches** (`107` turns total), yet our agent acquired a bomb in only **`4 / 12` matches (`33.3%`)** and placed **`4` bombs** total (all with `cd = 5`).

---

## 2. Win / Draw / Loss Percentages

| Outcome | Matches | Share | Total Logged Turns | Average Turns / Match | Avg Opp-Visible Turns / Match | Edge+Corner Visit Share |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **WIN** | 4 | **33.3%** | 97 | 24.25 | 5.50 (22.7%) | **23.7%** (`23 / 97`) |
| **DRAW** | 4 | **33.3%** | 102 | 25.50 | 4.50 (17.6%) | **39.2%** (`40 / 102`) |
| **LOSS** | 4 | **33.3%** | 97 | 24.25 | 4.75 (19.6%) | **29.9%** (`29 / 97`) |
| **TOTAL** | 12 | 100.0% | 296 | 24.67 | 4.92 (19.9%) | **31.1%** (`92 / 296`) |

---

## 3. 9×9 Position Heatmaps

Visit counts record `state.pos` at the start of each turn across `296` turns. Final position grids record `match_end.finalPositions.A` (where our agent came to rest after its final action).

### 3.1 Total Visits Across All 12 Matches (`296` turns)
```text
    c0   c1   c2   c3   c4   c5   c6   c7   c8
r0:  0    5    5    3    4    2    4    6    0
r1:  5    7    7    5    7    7    8    8    5
r2:  3    7    7    4    5    4    9    7    5
r3:  2    3    4    6   10    8    5    6    3
r4:  2    2    4    8    6    1    3    5    2
r5:  2    1    3    1    1    1    1    2    3
r6:  1    3    4    0    1    0    0    2    2
r7:  2    5    3    5    2    1    3    2    2
r8:  1    4    4    3    3    3    2    4    0
```

### 3.2 Visits Split by Match Outcome

**Win Visits (`97` turns)** vs **Loss Visits (`97` turns)** vs **Draw Visits (`102` turns)**:
```text
--- WIN (97) ---                     --- LOSS (97) ---                    --- DRAW (102) ---
    c0 c1 c2 c3 c4 c5 c6 c7 c8           c0 c1 c2 c3 c4 c5 c6 c7 c8           c0 c1 c2 c3 c4 c5 c6 c7 c8
r0:  0  2  1  0  1  0  1  1  0       r0:  0  0  2  1  2  2  2  3  0       r0:  0  3  2  2  1  0  1  2  0
r1:  1  3  3  3  3  1  2  2  2       r1:  1  3  2  1  2  3  3  2  2       r1:  3  1  2  1  2  3  3  4  1
r2:  1  2  3  1  2  1  3  2  2       r2:  0  3  2  3  1  1  2  2  3       r2:  2  2  2  0  2  2  4  3  0
r3:  0  1  1  1  3  2  2  2  1       r3:  0  1  2  3  3  2  1  2  1       r3:  2  1  1  2  4  4  2  2  1
r4:  0  1  2  2  4  0  1  2  1       r4:  0  1  2  4  1  1  1  1  1       r4:  2  0  0  2  1  0  1  2  0
r5:  0  1  2  0  1  1  1  1  2       r5:  0  0  0  1  0  0  0  0  1       r5:  2  0  1  0  0  0  0  1  0
r6:  0  1  2  0  1  0  0  0  1       r6:  0  1  1  0  0  0  0  1  0       r6:  1  1  1  0  0  0  0  1  1
r7:  1  2  2  2  1  0  1  0  1       r7:  0  1  1  3  1  1  1  1  0       r7:  1  2  0  0  0  0  1  1  1
r8:  0  2  0  0  0  1  0  1  0       r8:  1  1  2  1  1  0  1  1  0       r8:  0  1  2  2  2  2  1  2  0
```

### 3.3 Final Positions (Where the Agent Became Trapped or Ended the Match)
```text
FINAL SELF ON LOSS (4/4 on outer edge/corner):     FINAL SELF ON DRAW (3/4 on outer edge):       FINAL SELF ON WIN (3/4 interior):
  [0,3] (33bd69ff, row 0 top boundary)                [2,0] (c58fce03, col 0 left boundary)        [5,1] (9b99d34f, ring)
  [0,8] (bb6ae254, corner)                            [3,0] (5bc455ea, col 0 left boundary)        [6,3] (43ea99b8, core)
  [7,0] (55b55c5e, col 0 left boundary)               [8,6] (d79ab28f, row 8 bottom boundary)      [6,3] (7cb3e693, core)
  [8,5] (2d314d03, row 8 bottom boundary)             [7,2] (d2189edb, ring near [7,3] opp)      [5,8] (9d7fc766, edge win at t=15)
```

---

## 4. Regions Associated With Wins and Losses

| Board Region | Definition | All Turns | Win Turns | Loss Turns | Draw Turns | Key Multi-Match Pattern |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Four Corners** | `{0,8} × {0,8}` | 1 (0.3%) | 0 (0.0%) | 1 (1.0%) | 0 (0.0%) | Rarely entered mid-game, but `bb6ae254` ended on `[0,8]` (`t=27 N`) and `55b55c5e` visited `[8,0]` (`t=21`) before terminating at `[7,0]`. |
| **Outer Edges (incl. corners)** | `r∈{0,8}` or `c∈{0,8}` | 92 (31.1%) | **23 (23.7%)** | **29 (29.9%)** | **40 (39.2%)** | **4/4 losses** and **3/4 draws** terminated directly on outer edges/corners (`7/8` non-wins). Extended multi-turn edge runs (5–10 consecutive moves) preceded almost every loss/draw. |
| **Inner Ring** | `r∈{1,7}` or `c∈{1,7}` (non-edge) | 108 (36.5%) | 38 (39.2%) | 37 (38.1%) | 33 (32.4%) | Heavy upper-half clustering (`r=1..2`, e.g., `[1,6]=8`, `[1,7]=8`, `[2,6]=9`) due to frequent North openings leaving trails across rows 1–2 that later walled off row 0 pockets. |
| **Center Core** | `2..6 × 2..6` | 96 (32.4%) | **36 (37.1%)** | 31 (32.0%) | 29 (28.4%) | Wins retained higher center occupancy (`37.1%` vs `32.0%` loss / `28.4%` draw). |
| **Exact Center `[4,4]`** | Bomb pickup tile | 6 (2.0%) | **4** | 1 | 1 | Visiting `[4,4]` while holding open exits drove bomb-assisted wins (`9b99d34f`, `43ea99b8`). |
| **Adjacent to Obstacles** | Chebyshev dist 1 to any `#` | 86 (29.1%) | 30 (30.9%) | 22 (22.7%) | 34 (33.3%) | Obstacle proximity is **not** inherently fatal (`3/4` wins also ended near obstacles while boxing `B`). Damage occurs when permanent obstacles act as **pocket anchors** combined with row-1/col-7 trails (`[6,0]` in `55b55c5e`, `[2,6]` in `33bd69ff`, `[4,8]` in `bb6ae254`). |

**Important methodological distinction:** Entering an outer-edge tile briefly is not automatically losing (`7cb3e693` won despite being pushed down `c=8` from `t=9..13` because it later escaped into `[8,7]->[7,6]` interior). Across replays, losses correlate strongly with **entering 1-cell-wide perimeter rails or obstacle-anchored pockets without interior escape branches**, especially after row-1 or col-7 trails already seal the inward return path.

---

## 5. Common Movement Mistakes Detected Across Replays

Auditing all 10 failure patterns strictly using information visible at the exact turn:

1. **Entering closed small chambers / dead ends over open board (`33bd69ff t=15`, `bb6ae254 t=24`, `c58fce03 t=27`):**
   - **`33bd69ff`, `t=15`, `pos=[2,8]`** (`opp=FOG`, `pickup=true`, `legal=[N([1,8]), S([3,8]), NW([1,7])]`): Trails on `[1,3..1,6]`, `[2,7]`, and obstacle `[2,6]` already sealed `{[0,3..0,8],[1,7],[1,8]}` into an **8-cell pocket**. Chose **`MOVE(NW)`** (`[1,7]`) because local 5×5 confirmed space looked larger (`conf=5, ex=4`) than `S([3,8])` (`conf=2, ex=1`), sealing its own `NO_MOVES` coffin on `t=20`. **Safer visible alternative:** `MOVE(S)` (`[3,8]`), opening to **50** reachable cells in the southern arena.
   - **`bb6ae254`, `t=24`, `pos=[4,7]`** (`opp=FOG`, last seen `[6,6]` on `t=23`, `legal=[N([3,7]), NE([3,8]), SE([5,8]), S([5,7]), NW([3,6])]`): Trails at `[4,5],[4,6]`, obstacle `[4,8]`, and `[1,7],[2,5..2,7]` reduced everything north of `[4,7]` to just **6 cells**. Chose **`MOVE(N)`** (`[3,7]`), trapping itself in `{[3,8],[2,8],[1,8],[0,8]}` (`finalSelf=[0,8]` at `t=27`). **Safer visible alternative:** `MOVE(S)` (`[5,7]`) or `MOVE(SE)` (`[5,8]`), which accessed **23** reachable southern cells (though `opp` had been at `[6,6]` on `t=23`).
   - **`c58fce03`, `t=27`, `pos=[1,2]`** (`opp=FOG`, `legal=[N, NE, SE, SW, NW]`): Trails + obstacles `[1,1]` and `[1,3]` trapped NW/N/SW into an **11-cell pocket**. Chose **`MOVE(NW)`** (`[0,1]`), ending in `DRAW_NO_MOVES` (`[2,0]`). **Safer alternative:** `MOVE(SE)` (`[2,3]`), accessing **34** open cells (`19` interior).

2. **Committing to multi-turn outer boundary rails above an existing inner trail wall (`2d314d03 t=7..8`, `d79ab28f t=9..10`, `5bc455ea t=16`):**
   - **`2d314d03`, `t=7`, `pos=[1,1]`** (`opp=FOG`, `pickup=true`, `legal=[N([0,1]), NE([0,2]), SE([2,2]), SW([2,0]), NW([0,0])]`): Known trails (`[1,0],[1,2],[1,3],[2,1],[3,2]`) turned row `0` (`[0,2..0,7]`) into a 1-wide edge chute. Chose **`MOVE(NE)`** (`[0,2]`) because `[0,2]` had `immediateExits=2` (`[0,1]` dead-end neighbor + `[0,3]` chute), forcing **10 consecutive edge moves (`t=8..17`)** and losing bomb pickup `[4,4]`. **Safer visible alternative:** `MOVE(SE)` (`[2,2]`), stepping through the 1-cell doorway directly into open center `[3,3] -> [4,4]` (`pickup`). Notice that **even the current BFS implementation on disk still selects `NE` `[0,2]` at `t=7`** due to 1-ply `ex=2` vs `ex=1` horizon myopia!
   - **`d79ab28f`, `t=9`, `pos=[1,4]`** (`opp=FOG`, `legal=[N([0,4]), NE([0,5]), SW([2,3]), NW([0,3])]`): Chose **`MOVE(NW)`** (`[0,3]`) above trail wall `[1,2..1,7]`, locking into an 8-turn top-left perimeter slide (`[0,3]->[5,0]`). **Safer visible alternative:** `MOVE(SW)` (`[2,3]`), re-entering the interior.
   - **`5bc455ea`, `t=16`, `pos=[1,8]`** (`opp=FOG`, `legal=[N, S, SW, NW]`): Chose **`MOVE(NW)`** (`[0,7]`) above `[1,6]` obstacle + `[1,5..1,7]` wall, triggering an 11-turn edge march to `[3,0]` instead of `MOVE(SW)` (`[2,7]`) or `MOVE(S)` (`[2,8]`) into open southern rows.

3. **Unnecessary corner/obstacle-pocket bomb escape (`55b55c5e t=17..18`):**
   - **`55b55c5e`, `t=17`, `pos=[7,3]`** (`opp=FOG`, `placedBomb=[7,3]` placed on `t=16` with `cd=5`, `legal=[N([6,3]), SE([8,4]), S([8,3]), SW([8,2])]`): Chose **`MOVE(SW)`** (`[8,2]`), walking into a **6-cell bottom-left pocket** sealed by obstacle `[6,0]` and `t=12..15` trails (`[6,1],[6,2],[7,2]`), dying at `[7,0]` (`t=21`) before benefiting from blast clearing. **Safer visible alternative:** `MOVE(S)` (`[8,3]`), exiting East (`[8,3]->[8,4]->[8,5]`) to **53** open cells with `25` interior squares.

4. **Passive boundary meandering skipping available center bomb pickups (`5bc455ea t=9`, `2d314d03 t=7..17`, `d79ab28f t=11..27`, `33bd69ff t=12..17`):**
   - **`5bc455ea`, `t=9`, `pos=[3,5]`** (`pickup=true`, `opp=FOG`, `legal=[N, NE, E, SE, S, SW]`): `[4,4]` bomb tile was immediately adjacent via **`MOVE(SW)`** (`ex=3, tot=63`), yet the agent chose **`MOVE(SE)`** (`[4,6]`) for higher local 1-step neighbor degree (`ex=6`), later running out of space without ever holding a bomb.

5. **Diagonal/close contact with visible opponent and self-walling near obstacles:**
   - Opponent proximity (`dist == 1` on `17` turns) occasionally compressed escape directions (`bb6ae254 t=22..23` saw `opp=[6,5]->[6,6]` while trails `[4,2..4,7]` against obstacle `[4,8]` left only `N` vs risky `S/SE`), and in `55b55c5e`/`bb6ae254` obstacle-anchored trails formed 1-way walls because obstacles were not weighed inside multi-move lookahead.

---

## 6. Winning vs. Losing Strategy Comparison

| Dimension | Winning Matches (`4`) | Losing Matches (`4`) |
| :--- | :--- | :--- |
| **Opening & Midgame Territory** | Maintained higher core presence (**37.1%** core vs 32.0%) and center `[4,4]` control (**4** visits). Even when temporarily on edge (`7cb3e693 t=9..13`), rotated back into core rows `5..7` (`t=15..27`). | Drifted or got pushed onto outer rows/cols (`r=0`, `r=8`, `c=8`, `c=0`) cleanly separated from the center by own row-1 / row-7 / col-7 trail walls. |
| **Pocket vs. Hub Awareness** | Stayed on the open side of obstacle/trail dividers (`9d7fc766` pinned `B` on `c=8` against `[5,7]` `#`; `7cb3e693` held interior `[5,1..8,1]` pushing `B` to `[8,0]`). | Stepped across 1-tile doorways *into* closed edge/corner pockets (`33bd69ff t=15`, `bb6ae254 t=24`, `55b55c5e t=17`) or onto multi-turn edge rails (`2d314d03 t=7..8`). |
| **Bomb Acquisition & Use** | Acquired bombs in **`2 / 4` wins** (`9b99d34f t=23`, `43ea99b8 t=26`) right from `[4,4]` with clear exits, opening central cells (`W/S/SW`) while opponent ran out of space on edges (`[8,2]`, `[8,8]`). | Acquired only `1 / 4` losses (`55b55c5e`), placed it late on `[7,3]` and escaped *into* a corner cage; in `2d314d03` missed `11` turns of `pickup=true` allowing `opp` to seize the bomb instead. |
| **Final Termination Geometry** | `3 / 4` ended interior/ring (`[5,1], [6,3], [6,3]`); `1 / 4` (`9d7fc766 t=15`) sealed opponent along `c=8`. | `4 / 4` (**100%**) trapped themselves on outer boundaries (`[7,0], [8,5], [0,3], [0,8]`). |

---

## 7. Detailed Loss Forensic Analysis (Final Moves & Hypotheses)

*(All evaluations use only observations available at the exact turn. Confirmed facts are separated from hypotheses about opponent movement while `opp == null`.)*

### Loss 1: `match-20261207-073526-178-55b55c5e` (`LOSS` at `t=21`, `NO_MOVES`, `obs=[[0,1],[2,8],[6,0],[8,7]]`)
- **Last turns (`t=15..21`):** `[7,2] -> E [7,3] -> BOMB(5)@[7,3] (t=16) -> SW [8,2] (t=17) -> NW [7,1] (t=18) -> S [8,1] (t=19) -> W [8,0] (t=20) -> N [7,0] (t=21)`.
- **First dangerous turn (`t=17`, `pos=[7,3]`, also questionable at `t=12..16`):**
  - At `t=16`, while `opp` was in fog (`lastSeen` `t=9 [4,7]`), our agent held a bomb and placed `BOMB(5)` on `[7,3]` (where server later reported static `cd=5` through `t=21`).
  - At **`t=17` (`pos=[7,3]`, `legal=[N, SE, S, SW]`)**, our own earlier trails (`[5,3]->[6,2]->[6,1]->[7,2]`) plus permanent obstacle `[6,0]` reduced everything West of `c=2` to **`6` cells (`[8,2]` metric: `tot=6`)**, whereas `S ([8,3])` (`tot=53`) and `N ([6,3])` (`tot=47`) connected to the open east half of the board. Stepping `SW` to `[8,2]` sealed exit east behind `[7,3]`'s active bomb and `[7,2]` trail.
  - **Safest alternative (`t=17`):** `MOVE(S)` (`[8,3]`), escaping the bomb's 3×3 (`[6..8, 2..4]`) in 2 steps (`[8,3]->[8,4]->[8,5]` or `[8,4]->[7,5]`) before `t=21` into `53` reachable cells.
- **Hypothesis on opponent (`B` ended at `[4,2]`):** While `opp` was unseen after `t=9 [4,7]`, `opp` traversed west/central regions (`[4,2]` final), leaving central trails seen later near `[5,5]/[5,7]`, unrelated to our self-inflicted corner trap at `[7,0]`.

### Loss 2: `match-20261207-074740-566-2d314d03` (`LOSS` at `t=29`, `NO_MOVES`, `obs=[[3,1],[3,7],[5,1],[5,7]]`)
- **Last turns & earlier root (`t=7..17` + `t=24..29`):** Entered `[0,2]` at `t=7` (`pos=[1,1]`), forced along outer rail `[0,2]->...->[0,7]->[1,8]->...->[5,8]` (`t=7..17`), then looped `[6,7]->[7,6]->[7,7]->[8,7]->[8,6]->[7,5]->[7,4]->[7,3]->[8,2]->[8,3]->[8,4]->[8,5]` (`t=18..29`), where `[6,0]` opponent bomb detonated between `t=27` and `t=28` (hidden countdown).
- **First dangerous turn (`t=7`, `pos=[1,1]`) and secondary constriction (`t=25..26`):**
  - At `t=7`, trails (`[1,0],[1,2],[1,3],[2,1],[3,2]`) + obstacle `[3,1]` left `NE ([0,2])` with `ex=2` (`[0,1]` dead-end leaf + `[0,3]` 1-wide edge chute), whereas `SE ([2,2])` (`ex=1`) stepped directly through a doorway into open interior `[3,3] -> [4,4]` (`pickup=true`). Choosing `NE` forced `10` straight edge moves and yielded the center bomb (`pu` went `false` at `t=18`).
  - **Safest alternative (`t=7`):** `MOVE(SE)` (`[2,2]`), maintaining interior access and contesting `[4,4]`. By `t=26` (`pos=[7,3]`), `[6,3]` had only `2` cells and row `8` (`[8,2..8,5]`) had `6` cells — recovery without a bomb was already nearly impossible (`SE/S/SW` all `tot=6`).

### Loss 3: `match-20261207-074912-490-33bd69ff` (`LOSS` at `t=20`, `NO_MOVES`, `obs=[[2,6],[3,4],[5,4],[6,2]]`)
- **Last turns (`t=14..20`):** `[3,7] -> NE [2,8] (t=14) -> NW [1,7] (t=15) -> N [0,7] (t=16) -> W [0,6] (t=17) -> W [0,5] (t=18) -> W [0,4] (t=19) -> W [0,3] (t=20)`.
- **First dangerous turn (`t=15`, `pos=[2,8]`, avoidable earlier at `t=13` `[2,7]` too):**
  - At `t=15` (`opp=FOG`, `pickup=true`, `legal=[N([1,8]), S([3,8]), NW([1,7])]`), earlier trails (`[1,3..1,6]`), `[2,7]`, and obstacle `[2,6]` completely sealed `{[0,3..0,8],[1,7],[1,8]}` into **8 cells**. Both `N` and `NW` died in 5 moves.
  - **Safest alternative (`t=15`):** `MOVE(S)` (`[3,8]`), opening into **50** reachable open cells (`27` interior) across the lower board.

### Loss 4: `match-20261207-074929-051-bb6ae254` (`LOSS` at `t=27`, `NO_MOVES`, `obs=[[0,4],[4,0],[4,8],[8,4]]`)
- **Last turns (`t=22..27`):** `[4,5] -> E [4,6] (t=22, opp=[6,5]) -> E [4,7] (t=23, opp=[6,6]) -> N [3,7] (t=24, opp=FOG) -> NE [2,8] (t=25) -> N [1,8] (t=26) -> N [0,8] (t=27)`.
- **First dangerous turn (`t=24`, `pos=[4,7]`; precursor trail wall built `t=20..23`):**
  - On `t=23` (`pos=[4,6]`, `opp=[6,6]` visible), `E ([4,7])` created distance from `opp`, leaving our trail on `[4,6]`.
  - On **`t=24` (`pos=[4,7]`, `legal=[N, NE, SE, S, NW]`, `opp=FOG`)**, `[4,6]` + obstacle `[4,8]` + old north-east trails (`[1,7],[2,5..2,7]`) capped all northern moves (`N, NE, NW`) at **`6` cells total** (`[3,6..3,8],[2,8],[1,8],[0,8]`, with `[0,7]` already trail). Choosing `N ([3,7])` was a deterministic dead-end trap (`t=25..27 -> [0,8]`).
  - **Safest alternative (`t=24`):** `MOVE(S)` (`[5,7]`) or `MOVE(SE)` (`[5,8]`), which retained **23** reachable cells (`10` interior) while reserving lateral evasion if `opp` shifted up from `[6,6]`. *(Fact: `[5,7]/[5,8]` had `tot=23` vs `N/NE/NW` `tot=6`; Hypothesis: `opp` moved south afterward since `finalOpp=[8,6]` and `r5:[x , , x x x x . .]` left `[5,7],[5,8]` unblocked).*

---

## 8. Bomb Strategy Analysis

- **Frequency:** Only **4 bombs placed** in 12 matches (**33.3%** of matches, **1.35%** of turns: `c58fce03`, `55b55c5e`, `9b99d34f`, `43ea99b8`). Every bomb was picked up from `[4,4]` and placed using `cd = 5`.
- **Conversion outcome:** `2` Wins (`9b99d34f`, `43ea99b8`), `1` Draw (`c58fce03`), `1` Loss (`55b55c5e`). Note that in `55b55c5e`, loss happened because the post-bomb movement at `t=17` entered a small corner cage, not because bomb placement itself lacked an escape route.
- **Why bombs were rare & misses verified:**
  1. **Center pickup avoidance (`8 / 12` matches saw `pickup = true` without ever picking up the bomb):** Across `107` turns where `pickup == true`, 1-step neighbor heuristics routinely favored perimeter exploration over heading through `[4,4]` when `[4,4]` was near early trails (e.g., **`5bc455ea t=9`, `pos=[3,5]`**, `SW=[4,4]` was `1` move from a free bomb with `3` exits and `63` open cells, yet lost to `SE=[4,6]` because `[4,6]` had `6` immediate neighbors; **`2d314d03 t=7..17`**, `11` consecutive turns along `[0,2..5,8]` ceded the bomb to `opp`).
  2. **Overly rigid `cd = 5` & static server `cd` representation:** Replay logs prove the server echoes the initial `cd` statically (`c58fce03 t=14..18` and `55b55c5e t=17..21` always show `placedBomb.cd = 5` even 4–5 turns after `pt`). Any bomb tracking that advances `earliestDetonationTurn` from `currentTurn + cd` without capping at `pt + cd` drifts forward instead of recognizing imminent detonation, and defaulting to `cd = 5` delays clearing / trapping by 1 extra turn when a `cd = 4` escape (`<= 2` moves) is already proven safe.
  3. **Conservative non-reckless attack check:** No visible turn while `hasBomb == true` (`c58fce03 t=12 [4,4]` with `opp=[5,6]` at dist 2; `55b55c5e t=11..15` with `opp=FOG`) constituted an unequivocally missed visible kill — attacking `[5,6]` blindly at dist 2 when `[5,6]` still had open east/south fog exits would have been reckless. Instead, the true bomb gap is **(a) failing to contest `[4,4]` safely when near center / in danger of perimeter lock**, and **(b) lacking 2–4 ply lookahead when escaping our own blast (`55b55c5e t=17`) or evaluating trapped-opponent placements**.

---

## 9. Evidence Index (Replay Files & Key Turn Numbers)

| Phenomenon | Replay & Turn Numbers | Observed Decision vs. Evidence-Backed Better Move |
| :--- | :--- | :--- |
| Small corner pocket vs. open board | `33bd69ff t=15` (`[2,8]`) | `NW` (8 cells) vs `S [3,8]` (50 cells) |
| Boundary wall pocket behind trails | `bb6ae254 t=24` (`[4,7]`) | `N` (6 cells) vs `S/SE [5,7]/[5,8]` (23 cells) |
| Obstacle-anchored pocket near `[1,1]`/`[1,3]` | `c58fce03 t=27` (`[1,2]`) | `NW` (11 cells) vs `SE [2,3]` (34 cells) |
| 1-ply `ex=2` entry into 10-turn edge rail | `2d314d03 t=7` (`[1,1]`) | `NE [0,2]` (`10`-move perimeter chute, lost bomb) vs `SE [2,2]` (center + bomb) |
| Skipping adjacent bomb pickup on `[4,4]` | `5bc455ea t=9` (`[3,5]`) | `SE [4,6]` (0 bombs held, `DRAW @ t=25`) vs `SW [4,4]` (bomb + `63` reachable cells) |
| Wrong-side bomb escape into corner | `55b55c5e t=17` (`[7,3]`) | `SW [8,2]` (`6`-cell corner cage, `LOSS @ t=21`) vs `S [8,3]` (`53` cells east) |
| Perimeter rail entry above `[1,6]` `#` wall | `5bc455ea t=16` (`[1,8]`) | `NW [0,7]` (`10`-turn edge march) vs `SW [2,7]` / `S [2,8]` |
| Top-row rail entry above `[1,2..1,7]` trails | `d79ab28f t=9` (`[1,4]`) | `NW [0,3]` (`8`-turn top/left rail) vs `SW [2,3]` (interior) |
| Static server `cd` echoed every turn | `c58fce03 t=14..18`, `55b55c5e t=17..21`, `9b99d34f t=24..27`, `43ea99b8 t=27..28` | Server keeps `placed.cd = 5` unchanged across turns until detonation |

---

## 10. Three Highest-Priority Strategy Improvements

1. **Bounded Multi-Turn Self-Avoiding Backtracking / Lookahead (Depth 4–5):**
   - *Gap proven by `2d314d03 t=7`, `d79ab28f t=9`, `33bd69ff t=15`, `bb6ae254 t=24`, and current offline audit:* 1-step BFS assumes all cells in a component remain simultaneously reachable without self-blocking and misses 1-wide edge chutes whenever the entry tile has a leaf neighbor (`ex=2`). Adding a fast bounded DFS/backtracking evaluator over legal self-trail paths (respecting permanent obstacles, known trails, unseen/stale caution, and active bomb detonation turns) directly measures **maximum survivable sequence length, corridor forcing (`ex == 1` chains), boundary trapping, and remaining mobility after 3–5 moves** well within deadline limits.
2. **Boundary-Rail & Small-Pocket Avoidance Integrated With Center / Pickup Mobility:**
   - *Gap proven by `4/4` edge/corner losses and `8/12` missed center pickups (`5bc455ea t=9`, `2d314d03 t=7`):** Combine small-chamber detection, edge/obstacle-chute penalties, and balanced pickup routing so when `[4,4]` is safely reachable (via validated 2+ exit continuation or bounded lookahead survival), the agent contests the bomb rather than drifting into perimeter rails (`r=0,8` / `c=0,8`).
3. **Bomb Blast-Escape Corridor Continuity & Defensive/Offensive Placement Refinement:**
   - *Gap proven by `55b55c5e t=16..18` and live static `cd` traces:* Ensure blast-escape validation and follow-up move selection evaluate **post-escape reachable mobility** (`S [8,3] -> 53` vs `SW [8,2] -> 6`), prevent re-trapping into pockets while exiting a blast zone, use the shortest conservatively safe countdown (`cd=4` vs `cd=5` when verified), and expand opponent-pressure bomb triggers when `state.opp` is constrained near the blast without violating fog or hidden-countdown rules.

---

## 11. Addendum — Additional 8 Live Replays (`20` Matches Total On Disk)

During live server practice (`08:23`–`08:27 UTC`), 8 additional replays were recorded (`6c564caa`–`bc7f96f9`), bringing `replays/` to **20 files** (**449 total logged turns**):
- **Overall (`20` files):** **9 WIN (`45.0%`)**, **4 DRAW (`20.0%`)**, **6 LOSS (`30.0%`)**, **1 INCOMPLETE** (`bc7f96f9`, ended mid-match at `t=21`).
- **8 Newer Matches:** 5 wins (`6c564caa` `t=22`, `b5943e98` `t=15`, `a6c5b0be` `t=17`, `663b2c2d` `t=33` with 1 own bomb placed, `5260cc6e` `t=29`), 2 short losses (`ddf439d5` `t=7`, `283d1566` `t=9`), and 1 incomplete (`bc7f96f9`).
- **New Short-Loss Findings Feeding Phase 2 Opponent-Pinch Search:**
  - **`ddf439d5` (`t=6`, `pos=[7,0]`, `opp=[7,1]`):** `MOVE(SE)` (`[8,1]`) lost to `MOVE(N)` (`[6,0]`) even though `[8,1]` showed `70` open cells statically, because `opp` stepping `SE [8,2]` sealed `{[8,0],[8,1]}` in 1 move (`2` surviving cells vs `>= 20` north via `[6,0]`).
  - **`283d1566` (`t=8`, `pos=[5,1]`, `opp=[3,1]`):** `MOVE(E)` (`[5,2]`) entered a self-made trail spiral whose sole exit mouth (`[4,1],[4,2]`) lay within `opp`'s 1-step radius, enabling `opp` to seal `[4,2]` across `t=8..9` (`LOSS` at `[4,2]`, `t=9`).
  - Both cases confirmed that BFS/lookahead assuming a stationary opponent overlooks 1-to-2-ply opponent corridor pinches, motivating `FutureSearch.computeWorstCaseOppArea` and `FutureSearch.isOppMouthPinch`.
