"""Convert one checkout snapshot to a Robot test and replay against GKE mocks."""

import argparse
import base64
import gzip
import json
import subprocess
import tempfile
import uuid
from collections import Counter
from pathlib import Path

from checkout import BUILD, ROOT, STEPS, compile_pos

GKE = ROOT / "gke"


def read_rows(folder, name, count):
    rows = [
        json.loads(line)
        for line in (folder / name).read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    if len(rows) != count:
        raise ValueError(f"Expected {count} records in {name}, found {len(rows)}")
    return rows


def click(row):
    req = row["http"]["req"]
    headers = req["headers"]
    upstream = row["netinfo"]["upstream"]
    if not (
        row["direction"] == "IN"
        and req["method"] == "POST"
        and req["url"] == "/__speedscale/swing/click"
        and (upstream["hostname"], upstream["port"]) == ("swing.invalid", 80)
        and headers["X-Speedscale-Synthetic"] == ["swing"]
    ):
        raise ValueError("Expected a synthetic Swing action on port 80")
    data = base64.b64decode(req["bodyBase64"], validate=True)
    if data.startswith(b"\x1f\x8b"):
        data = gzip.decompress(data)
    return int(headers["X-Speedscale-Click-Sequence"][0]), json.loads(data)["name"]


def export(folder, output):
    actions = read_rows(folder, "action.jsonl", 8)
    replies = read_rows(folder, "reaction.jsonl", 11)
    read_rows(folder, "bad-rrs.jsonl", 0)
    if len({(r["cluster"], r["namespace"], r["service"]) for r in actions + replies}) != 1:
        raise ValueError("Mixed capture sources")
    sessions = {r["http"]["req"]["headers"]["X-Speedscale-Click-Session"][0] for r in actions}
    ordered = sorted(map(click, actions))
    if len(sessions) != 1 or ordered != [(i, step[0]) for i, step in enumerate(STEPS, 1)]:
        raise ValueError("Expected the eight checkout buttons in order from one session")

    expected = Counter()
    for sku in ("TAPE-01", "BITS-01", "GLOVE-01", "TAPE-01", "LAMP-01", "UNKNOWN"):
        expected[
            ("catalog.checkout.test", 8091, "/items/" + sku, 404 if sku == "UNKNOWN" else 200)
        ] += 1
        if sku != "UNKNOWN":
            expected[("inventory.checkout.test", 8092, "/stock/" + sku, 200)] += 1
    actual = Counter()
    ids = set()
    for row in replies:
        target = row["netinfo"]["upstream"]
        if row["direction"] != "OUT" or row["command"] != "GET":
            raise ValueError("Expected outbound checkout lookups")
        actual[(target["hostname"], target["port"], row["location"], int(row["status"]))] += 1
        ids.add(str(uuid.UUID(bytes=base64.b64decode(row["uuid"], validate=True))))
    if actual != expected or len(ids) != 11:
        raise ValueError("Expected six catalog and five inventory responses with distinct IDs")

    # Only the allowlisted button sequence enters the Robot source.
    lines = [
        "*** Settings ***",
        "Library    Controls",
        "Suite Setup    Start Register",
        "Suite Teardown    Stop Register",
        "Test Timeout    90 seconds",
        "",
        "*** Test Cases ***",
        "Worksite Supply checkout",
    ]
    for index, button in ordered:
        _, sku, total, message = STEPS[index - 1]
        lines.append(f"    Press Button    {button}" + (f"    {sku}" if sku else ""))
        lines.append(f"    Check Lane    {total}    {message}")
    (output / "Checkout.robot").write_text("\n".join(lines) + "\n", encoding="utf-8")
    (output / "reactions.txt").write_text("\n".join(sorted(ids)) + "\n", encoding="ascii")


def replay(context, sid, output):
    classes = compile_pos()
    jar = output / "checkout.jar"
    subprocess.run(["jar", "cf", jar, "-C", classes, "."], check=True)
    ns = "pos-replay-" + uuid.uuid4().hex[:10]
    cli = ["kubectl", "--context", context]
    subprocess.run([*cli, "get", "crd", "trafficreplays.speedscale.com", "-o", "name"], check=True)
    subprocess.run([*cli, "create", "namespace", ns], check=True)
    print(f"After inspection delete only namespace {ns} in context {context}.", flush=True)
    k = [*cli, "-n", ns]
    files = [
        jar,
        GKE / "Controls.py",
        GKE / "logging.properties",
        output / "Checkout.robot",
        output / "reactions.txt",
    ]
    subprocess.run(
        [*k, "create", "configmap", "register-code", *[f"--from-file={p}" for p in files]],
        check=True,
    )
    subprocess.run([*k, "create", "-f", GKE / "register.yaml"], check=True)
    ready = [*k, "rollout", "status", "deployment/checkout-pos", "--timeout=4m"]
    subprocess.run(ready, check=True)
    manifest = (GKE / "trafficreplay.yaml.in").read_text().replace("SNAPSHOT_ID", sid)
    subprocess.run([*k, "create", "-f", "-"], input=manifest.encode(), check=True)
    subprocess.run(
        [*k, "wait", "--for=condition=MocksReady", "trafficreplay/checkout-mocks", "--timeout=4m"],
        check=True,
    )
    subprocess.run(ready, check=True)
    ip = subprocess.check_output(
        [
            *k,
            "get",
            "service",
            "speedscale-responder-checkout-pos-checkout-mocks",
            "-o",
            "jsonpath={.spec.clusterIP}",
        ],
        text=True,
    ).strip()
    pod = [*k, "exec", "deployment/checkout-pos", "-c", "register", "--"]
    result = subprocess.run(
        [
            *pod,
            "env",
            f"RESPONDER_IP={ip}",
            "python",
            "-m",
            "robot",
            "--outputdir",
            "/tmp/results",
            "Checkout.robot",
        ]
    )
    for name in ("output.xml", "log.html", "report.html"):
        data = subprocess.check_output([*pod, "cat", "/tmp/results/" + name])
        (output / name).write_bytes(data)
    result.check_returncode()
    print("PASS: 8 clicks, 11 matching responses.", output / "report.html")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--snapshot-dir", type=Path, required=True, help="Pulled snapshot directory named by UUID"
    )
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument(
        "--kube-context",
        help="Explicit context for the lab cluster with Speedscale installed",
    )
    mode.add_argument(
        "--export-only",
        action="store_true",
        help="Check the recording and write the Robot suite locally",
    )
    args = parser.parse_args()
    if args.kube_context is not None and not args.kube_context.strip():
        parser.error("Specify the lab context")
    folder = args.snapshot_dir.expanduser().resolve(strict=True)
    sid = str(uuid.UUID(folder.name))
    BUILD.mkdir(exist_ok=True)
    output = Path(tempfile.mkdtemp(dir=BUILD, prefix="replay-"))
    export(folder, output)
    print(f"Snapshot {sid} -> {output/'Checkout.robot'}", flush=True)
    if args.kube_context:
        replay(args.kube_context, sid, output)


if __name__ == "__main__":
    main()
