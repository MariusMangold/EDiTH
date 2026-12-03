import tempfile
import unittest
from pathlib import Path

from build_timing_profiles import Trace, calibration_marker_start, find_markers, marker_entry
from historical_inputs import Event, expand, read_scripts


class MilestoneBoundaryTest(unittest.TestCase):
    def trace(self, script):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "run.s54"
            path.write_text(script, encoding="utf-8")
            trace = Trace(expand(read_scripts(path.parent)[path.name]))
            markers = find_markers(path.parent, {path.name: trace})[path.name]
        return trace.commands, markers

    @staticmethod
    def entries(commands, times):
        return {
            index: Event(index, second, "run.s54", commands[index].line, "", commands[index].signatures[0], "entry")
            for index, second in times.items()
        }

    def test_turbo_is_before_the_wait_for_the_concurrent_measurement(self):
        commands, markers = self.trace(
            "valve_close(6)\nvalve_close(4)\nwait(100)\nvalve_close(6)\n"
            "// AB JETZT TURBO SWITCH MOEGLICH\nstop_and_wait(msr_X)\nvalve_open(7)\n"
        )
        aligned = self.entries(commands, {0: 10, 1: 12, 3: 120, 5: 1220})
        self.assertEqual(122, marker_entry(markers["turbo"], commands, aligned))

    def test_calibration_and_water_kf_boundaries_use_their_own_log_events(self):
        cases = [
            ("wait(1200)\n// gas is trapped to KF\nvalve_close(8)\n", {1: 1350}, 1350),
            ("valve_close(2)\n// gas is trapped to KF\nrun_script(PGF_AKX56.s54)\n", {0: 411, 1: 413}, 413),
        ]
        for script, times, expected in cases:
            with self.subTest(script=script):
                commands, markers = self.trace(script)
                self.assertEqual(expected, marker_entry(markers["kf"], commands, self.entries(commands, times)))

    def test_turbo_transfer_starts_after_all_split_joins_if_their_order_changes(self):
        commands, markers = self.trace(
            "rga_check_signal(a;4;5e-11;nosplit.s54;splithe.s54)\n"
            "stop_and_wait(split)\nstop_and_wait(fhe_done)\nstop_and_wait(msr_he)\n"
            "rga_check_signal(a;20;2e-11;nosplit.s54;splitne.s54)\n"
            "stop_and_wait(msr_ne)\nstop_and_wait(split)\nstop_and_wait(fne)\n"
            "cryo_wait(2;140)\nvalve_close(6)\n// AB JETZT TURBO SWITCH MOEGLICH\n"
            "stop_and_wait(msr_X)\nclose_script()\n"
        )
        index = calibration_marker_start(commands, markers["turbo"])
        self.assertIsNotNone(index)
        self.assertEqual("cryo_wait(2;140)", commands[index].code)


if __name__ == "__main__":
    unittest.main()
