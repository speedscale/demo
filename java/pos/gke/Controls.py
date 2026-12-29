"""Robot keywords for the headless Swing register inside the replay pod."""

import json
import os
import re
import socket
import subprocess
from pathlib import Path


class Controls:
    ROBOT_LIBRARY_SCOPE = "SUITE"
    lane = None

    def start_register(self):
        self.index = 0
        expected = os.environ["RESPONDER_IP"]
        for host in ("catalog.checkout.test", "inventory.checkout.test"):
            if socket.gethostbyname(host) != expected:
                raise AssertionError(f"{host} must resolve to the responder at {expected}")
        with open("/tmp/lane.log", "w") as log:
            self.lane = subprocess.Popen(
                [
                    "/opt/jre/bin/java",
                    "-Djava.awt.headless=true",
                    "-Djava.util.logging.config.file=logging.properties",
                    "-cp",
                    "checkout.jar",
                    "speedscale.pos.SwingDriver",
                ],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=log,
                text=True,
            )
        if self.lane.stdout.readline().strip() != "READY":
            raise AssertionError("Register failed to start")

    def press_button(self, button, sku=""):
        print(f"{button} {sku}".strip(), file=self.lane.stdin, flush=True)
        self.result = self.lane.stdout.readline().strip()

    def check_lane(self, total=None, message=None):
        if total is None:
            if os.environ.get("RECORD_BASELINE") != "1":
                expected = json.loads(Path("baseline.json").read_text())["results"][self.index]
                if self.result != expected:
                    raise AssertionError(f"Expected {expected}, got {self.result}")
            self.index += 1
            print(self.result)
            return
        subtotal, actual, status = self.result.split("|", 2)
        if (actual, status) != (total, message):
            raise AssertionError(f"Expected {total} {message}, got {self.result}")
        if total == "$50.80" and subtotal != "$46.93":
            raise AssertionError(f"Unexpected subtotal {subtotal}")
        print(self.result)

    def stop_register(self):
        if self.lane is None:
            return
        try:
            self.lane.stdin.close()
            if self.lane.wait(timeout=10):
                raise AssertionError("Register exited with an error")
        finally:
            if self.lane.poll() is None:
                self.lane.kill()
                self.lane.wait()
        log = Path("/tmp/lane.log").read_text()
        hits = re.findall(r"(?i)x-speedscale-ref-uuid:\s*([0-9a-f-]+)", log)
        expected = Path("reactions.txt").read_text().splitlines()
        if sorted(hits) != sorted(expected) or re.search(
            r"(?i)x-speedscale-cache-miss:\s*true", log
        ):
            raise AssertionError("Responder IDs do not match the snapshot reactions")
        print(f"All {len(hits)} responses matched the snapshot", *hits, sep="\n")
