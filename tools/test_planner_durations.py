import unittest
from pathlib import Path
from types import SimpleNamespace

from build_timing_profiles import planner_durations, planner_minutes, sample_open_remaining
from historical_inputs import read_scripts


class PlannerDurationsTest(unittest.TestCase):
    def test_sample_open_uses_the_first_inlet_after_confirmation(self):
        scripts = read_scripts(Path(__file__).resolve().parents[1] / "app/src/main/assets/scripts")
        for root, first_inlet in (("sample-water-evening.s54", "valve_open(2)"),
                                  ("sample-water.s54", "valve_open(2)"),
                                  ("sample-air-evening.s54", "valve_open(1)")):
            with self.subTest(root=root):
                commands = scripts[root]
                index = next(i for i, command in enumerate(commands) if command.code == first_inlet)
                aligned = {i: SimpleNamespace(seconds=10 * i) for i in range(len(commands))}
                self.assertEqual(3000 - 10 * index, sample_open_remaining(commands, aligned, 3000))
                del aligned[index]
                self.assertIsNone(sample_open_remaining(commands, aligned, 3000))

    def test_weight_each_run_once_and_keep_lineblanks_and_preparation_separate(self):
        def run(root, duration, remaining=None):
            return SimpleNamespace(root=root, duration=duration, sample_open_remaining=remaining)

        groups = planner_durations([run("cal1big.s54", 120), run("cal1big.s54", 130),
                                    run("cal5big.s54", 500), run("cal1small.s54", 410),
                                    run("blank-v2closed.s54", 360), run("sample-water-evening.s54", 620, 150),
                                    run("sample-air-evening.s54", 640)])
        self.assertEqual(2, planner_minutes(groups["Big cal"]))
        self.assertEqual([410], groups["Small cal"])
        self.assertEqual([360], groups["Lineblank"])
        self.assertEqual([150], groups["Sample"])
        self.assertEqual(3, planner_minutes(groups["Sample"]))
        self.assertEqual([620, 640], groups["Sample (whole script)"])
