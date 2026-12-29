import base64
import gzip
import json
import tempfile
import unittest
import uuid
from pathlib import Path

from checkout import STEPS, private_ip
from replay import export, fingerprint, install_baseline
from service import render


class Recording(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        origin = dict(cluster="test", namespace="checkout", service="register")
        self.actions = []
        self.reactions = []
        for i, (button, *_) in enumerate(STEPS, 1):
            body = json.dumps({"name": button}).encode()
            headers = {
                "X-Speedscale-Synthetic": ["swing"],
                "X-Speedscale-Click-Session": ["one"],
                "X-Speedscale-Click-Sequence": [str(i)],
            }
            req = dict(
                url="/__speedscale/swing/click",
                method="POST",
                headers=headers,
                bodyBase64=base64.b64encode(gzip.compress(body) if i == 1 else body).decode(),
            )
            self.actions.append(
                dict(
                    origin,
                    direction="IN",
                    http={"req": req},
                    netinfo={"upstream": dict(hostname="swing.invalid", port=80)},
                )
            )
        for sku in ("TAPE-01", "BITS-01", "GLOVE-01", "TAPE-01", "LAMP-01", "UNKNOWN"):
            for port, host, path in [(8091, "catalog", "items"), (8092, "inventory", "stock")]:
                if sku == "UNKNOWN" and port == 8092:
                    continue
                self.reactions.append(
                    dict(
                        origin,
                        direction="OUT",
                        command="GET",
                        netinfo={"upstream": dict(hostname=host + ".checkout.test", port=port)},
                        location=f"/{path}/{sku}",
                        status="404" if sku == "UNKNOWN" else "200",
                        uuid=base64.b64encode(uuid.uuid4().bytes).decode(),
                    )
                )

    def generate(self, rejects=(), selected=False):
        for name, rows in [
            ("action", reversed(self.actions)),
            ("reaction", self.reactions),
            ("bad-rrs", rejects),
        ]:
            (self.folder / (name + ".jsonl")).write_text(
                "".join(json.dumps(r) + "\n" for r in rows)
            )
        export(self.folder, self.folder, selected)
        return (self.folder / "Checkout.robot").read_text()


class CheckoutTest(Recording):
    def test_private_listener(self):
        service = render("192.168.2.9")
        self.assertIn("networking.gke.io/l4-regional-internal", service)
        self.assertIn("192.168.2.9/32", service)
        self.assertIn("targetPort: 42427", service)
        for bad in ("0.0.0.0", "127.0.0.1", "8.8.8.8", "10.0.0.0/8", "10.0.0.1\nfoo"):
            with self.subTest(address=bad), self.assertRaises(ValueError):
                private_ip(bad)

    def test_order_and_typed_inputs(self):
        suite = self.generate()
        self.assertEqual(suite.count("Press Button"), 8)
        self.assertLess(suite.index("quickAdd-TAPE-01"), suite.index("quickAdd-BITS-01"))
        self.assertIn("addItemButton    UNKNOWN", suite)
        self.assertIn("Check Lane    $14.04    Unknown SKU UNKNOWN.", suite)

    def test_rejected_and_missing_records(self):
        with self.assertRaises(ValueError):
            self.generate([{}])
        self.actions.pop()
        with self.assertRaises(ValueError):
            self.generate()

    def test_mixed_sessions(self):
        self.actions[0]["http"]["req"]["headers"]["X-Speedscale-Click-Session"] = ["two"]
        with self.assertRaises(ValueError):
            self.generate()

    def test_wrong_button(self):
        self.actions[0]["http"]["req"]["bodyBase64"] = base64.b64encode(
            b'{"name":"clearCartButton"}'
        ).decode()
        with self.assertRaises(ValueError):
            self.generate()

    def test_zero_port(self):
        self.actions[0]["netinfo"]["upstream"]["port"] = 0
        with self.assertRaises(ValueError):
            self.generate()

    def test_reused_response(self):
        self.reactions[0]["uuid"] = self.reactions[1]["uuid"]
        with self.assertRaises(ValueError):
            self.generate()


class SelectedSaleTest(Recording):
    def setUp(self):
        super().setUp()
        self.actions = self.actions[5:] + [self.actions[3]]
        self.reactions = self.reactions[6:]
        for i, row in enumerate(self.actions):
            row["tags"] = {"sequence": str(100 + i * 3)}
            row["http"]["req"]["headers"]["X-Speedscale-Click-Sequence"] = [str(798 + i)]
        for i, row in enumerate(self.reactions):
            row["tags"] = {"sequence": str(101 + i + i // 2)}
        self.reactions.reverse()

    def generate(self):
        return super().generate(selected=True)

    def test_one_sale(self):
        suite = self.generate()
        self.assertEqual(suite.count("Check Lane"), 4)
        self.assertEqual(
            [line.split()[-1] for line in suite.splitlines() if "Press Button" in line],
            ["TAPE-01", "LAMP-01", "UNKNOWN", "checkoutButton"],
        )
        self.assertNotIn("$14.04", suite)

    def test_response_between_wrong_clicks(self):
        self.reactions[0]["tags"]["sequence"] = "1050"
        with self.assertRaises(ValueError):
            self.generate()

    def test_untrusted_code(self):
        self.reactions[0]["location"] = "/items/INVALID    input"
        with self.assertRaises(ValueError):
            self.generate()

    def test_missing_middle_click(self):
        self.actions.pop(1)
        with self.assertRaises(ValueError):
            self.generate()

    def test_missing_inventory(self):
        self.reactions.pop(1)
        with self.assertRaises(ValueError):
            self.generate()

    def test_baseline_is_bound_to_actions_and_response_ids(self):
        self.generate()
        path = self.folder / "original.json"
        path.write_text(
            json.dumps({"fingerprint": fingerprint(self.folder), "results": ["a|b|c"] * 4})
        )
        install_baseline(self.folder, path)
        self.reactions[0]["uuid"] = base64.b64encode(uuid.uuid4().bytes).decode()
        self.generate()
        with self.assertRaises(ValueError):
            install_baseline(self.folder, path)


if __name__ == "__main__":
    unittest.main()
