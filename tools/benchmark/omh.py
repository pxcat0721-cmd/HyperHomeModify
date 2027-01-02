#!/usr/bin/env python3
"""Run the same device-side OpenMiuiHome benchmark as the hidden settings page."""

import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import random
import re
import shlex
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]
APK = Path("app/build/outputs/apk/system/benchmark/app-system-benchmark.apk")
PACKAGE = "com.miui.home"
SUITES = ("smoke", "pr", "interrupt", "full", "energy", "stability", "confirm", "system")
OBSERVATIONS = {
    "A06": "Start the stopwatch beforehand. Swipe Home, reopen it from the island, then return Home.",
    "Y03": "Start with the screen locked. Unlock normally and tap the target as Home appears.",
    "Y04": "On the tablet, pull up the floating Dock, open the library, launch an app and swipe Home.",
    "Y05": "Start a return animation, then change display posture or the external display.",
}


def run(*args, cwd=ROOT, timeout=60, binary=False):
    proc = subprocess.run(args, cwd=cwd, timeout=timeout, capture_output=True)
    if proc.returncode:
        message = (proc.stderr or proc.stdout).decode(errors="replace").strip()
        raise RuntimeError(message[-700:] or f"{args[0]} exited with {proc.returncode}")
    return proc.stdout if binary else proc.stdout.decode(errors="replace").strip()


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class Device:
    def __init__(self, serial):
        if serial == "auto":
            devices = [row.split()[0] for row in run("adb", "devices").splitlines()[1:]
                       if row.split()[1:2] == ["device"] and not row.startswith("emulator-")]
            unique = {}
            for candidate in devices:
                boot = run("adb", "-s", candidate, "shell", "cat /proc/sys/kernel/random/boot_id")
                key = boot if re.fullmatch("[a-f0-9-]{36}", boot) else candidate
                if key not in unique or ":" not in candidate and "._tcp" not in candidate:
                    unique[key] = candidate
            if len(unique) != 1:
                raise ValueError("Select a single physical device with --device.")
            serial = next(iter(unique.values()))
        self.adb = ("adb", "-s", serial)
        if self.su("id", "-u") != "0":
            raise RuntimeError("ADB shell requires root access.")
        self.user = int(run(*self.adb, "shell", "am get-current-user"))
        self.data = f"/data/user/{self.user}/{PACKAGE}/files/benchmark"

    def su(self, *args, **kwargs):
        return run(*self.adb, "shell", "su -c " + shlex.quote(shlex.join(map(str, args))), **kwargs)

    def apk(self):
        paths = self.su("pm", "path", "--user", self.user, PACKAGE).splitlines()
        if len(paths) != 1 or not paths[0].startswith("package:"):
            raise ValueError("A single active system APK is required.")
        return paths[0][8:]

    def install(self, path):
        expected = sha(path)
        output = run(*self.adb, "install", "-r", "-d", str(path), timeout=180)
        if "Success" not in output or self.su("sha256sum", self.apk()).split()[0] != expected:
            raise RuntimeError("The active launcher APK differs from the requested build.")
        run(*self.adb, "shell", "input keyevent HOME")
        time.sleep(3)

    def save_original(self, path):
        original = self.apk()
        path.write_bytes(self.su("cat", original, binary=True))
        if sha(path) != self.su("sha256sum", original).split()[0]:
            raise RuntimeError("Original APK copy failed verification.")

    def temperature(self):
        try:
            return int(self.su("cat", "/sys/class/power_supply/battery/temp"))
        except (ValueError, RuntimeError):
            return None

    def attach(self):
        pending = self.data + "/waiting"
        token = self.su("cat", pending)
        if not re.fullmatch("[0-9a-f]{32}", token):
            raise ValueError("Start a benchmark from the phone first.")
        command = ("CLASSPATH=" + shlex.quote(self.apk()) + " setsid -d app_process /system/bin "
                   + PACKAGE + ".benchmark.Playback " + token + " </dev/null >/dev/null 2>&1 &")
        run(*self.adb, "shell", "su -c " + shlex.quote(command))
        for _ in range(20):
            time.sleep(.3)
            if self.su("ls", self.data).splitlines().count("waiting") == 0:
                print("The phone accepted the one-shot driver. Check the current run on the device.")
                return
        raise RuntimeError("The driver did not connect to the requested run.")

    def condition(self, initial):
        if initial is None:
            return
        # Avoid starting the next visit at a higher temperature after an APK install.
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            current = self.temperature()
            if current is None or current <= initial + 5:
                return
            time.sleep(5)
        print("Cooling budget exhausted. The report will check each recorded pair.", flush=True)

    def execute(self, suite, theme, args, output):
        token = uuid.uuid4().hex
        activity = f"{PACKAGE}/.benchmark.BenchmarkActivity"
        launch = ["am", "start", "--user", self.user, "-n", activity, "--es", "run", token,
                  "--es", "suite", suite, "--es", "theme", theme, "--ei", "warmups", args.warmups,
                  "--ez", "trace", str(not args.no_trace).lower()]
        if args.only:
            launch.extend(["--es", "only", args.only])
        if args.command == "plan":
            launch.extend(["--ez", "plan", "true"])
        reply = self.su(*launch)
        if "Error" in reply or "Exception" in reply:
            raise RuntimeError("Install a systemBenchmark APK before starting the runner.")
        command = "CLASSPATH=" + shlex.quote(self.apk()) + " app_process /system/bin " + PACKAGE + ".benchmark.Playback " + token
        print(f"Running {suite} ({theme})", flush=True)
        run(*self.adb, "shell", "su -c " + shlex.quote(command), timeout=43200)
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            try:
                report = json.loads(self.su("cat", self.data + "/latest.json"))
                if report.get("id") == token:
                    break
            except (RuntimeError, ValueError):
                pass
            time.sleep(.4)
        else:
            raise RuntimeError("The launcher did not return a matching report.")
        output.mkdir(parents=True, exist_ok=True)
        save(output / "report.json", report)
        for row in report["results"]:
            trace = row["sample"].get("trace")
            if not trace or not re.fullmatch(rf"omh-{token}-[0-9]+\.pftrace", trace):
                continue
            remote = "/data/local/tmp/" + trace
            private = output / "private"
            private.mkdir(exist_ok=True)
            raw = private / trace
            try:
                raw.write_bytes(self.su("cat", remote, binary=True))
                if sha(raw) != self.su("sha256sum", remote).split()[0]:
                    raise RuntimeError("Incomplete trace transfer")
            finally:
                self.su("rm", "-f", remote)
        if report["status"] == "cancelled":
            summarize(output, args)
            raise SystemExit(f"Benchmark cancelled. Completed measurements: {len(report['results'])}. Report: {output}")
        if report["status"] != "complete":
            raise RuntimeError("Device benchmark failed: " + report.get("error", report["status"]))
        return report

    def observe(self, args, output):
        """Capture physical actions without manufacturing unlock or posture events."""
        if args.only not in OBSERVATIONS or args.theme == "both":
            raise ValueError("Select one theme and one of A06, Y03, Y04, Y05.")
        if not 5 <= args.duration <= 30:
            raise ValueError("Use a capture length between 5 and 30 seconds.")
        token = uuid.uuid4().hex
        trace = output / "private" / f"omh-{token}-0.pftrace"
        trace.parent.mkdir(parents=True, exist_ok=False)
        apk = self.su("sha256sum", self.apk()).split()[0]
        config = f"""
            buffers {{ size_kb: 32768 fill_policy: RING_BUFFER }}
            duration_ms: {args.duration * 1000}
            data_sources {{ config {{ name: "android.surfaceflinger.frametimeline" }} }}
            data_sources {{ config {{ name: "linux.ftrace" ftrace_config {{
                atrace_apps: "com.miui.home"
                atrace_apps: "system_server"
                ftrace_events: "power/cpu_frequency"
            }} }} }}
        """
        print(OBSERVATIONS[args.only], flush=True)
        time.sleep(3)
        print(f"Recording for {args.duration}s", flush=True)
        with trace.open("wb") as sink:
            subprocess.run([*self.adb, "shell", "-T", "perfetto", "--txt", "-c", "-", "-o", "-"],
                           input=config.encode(), stdout=sink, check=True, timeout=args.duration + 20)
        if not trace.stat().st_size:
            raise RuntimeError("Empty trace")
        save(output / "report.json", {
            "id": token, "suite": "observe", "protocol": "home-v2", "apk": apk,
            "status": "complete", "condition": "manual", "durationSeconds": args.duration,
            "results": [{
                "route": args.only, "key": args.only + ".manual", "theme": args.theme,
                "status": "observe", "expected": 1, "peak": None,
                "sample": {"trace": trace.name, "startNs": 0, "endNs": (1 << 63) - 1},
            }],
        })
        summarize(output, args)


def save(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".partial")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(path)


def git(*args, cwd=ROOT):
    return run("git", *args, cwd=cwd)


def build(ref, folder, glasmio):
    commit = git("rev-parse", "--verify", "--end-of-options", ref + "^{commit}")
    tree = folder / "source"
    git("worktree", "add", "--detach", str(tree), commit)
    try:
        if not (tree / "app/src/benchmark").is_dir():
            raise ValueError(f"{ref} predates the benchmark. Build both with the same harness and use --base-apk/--head-apk.")
        if (ROOT / "local.properties").exists():
            shutil.copyfile(ROOT / "local.properties", tree / "local.properties")
        gradle = tree / ("gradlew.bat" if os.name == "nt" else "gradlew")
        command = [str(gradle), "--max-workers=2", "--no-watch-fs", "--console=plain", ":app:assembleSystemBenchmark"]
        if glasmio:
            command.append(f"-Pglasmio.sourceDir={glasmio}")
        subprocess.run(command, cwd=tree, check=True)
        output = folder / "build.apk"
        shutil.copyfile(tree / APK, output)
        return output, commit
    finally:
        git("worktree", "remove", "--force", str(tree))


def percentile(values, p):
    if not values:
        return None
    return sorted(values)[max(0, (len(values) * p + 99) // 100 - 1)]


def analyze_frames(processor, trace, row):
    start = int(row["sample"]["startNs"])
    end = int(row["sample"]["endNs"])
    sql = f"""
    WITH surface AS (
      SELECT display_frame_token,
             max(jank_type LIKE '%App Deadline Missed%') AS app_late,
             max(layer_name LIKE '%com.miui.home%') AS home
      FROM actual_frame_timeline_slice
      WHERE (layer_name LIKE '%com.miui.home%' OR layer_name LIKE '%io.github.neoruaa.fixture.%')
        AND ts BETWEEN {start} AND {end}
        AND dur >= 0 AND present_type NOT LIKE '%Dropped%'
      GROUP BY display_frame_token
    ), shown AS (
      SELECT d.ts+d.dur AS present, surface.app_late, surface.home,
             d.jank_type LIKE '%SurfaceFlinger%Deadline Missed%' AS sf_late
      FROM actual_frame_timeline_slice d JOIN surface USING (display_frame_token)
      WHERE d.surface_frame_token IS NULL AND d.dur >= 0
        AND d.ts+d.dur BETWEEN {start} AND {end} AND d.present_type NOT LIKE '%Dropped%'
    )
    SELECT present, max(app_late) AS app_late, max(sf_late) AS sf_late, max(home) AS home,
      (SELECT count(*) FROM stats WHERE severity='data_loss' AND value>0) AS loss
    FROM shown GROUP BY present ORDER BY present
    """
    output = run(processor, "-Q", sql, trace, timeout=120)
    frames = list(csv.DictReader(io.StringIO(output)))
    if not frames or int(frames[0]["loss"]):
        return {"status": "data-loss" if frames else "no-linked-frames"}
    shown = [int(row["present"]) for row in frames]
    gaps = [(b - a) / 1e6 for a, b in zip(shown, shown[1:])]
    # MiRIM writes one async slice per accepted scene. Keep it independent of client markers.
    scenes = run(processor, "-Q", f"""
        SELECT name, ts, dur FROM slice
        WHERE name GLOB 'M<*:com.miui.home:*>' AND ts BETWEEN {start} AND {end}
        ORDER BY ts
    """, trace, timeout=60)
    observed = []
    for scene in csv.DictReader(io.StringIO(scenes)):
        kind = scene["name"].rsplit(":", 1)[-1].rstrip(">")
        if kind.isdigit():
            observed.append({"id": int(kind), "startMs": (int(scene["ts"]) - start) / 1e6,
                             "durationMs": int(scene["dur"]) / 1e6 if int(scene["dur"]) >= 0 else None})
    return {
        "status": "linked",
        "displayFrames": len(shown),
        "homeFrames": sum(row["home"] == "1" for row in frames),
        "appMisses": sum(row["app_late"] == "1" for row in frames),
        "sfMisses": sum(row["sf_late"] == "1" for row in frames),
        "intervalP50Ms": percentile(gaps, 50),
        "intervalP95Ms": percentile(gaps, 95),
        "intervalP99Ms": percentile(gaps, 99) if len(gaps) >= 1000 else None,
        "maxGapMs": max(gaps, default=None),
        "scope": "whole-route-including-holds",
        "miRIM": observed,
    }


def summarize(folder, args):
    report = json.loads((folder / "report.json").read_text(encoding="utf-8"))
    processor = args.processor or shutil.which("trace_processor_shell")
    if processor:
        report["processor"] = run(processor, "--version").splitlines()[0]
        for row in report["results"]:
            name = row["sample"].get("trace", "")
            if not re.fullmatch(r"omh-[a-f0-9]{32}-[0-9]+\.pftrace", name):
                continue
            trace = folder / "private" / name
            if trace.is_file():
                row["presentation"] = analyze_frames(processor, trace, row)
    save(folder / "report.json", report)
    columns = ["theme", "key", "status", "completed", "expected", "launches", "returns", "peak",
               "inputP95Ms", "phaseDispatchMs", "cpuMs", "gpuMs", "pssDeltaKiB", "frames", "p95Ms", "missed",
               "displayFrames", "intervalP95Ms", "appMisses", "sfMisses", "joules", "meanW", "mJPerSuccess"]
    with (folder / "measurements.csv").open("w", newline="", encoding="utf-8") as stream:
        writer = csv.DictWriter(stream, columns, extrasaction="ignore")
        writer.writeheader()
        for row in report["results"]:
            flat = row.copy()
            for key in ("window", "energy", "presentation"):
                extra = row.get(key, {}).copy()
                extra.pop("status", None)
                flat.update(extra)
            writer.writerow(flat)
    rows = ["# OpenMiuiHome benchmark", "", f"Protocol: {report['protocol']} · {report['suite']}",
            f"Status: {report['status']} · Interrupted attempts: {len(report.get('interruptions', []))}",
            "", f"APK: `{report['apk']}`", "",
            "| Theme | Case | Status | Done / expected | Window P95 (ms) | Linked presents | Peak | UID GPU (ms) | Mean W |",
            "| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for row in report["results"]:
        def display(value):
            return "—" if value is None else f"{value:.2f}"
        elapsed = display(row.get("window", {}).get("p95Ms"))
        presents = row.get("presentation", {}).get("displayFrames", "—")
        success = row.get("completed", "—")
        power = display(row.get("energy", {}).get("meanW"))
        rows.append(f"| {row['theme']} | {row['key']} | {row['status']} | {success} / {row['expected']} | "
                    f"{elapsed} | {presents} | {row['peak']} | {display(row.get('gpuMs'))} | {power} |")
    by_theme = {(r["theme"], r["key"]): r for r in report["results"]}
    shared = sorted(key for theme, key in by_theme if theme == "miuix" and ("ios", key) in by_theme)
    if shared:
        rows.extend(["", "## Same workload across appearances", "",
                     "Deltas are iOS minus miuix. Each appearance uses its own geometry and animation backend.", "",
                     "| Case | Completed (miuix / iOS) | Window P95 Δ ms | CPU Δ ms | GPU Δ ms | Energy Δ mJ per success |",
                     "| --- | ---: | ---: | ---: | ---: | ---: |"])
        for key in shared:
            first = by_theme[("miuix", key)]
            second = by_theme[("ios", key)]
            def delta(metric, group=None):
                if first["status"] != "ok" or second["status"] != "ok":
                    return "—"
                a, b = (r.get(group, {}).get(metric) if group else r.get(metric) for r in (first, second))
                return f"{b - a:+.2f}" if a is not None and b is not None else "—"
            rows.append(f"| {key} | {first.get('completed', '—')} / {second.get('completed', '—')} | "
                        f"{delta('p95Ms', 'window')} | {delta('cpuMs')} | {delta('gpuMs')} | "
                        f"{delta('mJPerSuccess', 'energy')} |")
    (folder / "report.md").write_text("\n".join(rows) + "\n", encoding="utf-8")
    return report


def confidence(deltas):
    if len(deltas) < 8:
        return ""
    rng = random.Random(0x4F4D4831)
    samples = sorted(statistics.median(rng.choices(deltas, k=len(deltas))) for _ in range(10000))
    return f"[{samples[249]:+.2f}, {samples[9749]:+.2f}]"


def compare_report(folder, args):
    entries = {}
    for path in sorted(folder.glob("block-*/visit-*/*/report.json")):
        block, visit, theme = path.relative_to(folder).parts[:3]
        side = visit[-1]
        report = summarize(path.parent, args)
        grouped = {}
        for row in report["results"]:
            grouped.setdefault(row["key"], []).append(row)
        for case_key, rows in grouped.items():
            key = (theme, case_key)
            entries.setdefault(key, {}).setdefault(block, {}).setdefault(side, []).append((report, rows))
    if not entries:
        raise ValueError("No complete comparison reports")
    builds = json.loads((folder / "builds.json").read_text(encoding="utf-8"))
    lines = ["# OpenMiuiHome benchmark", "",
             f"Base `{builds['a']['commit'] or builds['a']['apk']}` → Head `{builds['b']['commit'] or builds['b']['apk']}`",
             "", "Paired medians per device. Delta = head − base. Higher completion counts are better.",
             "", "| Theme | Case | Metric | Base | Head | Delta | 95% CI | Blocks |",
             "| --- | --- | --- | ---: | ---: | ---: | --- | ---: |"]
    for (theme, key), blocks in sorted(entries.items()):
        def comparable(report, rows):
            return (report["protocol"], report["model"], report["capabilities"]["rom"],
                    report["width"], report["height"], report["density"], report["locale"],
                    report["warmups"], report.get("fixtures"), rows[0].get("pathHash"), report["displayHz"],
                    report["capabilities"]["batteryStatus"], report.get("processor"), report.get("settings"))
        rejected = 0
        for metric in ("completed", "p95Ms", "intervalP95Ms", "cpuMs", "gpuMs", "pssDeltaKiB", "mJPerSuccess"):
            pairs = []
            for sides in blocks.values():
                runs = sides.get("a", []) + sides.get("b", [])
                if any(len(sides.get(s, [])) != 2 for s in ("a", "b")):
                    if metric == "completed":
                        rejected += 1
                    continue
                if not all(comparable(*entry) == comparable(*runs[0]) for entry in runs):
                    if metric == "completed":
                        rejected += 1
                    continue
                flat_rows = [r for _, rows in runs for r in rows]
                if any(r["status"] == "unsupported" for r in flat_rows):
                    if metric == "completed":
                        rejected += 1
                    continue
                temperatures = [r["sample"]["before"].get("tempDeciC") for r in flat_rows]
                if None not in temperatures and max(temperatures) - min(temperatures) > 10:
                    if metric == "completed":
                        rejected += 1
                    continue
                if metric != "completed" and any(r["status"] not in ("ok", "observe") for r in flat_rows):
                    continue
                if metric != "completed" and len({frozenset(r.get("backends", [])) for r in flat_rows}) > 1:
                    continue
                def visit_value(entry):
                    _, rows = entry
                    vals = []
                    for row in rows:
                        for src in (row, row.get("window", {}), row.get("energy", {}), row.get("presentation", {})):
                            if metric in src and isinstance(src[metric], (int, float)):
                                vals.append(src[metric])
                                break
                    return statistics.mean(vals) if len(vals) == len(rows) and vals else None
                values = [visit_value(entry) for entry in runs]
                if all(isinstance(v, (int, float)) for v in values):
                    pairs.append((statistics.mean(values[:2]), statistics.mean(values[2:])))
            if not pairs:
                continue
            base = statistics.median(a for a, b in pairs)
            head = statistics.median(b for a, b in pairs)
            differences = [b-a for a, b in pairs]
            delta = statistics.median(differences)
            lines.append(f"| {theme} | {key} | {metric} | {base:.2f} | {head:.2f} | {delta:+.2f} | {confidence(differences)} | {len(pairs)} |")
        if rejected:
            lines.append(f"| {theme} | {key} | Incomplete or unmatched conditions | | | | | {rejected} |")
    (folder / "comparison.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def compare(device, args, folder):
    if bool(args.base_apk) != bool(args.head_apk):
        raise ValueError("Supply both --base-apk and --head-apk")
    if args.blocks < 1 or args.blocks > 20:
        raise ValueError("--blocks must be between 1 and 20")
    folder.mkdir(parents=True, exist_ok=False)
    glasmio = args.glasmio
    if not glasmio:
        local = ROOT / "local.properties"
        props = local.read_text(encoding="utf-8").splitlines() if local.exists() else []
        raw = next((v.split("=", 1)[1] for v in props if v.startswith("glasmio.sourceDir=")), None)
        if raw:
            glasmio = raw.replace(r"\\", "\\").replace(r"\:", ":")
        elif (ROOT / "../Glasmio").is_dir():
            glasmio = "../Glasmio"
    glasmio = (ROOT / glasmio).resolve() if glasmio else None
    with tempfile.TemporaryDirectory(prefix="omh-compare-") as tmp:
        files = {}
        source = {}
        for side, ref, apk in (("a", args.base, args.base_apk), ("b", args.head, args.head_apk)):
            if apk:
                path, commit = apk.resolve(), None
            else:
                tree = Path(tmp) / side
                tree.mkdir()
                path, commit = build(ref, tree, glasmio)
            files[side] = path
            source[side] = {"apk": sha(path), "commit": commit}
        if not args.base_apk and glasmio and (glasmio / ".git").exists():
            source["glasmio"] = git("rev-parse", "HEAD", cwd=glasmio)
        save(folder / "builds.json", source)
        original = folder / "private" / "original.apk"
        original.parent.mkdir()
        device.save_original(original)
        try:
            for block in range(args.blocks):
                initial = None
                order = "abba" if block % 2 == 0 else "baab"
                for index, side in enumerate(order):
                    device.install(files[side])
                    if index == 0:
                        initial = device.temperature()
                    else:
                        device.condition(initial)
                    themes = ["miuix", "ios"] if args.theme == "both" else [args.theme]
                    if (index + block) % 2 == 1:
                        themes.reverse()
                    for theme in themes:
                        output = folder / f"block-{block:02d}" / f"visit-{index}-{side}" / theme
                        device.execute(args.suite, theme, args, output)
        finally:
            device.install(original)
            original.unlink()
        compare_report(folder, args)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("doctor", "attach", "plan", "run", "observe", "compare", "report"))
    parser.add_argument("--duration", type=int, default=15)
    parser.add_argument("--suite", choices=SUITES, default="smoke")
    parser.add_argument("--theme", "--themes", choices=("miuix", "ios", "both"), default="miuix",
                        type=lambda value: "both" if value == "miuix,ios" else value)
    parser.add_argument("--only", default="", help="Comma-separated route IDs or full case keys")
    parser.add_argument("--device", default="auto")
    parser.add_argument("--no-trace", action="store_true")
    parser.add_argument("--processor", default=os.getenv("TRACE_PROCESSOR"))
    parser.add_argument("--output", type=Path)
    parser.add_argument("--input", type=Path)
    parser.add_argument("--share", action="store_true", help="Print the path to the shareable Markdown summary")
    parser.add_argument("--base", default="origin/main")
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--glasmio", type=Path)
    parser.add_argument("--base-apk", type=Path)
    parser.add_argument("--head-apk", type=Path)
    parser.add_argument("--blocks", type=int, default=1)
    parser.add_argument("--warmups", type=int, choices=range(4), default=3)
    args = parser.parse_args()
    if args.only == "N02":
        args.suite, args.only = "energy", "P01,F01,W01,X02"
    elif args.only == "N03":
        args.suite, args.only = "stability", ""
    if not re.fullmatch(r"[A-Za-z0-9.,+_-]{0,256}", args.only):
        parser.error("Invalid case key")
    if args.command == "report":
        if not args.input:
            parser.error("report requires --input")
        args.input = args.input.resolve()
        if (args.input / "report.json").exists():
            summarize(args.input, args)
            summary = args.input / "report.md"
        else:
            compare_report(args.input, args)
            summary = args.input / "comparison.md"
        if args.share:
            print(summary)
        return
    output = args.output.resolve() if args.output else ROOT / "build" / "benchmark" / uuid.uuid4().hex
    device = Device(args.device)
    if args.command == "attach":
        device.attach()
        return
    if args.command == "observe":
        device.observe(args, output)
    elif args.command == "compare":
        compare(device, args, output)
    else:
        if output.exists():
            parser.error("Use an empty output location")
        suite = "doctor" if args.command == "doctor" else args.suite
        data = device.execute(suite, args.theme, args, output)
        if args.command == "doctor":
            print(json.dumps(data["capabilities"], indent=2))
        elif args.command == "plan":
            print("\n".join(data["plan"]))
        else:
            summary = summarize(output, args)
            for row in summary["results"]:
                print(row["theme"], row["key"], row["status"])
    print(output)


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
