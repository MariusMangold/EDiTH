"""Build aggregate timing profiles from complete, cross-checked S54 instrument runs."""

from __future__ import annotations

import argparse
from bisect import bisect_right
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import datetime, timedelta
import hashlib
from itertools import accumulate
from math import ceil, floor
from pathlib import Path
import re
from statistics import median

from historical_inputs import (
    Command, Event, associate_measurements, assay_exports, catalog_digest, expand, plot_modification_audit,
    read_export, read_log, read_scripts,
)


ROOT = Path(__file__).resolve().parents[1]
CALIBRATION = re.compile(r"cal\d+(?:small|big)\.s54\Z")
TIMESTAMP_PAD = 2
VALIDATION_FRACTION = 0.20
SIGNATURES = {"run_script", "cryo_wait", "cryo_setpoint", "valve_open", "valve_close", "sample_type", "rga_check_signal"}
MARKER_COMMENTS = {"gas is trapped to kf": "kf", "ab jetzt turbo switch moeglich": "turbo"}


@dataclass(frozen=True)
class Window:
    low: int
    typical: int
    high: int


@dataclass(frozen=True)
class Profile:
    window: Window
    count: int
    basis: str


@dataclass(frozen=True)
class Stage:
    gas: str
    count: int
    seconds: int
    cycles: tuple[int, ...]
    gate: int
    downstream: int


@dataclass(frozen=True)
class Marker:
    name: str
    line: int
    boundary: int
    anchor: str


@dataclass(frozen=True)
class MarkerTime:
    marker: Marker
    remaining: int
    observations: dict[str, tuple[int, int]]


@dataclass(frozen=True)
class MarkerProfile:
    seconds: int
    count: int
    transferred: bool = False


@dataclass
class Run:
    name: str
    root: str
    start: datetime
    duration: int
    missing_plots: int
    stages: dict[str, Stage]
    tracks: dict[tuple[str, int, int, int], Window]
    midrun: dict[int, int]
    aligned: tuple[int, int]
    measurements: tuple[int, ...]
    markers: dict[str, MarkerTime]
    marker_tracks: dict[tuple[int, int], int]
    sample_open_remaining: int | None

    @property
    def split(self) -> bool:
        return any(stage.count for stage in self.stages.values())


class Trace:
    def __init__(self, commands: list[Command]):
        self.commands = commands
        self.indices = defaultdict(list)
        for pos, command in enumerate(commands):
            for signature in command.signatures:
                self.indices[signature].append(pos)

    def align(self, events: list[Event]) -> dict[int, Event]:
        matches = {}
        previous = -1
        offset = 1
        for event in events:
            candidates = self.indices.get(event.signature, ())
            after = bisect_right(candidates, previous)
            # Offset can change at an edited comment or instruction. Match both the operation and its arguments.
            near = []
            for candidate in candidates[after:after + 40]:
                command = self.commands[candidate]
                delta = command.line - event.line
                if abs(delta - offset) <= 8:
                    near.append((abs(delta - offset), candidate))
            if near:
                _, chosen = min(near)
                matches[chosen] = event
                previous = chosen
                offset = self.commands[chosen].line - event.line
        return matches


def find_markers(directory: Path, traces: dict[str, Trace]) -> dict[str, dict[str, Marker]]:
    found = {}
    for path in directory.iterdir():
        script = path.name.lower()
        if script not in traces:
            continue
        commands = traces[script].commands
        matches = defaultdict(list)
        for line, raw in enumerate(read_export(path).split("\n"), 1):
            comment = raw.lstrip()
            if not comment.startswith("//"):
                continue
            name = MARKER_COMMENTS.get(" ".join(comment[2:].lower().replace("ö", "oe").split()))
            if name is None:
                continue
            boundary = next((pos for pos, cmd in enumerate(commands) if cmd.line > line), None)
            if boundary is None or boundary == 0:
                continue
            previous, following = commands[boundary - 1:boundary + 1]
            if sum(cmd.line == following.line for cmd in commands) != 1:
                continue
            if name == "kf" and previous.name == "wait" and following.code == "valve_close(8)":
                matches[name].append(Marker(name, line, boundary, "trap valve entry"))
            elif name == "kf" and previous.code in {"valve_close(1)", "valve_close(2)"} and \
                    following.code == "run_script(pgf_akx56.s54)":
                matches[name].append(Marker(name, line, boundary, "following script launch"))
            elif name == "turbo" and previous.code == "valve_close(6)" and following.code == "stop_and_wait(msr_x)":
                matches[name].append(Marker(name, line, boundary, "valve dispatch before synchronization"))
        eligible = {name: values[0] for name, values in matches.items() if len(values) == 1}
        if eligible:
            found[script] = eligible
    return found


def marker_entry(marker: Marker, commands: list[Command], aligned: dict[int, Event]) -> int | None:
    if marker.anchor != "valve dispatch before synchronization":
        event = aligned.get(marker.boundary)
        previous = aligned.get(marker.boundary - 1)
        if event is None or event.phase != "entry":
            return None
        if marker.anchor == "following script launch" and (previous is None or previous.seconds > event.seconds):
            return None
        return event.seconds
    close = aligned.get(marker.boundary - 1)
    following = next((event for pos, event in aligned.items() if pos > marker.boundary), None)
    if close is None or close.phase != "entry" or following is None:
        return None
    # The valve's entry is logged, but the next instruction can block without an entry record.
    # Measure dispatch from consecutive logged commands elsewhere in this same parent trace.
    durations, same_valve = [], []
    for pos, event in aligned.items():
        after = aligned.get(pos + 1)
        if commands[pos].name != "valve_close" or after is None or event.phase != "entry" or after.phase != "entry":
            continue
        elapsed = after.seconds - event.seconds
        if 0 <= elapsed <= 8:
            durations.append(elapsed)
            if commands[pos].code == "valve_close(6)":
                same_valve.append(elapsed)
    if not durations:
        return None
    dispatch = quantile(same_valve if len(same_valve) >= 3 else durations, .50)
    return min(close.seconds + dispatch, following.seconds)


def find_finish(events: list[Event], trace: Trace, aligned: dict[int, Event]) -> tuple[int, int, int]:
    commands = trace.commands
    completion = next((i for i, c in enumerate(commands) if c.name == "sample_prep_finished"), None)
    if completion is None:
        raise ValueError("script has no sample completion marker")
    launches = [(i, e) for i, e in aligned.items() if i < completion and e.signature == ("run_script", "valves_start.s54")]
    if not launches:
        raise ValueError("missing terminal valves launch")
    launch_pos, launch = launches[-1]
    tail = commands[launch_pos + 1:completion]
    if not tail or tail[0].code != "stop_and_wait(valves_start)" or any(c.name != "wait" for c in tail[1:]):
        raise ValueError("unverified terminal script shape")
    child = [e for e in events if e.index > launch.index and e.script == "valves_start.s54"]
    expected = [("valve_close", "25.0"), ("pip3_open",), ("run_script", "open26.s54")]
    if [e.signature for e in child[-3:]] != expected or child[-1].seconds - launch.seconds > 120:
        raise ValueError("missing terminal cleanup evidence")
    # open26 launches directly before the unlogged proceed_script(valves_start), then the parent executes its final wait.
    signal = child[-1].seconds
    return completion, signal + sum(c.wait for c in tail), launch_pos + 2


def reconstruct(commands: list[Command], constraints: dict[int, int], finish: int) -> dict[tuple[int, int], Window]:
    """Convert timestamped entry/exit boundaries and exact fixed waits into per-visit intervals."""
    prefix = list(accumulate((command.wait for command in commands), initial=0))
    lower = [None] * (len(commands) + 1)
    upper = [None] * (len(commands) + 1)
    anchors = sorted(constraints.items())
    for (left, start), (right, end) in zip(anchors, anchors[1:]):
        if end - start + 2 * TIMESTAMP_PAD < prefix[right] - prefix[left]:
            # A script revision or a skipped span violates this pair of anchors.
            continue
        for boundary in range(left, right + 1):
            earliest = start - TIMESTAMP_PAD + prefix[boundary] - prefix[left]
            latest = end + TIMESTAMP_PAD - (prefix[right] - prefix[boundary])
            lower[boundary] = earliest if lower[boundary] is None else max(lower[boundary], earliest)
            upper[boundary] = latest if upper[boundary] is None else min(upper[boundary], latest)
    output = {}
    occurrences = Counter()
    for position, command in enumerate(commands):
        occurrences[command.line] += 1
        start, end = lower[position], upper[position + 1]
        if position in constraints:
            start = constraints[position] - TIMESTAMP_PAD
        if position + 1 in constraints:
            end = constraints[position + 1] + TIMESTAMP_PAD
        if start is None or end is None or start > end or end - start > 5400:
            continue
        output[command.line, occurrences[command.line]] = Window(
            max(0, finish - end), max(0, finish - (start + end) // 2), max(0, finish - start)
        )
    return output


def time_constraints(aligned: dict[int, Event]) -> dict[int, int]:
    result = {}
    for position, event in aligned.items():
        boundary = position + (event.phase == "exit")
        # A previous command's logged return and the next command's entry can share a boundary.
        # The later instant reflects the restart following that small dispatch gap.
        result[boundary] = max(result.get(boundary, 0), event.seconds)
    return result


def stage_observations(events, trace, aligned, measurements) -> dict[str, Stage]:
    results = {}
    stages = (
        ("he", "4.0", 1, "stop_and_wait(msr_he)"),
        ("ne", "20.0", 3, "stop_and_wait(msr_ne)"),
    )
    for gas, mass, measurement_index, join in stages:
        phase = [(i, e) for i, e in aligned.items() if e.signature and e.signature[0] == "rga_check_signal" and e.signature[-1] == mass]
        if len(phase) != 1:
            raise ValueError(f"missing or ambiguous {gas} split entry")
        source, entry = phase[0]
        gate = next((i for i in range(source + 1, min(source + 45, len(trace.commands)))
                     if trace.commands[i].code == join), None)
        anchor = ("sample_type", measurements[measurement_index].stage)
        after = next(((i, e) for i, e in aligned.items() if gate is not None and gate < i <= gate + 12 and
                      e.signature == anchor), None)
        if after is None:
            raise ValueError(f"missing {gas} post-split parent anchor")
        position, downstream = after
        chain = [entry] + [e for e in events if entry.index < e.index < downstream.index and
                          e.script == f"split{gas}.s54" and e.signature and e.signature[0] == "rga_check_signal"]
        splits = sum(e.target == f"split{gas}.s54" for e in chain)
        reported = measurements[measurement_index].dilutions[gas == "ne"]
        if chain[-1].target != "nosplit.s54" or splits != reported or len(chain) != splits + 1:
            raise ValueError(f"{gas} split trace disagrees with DAT")
        cycles = tuple(b.seconds - a.seconds for a, b in zip(chain, chain[1:]))
        if any(cycle <= 0 or cycle > 7200 for cycle in cycles):
            raise ValueError(f"invalid {gas} split cycle")
        results[gas] = Stage(gas, splits, entry.seconds, cycles,
                             trace.commands[source].line, trace.commands[position].line)
    return results


def add_track(output, file, launch, windows):
    by_line = defaultdict(list)
    for (line, occurrence), window in windows.items():
        output[file, launch, line, occurrence] = window
        by_line[line].append(window)
    for line, visits in by_line.items():
        output[file, launch, line, 0] = Window(
            min(item.low for item in visits), quantile([item.typical for item in visits], .5), max(item.high for item in visits)
        )


def root_constraints(events, trace, aligned, finish, completion, sync_boundary):
    constraints = time_constraints(aligned)
    constraints.setdefault(0, events[0].seconds - 2)
    commands = trace.commands[:completion + 1]
    terminal_wait = sum(c.wait for c in commands[sync_boundary:completion])
    constraints[sync_boundary] = finish - terminal_wait
    constraints[completion] = finish
    constraints[completion + 1] = finish
    return commands, constraints


def root_tracks(events, commands, constraints, finish) -> dict:
    output = {}
    add_track(output, events[0].script, 0, reconstruct(commands, constraints, finish))
    return output


def marker_observations(events, commands, constraints, aligned, finish, markers):
    times, new_constraints = {}, constraints.copy()
    for name, marker in markers.items():
        if marker.boundary >= len(commands):
            continue
        entry = marker_entry(marker, commands, aligned)
        if entry is None:
            continue
        first = next(iter(aligned))
        known = {"first action": (commands[first].line, entry - events[0].seconds)}
        signature = ("valve_open", "8.0") if name == "kf" else ("cryo_wait", "2.0", "140.0")
        candidates = [(pos, event) for pos, event in aligned.items() if pos < marker.boundary and
                      event.signature == signature]
        if candidates:
            pos, event = candidates[-1]
            label = "trap valve opens" if name == "kf" else "CKX cryostat wait exits"
            known[label] = (commands[pos].line, entry - event.seconds)
        times[name] = MarkerTime(marker, finish - entry, known)
        new_constraints[marker.boundary] = entry
    if not times:
        return times, {}
    visits = reconstruct(commands, new_constraints, finish)
    pooled = {}
    add_track(pooled, events[0].script, 0, visits)
    return times, {(line, occurrence): window.typical for (_, _, line, occurrence), window in pooled.items()}


def child_tracks(events, root, root_trace, aligned, traces, finish, output):
    by_script = defaultdict(list)
    launches = defaultdict(list)
    for event in events:
        by_script[event.script].append(event)
        if event.target is not None:
            launches[event.target].append(event.index)
    for pos, launch in aligned.items():
        child = launch.target
        if child is None or child == root or child not in traces:
            continue
        source = root_trace.commands[pos].line
        next_launch = bisect_right(launches[child], launch.index)
        stop = launches[child][next_launch] if next_launch < len(launches[child]) else events[-1].index + 1
        observed = [e for e in by_script[child] if launch.index < e.index < stop and e.seconds <= finish]
        if len(observed) < 3:
            continue
        trace = traces[child]
        matches = trace.align(observed)
        if len(matches) < 3 or len(matches) < .75 * sum(e.signature is not None for e in observed):
            continue
        constraints = time_constraints(matches)
        constraints.setdefault(0, launch.seconds)
        windows = reconstruct(trace.commands, constraints, finish)
        # Several executions of the same call site remain possible. Keep the union when the screen omits the iteration.
        instance = {}
        add_track(instance, child, source, windows)
        for key, window in instance.items():
            previous = output.get(key)
            output[key] = window if previous is None else Window(
                min(previous.low, window.low), (previous.typical + window.typical) // 2, max(previous.high, window.high)
            )


def sample_open_remaining(commands, aligned, finish):
    """The first logged inlet opening after manual confirmation is the planner's Open proxy."""
    after_prompt = False
    for pos, command in enumerate(commands):
        if command.name == "message" and "opensamplemanually" in command.code:
            after_prompt = True
        elif command.code == "run_script(fhe_1time.s54)":
            break
        elif after_prompt and command.name == "valve_open":
            event = aligned.get(pos)
            return finish - event.seconds if event else None
    return None


def read_run(path, traces, measurements, plots, markers=None) -> Run:
    events = read_log(path)
    root = events[0].script
    if root not in traces or events[0].signature != ("run_script", "checkvalves.s54"):
        raise ValueError("unrecognized root script start")
    base, outputs, missing_plots = associate_measurements(events, measurements, plots, int(path.name.split("_", 1)[0]))
    phase = "c" if CALIBRATION.fullmatch(root) else "b" if root.startswith("blank-") else "s"
    if [m.stage for m in outputs] != ["fhe", phase + "he", "fne", phase + "ne", "fkx", phase + "kx", phase + "ar"]:
        raise ValueError("unexpected measurement stage sequence")
    root_events = [e for e in events if e.script == root]
    trace = traces[root]
    aligned = trace.align(root_events)
    important = [e for e in root_events if e.signature and e.signature[0] in SIGNATURES]
    verified = sum(e.signature[0] in SIGNATURES for e in aligned.values())
    if verified < 0.88 * len(important) or verified < 55:
        raise ValueError("insufficient matching root instructions")
    completion, finish, sync = find_finish(events, trace, aligned)
    duration = finish - events[0].seconds
    if not 3600 < duration < 36 * 3600 or (outputs[-1].stamp - base).total_seconds() + outputs[-1].last_read_seconds > finish + 90:
        raise ValueError("invalid or incomplete sample duration")
    stages = stage_observations(events, trace, aligned, outputs)
    commands, constraints = root_constraints(events, trace, aligned, finish, completion, sync)
    tracks = root_tracks(events, commands, constraints, finish)
    child_tracks(events, root, trace, aligned, traces, finish, tracks)
    marker_times, marker_tracks = marker_observations(events, commands, constraints, aligned, finish,
                                                       (markers or {}).get(root, {}))
    wanted_lines = {stage.gate for stage in stages.values()} | {stage.downstream for stage in stages.values()}
    midrun = {
        trace.commands[pos].line: finish - event.seconds
        for pos, event in aligned.items()
        if trace.commands[pos].line in wanted_lines or event.signature == ("cryo_wait", "2.0", "140.0") or
        event.signature in {("sample_type", phase + "ar"), ("sample_type", phase + "he"), ("sample_type", phase + "ne")}
    }
    return Run(path.name, root, base + timedelta(seconds=events[0].seconds), duration, missing_plots,
               stages, tracks, midrun, (verified, len(important)), tuple(m.number for m in outputs), marker_times,
               marker_tracks, sample_open_remaining(trace.commands, aligned, finish) if phase == "s" else None)


def quantile(values, q):
    if not values:
        raise ValueError("empty quantile")
    ordered = sorted(values)
    index = (len(ordered) - 1) * q
    before, after = floor(index), ceil(index)
    return round(ordered[before] + (ordered[after] - ordered[before]) * (index - before))


def planner_durations(runs):
    durations = defaultdict(list)
    for run in runs:
        if CALIBRATION.fullmatch(run.root):
            label = "Small cal" if run.root.endswith("small.s54") else "Big cal"
            durations[label].append(run.duration)
        elif run.root == "blank-v2closed.s54":
            durations["Lineblank"].append(run.duration)
        elif run.root in {"sample-water.s54", "sample-water-evening.s54", "sample-air-evening.s54"}:
            durations["Sample (whole script)"].append(run.duration)
            if run.sample_open_remaining is not None:
                durations["Sample"].append(run.sample_open_remaining)
    return durations


def planner_minutes(seconds):
    return floor(median(seconds) / 60 + .5)


def write_planner_defaults(path, durations):
    labels = {"SMALL_CAL": "Small cal", "BIG_CAL": "Big cal", "SAMPLE": "Sample"}
    if not all(durations.get(label) for label in labels.values()):
        print("Keeping the existing planner defaults because one or more entry types have no timing observations.")
        return
    lines = ["package de.messplan.app;", "",
             "// Generated by tools/build_timing_profiles.py from reconciled instrument runs.",
             "final class PlannerDurationDefaults {", "    private PlannerDurationDefaults() {}", ""]
    lines.extend(f"    static final int {key}_MINUTES = {planner_minutes(durations[label])};"
                 for key, label in labels.items())
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join([*lines, "}", ""]), encoding="utf-8", newline="\n")


def aggregate(samples: list[Window], basis: str) -> Profile:
    typical = quantile([sample.typical for sample in samples], .5)
    # The historical spread and the uncertain position within the highlighted command are separate.
    low = quantile([sample.low for sample in samples], .05)
    high = quantile([sample.high for sample in samples], .95)
    padding = 3 if len(samples) >= 3 else max(30, round(typical * .10))
    return Profile(Window(max(0, min(low, typical) - padding), typical, max(high, typical) + padding), len(samples), basis)


def family(file: str) -> str | None:
    if CALIBRATION.fullmatch(file):
        return "small calibration" if file.endswith("small.s54") else "large calibration"
    if file in {"sample-water.s54", "sample-water-evening.s54", "sample-air-evening.s54"}:
        return "sample water and air"
    return None


def transfer_lines(scripts) -> dict[tuple[str, int], list[tuple[str, int]]]:
    groups = defaultdict(list)
    for file, commands in scripts.items():
        kind = family(file)
        if kind is None:
            continue
        suffix = b""
        for command in reversed(commands):
            code = command.code
            if kind.endswith("calibration") and re.fullmatch(r"run_script\(stdinfo_\d+(?:small|big)\.s54\)", code):
                # The standard number selects sample metadata. These scripts have no timed waits.
                code = "run_script(calibration_metadata)"
            suffix = hashlib.sha256(code.encode() + b"\x00" + suffix).digest()
            groups[kind, suffix].append((file, command.line))
    result = {}
    for locations in groups.values():
        if len(locations) > 1:
            for location in locations:
                result[location] = [other for other in locations if other[0] != location[0]]
    return result


def build_profiles(runs: list[Run], scripts, transferable):
    samples = defaultdict(list)
    children = defaultdict(set)
    for run in runs:
        for (observed, launch, line, occurrence), window in run.tracks.items():
            samples[run.root, observed, launch, line, occurrence].append(window)
            if launch:
                children[run.root, launch].add((observed, line, occurrence))

    profiles = {}
    repeated = {key[:4] for key in samples if key[4] > 1}
    for key, values in samples.items():
        if key[4] == 0 or key[:4] in repeated:
            profiles[key] = aggregate(values, "direct")

    for (root, line), donors in transferable.items():
        root_key = (root, root, 0, line, 0)
        basis = "calibration-family" if CALIBRATION.fullmatch(root) else "equivalent-suffix"
        own = samples.get(root_key, [])
        if not own:
            related = [sample for file, source in donors for sample in samples.get((file, file, 0, source, 0), [])]
            if related:
                profiles[root_key] = aggregate(own + related, basis)

        targets = {target for command in scripts[root] if command.line == line and command.name in {
            "run_script", "rga_check_signal"
        } for target in command.args if target.endswith(".s54")}
        if not targets:
            continue
        related_children = defaultdict(list)
        for file, source in donors:
            for child, child_line, occurrence in children.get((file, source), ()):
                if child in targets:
                    related_children[child, child_line, occurrence].extend(
                        samples[file, child, source, child_line, occurrence]
                    )
        for (child, child_line, occurrence), related in related_children.items():
            child_key = (root, child, line, child_line, occurrence)
            own = samples.get(child_key, [])
            if not own and (occurrence == 0 or child_key[:4] in repeated or occurrence > 1):
                profiles[child_key] = aggregate(own + related, basis)
    return profiles


def calibration_marker_start(commands, marker):
    before = commands[:marker.boundary]
    if marker.name == "kf":
        if len(before) >= 2 and before[-2].code == "valve_open(8)" and before[-1].wait > 0:
            return marker.boundary - 2
        return None
    stages = {
        gas: [i for i, cmd in enumerate(before) if cmd.name == "rga_check_signal" and
              cmd.args[-2:] == ("nosplit.s54", f"split{gas}.s54")]
        for gas in ("he", "ne")
    }
    if len(stages["he"]) != 1 or len(stages["ne"]) != 1:
        return None
    he, ne = stages["he"][0], stages["ne"][0]
    helium = {cmd.code for cmd in before[he + 1:ne]}
    neon = {cmd.code for cmd in before[ne + 1:]}
    helium_joins = {"stop_and_wait(split)", "stop_and_wait(fhe_done)", "stop_and_wait(msr_he)"}
    neon_joins = {"stop_and_wait(split)", "stop_and_wait(fne)", "stop_and_wait(msr_ne)"}
    if not helium_joins <= helium or not neon_joins <= neon:
        return None
    return max(i for i, cmd in enumerate(before) if i > ne and cmd.code in neon_joins) + 1


def marker_code(command, traces):
    if command.name == "run_script" and re.fullmatch(r"stdinfo_\d+(?:small|big)\.s54", command.args[0]):
        metadata = traces.get(command.args[0])
        if metadata is not None and all(cmd.name in {"log_mm5400", "log_mm5400_message", "close_script"}
                                        for cmd in metadata.commands):
            return "run_script(calibration_metadata)"
    return command.code


def calibration_marker_intervals(traces, markers, positions):
    intervals = {}
    for root, descriptors in markers.items():
        if not CALIBRATION.fullmatch(root):
            continue
        commands = traces[root].commands
        for marker in descriptors.values():
            start = calibration_marker_start(commands, marker)
            if start is None:
                continue
            tail = commands[start:marker.boundary]
            codes = tuple(marker_code(cmd, traces) for cmd in tail)
            repeated = Counter(cmd.line for cmd in tail)
            for ordinal, command in enumerate(tail):
                location = (root, root, 0, command.line, 0)
                prior = positions.get(location)
                if repeated[command.line] == 1 and prior is not None and prior.basis in {"direct", "calibration-family"}:
                    intervals[location + (marker.name, marker.line)] = (family(root), marker.name, marker.anchor, codes[ordinal:])
    return intervals


def build_marker_profiles(runs, traces, markers, positions, *, include_children=True):
    results = {}
    intervals = calibration_marker_intervals(traces, markers, positions)
    calibration_samples = defaultdict(list)
    by_root = defaultdict(list)
    for run in runs:
        if run.markers:
            by_root[run.root].append(run)
    for root, group in by_root.items():
        paired = defaultdict(list)
        for run in group:
            for (line, occurrence), remaining in run.marker_tracks.items():
                location = (root, root, 0, line, occurrence)
                if occurrence and location not in positions:
                    continue
                for name, point in run.markers.items():
                    if line < point.marker.line:
                        paired[location + (name, point.marker.line)].append(max(0, remaining - point.remaining))
            if not include_children:
                continue
            for (observed, launch, line, occurrence), window in run.tracks.items():
                location = (root, observed, launch, line, occurrence)
                if not launch or location not in positions:
                    continue
                for name, point in run.markers.items():
                    if launch < point.marker.line:
                        paired[location + (name, point.marker.line)].append(window.typical - point.remaining)
        for key, values in paired.items():
            results[key] = MarkerProfile(quantile(values, .5), len(values))
            if key in intervals:
                calibration_samples[intervals[key]].extend(values)
    for key, interval in intervals.items():
        values = calibration_samples.get(interval)
        if key not in results and values:
            results[key] = MarkerProfile(quantile(values, .5), len(values), transferred=True)
    # A transfer requires the same named boundary and identical instructions up to it, including earlier gas handling.
    equivalents = defaultdict(list)
    for root, found in markers.items():
        group = family(root)
        if group is None:
            continue
        for name, marker in found.items():
            prefix = traces[root].commands[:marker.boundary]
            codes = tuple(marker_code(cmd, traces) if group.endswith("calibration") else cmd.code for cmd in prefix)
            equivalents[group, name, codes, marker.anchor].append((root, marker, prefix))
    direct = {key: value for key, value in results.items() if not value.transferred}
    for contexts in equivalents.values():
        if len(contexts) < 2:
            continue
        for ordinal, visit in enumerate(zip(*(prefix for _, _, prefix in contexts))):
            candidates = []
            for (root, marker, _), source in zip(contexts, visit):
                key = (root, root, 0, source.line, 0, marker.name, marker.line)
                if key in direct:
                    candidates.append(direct[key])
            if not candidates:
                continue
            best = max(candidates, key=lambda fit: fit.count)
            for (root, marker, _), source in zip(contexts, visit):
                key = (root, root, 0, source.line, 0, marker.name, marker.line)
                if key not in results and len({cmd.line for cmd in traces[root].commands[:ordinal + 1]}) == ordinal + 1:
                    results[key] = MarkerProfile(best.seconds, best.count, transferred=True)
    return results


def score_markers(profiles, runs):
    metrics = defaultdict(list)
    coverage = Counter()
    for run in runs:
        for name, point in run.markers.items():
            for label, (line, wall_time) in point.observations.items():
                key = (run.root, run.root, 0, line, 0, name, point.marker.line)
                coverage[name, label] += 1
                fit = profiles.get(key)
                if fit is not None:
                    metrics[name, label].append(abs(fit.seconds - wall_time))
    return metrics, coverage


def summarize_seconds(values, pad=2) -> Window:
    return Window(max(0, quantile(values, .05) - pad), quantile(values, .5), quantile(values, .95) + pad)


def split_range(values: list[int]) -> Window:
    pad = max(15, round(quantile(values, .5) * .05)) if len(values) < 3 else 2
    return summarize_seconds(values, pad)


def stage_horizon(run: Run, gas: str) -> int:
    # He ends at the next gas decision. Its effect excludes the later Ne split choice.
    if gas == "he":
        return run.stages["ne"].seconds - run.stages["he"].seconds
    return run.midrun[run.stages["ne"].gate]


def split_statistics(runs: list[Run]):
    stages = defaultdict(list)
    for run in runs:
        for gas, stage in run.stages.items():
            stages[run.root, gas].append((stage, stage_horizon(run, gas)))
    results = defaultdict(list)
    gross = defaultdict(list)
    slack = defaultdict(list)
    for (root, gas), observations in stages.items():
        baseline = [span for stage, span in observations if stage.count == 0]
        if not baseline:
            baseline = [span for (other, kind), values in stages.items() if kind == gas and family(other) == family(root)
                        for stage, span in values if stage.count == 0]
        center = quantile(baseline, .5) if baseline else None
        detected_slack = defaultdict(list)
        for stage, span in observations:
            gross[gas].extend(stage.cycles)
            if stage.count == 0:
                results[root, gas, 0].append(0)
                results["*", gas, 0].append(0)
            elif center is not None:
                # Subtract a matched baseline through the point where later measurement work has caught up.
                extra = max(0, span - center)
                results[root, gas, stage.count].append(extra)
                results["*", gas, stage.count].append(extra)
                detected_slack[stage.count].append((extra, max(0, sum(stage.cycles) - extra)))
        ordinary_spread = max(30, quantile(baseline, .90) - quantile(baseline, .10)) if baseline else 30
        for count, values in sorted(detected_slack.items(), reverse=True):
            if quantile([extra for extra, _ in values], .5) > ordinary_spread:
                slack[root, gas].extend(seconds for _, seconds in values)
                break
    return results, gross, slack


def profile_values(window: Window, count: int) -> tuple[int, int, int, int]:
    return window.typical, window.low, window.high, count


def write_profiles(path, scripts, sources, runs, transferable, traces, markers):
    profiles = build_profiles(runs, scripts, transferable)
    milestones = build_marker_profiles(runs, traces, markers, profiles)
    extra, gross, slack = split_statistics(runs)
    rows = [("GLASKUGEL-HISTORY", 1), ("C", catalog_digest(sources))]
    rows.extend(("P", *key, *profile_values(profile.window, profile.count), profile.basis)
                for key, profile in sorted(profiles.items()))
    rows.extend(("S", *key, *profile_values(Window(0, 0, 0) if key[-1] == 0 else split_range(values), len(values)))
                for key, values in sorted(extra.items()))
    rows.extend(("G", gas, *profile_values(summarize_seconds(values), len(values))) for gas, values in sorted(gross.items()) if values)
    rows.extend(("A", *key, *profile_values(split_range(values), len(values))) for key, values in sorted(slack.items()))
    rows.extend(("M", *key, profile.seconds) for key, profile in sorted(milestones.items()))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join("\t".join(map(str, row)) + "\n" for row in rows), encoding="utf-8", newline="\n")
    return profiles, milestones


def score(profiles, runs: list[Run], scripts, train: list[Run]):
    whole, midrun = defaultdict(list), defaultdict(list)
    coverage = Counter()
    for run in runs:
        group = "Split" if run.split else "No split"
        population = "Calibration" if CALIBRATION.fullmatch(run.root) else {
            "sample-water-evening.s54": "Water evening",
            "sample-air-evening.s54": "Air evening",
        }.get(run.root, "Line blank")
        entry = scripts[run.root][0].line
        first = profiles.get((run.root, run.root, 0, entry, 0))
        coverage["whole available" if first else "whole unavailable"] += 1
        if first:
            whole[group].append((first.window, run.duration))
            whole["All"].append((first.window, run.duration))
            whole[population].append((first.window, run.duration))
        for current, actual in run.midrun.items():
            estimate = profiles.get((run.root, run.root, 0, current, 0))
            coverage["midrun available" if estimate else "midrun unavailable"] += 1
            if estimate:
                midrun[group].append((estimate.window, actual))
                midrun["All"].append((estimate.window, actual))
                midrun[population].append((estimate.window, actual))
    # Stage-replay validation isolates split cost from waiting for the operator at the start of a sample.
    split_stage = defaultdict(list)
    extra, _, _ = split_statistics(train)
    baseline = defaultdict(list)
    for run in train:
        for gas, stage in run.stages.items():
            if stage.count == 0:
                baseline[run.root, gas].append(stage_horizon(run, gas))
    for run in runs:
        for gas, stage in run.stages.items():
            reference = baseline.get((run.root, gas), [])
            if not reference:
                reference = [span for (root, kind), spans in baseline.items() if kind == gas and family(root) == family(run.root)
                             for span in spans]
            delay = extra.get((run.root, gas, stage.count), [])
            if not delay and stage.count > 0:
                delay = extra.get(("*", gas, stage.count), [])
            if not reference or not delay:
                continue
            typical = quantile(reference, .5) + quantile(delay, .5)
            width = Window(max(0, quantile(reference, .05) + quantile(delay, .05) - 5), typical,
                           quantile(reference, .95) + quantile(delay, .95) + 5)
            actual = stage_horizon(run, gas)
            split_stage["Split" if stage.count else "No split"].append((width, actual))
            split_stage["All"].append((width, actual))
    return whole, midrun, split_stage, coverage


def water_split_backtest(runs, scripts, transferable):
    whole, midrun, stages = [], [], []
    for index, run in enumerate(runs):
        if run.root != "sample-water-evening.s54" or not run.split or index < 5:
            continue
        past = [prior for prior in runs[:index] if prior.start < run.start]
        profiles = {}
        for line in {scripts[run.root][0].line, *run.midrun}:
            key = (run.root, 0, line, 0)
            direct = [prior.tracks[key] for prior in past if prior.root == run.root and key in prior.tracks]
            if direct:
                profiles[(run.root,) + key] = aggregate(direct, "direct")
                continue
            donors = dict(transferable.get((run.root, line), ()))
            related = []
            for prior in past:
                if prior.root in donors:
                    borrowed = prior.tracks.get((prior.root, 0, donors[prior.root], 0))
                    if borrowed:
                        related.append(borrowed)
            if related:
                profiles[(run.root,) + key] = aggregate(related, "equivalent-suffix")
        whole_fit, midrun_fit, stages_fit, _ = score(profiles, [run], scripts, past)
        whole.extend(whole_fit["Split"])
        midrun.extend(midrun_fit["Split"])
        stages.extend(stages_fit["Split"])
    return whole, midrun, stages


def metric_row(section, label, values):
    if not values:
        return f"| {section} | {label} | 0 | — | — | — |"
    errors = [abs(window.typical - actual) for window, actual in values]
    inside = sum(window.low <= actual <= window.high for window, actual in values)
    return (f"| {section} | {label} | {len(values)} | {quantile(errors, .5)} s | "
            f"{quantile(errors, .9)} s | {inside}/{len(values)} ({inside / len(values):.1%}) |")


def milestone_report(runs, profiles, scores):
    metrics, coverage = scores
    evidence = Counter((name, point.marker.anchor) for run in runs for name, point in run.markers.items())
    text = [
        "## KF and turbo milestones", "",
        "Each estimate takes the median of paired offsets from the highlighted command to the milestone within the same historical run. "
        "The marker is the entry boundary of the next active instruction. KF uses the logged trap valve entry in calibrations and blanks, "
        "or the PGF script launch directly after the final inlet valve closes in samples. Turbo uses the logged valve 6 close plus the short valve dispatch measured elsewhere in that run. "
        "Its estimate excludes the following `stop_and_wait(msr_X)` duration. The turbo endpoint remains a reconstruction. "
        "Child offsets can be negative when the parent has already passed the marker. Transfers require equivalent instructions through the same marker. "
        "For calibration positions with an existing finish profile, KF transfer starts at the valve opening or fixed trapping wait, and turbo transfer starts after both split and measurement joins. These transfers pool paired offsets across runs with the same pipette size and equivalent remaining instructions.",
        "", "| Marker | Reconstructed from | Accepted runs |", "| --- | --- | ---: |",
    ]
    for (name, anchor), count in sorted(evidence.items()):
        text.append(f"| {name.upper()} | {anchor} | {count} |")
    text.extend([
        "", "Held-out offsets are scored at a known event timestamp. On a blocking instruction the photo model includes the time spent on that command, so the error at the logged exit can include this phase difference.",
        "", "| Marker | Held-out observation | Scored / eligible | Median absolute error | 90th-percentile absolute error |",
        "| --- | --- | ---: | ---: | ---: |",
    ])
    for (name, label), count in sorted(coverage.items()):
        errors = metrics.get((name, label), ())
        statistics = f"{quantile(errors, .5)} s | {quantile(errors, .9)} s" if errors else "— | —"
        text.append(f"| {name.upper()} | {label} | {len(errors)}/{count} | {statistics} |")
    text.extend(["", "| Example | KF offset | Turbo offset |", "| --- | ---: | ---: |"])
    for root, line in (("cal2small.s54", 9), ("cal5small.s54", 336), ("cal7big.s54", 74), ("cal7big.s54", 336),
                       ("sample-water-evening.s54", 9)):
        values = {key[5]: f"{profile.seconds:,} s" for key, profile in profiles.items() if key[:5] == (root, root, 0, line, 0)}
        for key in profiles:
            if key[0] == root and key[6] <= line:
                values.setdefault(key[5], "Reached by source order")
        text.append(f"| `{root}:{line}` | {values.get('kf', '—')} | {values.get('turbo', '—')} |")
    transfers = sum(profile.transferred for profile in profiles.values())
    text.extend(["", f"The asset adds {len(profiles):,} milestone positions, including {transfers:,} equivalent-instruction transfers.", ""])
    return text


def write_report(path, runs, excluded, invalid, counts, profiles, held_out, training, scores, water_replay,
                 asset, plot_audit, archive_scripts, milestones, milestone_scores, planner):
    whole, midrun, stages, coverage = scores
    direct_counts = Counter(run.root for run in runs)
    kinds = Counter((run.root, run.stages["he"].count, run.stages["ne"].count) for run in runs)
    ratios = [verified / total for verified, total in (run.aligned for run in runs)]
    records = sum(run.missing_plots for run in runs)
    split_water = sum(run.root == "sample-water-evening.s54" and run.split for run in runs)
    heldout_split_water = sum(run.root == "sample-water-evening.s54" and run.split for run in held_out)
    accepted_labels = Counter(run.name.partition("_")[0] for run in runs)
    reused_labels = sum(count > 1 for count in accepted_labels.values())
    text = [
        "# Historical timing validation", "",
        f"The source export contained {counts['.log']} LOG, {counts['.dat']:,} DAT and {counts['.emf']:,} EMF files. "
        f"{len(runs)} runs had matching sample identities, seven expected DAT measurement stages and a terminal LOG cleanup trace. "
        f"{len(runs) - records} runs had all 14 expected vector plots. Runs missing one plot retained its corresponding LOG scan closure ({records} total).",
        "",
        f"The lowest match rate for recognized parent LOG commands with action and argument checks was {min(ratios):.1%}. "
        "Alignment permits small line shifts when edits change the published line numbers. "
        "DAT headers establish the calendar date and measurement identity. Binary EMF isotope labels and filename timestamps corroborate the corresponding LOG scan events. "
        f"Separate runs can reuse a sample label when their measurement numbers are distinct. Accepted reused labels totaled {reused_labels}.",
        "",
        f"{archive_scripts[0]} of the {archive_scripts[1]} script copies in the archive have the same executable commands as the packaged versions.",
        "", "## Finish time and photo timing", "",
        "The endpoint is reconstructed from the final `valves_start.s54` cleanup, its logged `open26.s54` launch immediately before the `valves_start` signal, and the final five-second parent wait. Whole-run evaluation starts at the first LOG action. The reconstruction adds rounding slack and models the time within the photographed command. Unlogged intervals are constrained by logged entry or exit events and the intervening fixed waits. Validation uses the reconstructed endpoint and timestamped commands.",
        "", "## Planner durations", "",
        "Each accepted run has equal weight. Planner defaults use the median rounded to the nearest minute. "
        "Calibrations and lineblanks span the first logged action through reconstructed cleanup. "
        "For Sample, the planner adds the duration to Open. The first logged inlet valve opening after the manual-open prompt approximates this time. "
        "The whole sample script also includes preparation and time spent waiting for the operator. Recorded split runs are included.", "",
        "| Entry | Runs | Median (min) | 5th–95th percentiles (s) |",
        "| --- | ---: | ---: | ---: |",
        *(f"| {label} | {len(values)} | {planner_minutes(values)} | {quantile(values, .05):,}–{quantile(values, .95):,} |"
          for label, values in sorted(planner.items())),
        "", "## Chronological holdout", "",
        f"The first {len(training)} accepted runs trained the holdout model. The latest {len(held_out)} runs, beginning {held_out[0].start:%Y-%m-%d %H:%M:%S}, were held out entirely. "
        "Mid-run observations cover helium and neon split decisions and post-join anchors, the CKX cryostat wait exit, and sample-type switches for helium, neon and argon. Observations from the same run share an endpoint. Split stage replay uses the actual gas count only for that separate, conditional validation.",
        "",
        f"Whole-run profiles covered {coverage['whole available']} of {len(held_out)} runs. "
        f"Mid-run profiles covered {coverage['midrun available']} of {coverage['midrun available'] + coverage['midrun unavailable']} anchors.",
        "",
        "| Evaluation | Group | Scored | Median absolute error | 90th-percentile absolute error | Covered by range |",
        "| --- | --- | ---: | ---: | ---: | ---: |",
    ]
    for section, metrics in (("Whole run", whole), ("Mid-run", midrun), ("Conditional split stage", stages)):
        text.extend(metric_row(section, label, metrics[label]) for label in ("All", "No split", "Split"))
        if section != "Conditional split stage":
            text.extend(metric_row(section, label, metrics[label]) for label in ("Calibration", "Line blank", "Water evening", "Air evening"))
    text.extend([
        "", f"The final holdout contains {heldout_split_water} of the {split_water} accepted water runs with splits. "
        "The separate replay evaluates the water split runs against earlier data only. A conditioned split stage was scored only when an earlier example of that count was available.", "",
        "| Evaluation | Group | Scored | Median absolute error | 90th-percentile absolute error | Covered by range |",
        "| --- | --- | ---: | ---: | ---: | ---: |",
    ])
    text.extend(metric_row(section, "Water split replay", values) for section, values in
                zip(("Whole run", "Mid-run", "Conditional split stage"), water_replay))
    text.extend([
        "", "## Coverage and exclusions", "",
        "| Script | Accepted runs | Observed He, Ne split counts (frequency) |",
        "| --- | ---: | --- |",
    ])
    for root, count in sorted(direct_counts.items()):
        patterns = ", ".join(f"{he}, {ne} ({frequency})" for (script, he, ne), frequency in sorted(kinds.items()) if script == root)
        text.append(f"| `{root}` | {count} | {patterns} |")
    air_total = direct_counts["sample-air-evening.s54"]
    air_holdout = sum(run.root == "sample-air-evening.s54" for run in held_out)
    text.extend(["", "The asset is regenerated from all accepted runs after holdout scoring. Calibration profiles can use timing-equivalent remaining commands from standards with the same pipette size. Day-water profiles require an equivalent suffix and are labelled accordingly. "
                 f"Air-evening has {air_total} historical runs, {air_holdout} in the final holdout. Its evidence is sparse. Operator stretches and unmapped revision spans can reduce profile coverage or widen ranges."])
    zone, residuals = plot_audit
    if residuals:
        verified_times = sum(value <= 2 for value in residuals)
        text.extend(["", f"File modification audit only. {verified_times:,}/{len(residuals):,} EMF files matched their filename timestamps within two seconds under {zone}, with a maximum difference of {max(residuals):.2f} s. Copy metadata did not affect run inclusion or timing."])
    extra, gross, _ = split_statistics(runs)
    text.extend([
        "", "## Net effect of a split", "",
        "Each split span starts at the parent RGA branch choice. Helium is compared through the following neon decision to isolate its delay from a later neon split. Neon is compared through the modeled finish to allow for overlap after the initial measurement join. The model subtracts a zero-split baseline for the same script and can borrow one from its timing-equivalent calibration family when needed. Gross loop duration is measured between RGA decisions. A small observed delay can be within normal zero-split variation. Projections use the largest count with a detectable net delay to estimate how much split work overlapped other activities.",
        "", "| Script | Gas | Count | Net extra time (median) | Matching runs |",
        "| --- | --- | ---: | ---: | ---: |",
    ])
    for (root, gas, count), values in sorted(extra.items()):
        if root != "*" and count:
            text.append(f"| `{root}` | {gas.title()} | {count} | {quantile(values, .5)} s | {len(values)} |")
    text.extend(["", "Gross cycle medians were " + " and ".join(
        f"{quantile(values, .5)} s for {gas.title()} ({len(values)} cycles)" for gas, values in sorted(gross.items()) if values
    ) + "."])
    if excluded:
        text.extend(["", "### Excluded LOG records", "", f"{sum(excluded.values())} records were excluded.", ""])
        text.extend(f"- {cause[:1].upper() + cause[1:]} ({count})." for cause, count in sorted(excluded.items()))
    if invalid:
        text.extend(["", "### Invalid input files", ""])
        for issue, count in sorted(invalid.items()):
            suffix, detail = issue.split(": ", 1)
            text.append(f"- {suffix.lstrip('.').upper()} files with {detail} ({count}).")
    example = profiles.get(("cal5small.s54", "cal5small.s54", 0, 336, 0))
    if example:
        exits = [run.midrun[336] for run in runs if run.root == "cal5small.s54" and 336 in run.midrun]
        basis = "with direct observations" if example.basis == "direct" else "from equivalent calibration instructions"
        text.extend(["", "## Supplied photo position", "", f"`cal5small.s54` line 336 has a typical remaining time of {example.window.typical:,} s and a modeled range of {example.window.low:,}–{example.window.high:,} s from {example.count} {'run' if example.count == 1 else 'runs'} {basis}. Its script-only lower bound is 3,146 s."])
        if exits:
            text[-1] += f" The median logged cryostat exit was {quantile(exits, .50):,} s before the modeled finish."
    text.extend(["", *milestone_report(runs, milestones, milestone_scores)])
    text.extend([f"The shipped UTF-8 TSV contains {len(profiles):,} finish profiles, milestone offsets, and aggregate split statistics ({asset.stat().st_size:,} bytes). It omits sample IDs, raw LOG entries, readings and plots.", ""])
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(text), encoding="utf-8", newline="\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--outputs", type=Path, default=ROOT / "FULL OUTPUTS")
    parser.add_argument("--scripts", type=Path, default=ROOT / "app" / "src" / "main" / "assets" / "scripts")
    parser.add_argument("--asset", type=Path, default=ROOT / "app" / "src" / "main" / "assets" / "timing-profiles.tsv")
    parser.add_argument("--report", type=Path, default=ROOT / "tools" / "historical-validation.md")
    parser.add_argument("--planner-defaults", type=Path, default=ROOT / "app/src/main/java/de/messplan/app/PlannerDurationDefaults.java")
    args = parser.parse_args()
    scripts = read_scripts(args.scripts)
    traces = {file: Trace(expand(commands)) for file, commands in scripts.items()}
    markers = find_markers(args.scripts, traces)
    copies = read_scripts(args.outputs)
    matching_copies = sum([c.code for c in commands] == [c.code for c in scripts.get(file, ())]
                          for file, commands in copies.items())
    measurements, plots, invalid = assay_exports(args.outputs)
    counts = Counter(p.suffix.lower() for p in args.outputs.iterdir() if p.is_file())
    runs, excluded = [], Counter()
    for path in sorted(p for p in args.outputs.iterdir() if p.suffix.lower() == ".log"):
        try:
            runs.append(read_run(path, traces, measurements, plots, markers))
        except ValueError as exc:
            excluded[str(exc)] += 1
    measurement_counts = Counter(number for run in runs for number in run.measurements)
    reconciled = [run for run in runs if all(measurement_counts[number] == 1 for number in run.measurements)]
    if len(reconciled) < len(runs):
        excluded["overlapping measurement numbers across LOG records"] += len(runs) - len(reconciled)
        runs = reconciled
    runs.sort(key=lambda run: (run.start, run.name))
    if len(runs) < 5:
        parser.error("At least five complete, reconciled runs are required.")
    holdout_count = ceil(len(runs) * VALIDATION_FRACTION)
    cutoff = runs[-holdout_count].start
    training = [run for run in runs if run.start < cutoff]
    held_out = [run for run in runs if run.start >= cutoff]
    transferable = transfer_lines(scripts)
    fitted = build_profiles(training, scripts, transferable)
    scores = score(fitted, held_out, scripts, training)
    marker_scores = score_markers(build_marker_profiles(training, traces, markers, fitted, include_children=False), held_out)
    water_replay = water_split_backtest(runs, scripts, transferable)
    profiles, milestones = write_profiles(args.asset, scripts, args.scripts, runs, transferable, traces, markers)
    planner = planner_durations(runs)
    write_planner_defaults(args.planner_defaults, planner)
    write_report(args.report, runs, excluded, invalid, counts, profiles, held_out, training, scores, water_replay, args.asset,
                 plot_modification_audit(args.outputs), (matching_copies, len(copies)), milestones, marker_scores, planner)
    print(f"Accepted {len(runs)} runs, held out {len(held_out)}, wrote {len(profiles):,} finish and "
          f"{len(milestones):,} milestone profiles to {args.asset}.")


if __name__ == "__main__":
    main()
