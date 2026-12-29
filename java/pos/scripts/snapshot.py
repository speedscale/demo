"""Create and pull a Speedscale Cloud snapshot of one synthetic checkout."""

import argparse
import json
import re
import subprocess
import uuid
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True, type=Path)
    parser.add_argument("--context", default="my-context")
    parser.add_argument("--cluster", required=True, help="Forwarder cluster name")
    parser.add_argument("--service", required=True, help="Service printed by capture.py")
    args = parser.parse_args()
    config = args.config.expanduser().resolve(strict=True)
    if not config.is_file() or not args.context.strip() or not args.cluster.strip():
        parser.error("Supply the lab config file, context and cluster name")
    cli = ["speedctl", "--config", str(config), "--context", args.context]
    if not re.fullmatch(r"checkout-[a-f0-9]{12}", args.service):
        parser.error("Use the unique checkout service from capture.py")
    result = subprocess.check_output(
        [
            *cli,
            "create",
            "snapshot",
            "--name",
            args.service,
            "--service",
            args.service,
            "--namespace",
            "checkout",
            "--cluster",
            args.cluster,
            "--start",
            "15m",
            "-o",
            "json",
        ]
    )
    sid = str(uuid.UUID(json.loads(result)["snapshot"]["id"]))
    print(f"Snapshot {sid}", flush=True)
    subprocess.run([*cli, "wait", "snapshot", sid, "--timeout", "4m"], check=True)
    meta = json.loads(subprocess.check_output([*cli, "get", "snapshot", sid]))
    if meta["status"] != "Complete" or int(meta["recordsProcessed"]) != 19:
        raise SystemExit(
            "Expected 19 records. Check the service, capture interval and last API call."
        )
    subprocess.run([*cli, "pull", "snapshot", sid], check=True)
    folder = config.parent / "data" / "snapshots" / sid
    if (folder / "action.jsonl").is_file():
        print(f"Snapshot directory: {folder}")
    else:
        print("Use the snapshot directory shown by speedctl pull.")


if __name__ == "__main__":
    main()
