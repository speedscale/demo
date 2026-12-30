"""Convert one checkout snapshot to a Robot test and replay against GKE mocks."""

import argparse
import base64
import gzip
import hashlib
import json
import re
import subprocess
import tempfile
import uuid
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

from checkout import BUILD, ROOT, STEPS, compile_pos

GKE = ROOT / "gke"


def read_rows(folder, name, count=None):
    rows = [
        json.loads(line)
        for line in (folder / name).read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    if count is not None and len(rows) != count:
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


def selected_steps(actions, replies):
    # A single sale starts with an empty basket and ends at Complete checkout.
    def sequence(row):
        return int(row["tags"]["sequence"])

    actions = sorted(actions, key=sequence)
    positions = list(map(sequence, actions + replies))
    if len(set(positions)) != len(positions) or min(positions) != sequence(actions[0]):
        raise ValueError("Ambiguous capture sequence")
    clicks = list(map(click, actions))
    first = clicks[0][0]
    if [n for n, _ in clicks] != list(range(first, first + len(clicks))):
        raise ValueError("Missing or reordered Swing clicks")
    if clicks[-1][1] != "checkoutButton" or len(clicks) < 2:
        raise ValueError("Select one complete sale")

    steps = []
    for action, following, (_, button) in zip(actions, actions[1:], clicks):
        calls = [r for r in replies if sequence(action) < sequence(r) < sequence(following)]
        catalog = [r for r in calls if r["location"].startswith("/items/")]
        if len(catalog) != 1:
            raise ValueError("Expected one catalog request per item")
        item = catalog[0]
        sku = item["location"].removeprefix("/items/")
        if not re.fullmatch(r"[A-Z0-9][A-Z0-9-]{0,31}", sku):
            raise ValueError("Invalid checkout SKU")
        if button == "addItemButton":
            steps.append((button, sku))
        elif (
            button in {"quickAdd-TAPE-01", "quickAdd-BITS-01", "quickAdd-GLOVE-01"}
            and button == "quickAdd-" + sku
        ):
            steps.append((button, ""))
        else:
            raise ValueError("Unexpected checkout button or product")
        expected = [("catalog.checkout.test", 8091, "/items/" + sku, int(item["status"]))]
        if int(item["status"]) == 200:
            expected.append(("inventory.checkout.test", 8092, "/stock/" + sku, 200))
        elif int(item["status"]) != 404:
            raise ValueError("Unexpected catalog status")
        if sorted(map(response_key, calls)) != expected:
            raise ValueError("Unexpected checkout replies")
    if any(sequence(r) > sequence(actions[-1]) for r in replies):
        raise ValueError("Extra traffic after checkout")
    return steps + [("checkoutButton", "")]


def response_key(row):
    target = row["netinfo"]["upstream"]
    return target["hostname"], target["port"], row["location"], int(row["status"])


def fixture_steps(actions, replies):
    ordered = sorted(map(click, actions))
    if ordered != [(i, step[0]) for i, step in enumerate(STEPS, 1)]:
        raise ValueError("Expected the eight checkout buttons in order from one session")

    expected = Counter()
    for sku in ("TAPE-01", "BITS-01", "GLOVE-01", "TAPE-01", "LAMP-01", "UNKNOWN"):
        expected[
            ("catalog.checkout.test", 8091, "/items/" + sku, 404 if sku == "UNKNOWN" else 200)
        ] += 1
        if sku != "UNKNOWN":
            expected[("inventory.checkout.test", 8092, "/stock/" + sku, 200)] += 1
    if Counter(map(response_key, replies)) != expected:
        raise ValueError("Expected six catalog and five inventory responses")
    return STEPS


def export(folder, output, selected=False):
    actions = read_rows(folder, "action.jsonl")
    replies = read_rows(folder, "reaction.jsonl")
    read_rows(folder, "bad-rrs.jsonl", 0)
    if len({(r["cluster"], r["namespace"], r["service"]) for r in actions + replies}) != 1:
        raise ValueError("Mixed capture sources")
    sessions = {r["http"]["req"]["headers"]["X-Speedscale-Click-Session"][0] for r in actions}
    if len(sessions) != 1 or not replies:
        raise ValueError("Expected one Swing session and recorded replies")
    ids = set()
    for row in replies:
        if row["direction"] != "OUT" or row["command"] != "GET":
            raise ValueError("Expected outbound checkout lookups")
        ids.add(str(uuid.UUID(bytes=base64.b64decode(row["uuid"], validate=True))))
    if len(ids) != len(replies):
        raise ValueError("Repeated response ID")
    steps = selected_steps(actions, replies) if selected else fixture_steps(actions, replies)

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
    for button, sku, *expected in steps:
        lines.append(f"    Press Button    {button}" + (f"    {sku}" if sku else ""))
        lines.append("    Check Lane" + "".join("    " + value for value in expected))
    (output / "Checkout.robot").write_text("\n".join(lines) + "\n", encoding="utf-8")
    (output / "reactions.txt").write_text("\n".join(sorted(ids)) + "\n", encoding="ascii")


def fingerprint(output):
    data = (output / "Checkout.robot").read_bytes() + (output / "reactions.txt").read_bytes()
    return hashlib.sha256(data).hexdigest()


def install_baseline(output, path):
    data = json.loads(path.read_text())
    count = (output / "Checkout.robot").read_text().count("    Check Lane")
    results = data["results"]
    if (
        data["fingerprint"] != fingerprint(output)
        or not isinstance(results, list)
        or len(results) != count
        or not all(isinstance(r, str) and len(r.split("|", 2)) == 3 for r in results)
    ):
        raise ValueError("Baseline does not match this checkout")
    (output / "baseline.json").write_text(json.dumps(data))


def replay(context, sid, output, record=False):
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
    if (output / "baseline.json").exists():
        files.append(output / "baseline.json")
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
            *(["RECORD_BASELINE=1"] if record else []),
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
    if record:
        doc = ET.parse(output / "output.xml")
        results = [m.text for m in doc.findall('.//kw[@name="Check Lane"]/msg')]
        data = {"fingerprint": fingerprint(output), "results": results}
        (output / "baseline.json").write_text(json.dumps(data, indent=2) + "\n")
        print("Recorded original behavior:", output / "baseline.json")
    print("PASS: All snapshot responses matched.", output / "report.html")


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
    sale = parser.add_mutually_exclusive_group()
    sale.add_argument(
        "--record-baseline", action="store_true", help="Learn one sale on the original POS"
    )
    sale.add_argument("--baseline", type=Path, help="Compare one sale with a saved baseline.json")
    args = parser.parse_args()
    if args.kube_context is not None and not args.kube_context.strip():
        parser.error("Specify the lab context")
    folder = args.snapshot_dir.expanduser().resolve(strict=True)
    sid = str(uuid.UUID(folder.name))
    BUILD.mkdir(exist_ok=True)
    output = Path(tempfile.mkdtemp(dir=BUILD, prefix="replay-"))
    export(folder, output, args.record_baseline or args.baseline is not None)
    if args.baseline:
        install_baseline(output, args.baseline)
    print(f"Snapshot {sid} -> {output/'Checkout.robot'}", flush=True)
    if args.kube_context:
        replay(args.kube_context, sid, output, args.record_baseline)


if __name__ == "__main__":
    main()
