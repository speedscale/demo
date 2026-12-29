import base64
import gzip
import json
import tempfile
import unittest
import uuid
from pathlib import Path

from checkout import STEPS, private_ip
from replay import export
from service import render


class CheckoutTest(unittest.TestCase):
    def test_private_listener(self):
        service = render("192.168.2.9")
        self.assertIn("networking.gke.io/l4-regional-internal", service)
        self.assertIn("192.168.2.9/32", service)
        self.assertIn("targetPort: 42427", service)
        for bad in ("0.0.0.0", "127.0.0.1", "8.8.8.8", "10.0.0.0/8", "10.0.0.1\nfoo"):
            with self.subTest(address=bad), self.assertRaises(ValueError):
                private_ip(bad)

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

    def generate(self, rejects=()):
        for name, rows in [
            ("action", reversed(self.actions)),
            ("reaction", self.reactions),
            ("bad-rrs", rejects),
        ]:
            (self.folder / (name + ".jsonl")).write_text(
                "".join(json.dumps(r) + "\n" for r in rows)
            )
        export(self.folder, self.folder)
        return (self.folder / "Checkout.robot").read_text()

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
