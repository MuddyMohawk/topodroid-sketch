"""Summarize whole-tablet battery drain during foreground Sketch QA sessions.

Pass a work folder or Sketch-backup-QA.tsv per tablet. Keep the rotated
.previous beside it. Use matched runs of about an hour on the same tablet.
"""
import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

LOG = "Sketch-backup-QA.tsv"
HOUR = 3600000
MIN_RATE_MS = 10 * 60000
MAX_GAP_MS = 90000


def timestamp(value):
    """Local time on the reporting computer unless an offset is supplied."""
    return int(datetime.fromisoformat(value).timestamp() * 1000)


def readings(paths, since=None, until=None):
    """Only adjacent samples in a single foreground window may be paired."""
    for path in paths:
        with path.open(encoding="utf-8", errors="replace") as stream:
            for row in stream:
                cols = row.rstrip("\r\n").split("\t")
                if len(cols) != 6 or cols[3] != "battery":
                    continue
                try:
                    utc = int(cols[0])
                    if (since is not None and utc < since) or (until is not None and utc > until):
                        continue
                    data = dict(token.split("=", 1) for token in cols[5].split())
                    data["time"] = int(cols[1])  # elapsedRealtime, independent of wall clock
                    data["project"] = cols[2]
                    for name in ("seq", "lag_ms", "status", "plugged", "interactive", "saver",
                                 "level", "scale", "charge_uah", "brightness", "auto"):
                        data[name] = int(data[name])
                    if not all(data.get(name) for name in
                               ("model", "sdk", "build", "id", "screen", "sync", "wifi", "network", "edge")):
                        continue
                    yield data
                except (ValueError, KeyError):
                    continue  # rotation, truncated last line, or missing sensor data


def conditions(data):
    brightness = str(data["brightness"]) if data["auto"] == 0 else "auto" if data["auto"] == 1 else "?"
    return (data["model"], data["sdk"], data["build"], data["sync"], data["wifi"],
            data["network"], data["saver"], brightness)


def reject(a, b, ms):
    if (not 0 < ms <= MAX_GAP_MS or b["seq"] != a["seq"] + 1 or
            max(a["lag_ms"], b["lag_ms"]) > 2000 or a["edge"] == "end"):
        return "gap or delay"
    if b["edge"] not in ("tick", "end") or conditions(a) != conditions(b):
        return "conditions changed"
    for sample in (a, b):
        # Android BATTERY_STATUS_DISCHARGING=3, NOT_CHARGING=4.
        if sample["plugged"] != 0 or sample["status"] not in (3, 4):
            return "powered or discharge unconfirmed"
        if sample["interactive"] != 1:
            return "screen off or unknown"
        if not 0 <= sample["level"] <= sample["scale"] or sample["scale"] <= 0:
            return "invalid gauge"
    if a["scale"] != b["scale"] or a["level"] < b["level"]:
        return "gauge reset"
    return None


@dataclass
class Drain:
    ms: int = 0
    sketch_ms: int = 0
    points: float = 0
    charge_uah: int = 0
    counter_ok: bool = True

    def add(self, a, b, ms):
        self.ms += ms
        if a["screen"] == "sketch":
            self.sketch_ms += ms
        self.points += (a["level"] - b["level"]) * 100 / a["scale"]
        if a["charge_uah"] >= b["charge_uah"] > 0:
            self.charge_uah += a["charge_uah"] - b["charge_uah"]
        else:
            self.counter_ok = False

    def summary(self):
        result = (f"{self.ms / 60000:.1f} min, {self.sketch_ms / self.ms:.0%} sketch, "
                  f"drop {self.points:.2f} percentage points")
        if self.ms < MIN_RATE_MS:
            return result + " (short sample)"
        if self.points > 0:
            result += f", {self.points * HOUR / self.ms:.2f} points/h"
        else:
            result += ", no percentage change measured"
        if self.counter_ok and self.charge_uah > 0:
            result += f", {self.charge_uah * HOUR / (1000 * self.ms):.1f} mAh/h"
        return result


def analyze(samples):
    groups = defaultdict(Drain)
    skipped = Counter()
    last = None
    for sample in samples:
        if last and last["id"] == sample["id"] and last["project"] == sample["project"]:
            ms = sample["time"] - last["time"]
            reason = reject(last, sample, ms)
            if reason:
                skipped[reason] += 1
            else:
                groups[conditions(sample)].add(last, sample, ms)
        last = sample
    return groups, skipped


def log_files(path):
    if path.is_dir():
        path /= LOG
    if path.name.endswith(".previous"):
        path = path.with_suffix("")
    return tuple(f for f in (path.with_name(path.name + ".previous"), path) if f.is_file())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", type=Path, nargs="+", help="One work folder or QA log per device")
    parser.add_argument("--since", type=timestamp, help="Trip start, e.g. 2026-12-19T09:00 (local time or include offset)")
    parser.add_argument("--until", type=timestamp, help="Trip end, e.g. 2026-12-19T17:00 (local time or include offset)")
    args = parser.parse_args()
    if args.since is not None and args.until is not None and args.since >= args.until:
        parser.error("--until must be after --since")
    seen = set()
    for path in args.paths:
        files = log_files(path.resolve())
        if not files:
            parser.error(f"No QA log found at {path}")
        if files in seen:
            continue
        seen.add(files)
        print(f"\n{path}  (whole tablet, foreground survey time)")
        groups, skipped = analyze(readings(files, args.since, args.until))
        if not groups:
            print("No usable unplugged intervals.")
        for key, drain in sorted(groups.items()):
            model, sdk, build, sync, wifi, network, saver, brightness = key
            print(f"  {model} API {sdk}, Sketch {build}, sync {sync}, Wi-Fi {wifi}, "
                  f"default network {network}, saver {saver}, brightness {brightness}")
            print("   ", drain.summary())
        for reason, count in skipped.items():
            print(f"  Skipped {count} interval{'s' if count != 1 else ''} ({reason})")
    print("\nRates are estimates. Compare similar hour-long runs on the same device.")


if __name__ == "__main__":
    main()
