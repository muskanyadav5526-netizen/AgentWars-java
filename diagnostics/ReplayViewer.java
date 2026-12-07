package diagnostics;

import client.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Independent offline replay viewer for saved AgentWars JSONL replay logs.
 *
 * <p>Runs as its own JVM process ({@code java -cp out diagnostics.ReplayViewer}) and remains
 * online across matches and after {@code Play} exits. Also supports {@code --inspect <file>} for
 * terminal diagnostics.
 *
 * <p>Never computes or displays opponent bomb countdowns (always shows {@code UNKNOWN}).
 */
public final class ReplayViewer {

    private final Path replaysDir;

    public ReplayViewer(Path replaysDir) {
        this.replaysDir = replaysDir;
    }

    public static void main(String[] args) throws Exception {
        int requestedPort = envInt("REPLAY_VIEWER_PORT", 3030);
        Path dir = resolveReplayDir();
        Path inspectFile = null;

        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                requestedPort = Integer.parseInt(args[++i]);
            } else if ("--dir".equals(args[i]) && i + 1 < args.length) {
                dir = Path.of(args[++i]);
            } else if ("--inspect".equals(args[i]) && i + 1 < args.length) {
                inspectFile = Path.of(args[++i]);
            }
        }

        if (inspectFile != null) {
            System.out.print(ReplayAnalyzer.formatDiagnosticReport(inspectFile));
            return;
        }

        Files.createDirectories(dir);
        ReplayViewer viewer = new ReplayViewer(dir);
        HttpServer server = bindWithFallback(requestedPort);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", viewer::handleRoot);
        server.createContext("/api/replays", viewer::handleListReplays);
        server.createContext("/api/replay", viewer::handleGetReplay);
        server.start();

        int boundPort = server.getAddress().getPort();
        System.out.println("[ReplayViewer] Serving replays from: " + dir.toAbsolutePath());
        System.out.println("[ReplayViewer] Open http://127.0.0.1:" + boundPort + "/");
        System.out.println("[ReplayViewer] Press Ctrl+C to stop.");

        // Keep process alive independently of Play.java.
        Thread.currentThread().join();
    }

    private static HttpServer bindWithFallback(int requestedPort) throws IOException {
        for (int offset = 0; offset < 25; offset++) {
            int candidate = requestedPort + offset;
            try {
                return HttpServer.create(new InetSocketAddress("127.0.0.1", candidate), 0);
            } catch (BindException ignored) {
                // Try next port.
            }
        }
        throw new IOException("Could not bind any port starting at " + requestedPort);
    }

    private void handleRoot(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            ex.close();
            return;
        }
        byte[] body = HTML_UI.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    private void handleListReplays(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            ex.close();
            return;
        }
        List<Map<String, Object>> summaries = listReplaySummaries();
        byte[] body = Json.stringify(Map.of("replays", summaries)).getBytes(StandardCharsets.UTF_8);
        sendJson(ex, 200, body);
    }

    private void handleGetReplay(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            ex.close();
            return;
        }
        String fileName = queryParam(ex.getRequestURI().getRawQuery(), "file");
        Path safeFile = resolveSafeReplayFile(fileName);
        if (safeFile == null || !Files.isRegularFile(safeFile)) {
            byte[] err = Json.stringify(Map.of("error", "Replay file not found")).getBytes(StandardCharsets.UTF_8);
            sendJson(ex, 404, err);
            return;
        }
        ReplayAnalyzer.ParsedReplay parsed = ReplayAnalyzer.load(safeFile);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("file", safeFile.getFileName().toString());
        payload.put("matchStart", parsed.matchStart);
        payload.put("turns", parsed.turns);
        payload.put("matchEnd", parsed.matchEnd);
        sendJson(ex, 200, Json.stringify(payload).getBytes(StandardCharsets.UTF_8));
    }

    public List<Map<String, Object>> listReplaySummaries() throws IOException {
        if (!Files.isDirectory(replaysDir)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(replaysDir)) {
            files = s.filter(Files::isRegularFile)
                     .filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                     .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                     .toList();
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Path p : files) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("file", p.getFileName().toString());
            try {
                ReplayAnalyzer.ParsedReplay r = ReplayAnalyzer.load(p);
                item.put("matchId", r.matchStart != null ? r.matchStart.get("matchId") : null);
                item.put("you", r.matchStart != null ? r.matchStart.get("you") : null);
                item.put("turnCount", r.turns.size());
                item.put("result", r.matchEnd != null ? r.matchEnd.get("result") : "IN_PROGRESS");
                item.put("winner", r.matchEnd != null ? r.matchEnd.get("winner") : null);
                item.put("reason", r.matchEnd != null ? r.matchEnd.get("reason") : null);
                item.put("finalTurn", r.matchEnd != null ? r.matchEnd.get("t") : null);
            } catch (Exception e) {
                item.put("error", e.getMessage());
            }
            out.add(item);
        }
        return out;
    }

    public Path resolveSafeReplayFile(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            return null;
        }
        if (!fileName.endsWith(".jsonl")) {
            return null;
        }
        Path candidate = replaysDir.resolve(fileName).normalize();
        if (!candidate.startsWith(replaysDir.normalize())) {
            return null;
        }
        return candidate;
    }

    private static void sendJson(HttpExchange ex, int status, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                if (key.equals(k)) {
                    return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    private static Path resolveReplayDir() {
        String env = System.getenv("REPLAY_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env.trim());
        }
        return Path.of("replays");
    }

    private static int envInt(String key, int fallback) {
        String val = System.getenv(key);
        if (val == null || val.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static final String HTML_UI = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>AgentWars — Independent Replay Viewer</title>
  <style>
    :root {
      color-scheme: light;
      --bg: #f4efe6;
      --panel: #ebe3d5;
      --card: #faf7f2;
      --border: #bda88a;
      --dark: #292520;
      --muted: #6c6052;
      --floor: #e7d8be;
      --floor-alt: #decbae;
      --fog: #aba396;
      --obs: #7e7366;
      --trail: #cfc1a7;
      --trail-fog: #b8af9e;
      --you: #244c96;
      --opp: #a53d2d;
      --pickup: #d9a326;
      --bomb: #352b1f;
      --warn: #e0712c;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      padding: 20px;
      background: var(--bg);
      color: var(--dark);
      font-family: ui-sans-serif, system-ui, -apple-system, sans-serif;
    }
    .layout {
      max-width: 1060px;
      margin: 0 auto;
      display: grid;
      grid-template-columns: minmax(340px, 540px) 1fr;
      gap: 20px;
      align-items: start;
    }
    @media (max-width: 860px) {
      .layout { grid-template-columns: 1fr; }
    }
    .card {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: 6px;
      padding: 16px;
    }
    .toolbar {
      display: flex;
      gap: 8px;
      align-items: center;
      flex-wrap: wrap;
      margin-bottom: 14px;
    }
    select, button {
      background: var(--panel);
      color: var(--dark);
      border: 1px solid var(--border);
      border-radius: 4px;
      padding: 6px 10px;
      font-size: 13px;
      font-weight: 600;
      cursor: pointer;
    }
    select { flex: 1; min-width: 180px; }
    button:hover:not(:disabled) { background: var(--floor); }
    button:disabled { opacity: 0.45; cursor: not-allowed; }
    .board {
      width: 100%;
      aspect-ratio: 1 / 1;
      display: grid;
      grid-template-columns: repeat(9, 1fr);
      grid-template-rows: repeat(9, 1fr);
      border: 3px solid var(--dark);
      background: var(--border);
    }
    .cell {
      position: relative;
      border-right: 1px solid rgba(90, 75, 58, 0.3);
      border-bottom: 1px solid rgba(90, 75, 58, 0.3);
      background: var(--floor);
      display: grid;
      place-items: center;
      font-size: 12px;
      font-weight: 700;
    }
    .cell.alt { background: var(--floor-alt); }
    .cell.fog { background: var(--fog); color: #ece7df; }
    .cell.vis { outline: 1px solid rgba(36, 76, 150, 0.25); outline-offset: -1px; }
    .cell.blast { box-shadow: inset 0 0 0 2px var(--warn); }
    .coord {
      position: absolute;
      top: 1px;
      left: 2px;
      font-size: 9px;
      font-weight: 500;
      opacity: 0.55;
      font-family: ui-monospace, monospace;
    }
    .obstacle {
      width: 78%; height: 78%;
      background: var(--obs);
      border: 2px solid #4e463c;
      border-radius: 2px;
    }
    .trail {
      width: 74%; height: 74%;
      background: var(--trail);
      border: 1.5px solid #6b5b47;
      border-radius: 2px;
      display: grid;
      place-items: center;
      color: #4e463c;
      font-size: 15px;
    }
    .trail.mem {
      opacity: 0.55;
      background: var(--trail-fog);
      border-style: dashed;
    }
    .pickup {
      width: 68%; height: 68%;
      background: var(--pickup);
      border: 2px solid var(--bomb);
      border-radius: 4px;
      display: grid;
      place-items: center;
      font-size: 10px;
      color: var(--dark);
    }
    .token {
      width: 74%; height: 74%;
      border-radius: 50%;
      border: 2.5px solid #fff;
      display: grid;
      place-items: center;
      color: #fff;
      font-size: 14px;
      z-index: 2;
      box-shadow: 0 2px 4px rgba(0,0,0,0.28);
    }
    .token.you { background: var(--you); }
    .token.opp { background: var(--opp); }
    .bomb-badge {
      position: absolute;
      bottom: 2px;
      right: 2px;
      background: var(--bomb);
      color: #fff3c4;
      border: 1.5px solid var(--warn);
      border-radius: 4px;
      padding: 1px 4px;
      font-size: 10px;
      font-family: ui-monospace, monospace;
      z-index: 3;
    }
    .controls {
      margin-top: 12px;
      display: grid;
      grid-template-columns: auto auto 1fr auto auto auto;
      gap: 6px;
      align-items: center;
    }
    .controls input[type="range"] { width: 100%; }
    .legend {
      margin-top: 10px;
      display: flex;
      flex-wrap: wrap;
      gap: 10px 14px;
      font-size: 12px;
      color: var(--muted);
    }
    .result-banner {
      padding: 10px 12px;
      border-radius: 4px;
      border: 2px solid var(--border);
      background: var(--panel);
      margin-bottom: 12px;
    }
    .result-banner.win { border-color: var(--you); }
    .result-banner.loss { border-color: var(--opp); }
    .result-banner.draw { border-color: var(--pickup); }
    .grid-meta {
      display: grid;
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 8px;
      margin-bottom: 12px;
    }
    .stat {
      background: var(--panel);
      border: 1px solid var(--border);
      border-radius: 4px;
      padding: 8px 10px;
    }
    .stat .label {
      font-size: 10px;
      text-transform: uppercase;
      letter-spacing: 0.06em;
      color: var(--muted);
      margin-bottom: 2px;
    }
    .stat .val {
      font-family: ui-monospace, monospace;
      font-size: 13px;
      font-weight: 600;
      word-break: break-word;
    }
  </style>
</head>
<body>
  <div class="layout">
    <section class="card">
      <div class="toolbar">
        <select id="replaySelect" aria-label="Select replay"></select>
        <button id="refreshBtn" type="button">Refresh</button>
      </div>
      <div id="board" class="board"></div>
      <div class="controls">
        <button id="firstBtn" type="button">First</button>
        <button id="prevBtn" type="button">Previous</button>
        <input id="scrubber" type="range" min="0" max="0" value="0" aria-label="Turn scrubber" />
        <button id="nextBtn" type="button">Next</button>
        <button id="lastBtn" type="button">Last</button>
        <span id="frameReadout" style="font-family: ui-monospace, monospace; font-size: 12px;">0 / 0</span>
      </div>
      <div class="legend">
        <span><strong>YOU</strong> = Our Agent</span>
        <span><strong>OPP</strong> = Opponent (when visible)</span>
        <span><strong>#</strong> = Permanent Obstacle</span>
        <span><strong>×</strong> = Visible Trail (dashed = fog memory)</span>
        <span><strong>B:?</strong> = Opponent Bomb (UNKNOWN cd)</span>
      </div>
    </section>

    <aside class="card">
      <div id="resultBanner" class="result-banner">
        <div id="resultTitle" style="font-size: 18px; font-weight: 700;">No Replay Loaded</div>
        <div id="resultSub" style="font-size: 12px; color: var(--muted);">Select a saved replay file</div>
      </div>
      <div class="grid-meta">
        <div class="stat"><div class="label">Match ID</div><div id="mId" class="val">-</div></div>
        <div class="stat"><div class="label">Seat</div><div id="mSeat" class="val">-</div></div>
        <div class="stat"><div class="label">Turn Number</div><div id="tNum" class="val">-</div></div>
        <div class="stat"><div class="label">Chosen Action</div><div id="tAction" class="val">-</div></div>
        <div class="stat"><div class="label">Our Position</div><div id="tPos" class="val">-</div></div>
        <div class="stat"><div class="label">Opponent (5×5)</div><div id="tOpp" class="val">-</div></div>
        <div class="stat"><div class="label">Has Bomb / Pickup</div><div id="tBombFlags" class="val">-</div></div>
        <div class="stat"><div class="label">Strikes</div><div id="tStrikes" class="val">-</div></div>
      </div>
      <div class="stat" style="margin-bottom: 8px;">
        <div class="label">Legal Moves (SDK)</div>
        <div id="tLegal" class="val">-</div>
      </div>
      <div class="stat" style="margin-bottom: 8px;">
        <div class="label">Visible Placed Bomb</div>
        <div id="tPlaced" class="val">None</div>
      </div>
      <div class="stat">
        <div class="label">Final Positions (EndInfo)</div>
        <div id="mFinalPos" class="val">-</div>
      </div>
    </aside>
  </div>

  <script>
    let replayData = null;
    let turnIdx = 0;

    const selectEl = document.getElementById('replaySelect');
    const boardEl = document.getElementById('board');
    const scrubberEl = document.getElementById('scrubber');

    function key(r, c) { return r + ',' + c; }

    async function loadList(preserveCurrent) {
      const prev = selectEl.value;
      const res = await fetch('/api/replays');
      const data = await res.json();
      const list = data.replays || [];
      selectEl.innerHTML = '';
      if (list.length === 0) {
        const opt = document.createElement('option');
        opt.value = '';
        opt.textContent = 'No .jsonl replays found in replays/';
        selectEl.appendChild(opt);
        replayData = null;
        render();
        return;
      }
      for (const item of list) {
        const opt = document.createElement('option');
        opt.value = item.file;
        const tag = item.result ? item.result : 'IN_PROGRESS';
        opt.textContent = `${item.file} (${tag}${item.reason ? ': ' + item.reason : ''})`;
        selectEl.appendChild(opt);
      }
      if (preserveCurrent && list.some(x => x.file === prev)) {
        selectEl.value = prev;
      } else {
        selectEl.value = list[0].file;
        await loadReplay(selectEl.value);
      }
    }

    async function loadReplay(file) {
      if (!file) return;
      const res = await fetch('/api/replay?file=' + encodeURIComponent(file));
      if (!res.ok) return;
      replayData = await res.json();
      turnIdx = 0;
      render();
    }

    function render() {
      const start = replayData ? replayData.matchStart : null;
      const turns = replayData ? (replayData.turns || []) : [];
      const end = replayData ? replayData.matchEnd : null;

      const maxIdx = Math.max(0, turns.length - 1);
      turnIdx = Math.min(Math.max(0, turnIdx), maxIdx);
      scrubberEl.max = String(maxIdx);
      scrubberEl.value = String(turnIdx);
      document.getElementById('prevBtn').disabled = turns.length === 0 || turnIdx === 0;
      document.getElementById('firstBtn').disabled = turns.length === 0 || turnIdx === 0;
      document.getElementById('nextBtn').disabled = turns.length === 0 || turnIdx >= maxIdx;
      document.getElementById('lastBtn').disabled = turns.length === 0 || turnIdx >= maxIdx;
      document.getElementById('frameReadout').textContent = turns.length ? `${turnIdx + 1} / ${turns.length}` : '0 / 0';

      const banner = document.getElementById('resultBanner');
      banner.className = 'result-banner';
      if (end) {
        const r = end.result || 'ENDED';
        if (r === 'WIN') banner.classList.add('win');
        else if (r === 'LOSS') banner.classList.add('loss');
        else if (r === 'DRAW') banner.classList.add('draw');
        document.getElementById('resultTitle').textContent = `${r}${end.winner ? ' (Winner: ' + end.winner + ')' : ''}`;
        document.getElementById('resultSub').textContent = `${end.reason || 'UNKNOWN'} · Final turn t=${end.t ?? '-'}`;
        const fp = end.finalPositions;
        document.getElementById('mFinalPos').textContent = fp
          ? `A=${fp.A ? JSON.stringify(fp.A) : '?'}  B=${fp.B ? JSON.stringify(fp.B) : '?'}`
          : 'Not provided';
      } else {
        document.getElementById('resultTitle').textContent = replayData ? 'Incomplete / No match_end' : 'No Replay Loaded';
        document.getElementById('resultSub').textContent = replayData ? `${turns.length} turn(s) recorded` : '-';
        document.getElementById('mFinalPos').textContent = '-';
      }

      document.getElementById('mId').textContent = start ? (start.matchId || '-') : '-';
      document.getElementById('mSeat').textContent = start ? (start.you || '-') : '-';

      const turn = turns[turnIdx] || null;
      const size = (start && start.size) || 9;
      const obsSet = new Set(((start && start.obstacles) || []).map(([r, c]) => key(r, c)));
      const visTrails = new Set(((turn && turn.visibleTrails) || []).map(([r, c]) => key(r, c)));
      const knownTrails = new Set(((turn && turn.knownTrails) || []).map(([r, c]) => key(r, c)));
      const pos = turn ? turn.pos : (start ? start.startPos : null);
      const opp = turn ? turn.opp : null;
      const placed = turn ? turn.placedBomb : null;
      const pickup = turn ? Boolean(turn.pickup) : false;

      if (turn) {
        document.getElementById('tNum').textContent = `t = ${turn.t}`;
        const act = turn.action;
        document.getElementById('tAction').textContent = act
          ? (act.type === 'MOVE' ? `MOVE ${act.direction}` : `BOMB (cd=${act.countdown})`)
          : '-';
        document.getElementById('tPos').textContent = pos ? `[${pos[0]}, ${pos[1]}]` : '-';
        document.getElementById('tOpp').textContent = opp ? `[${opp[0]}, ${opp[1]}]` : 'In fog (hidden)';
        document.getElementById('tBombFlags').textContent = `hasBomb=${Boolean(turn.hasBomb)} | pickup=${pickup}`;
        document.getElementById('tStrikes').textContent = String(turn.strikes ?? 0);
        document.getElementById('tLegal').textContent = (turn.legalMoves && turn.legalMoves.length)
          ? turn.legalMoves.join(', ')
          : 'NONE (empty)';
        if (placed && placed.pos) {
          const isSelf = placed.owner === 'SELF';
          const cdText = isSelf ? (placed.cd != null ? String(placed.cd) : 'UNKNOWN') : 'UNKNOWN';
          document.getElementById('tPlaced').textContent =
            `pos=[${placed.pos[0]},${placed.pos[1]}] | owner=${placed.owner} | cd=${cdText}`;
        } else {
          document.getElementById('tPlaced').textContent = 'None';
        }
      } else {
        document.getElementById('tNum').textContent = '-';
        document.getElementById('tAction').textContent = '-';
        document.getElementById('tPos').textContent = '-';
        document.getElementById('tOpp').textContent = '-';
        document.getElementById('tBombFlags').textContent = '-';
        document.getElementById('tStrikes').textContent = '-';
        document.getElementById('tLegal').textContent = '-';
        document.getElementById('tPlaced').textContent = 'None';
      }

      boardEl.innerHTML = '';
      for (let r = 0; r < size; r++) {
        for (let c = 0; c < size; c++) {
          const cell = document.createElement('div');
          cell.className = 'cell';
          if ((r + c) % 2 === 1) cell.classList.add('alt');

          const inVis = pos ? (Math.abs(r - pos[0]) <= 2 && Math.abs(c - pos[1]) <= 2) : false;
          cell.classList.add(inVis ? 'vis' : 'fog');

          if (placed && placed.pos && Math.abs(r - placed.pos[0]) <= 1 && Math.abs(c - placed.pos[1]) <= 1) {
            cell.classList.add('blast');
          }

          const coord = document.createElement('span');
          coord.className = 'coord';
          coord.textContent = `${r},${c}`;
          cell.appendChild(coord);

          const k = key(r, c);
          if (obsSet.has(k)) {
            const o = document.createElement('div');
            o.className = 'obstacle';
            o.title = 'Permanent Obstacle';
            cell.appendChild(o);
          } else if (visTrails.has(k)) {
            const tr = document.createElement('div');
            tr.className = 'trail';
            tr.textContent = '×';
            tr.title = 'Visible Trail';
            cell.appendChild(tr);
          } else if (knownTrails.has(k)) {
            const tr = document.createElement('div');
            tr.className = 'trail mem';
            tr.textContent = '×';
            tr.title = 'Remembered Trail (outside 5x5)';
            cell.appendChild(tr);
          }

          if (pickup && r === Math.floor(size / 2) && c === Math.floor(size / 2) && (!pos || pos[0] !== r || pos[1] !== c)) {
            const p = document.createElement('div');
            p.className = 'pickup';
            p.textContent = 'BOMB';
            cell.appendChild(p);
          }

          if (pos && pos[0] === r && pos[1] === c) {
            const tok = document.createElement('div');
            tok.className = 'token you';
            tok.textContent = (start && start.you) ? start.you : 'Y';
            cell.appendChild(tok);
          } else if (opp && opp[0] === r && opp[1] === c) {
            const tok = document.createElement('div');
            tok.className = 'token opp';
            tok.textContent = (start && start.you === 'A') ? 'B' : 'A';
            cell.appendChild(tok);
          }

          if (placed && placed.pos && placed.pos[0] === r && placed.pos[1] === c) {
            const b = document.createElement('div');
            b.className = 'bomb-badge';
            const isSelf = placed.owner === 'SELF';
            const cdLabel = isSelf ? (placed.cd != null ? placed.cd : '?') : '?';
            b.textContent = 'B:' + cdLabel;
            b.title = isSelf ? ('Own bomb cd=' + (placed.cd ?? 'UNKNOWN')) : 'Opponent bomb cd=UNKNOWN';
            cell.appendChild(b);
          }

          boardEl.appendChild(cell);
        }
      }
    }

    selectEl.addEventListener('change', () => loadReplay(selectEl.value));
    document.getElementById('refreshBtn').addEventListener('click', () => loadList(false));
    document.getElementById('firstBtn').addEventListener('click', () => { turnIdx = 0; render(); });
    document.getElementById('prevBtn').addEventListener('click', () => { turnIdx = Math.max(0, turnIdx - 1); render(); });
    document.getElementById('nextBtn').addEventListener('click', () => { turnIdx++; render(); });
    document.getElementById('lastBtn').addEventListener('click', () => {
      turnIdx = Math.max(0, ((replayData && replayData.turns) || []).length - 1);
      render();
    });
    scrubberEl.addEventListener('input', () => { turnIdx = Number(scrubberEl.value); render(); });
    window.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowLeft') { turnIdx = Math.max(0, turnIdx - 1); render(); }
      if (e.key === 'ArrowRight') { turnIdx++; render(); }
    });

    loadList(false);
  </script>
</body>
</html>
""";
}
