"""Shared checkout fixture. Typed SKUs and assertions come from the test."""

import ipaddress
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "build"

# Button, typed SKU, expected total, expected message.
STEPS = [
    ("quickAdd-TAPE-01", "", "$14.04", "Added 25 ft. tape measure."),
    ("quickAdd-BITS-01", "", "$34.59", "Added Impact driver bit set."),
    ("quickAdd-GLOVE-01", "", "$50.80", "Added Work gloves."),
    ("checkoutButton", "", "$50.80", "Demo checkout complete. Total $50.80."),
    ("checkoutButton", "", "$0.00", "Ready to scan"),
    ("addItemButton", "TAPE-01", "$14.04", "Added 25 ft. tape measure."),
    ("addItemButton", "LAMP-01", "$14.04", "Insufficient stock for LAMP-01."),
    ("addItemButton", "UNKNOWN", "$14.04", "Unknown SKU UNKNOWN."),
]


def compile_pos():
    classes = BUILD / "checkout-classes"
    classes.mkdir(parents=True, exist_ok=True)
    sources = sorted((ROOT / "server/src").glob("*/java/speedscale/pos/*.java"))
    subprocess.run(["javac", "--release", "17", "-d", classes, *sources], check=True)
    return classes


def private_ip(value):
    address = ipaddress.IPv4Address(value)
    if not any(
        address in ipaddress.ip_network(net)
        for net in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
    ):
        raise ValueError("Use an RFC 1918 IPv4 address")
    return str(address)
