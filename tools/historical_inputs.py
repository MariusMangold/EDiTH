"""Read and reconcile instrument script, LOG, DAT, and EMF exports."""

from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
from datetime import datetime, timedelta
import hashlib
from pathlib import Path
import re
import struct
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError


COMMAND = re.compile(r"^([A-Za-z_]\w*)\s*\((.*)\)")
RECORD = re.compile(r"^([A-Za-z][A-Za-z_0-9]*) --\s+(\d\d:\d\d:\d\d) -- ", re.M)
LOCATION = re.compile(r"\s*-- line (\d+) -- ([^\r\n]+?\.s54)\s*\Z", re.I)
DATA_FILE = re.compile(r"^(\d+)--(.+)--([a-z]+)\.dat$", re.I)
PLOT_FILE = re.compile(r"^(\d+)--(.+)--([a-z]+)_scanplot_(\d{12})\.emf$", re.I)
READING = re.compile(r"^(PEAK|ZERO)\s+([a-z0-9.\-/]+)\s+\S+\s+([\d.,-]+)\s*$", re.I | re.M)
ISOTOPE = {
    "he": ("he3", "he4"), "ne": ("ne20", "ne22"),
    "kx": ("xe132", "kr84"), "ar": ("ar36", "ar40"),
}
SCAN_ISOTOPE = {
    "msr_he3_peaksearch.s54": "he3", "msr_he4_peaksearch.s54": "he4",
    "msr_ne20_peaksearch.s54": "ne20", "msr_ne22_peaksearch.s54": "ne22",
    "msr_xe132_peaksearch.s54": "xe132", "msr_kr84_peaksearch.s54": "kr84",
    "msr_ar36_peaksearch.s54": "ar36", "msr_ar40_peaksearch.s54": "ar40",
}


def read_export(path: Path) -> str:
    data = path.read_bytes()
    try:
        text = data.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = data.decode("cp1252", errors="replace")
    return text.replace("\r\n", "\n").replace("\r", "\n")


def normalized(text: str) -> str:
    return re.sub(r"[\t\n\v\f\r ]+", "", text.lower())


def numeric(text: str) -> str:
    try:
        return str(float(text.replace(",", ".")))
    except ValueError:
        return normalized(text)


def catalog_digest(source_dir: Path) -> str:
    digest = hashlib.sha256()
    paths = sorted((p for p in source_dir.iterdir() if p.suffix.lower() == ".s54"), key=lambda p: p.name.lower())
    for path in paths:
        digest.update((path.name.lower() + "\n").encode())
        for line, raw in enumerate(read_export(path).split("\n"), 1):
            code = normalized(raw.split("//", 1)[0])
            if code:
                digest.update(f"{line}\t{code}\n".encode())
        digest.update(b"\n")
    return digest.hexdigest()


@dataclass(frozen=True)
class Command:
    line: int
    name: str
    args: tuple[str, ...]
    code: str

    @property
    def wait(self) -> int:
        return int(self.args[0]) if self.name == "wait" and self.args[0].isdigit() else 0

    @property
    def signatures(self) -> tuple[tuple[str, ...], ...]:
        if self.name == "rga_check_signal" and len(self.args) == 5:
            return tuple((self.name, target, numeric(self.args[1])) for target in self.args[3:])
        if self.name in {"cryo_wait", "cryo_setpoint", "wait_for_komparator", "valve_open", "valve_close", "pip"}:
            return ((self.name, *(numeric(arg) for arg in self.args)),)
        if self.name in {"open_plot", "close_plot"}:
            return ((self.name, self.args[0]),)
        if self.name in {
            "run_script", "sample_type", "masslynx_set_strobe", "masslynx_load_tunefile",
            "masslynx_read_signal_vs_time", "masslynx_read_signal_vs_mass", "find_single_peak",
            "he_dilution", "ne_dilution",
        }:
            return ((self.name, *self.args),)
        return ((self.name,),)


def read_scripts(source_dir: Path) -> dict[str, tuple[Command, ...]]:
    scripts = {}
    for path in sorted(source_dir.iterdir()):
        if path.suffix.lower() != ".s54":
            continue
        commands = []
        for index, line in enumerate(read_export(path).split("\n"), 1):
            code = normalized(line.split("//", 1)[0])
            match = COMMAND.match(code.split(")->", 1)[0] + (")" if ")->" in code else ""))
            if match:
                commands.append(Command(index, match[1], tuple(match[2].split(";")), code))
        scripts[path.name.lower()] = tuple(commands)
    return scripts


def expand(commands: tuple[Command, ...]) -> list[Command]:
    """Keep the physical source line on each iteration in execution order."""
    stack: list[tuple[Command | None, list[Command]]] = [(None, [])]
    for command in commands:
        if command.name == "repeat":
            stack.append((command, []))
        elif command.name == "repeat_end":
            if len(stack) < 2:
                raise ValueError("unmatched repeat")
            start, body = stack.pop()
            assert start is not None
            count = int(start.args[0])
            if (len(body) + 2) * count > 100_000:
                raise ValueError("repeat expansion exceeds limit")
            stack[-1][1].extend([start, *body, command] * count)
        else:
            stack[-1][1].append(command)
    if len(stack) != 1:
        raise ValueError("unclosed repeat")
    return stack[0][1]


@dataclass(frozen=True)
class Event:
    index: int
    seconds: int
    script: str
    line: int
    message: str
    signature: tuple[str, ...] | None
    phase: str

    @property
    def target(self) -> str | None:
        if self.signature and self.signature[0] in {"run_script", "rga_check_signal"}:
            return self.signature[1]
        return None

    @property
    def sample_number(self) -> int | None:
        match = re.fullmatch(r"sample number is (\d+)", self.message)
        return int(match[1]) if match else None


def log_signature(message: str) -> tuple[tuple[str, ...] | None, str]:
    entry, exit_ = "entry", "exit"
    if match := re.match(r"starting script:\s*(.+?\.s54)$", message):
        return ("run_script", match[1]), entry
    if match := re.match(r"check signal at mass ([\d.,]+), .*running script\s+(\S+\.s54)$", message):
        return ("rga_check_signal", match[2], numeric(match[1])), exit_
    if match := re.match(r"(open|close) valve (\d+)$", message):
        return ("valve_" + match[1], numeric(match[2])), entry
    if match := re.match(r"(?:cryo reached temp\s*\(\s*|setpoint\s+)(\d+)\s*;\s*([\d.]+)", message):
        is_wait = message.startswith("cryo")
        return (("cryo_wait" if is_wait else "cryo_setpoint"), numeric(match[1]), numeric(match[2])), (
            exit_ if is_wait else entry
        )
    if match := re.match(r"wait for komparator\s*\((\d+)\)", message):
        return ("wait_for_komparator", numeric(match[1])), entry
    if match := re.match(r"inlet of pip\s*=\s*(\d+)\s*;\s*(\d+)", message):
        return ("pip", numeric(match[1]), numeric(match[2])), entry
    if match := re.match(r"pip3 is (open|closed)", message):
        return ("pip3_open" if match[1] == "open" else "pip3_close",), entry
    if message == "reset counter of pip3 to 0":
        return ("reset_counter_pip3",), entry
    if match := re.match(r"(he|ne)-dilution is manually set to (\d+)", message):
        return (match[1] + "_dilution", match[2]), entry
    if match := re.match(r"sampletype is ([a-z0-9]+)", message):
        return ("sample_type", match[1]), entry
    if re.match(r"sample number is \d+", message):
        return ("sample_number",), entry
    if match := re.match(r"(opening|closing) plot \(([^;)]+)", message):
        return ("open_plot" if match[1] == "opening" else "close_plot", match[2]), entry
    if match := re.match(r"(masslynx_read_signal_vs_(?:mass|time)).*?string=\s*([^,]+),", message):
        return (match[1], *normalized(match[2]).split(";")), exit_
    if match := re.match(r"(masslynx_set_strobe|load_tunefile|find_single_peak)\(\s*([^)]*?)\s*\)", message):
        name = "masslynx_load_tunefile" if match[1] == "load_tunefile" else match[1]
        return (name, *normalized(match[2]).split(";")), exit_ if name == "find_single_peak" else entry
    if message.startswith("masslynx_set_magnet"):
        return ("masslynx_set_magnet",), entry
    if message.startswith("masslynx_finished"):
        return ("masslynx_finished",), exit_
    if message.startswith("settimezero"):
        return ("masslynx_set_time_zero",), entry
    return None, entry


def read_log(path: Path) -> list[Event]:
    text = read_export(path)
    records = list(RECORD.finditer(text))
    events = []
    previous = None
    day = 0
    for index, start in enumerate(records):
        hour, minute, second = map(int, start[2].split(":"))
        if hour > 23 or minute > 59 or second > 59:
            raise ValueError("invalid LOG clock")
        raw = 3600 * hour + 60 * minute + second
        if previous is not None and raw < previous:
            if previous - raw > 18 * 3600 and previous >= 18 * 3600 and raw < 6 * 3600:
                day += 86400
            else:
                raise ValueError("backwards clock")
        previous = raw
        end = records[index + 1].start() if index + 1 < len(records) else len(text)
        body = text[start.end():end].strip()
        location = LOCATION.search(body)
        if location:
            message = body[:location.start()].splitlines()[0].strip().lower()
            signature, phase = log_signature(message)
            events.append(Event(index, day + raw, location[2].strip().lower(), int(location[1]), message, signature, phase))
    if not events:
        raise ValueError("empty LOG")
    return events


@dataclass(frozen=True)
class Measurement:
    number: int
    sample: str
    stage: str
    stamp: datetime
    dilutions: tuple[int, int]
    last_read_seconds: float


def read_dat(path: Path) -> Measurement:
    name = DATA_FILE.fullmatch(path.name)
    if not name:
        raise ValueError("invalid DAT filename")
    number, sample, stage = int(name[1]), name[2].lower(), name[3].lower()
    text = read_export(path)
    header = dict((key.strip().lower(), value.strip()) for key, value in re.findall(r"^([^=\r\n]+)=([^\r\n]*)$", text, re.M))
    if (header.get("samplenumber"), header.get("sampleid", "").lower(), header.get("sampletype", "").lower()) != (
        str(number), sample, stage
    ):
        raise ValueError("DAT header mismatch")
    stamp = datetime.strptime(header["date"] + " " + header["time"], "%d.%m.%Y %H:%M:%S")
    readings = READING.findall(text)
    wanted = ISOTOPE[stage[-2:]]
    if not all(any(kind.lower() == "peak" and isotope.lower().startswith(element) for kind, isotope, _ in readings) for element in wanted):
        raise ValueError("missing DAT isotopes")
    if not any(kind.lower() == "zero" for kind, _, _ in readings):
        raise ValueError("missing DAT baseline")
    times = [float(duration.replace(",", ".")) for _, _, duration in readings]
    return Measurement(number, sample, stage, stamp, (int(header["he-dilution"]), int(header["ne-dilution"])), max(times))


def emf_text(data: bytes) -> list[str]:
    if len(data) < 88 or data[40:44] != b" EMF" or struct.unpack_from("<I", data, 48)[0] != len(data):
        raise ValueError("invalid EMF header")
    strings = []
    start = 0
    last_type = None
    while start < len(data):
        kind, size = struct.unpack_from("<II", data, start)
        if size < 8 or size % 4 or start + size > len(data):
            raise ValueError("invalid EMF record")
        if kind in (83, 84) and size >= 76:
            count, offset = struct.unpack_from("<II", data, start + 44)
            width = 2 if kind == 84 else 1
            if 0 < offset <= size and offset + width * count <= size:
                strings.append(data[start + offset:start + offset + count * width].decode(
                    "utf-16-le" if width == 2 else "cp1252", errors="replace"
                ).lower())
        start += size
        last_type = kind
    if last_type != 14:
        raise ValueError("EMF missing end record")
    return strings


@dataclass(frozen=True)
class Plot:
    number: int
    sample: str
    stage: str
    stamp: datetime
    isotope: str


def read_emf(path: Path) -> Plot:
    name = PLOT_FILE.fullmatch(path.name)
    if not name:
        raise ValueError("invalid EMF filename")
    stage = name[3].lower()
    stamp = datetime.strptime(name[4], "%d%m%y%H%M%S")
    labels = emf_text(path.read_bytes())
    isotopes = [isotope for isotope in ISOTOPE[stage[-2:]] if any(isotope in label for label in labels)]
    if len(isotopes) != 1:
        raise ValueError("ambiguous EMF isotope label")
    return Plot(int(name[1]), name[2].lower(), stage, stamp, isotopes[0])


def assay_exports(directory: Path):
    measurements, plots = {}, defaultdict(list)
    invalid = defaultdict(int)
    ambiguous_numbers = set()
    for path in sorted(directory.iterdir()):
        try:
            if path.suffix.lower() == ".dat":
                measurement = read_dat(path)
                if measurement.number in measurements or measurement.number in ambiguous_numbers:
                    measurements.pop(measurement.number, None)
                    ambiguous_numbers.add(measurement.number)
                    raise ValueError("duplicate DAT measurement")
                measurements[measurement.number] = measurement
            elif path.suffix.lower() == ".emf":
                plot = read_emf(path)
                plots[plot.number].append(plot)
        except (ValueError, KeyError, struct.error) as error:
            invalid[f"{path.suffix.lower()}: {error}"] += 1
    return measurements, plots, invalid


def plot_modification_audit(directory: Path) -> tuple[str, list[float]]:
    """Compare filename wall time with mtime without using copy metadata as an input constraint."""
    epoch = datetime(1970, 1, 1)
    try:
        zone = ZoneInfo("Europe/Berlin")
        label = "Europe/Berlin local time"
    except ZoneInfoNotFoundError:
        zone = None
        label = "the nearest of UTC+1 and UTC+2"
    residuals = []
    for path in directory.iterdir():
        match = PLOT_FILE.fullmatch(path.name)
        if match:
            try:
                stamp = datetime.strptime(match[4], "%d%m%y%H%M%S")
                modified = path.stat().st_mtime
                if zone is None:
                    candidates = [(stamp - epoch).total_seconds() - offset for offset in (3600, 7200)]
                else:
                    candidates = [stamp.replace(tzinfo=zone, fold=fold).timestamp() for fold in (0, 1)]
                residuals.append(min(abs(candidate - modified) for candidate in candidates))
            except (ValueError, OSError):
                continue
    return label, residuals


def associate_measurements(events: list[Event], measurements: dict[int, Measurement], plots: dict[int, list[Plot]], sample: int):
    numbers = [(event.sample_number, event) for event in events if event.sample_number is not None]
    if len(numbers) != 7 or len({number for number, _ in numbers}) != 7:
        raise ValueError("missing or extra LOG measurement numbers")
    first = measurements.get(numbers[0][0])
    if first is None:
        raise ValueError("missing matching DAT")
    first_event = numbers[0][1]
    midnight = first.stamp.replace(hour=0, minute=0, second=0)
    base = midnight - timedelta(days=first_event.seconds // 86400)
    if (first.stamp - (base + timedelta(seconds=first_event.seconds))).total_seconds() < -43200:
        base -= timedelta(days=1)
    outputs = []
    missing_plots = 0
    previous = None
    for index, (number, number_event) in enumerate(numbers):
        measurement = measurements.get(number)
        if measurement is None:
            raise ValueError("missing matching DAT")
        if not measurement.sample.startswith(f"{sample}_"):
            raise ValueError("sample identity mismatch between LOG and DAT")
        begin = number_event.index
        next_event = numbers[index + 1][1] if index + 1 < len(numbers) else None
        end = next_event.index if next_event else len(events) + events[-1].index
        type_event = next((e for e in events if begin < e.index < begin + 12 and e.script == number_event.script and
                           e.signature == ("sample_type", measurement.stage)), None)
        if type_event is None:
            raise ValueError("measurement type mismatch between LOG and DAT")
        stamp = base + timedelta(seconds=type_event.seconds)
        if abs((measurement.stamp - stamp).total_seconds()) > 60 or (previous and measurement.stamp < previous):
            raise ValueError("DAT wall time inconsistent with LOG")
        previous = measurement.stamp
        candidates = plots.get(number, [])
        wanted = ISOTOPE[measurement.stage[-2:]]
        present = {p.isotope for p in candidates}
        if not present <= set(wanted) or len(candidates) != len(present):
            raise ValueError("conflicting EMF isotope pair")
        missing_plots += len(wanted) - len(present)
        if missing_plots > 1:
            raise ValueError("multiple missing EMF exports")
        for isotope in wanted:
            if not any(begin < e.index < end and e.signature == ("close_plot", "scanplot") and
                       SCAN_ISOTOPE.get(e.script) == isotope for e in events):
                raise ValueError("missing LOG scan anchor")
        for plot in candidates:
            if plot.sample != measurement.sample or plot.stage != measurement.stage:
                raise ValueError("EMF identity mismatch")
            if plot.stamp < measurement.stamp or (next_event and plot.stamp > base + timedelta(seconds=next_event.seconds)):
                raise ValueError("EMF wall time outside measurement")
            if not any(
                begin < e.index < end and e.signature == ("close_plot", "scanplot") and
                SCAN_ISOTOPE.get(e.script) == plot.isotope and
                abs((plot.stamp - (base + timedelta(seconds=e.seconds))).total_seconds()) <= 35
                for e in events
            ):
                raise ValueError("EMF has no matching LOG scan anchor")
        if next_event and measurement.last_read_seconds > next_event.seconds - number_event.seconds + 60:
            raise ValueError("DAT readings extend past the next measurement")
        outputs.append(measurement)
    return base, outputs, missing_plots
