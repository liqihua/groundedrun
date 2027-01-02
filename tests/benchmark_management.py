"""Sequential loopback benchmark on a private check_tenant_upgrade fixture. Writes same-role grants."""
import argparse
from http.client import HTTPConnection
import json
from math import ceil
import os
from statistics import mean, median
from time import perf_counter_ns
from urllib.parse import urlsplit
from urllib.request import Request

from check_tenant_upgrade import login


def measure(manifest, warmup, count):
    with open(manifest) as source:
        fixture, _ = json.load(source)
    library = fixture["library"]
    reader = fixture["members"][0]
    url = urlsplit(os.environ["GROUNDEDRUN_TEST_API"])
    if url.scheme != "http" or url.hostname not in ("127.0.0.1", "localhost"):
        raise ValueError("Only disposable loopback APIs are supported")
    if count < 1 or warmup < 0:
        raise ValueError("Invalid benchmark sample count")
    client = login("admin")
    request = Request(client.base + "/libraries")
    for handler in client.http.handlers:
        if hasattr(handler, "cookiejar"):
            handler.cookiejar.add_cookie_header(request)
    headers = {"Cookie": request.get_header("Cookie"), "X-GroundedRun": "1", "Content-Type": "application/json"}
    conn = HTTPConnection(url.hostname, url.port, timeout=10)
    grant = json.dumps({"username": reader, "role": "READER"})
    for method, path, body, expected in [
        ("GET", f"/knowledge/documents?libraryId={library}", None, 200),
        ("PUT", f"/libraries/{library}/members", grant, 204),
    ]:
        samples = []
        for i in range(warmup + count):
            start = perf_counter_ns()
            conn.request(method, path, body, headers)
            response = conn.getresponse()
            response.read()
            elapsed = (perf_counter_ns() - start) / 1e6
            if response.status != expected:
                raise AssertionError((method, response.status))
            if i >= warmup:
                samples.append(elapsed)
        print(method, len(samples), "mean/p50/p95 ms", *(round(x, 3) for x in
              (mean(samples), median(samples), sorted(samples)[ceil(.95 * count) - 1])))
    conn.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest")
    parser.add_argument("--warmup", type=int, default=100)
    parser.add_argument("--count", type=int, default=500)
    args = parser.parse_args()
    measure(args.manifest, args.warmup, args.count)
