"""Render the private GKE Service for review without changing the cluster."""

import argparse

from checkout import BUILD, ROOT, private_ip


def render(source):
    template = (ROOT / "gke/private-service.yaml.in").read_text()
    if template.count("REGISTER_PRIVATE_IPV4/32") != 1:
        raise ValueError("Expected exactly one Windows source address")
    return template.replace("REGISTER_PRIVATE_IPV4", private_ip(source))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, type=private_ip)
    args = parser.parse_args()
    BUILD.mkdir(exist_ok=True)
    target = BUILD / "private-service.yaml"
    target.write_text(render(args.source))
    print(f"Review {target} before creating the internal load balancer.")
