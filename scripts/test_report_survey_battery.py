"""Tests for the offline field battery report. All readings are synthetic."""
from pathlib import Path
import tempfile
import unittest
import report_survey_battery as report


def sample(n, **changes):
    item = dict(id="trial", project="abc", time=n*60000, seq=n, edge="tick" if n else "start",
                model="SM-T577U", sdk="33", build="qa", sync="off", screen="sketch", auto=0,
                brightness=46, wifi="off", network="none", plugged=0, status=3, interactive=1,
                lag_ms=0, saver=0, scale=100, level=90-n//10, charge_uah=4000000-n*5000)
    item.update(changes)
    return item


class FieldBattery(unittest.TestCase):
    def test_hour_accumulates_deltas_instead_of_averaging_rates(self):
        rows = [sample(n) for n in range(61)]
        rows[-1].update(edge="end")
        groups, skipped = report.analyze(rows)
        drain, = groups.values()
        self.assertEqual(skipped, {})
        self.assertEqual(drain.ms, 3600000)
        self.assertIn("6.00 points/h", drain.summary())
        self.assertIn("300.0 mAh/h", drain.summary())

    def test_never_bridges_background_reboot_or_project_switch(self):
        for change in (dict(id="next"), dict(project="other"), dict(time=0), dict(time=1000000),
                       dict(edge="start"), dict(seq=3), dict(lag_ms=3000), dict(interactive=0)):
            self.assertFalse(report.analyze([sample(0),sample(1, **change)])[0], change)

    def test_no_charging_or_transition_minutes(self):
        for change in (dict(plugged=2),dict(status=2),dict(status=5),dict(plugged=-1),
                       dict(edge="change"),dict(level=95),dict(wifi="on"),dict(network="mobile"),
                       dict(sync="host"),dict(brightness=255),dict(saver=1)):
            self.assertFalse(report.analyze([sample(0),sample(1, **change)])[0], change)
        rows = [sample(0), sample(1), sample(2, edge="change", wifi="on"), sample(3, wifi="on")]
        groups, skipped = report.analyze(rows)
        self.assertEqual(len(groups), 2)
        self.assertEqual(sum(d.ms for d in groups.values()), 120000)
        self.assertEqual(sum(skipped.values()), 1)

    def test_short_runs_frozen_and_unavailable_counters(self):
        groups, _ = report.analyze([sample(0), sample(1, level=89)])
        self.assertNotIn("/h", next(iter(groups.values())).summary())
        for counter in (-1,0,4000000):
            groups, _ = report.analyze(sample(n, charge_uah=counter) for n in range(31))
            text = next(iter(groups.values())).summary()
            self.assertIn("6.00 points/h", text)
            self.assertNotIn("mAh/h", text)

    @staticmethod
    def line(record):
        fields = " ".join(f"{k}={v}" for k, v in record.items() if k not in ("time", "project"))
        return f"{record['time'] + 123}\t{record['time']}\tabc\tbattery\t0\t{fields}\n"

    def test_select_a_trip_without_including_prep_or_recharging_afterward(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / report.LOG
            log.write_text("".join(self.line(sample(n)) for n in range(5)))
            since = report.timestamp("1970-01-01T01:01:00+01:00")
            until = report.timestamp("1970-01-01T00:02:01+00:00")
            rows = list(report.readings([log], since, until))
            self.assertEqual([r["seq"] for r in rows], [1, 2])
            self.assertEqual(next(iter(report.analyze(rows)[0].values())).ms, 60000)

    def test_rotated_log_survives_a_torn_row_and_ignores_unrelated_events(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory)/report.LOG
            Path(str(log)+".previous").write_text(self.line(sample(0))+"123\t500\tabc\tbattery\t0\tid=x bad")
            log.write_text("123\t400\tabc\tsketch_save\t12\tsaved\n"+self.line(sample(1)))
            groups, _ = report.analyze(report.readings(report.log_files(Path(directory))))
            self.assertEqual(next(iter(groups.values())).ms, 60000)


if __name__ == "__main__":
    unittest.main()
