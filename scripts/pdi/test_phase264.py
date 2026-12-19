import unittest
from export_phase264 import summarize


class CounterTest(unittest.TestCase):
    def test_window_and_pid_reuse(self):
        samples = {i*100: {(5,i//6): ((i%6)*1000000, 1048576, i, i*3)}
                   for i in range(14)}
        result = summarize(samples,100,1200)
        self.assertEqual(1100,result["observed_ms"])
        self.assertEqual(9,result["read_bytes"])
        self.assertEqual(27,result["write_bytes"])
        self.assertEqual(100,result["cpu_peak_pct"])
        self.assertEqual(1,result["rss_avg_mib"])

    def test_group(self):
        samples = {i*100: {pid: (i*1000000, 1048576, i, 0) for pid in (5,6)}
                   for i in range(11)}
        result = summarize(samples,0,1000)
        self.assertEqual(200,result["cpu_avg_pct"])
        self.assertEqual(2,result["rss_peak_mib"])

    def test_missing_worker(self):
        with self.assertRaises(ValueError):
            summarize({},0,1000)


if __name__ == "__main__":
    unittest.main()
