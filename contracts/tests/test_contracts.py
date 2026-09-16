import json
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


class ContractFixturesTest(unittest.TestCase):
    def test_lifetime_contract_distinguishes_entitlement_from_refresh(self):
        schema = json.loads((ROOT / "license-claims.schema.json").read_text(encoding="utf-8"))
        self.assertEqual(schema["if"]["properties"]["plan"]["const"], "lifetime")
        self.assertEqual(schema["then"]["properties"]["expiresAt"], {"type": "null"})
        self.assertEqual(schema["then"]["properties"]["status"], {"const": "active"})
        self.assertEqual(schema["else"]["properties"]["expiresAt"]["type"], "string")

    def test_payment_fixtures_have_required_envelope(self):
        fixtures = sorted((ROOT / "fixtures").glob("*.json"))
        self.assertGreaterEqual(len(fixtures), 2)
        for fixture in fixtures:
            payload = json.loads(fixture.read_text(encoding="utf-8"))
            with self.subTest(fixture=fixture.name):
                self.assertIn("id", payload)
                self.assertIsInstance(payload.get("type"), str)
                self.assertTrue(payload["type"])
                self.assertIn("id", payload.get("data", {}))

    def test_license_contract_rejects_undeclared_fields_by_design(self):
        schema = json.loads((ROOT / "license-claims.schema.json").read_text(encoding="utf-8"))
        self.assertFalse(schema["additionalProperties"])
        self.assertEqual(set(schema["required"]), set(schema["properties"]))
        self.assertEqual(schema["properties"]["version"]["const"], 1)

    def test_commercial_enums_stay_aligned(self):
        schema = json.loads((ROOT / "license-claims.schema.json").read_text(encoding="utf-8"))
        migration = next((ROOT.parent / "supabase" / "migrations").glob("*.sql")).read_text(encoding="utf-8")
        for value in schema["properties"]["plan"]["enum"] + schema["properties"]["status"]["enum"]:
            self.assertIn(f"'{value}'", migration)


if __name__ == "__main__":
    unittest.main()
