"""Compare the Java staging export with independently computed CRC-32 buckets."""

import argparse
import csv
import zlib
from pathlib import Path


def check(path):
    counts = [0, 0, 0]
    with path.open(encoding="utf-8", newline="") as source:
        rows = csv.reader(source)
        for number in range(1, 10_001):
            subject = f"user-{number:03d}"
            key = f"acme|research|staging|report-v2|cohort-1|{subject}"
            bucket = zlib.crc32(key.encode("utf-8")) % 10_000
            row = next(rows, None)
            if row != [subject, str(bucket)]:
                raise SystemExit(f"{subject}: expected bucket {bucket}, got row {row}")
            for index, threshold in enumerate((1000, 2500, 5000)):
                counts[index] += bucket < threshold
        if next(rows, None) is not None:
            raise SystemExit("Unexpected rows after user-10000")

    if counts != [1007, 2526, 5045]:
        raise SystemExit(f"Unexpected staging distribution: {counts}")
    print(f"10,000 matches. Selected at 10%, 25%, 50%: {counts}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path)
    args = parser.parse_args()
    if not args.export.is_file():
        parser.error(f"Missing Java export: {args.export}")
    check(args.export)
