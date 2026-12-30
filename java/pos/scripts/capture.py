"""Run the checkout with the Java Agent against a private collector."""

import argparse
import hashlib
import os
import socket
import subprocess
import time
import uuid
from pathlib import Path

from checkout import BUILD, STEPS, compile_pos, private_ip

AGENT_SHA256 = "178f71041579dd47dc9d528ab02a70a70e37e37b66fba0b8d7900c78d3e556a5"


def smoke(args, env):
    with subprocess.Popen(
        [*args, "-Djava.awt.headless=true", "speedscale.pos.SwingDriver"],
        env=env,
        text=True,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
    ) as pos:
        try:
            if pos.stdout.readline().strip() != "READY":
                raise RuntimeError("Register failed to start")
            for button, sku, total, message in STEPS:
                time.sleep(3)
                print((button + " " + sku).strip(), file=pos.stdin, flush=True)
                actual = pos.stdout.readline().strip()
                print(actual, flush=True)
                if not actual.endswith(f"|{total}|{message}"):
                    raise RuntimeError(f"Unexpected result for {button} {sku}")
            time.sleep(6)
            pos.stdin.close()
            if pos.wait(timeout=20):
                raise RuntimeError("Register failed to exit cleanly")
        finally:
            if pos.poll() is None:
                pos.kill()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--address", type=private_ip, required=True)
    parser.add_argument("--cluster", required=True, help="Forwarder cluster name")
    parser.add_argument("--agent", type=Path, default=BUILD / "nettap-agent.jar")
    parser.add_argument("--smoke", action="store_true", help="Drive the eight clicks headlessly")
    args = parser.parse_args()
    if not args.cluster.strip():
        parser.error("Supply the Forwarder cluster name")
    agent = args.agent.resolve()
    if not agent.is_file() or hashlib.sha256(agent.read_bytes()).hexdigest() != AGENT_SHA256:
        parser.error("Supply the v0.1.118 nettap-agent.jar from the linux/amd64 image")
    with socket.create_connection((args.address, 4222), timeout=5):
        pass
    classes = compile_pos()
    hosts = BUILD / "checkout.hosts"
    hosts.write_text(
        "127.0.0.1 localhost catalog.checkout.test inventory.checkout.test\n", encoding="ascii"
    )
    service = "checkout-" + uuid.uuid4().hex[:12]
    env = dict(
        os.environ,
        SPEEDSCALE_CLUSTER_NAME=args.cluster,
        SPEEDSCALE_POD_NAMESPACE="checkout",
        SPEEDSCALE_APP_NAME=service,
    )
    print(f"Cluster {args.cluster} / namespace checkout / service {service}", flush=True)
    java = ["java", "-cp", classes]
    pos = [
        *java,
        "-Dnettap.swing=true",
        f"-Djdk.net.hosts.file={hosts}",
        f"-javaagent:{agent}=nats://{args.address}:4222",
    ]
    with subprocess.Popen(
        [*java, "speedscale.pos.DemoBackends"], stdout=subprocess.PIPE, text=True
    ) as apis:
        try:
            for name in ("Catalog", "Inventory"):
                if not apis.stdout.readline().startswith(name):
                    raise RuntimeError("Cannot start demo APIs. Check ports 8091 and 8092.")
            if args.smoke:
                smoke(pos, env)
            else:
                subprocess.run(
                    [
                        *pos,
                        "speedscale.pos.PosDemo",
                        "http://catalog.checkout.test:8091",
                        "http://inventory.checkout.test:8092",
                    ],
                    env=env,
                    check=True,
                )
        finally:
            apis.terminate()


if __name__ == "__main__":
    main()
