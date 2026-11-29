import { useEffect, useState } from "react";

/**
 * Phase 2 control panel:
 *   - pick which spatial index answers searches (redis-geo / geohash-6 / quadtree-32)
 *   - toggle the cell overlay (geohash cells or QuadTree leaves drawn on the map)
 *   - run the benchmark: every index on the same synthetic drivers and queries
 */
const CORE_URL = import.meta.env.VITE_CORE_URL ?? "http://localhost:8080";

type IndexInfo = { name: string; drivers: number };
type IndexList = { active: string; indexes: IndexInfo[] };
type BenchRow = {
  index: string;
  drivers: number;
  insertMs: number;
  avgQueryUs: number;
  p50Us: number;
  p99Us: number;
  avgCandidatesChecked: number;
  avgCellsVisited: number;
  mismatchesVsBruteForce: number;
};
type BenchResult = { drivers: number; queries: number; radiusM: number; totalMs: number; results: BenchRow[] };

type Props = {
  showCells: boolean;
  onShowCellsChange: (show: boolean) => void;
  onActiveChange: (name: string) => void;
};

export default function IndexPanel({ showCells, onShowCellsChange, onActiveChange }: Props) {
  const [list, setList] = useState<IndexList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [benchDrivers, setBenchDrivers] = useState(10000);
  const [benchRadius, setBenchRadius] = useState(500);
  const [bench, setBench] = useState<BenchResult | null>(null);
  const [running, setRunning] = useState(false);

  const load = async () => {
    try {
      const res = await fetch(`${CORE_URL}/api/drivers/indexes`);
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data = (await res.json()) as IndexList;
      setList(data);
      onActiveChange(data.active);
      setError(null);
    } catch (e) {
      setError((e as Error).message);
    }
  };

  useEffect(() => {
    void load();
    const id = setInterval(load, 5000); // keep driver counts fresh
    return () => clearInterval(id);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const choose = async (name: string) => {
    const res = await fetch(`${CORE_URL}/api/drivers/indexes/active?name=${encodeURIComponent(name)}`, { method: "PUT" });
    if (res.ok) {
      const data = (await res.json()) as IndexList;
      setList(data);
      onActiveChange(data.active);
    }
  };

  const runBenchmark = async () => {
    setRunning(true);
    setBench(null);
    try {
      const res = await fetch(
        `${CORE_URL}/api/drivers/benchmark?drivers=${benchDrivers}&queries=1000&radius=${benchRadius}`,
        { method: "POST" },
      );
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      setBench((await res.json()) as BenchResult);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setRunning(false);
    }
  };

  // The fastest average query gets highlighted in the table.
  const fastest = bench ? Math.min(...bench.results.map((r) => r.avgQueryUs)) : null;

  return (
    <div className={`index-panel ${bench ? "wide" : ""}`}>
      <div className="ip-head">Spatial index</div>
      {error && !list && <div className="ip-error">Core not reachable ({error})</div>}

      {list && (
        <div className="ip-options">
          {list.indexes.map((ix) => (
            <label key={ix.name} className={ix.name === list.active ? "active" : ""}>
              <input
                type="radio"
                name="index"
                checked={ix.name === list.active}
                onChange={() => void choose(ix.name)}
              />
              <span className="ip-name">{ix.name}</span>
              <span className="ip-count">{ix.drivers} drivers</span>
            </label>
          ))}
        </div>
      )}

      <label className="ip-toggle">
        <input type="checkbox" checked={showCells} onChange={(e) => onShowCellsChange(e.target.checked)} />
        Show cells on map
      </label>

      <div className="ip-head ip-sub">Benchmark</div>
      <div className="ip-bench-controls">
        <select value={benchDrivers} onChange={(e) => setBenchDrivers(Number(e.target.value))}>
          <option value={1000}>1,000 drivers</option>
          <option value={10000}>10,000 drivers</option>
          <option value={50000}>50,000 drivers</option>
        </select>
        <select value={benchRadius} onChange={(e) => setBenchRadius(Number(e.target.value))}>
          <option value={300}>300 m</option>
          <option value={500}>500 m</option>
          <option value={1500}>1,500 m</option>
        </select>
        <button onClick={() => void runBenchmark()} disabled={running}>
          {running ? "Running…" : "Run"}
        </button>
      </div>

      {bench && (
        <>
          <table className="ip-table">
            <thead>
              <tr>
                <th>index</th>
                <th title="average time per search">avg µs</th>
                <th title="99% of searches were faster than this">p99 µs</th>
                <th title="drivers whose distance had to be measured">checked</th>
                <th title="cells / leaves looked at">cells</th>
                <th title="answers different from brute force">diff</th>
              </tr>
            </thead>
            <tbody>
              {bench.results.map((r) => (
                <tr key={r.index} className={r.avgQueryUs === fastest ? "best" : ""}>
                  <td>{r.index}</td>
                  <td>{r.avgQueryUs.toFixed(0)}</td>
                  <td>{r.p99Us.toFixed(0)}</td>
                  <td>{r.avgCandidatesChecked < 0 ? "?" : r.avgCandidatesChecked.toFixed(0)}</td>
                  <td>{r.avgCellsVisited < 0 ? "?" : r.avgCellsVisited.toFixed(0)}</td>
                  <td>{r.mismatchesVsBruteForce}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <div className="ip-note">
            {bench.drivers.toLocaleString()} drivers · {bench.queries} searches · {bench.radiusM} m · took{" "}
            {(bench.totalMs / 1000).toFixed(1)} s. redis-geo includes a network round trip per search.
          </div>
        </>
      )}
    </div>
  );
}
