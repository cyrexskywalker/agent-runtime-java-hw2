import unittest

from run import evaluate_update


class EvaluationRulesTest(unittest.TestCase):
    def setUp(self):
        self.rows = [
            dict(case_id=str(case), version=version, outcome_pass=True, routing_pass_or_na=True,
                 model_requests=2, input_tokens=100, output_tokens=100,
                 input_tokens_coverage=2, output_tokens_coverage=2, error="",
                 constraints_pass=True)
            for case in range(5) for version in ("A", "B") for trial in range(3)
        ]

    def test_equal_and_partial_usage(self):
        self.assertTrue(evaluate_update(self.rows)[0])
        self.rows[0]["input_tokens_coverage"] = 1
        self.assertFalse(evaluate_update(self.rows)[0])

    def test_quality_regression_and_token_limit(self):
        self.rows[3]["outcome_pass"] = False
        self.assertFalse(evaluate_update(self.rows)[0])
        self.rows[3]["outcome_pass"] = True
        for row in self.rows:
            if row["version"] == "B":
                row["input_tokens"] = 151
        self.assertFalse(evaluate_update(self.rows)[0])
