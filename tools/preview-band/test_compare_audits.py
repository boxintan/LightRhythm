"""Run with python3 -B tools/preview-band/test_compare_audits.py."""
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compare_audits import load, paired, report


HEADER = "seed\tkind\ttruth\tcandidate\tinput_mse\tb_mse\tresult\n"
ROW = "1 sections rows cols 4 1 improved"


def audit(*rows, header=HEADER):
    with TemporaryDirectory() as folder:
        path = Path(folder) / "audit.tsv"
        path.write_text(header + "".join(row.replace(" ", "\t") + "\n" for row in rows),
                        encoding="utf-8")
        return load(path)


class CompareTests(unittest.TestCase):
    def test_positive_gain_requires_correct_axis(self):
        header = HEADER.rstrip() + "\tgain\n"
        old = audit(ROW + " 1", "2 table cols - 9 9 no_candidate 1",
                    "3 table rows rows 4 4 unchanged 0", header=header)
        new = audit(ROW + " 1", "2 table cols cols 9 1 improved 0.5",
                    "3 table rows rows 4 4 unchanged 0", header=header)
        with redirect_stdout(StringIO()) as output:
            report(paired(old, new), clean=False, top=0)
        self.assertIn("positive gain (old/new) 0/1 of 3", output.getvalue())
        for gain in ("nan", "-1", "inf"):
            with self.assertRaises(ValueError):
                audit(ROW + " " + gain, header=header)

    def test_pairs_by_seed_and_scores_b_independently_of_result(self):
        old = audit(ROW, "2 table cols - 9 9 no_candidate", "3 table rows rows 4 9 improved")
        new = audit("3 table rows rows 4 4 unchanged", "1 sections rows rows 4 9 improved",
                    "2 table cols cols 9 1 unchanged")
        with redirect_stdout(StringIO()) as output:
            report(paired(old, new), clean=False, top=1)
        summary = output.getvalue().split()
        start = summary.index("ALL")
        self.assertEqual(summary[start:start+9], [
            "ALL", "3", "2.5166", "1/1/1", "2.1602", "3/0/0", "1/1/1", "1/1/1", "2/0/1"])
        self.assertIn("1 sections rows  RMS input/old/new 2.0000/1.0000/3.0000", output.getvalue())

    def test_clean_nonzero_and_only_newly_harmful_samples(self):
        old = audit("1 paper clean rows 0 1 improved", "2 table clean - 0 0 no_candidate")
        new = audit("1 paper clean rows 0 9 improved", "2 table clean rows 0 1 improved")
        with redirect_stdout(StringIO()) as output:
            report(paired(old, new), clean=True, top=5)
        self.assertIn("ALL 2 0.7071 1 2.2361 2 0/1/1 0/0/2 0/0/2", " ".join(output.getvalue().split()))
        self.assertIn("2 table clean", output.getvalue())
        self.assertNotIn("1 paper clean", output.getvalue())

    def test_incompatible_or_missing_scenes_fail(self):
        old = audit(ROW)
        for key, row in (("kind", ROW.replace("sections", "paper")),
                         ("truth", ROW.replace("rows", "cols")),
                         ("input_mse", ROW.replace("4", "5")),
                         ("missing seed", "2 table clean - 0 0 no_candidate")):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, key):
                paired(old, audit(row))

    def test_invalid_reports_fail(self):
        for rows in ((), (ROW, ROW), ("1 table",), (ROW.replace("4", "nan"),),
                     ("2 paper clean rows 0 -1 invalid",)):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                audit(*rows)


if __name__ == "__main__":
    unittest.main()
