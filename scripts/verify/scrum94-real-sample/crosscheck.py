#!/usr/bin/env python3
"""SCRUM-94: cross-check a frozen KAMIS sample against the loaded DB and the I-0~I-3 responses.

Independent of the BE code: the regional daily value is recomputed here from ``market_rows.csv``
(median of VALID market prices, as in ML ``region_daily``), and the display rules are applied as
written in ``docs/price/price-read-api.md`` (HALF_UP integer KRW, D33 comparison).

Output holds counts, dates, keys and SHA-256 digests only. A price value is never printed,
including on a mismatch (only the key and the field name are shown).

Inputs: the snapshot CSV, the ML service catalog, two TSV dumps made with the ``*.sql`` files next
to this script (``mysql -N -B``), and the base URL of a BE whose read API is on. Standard library
only. Exit status: 0 no mismatch, 1 at least one mismatch.

    python -I crosscheck.py --market-rows <snapshot>/market_rows.csv \
        --catalog <ml>/config/kamis_service_catalog.json \
        --actuals-tsv actuals.tsv --markets-tsv markets.tsv \
        --base-url http://127.0.0.1:18094 --from 2026-11-27 --to 2026-12-06
"""

import argparse
import csv
import hashlib
import json
import sys
import urllib.error
import urllib.request
from collections import Counter, defaultdict
from datetime import date, timedelta
from decimal import ROUND_HALF_UP, Decimal
from fractions import Fraction

# BE price_item ids of the two service items (docs/price/price-read-api.md 6.4).
ITEM_IDS = {"onion": 101, "apple": 102}
CALC_RULE_VERSION = "REGION_MEDIAN_V1"

checks = Counter()
mismatches = []


def check(area, key, field, expected, actual):
    checks[area] += 1
    if expected != actual:
        mismatches.append(f"{area} {key} {field}")


def digest(lines):
    return hashlib.sha256("\n".join(sorted(lines)).encode("utf-8")).hexdigest()


def median(values):
    ordered = sorted(values)
    mid = len(ordered) // 2
    if len(ordered) % 2:
        return Fraction(ordered[mid])
    return Fraction(ordered[mid - 1] + ordered[mid], 2)


def shown(price):
    """Stored value -> displayed integer KRW (HALF_UP). Prices are positive."""
    if price is None:
        return None
    return int((price.numerator * 2 + price.denominator) // (price.denominator * 2))


def from_sample(path):
    cells = defaultdict(dict)
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            if row["row_type"] != "MARKET" or row["date_status"] != "VALID":
                sys.exit("unexpected row type or date status in sample")
            if row["disposition"] not in ("OBSERVATION", "NULL_PRICE"):
                sys.exit("unexpected disposition in sample")
            key = (row["request_country_code"], ITEM_IDS[row["item_key"]], row["obs_date"])
            official = row["market_code_status"] == "OFFICIAL_TABLE"
            market = (
                "CONFIRMED" if official else "UNKNOWN",
                row["market_code"] if official else "",
                row["src_marketname"],
            )
            if market in cells[key]:
                sys.exit("duplicate market row in sample")
            valid = row["price_status"] == "VALID"
            cells[key][market] = int(row["price_krw"]) if valid else None
    result = {}
    for key, cell in cells.items():
        valid = {m: v for m, v in cell.items() if v is not None}
        result[key] = {
            "status": "TRADED" if valid else "MISSING",
            "price": median(valid.values()) if valid else None,
            "valid": len(valid),
            "missing": len(cell) - len(valid),
            "markets": frozenset(valid),
        }
    return result


def from_db(actuals_tsv, markets_tsv):
    links = defaultdict(set)
    with open(markets_tsv, encoding="utf-8") as f:
        for line in f.read().splitlines():
            region, item, day, status, code, name = line.split("\t")
            links[(region, int(item), day)].add((status, "" if code == "NULL" else code, name))
    result = {}
    rules = Counter()
    with open(actuals_tsv, encoding="utf-8") as f:
        for line in f.read().splitlines():
            region, item, day, status, price, valid, missing, rule = line.split("\t")
            key = (region, int(item), day)
            if key in result:
                sys.exit("duplicate series-day in DB dump")
            rules[rule] += 1
            result[key] = {
                "status": status,
                "price": None if price == "NULL" else Fraction(price),
                "valid": int(valid),
                "missing": int(missing),
                "markets": frozenset(links.get(key, ())),
            }
    return result, rules


def expected_views(days):
    """Per series: date-descending daily rows and the comparison of each row."""
    series = defaultdict(list)
    for (region, item, day), value in days.items():
        series[(region, item)].append((day, value))
    views = {}
    for key, rows in series.items():
        rows.sort()
        previous = None  # (date, displayed price) of the last TRADED day before the current one
        out = []
        for day, value in rows:
            price = shown(value["price"])
            comparison = (None, None, None)
            if value["status"] == "TRADED":
                if previous is not None:
                    amount = price - previous[1]
                    rate = (Decimal(amount) * 100 / Decimal(previous[1])).quantize(
                        Decimal("0.1"), rounding=ROUND_HALF_UP
                    )
                    comparison = (previous[0], amount, rate)
                previous = (day, price)
            out.append((day, price, value["status"], comparison))
        out.reverse()
        views[key] = out
    return views


def get(base, path):
    try:
        with urllib.request.urlopen(base + path, timeout=30) as response:
            return response.status, json.loads(response.read().decode("utf-8"), parse_float=Decimal)
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read().decode("utf-8"))


def comparison_of(body):
    rate = body["changeRate"]
    return (
        body["comparisonDate"],
        body["changeAmount"],
        None if rate is None else Decimal(rate),
    )


def envelope(area, key, body, extra):
    check(area, key, "keys", True, set(body) == extra | {"source", "priceType", "currency", "collectedAt"})
    check(area, key, "source", "KAMIS", body.get("source"))
    check(area, key, "priceType", "RETAIL", body.get("priceType"))
    check(area, key, "currency", "KRW", body.get("currency"))
    check(area, key, "collectedAt", None, body.get("collectedAt"))


def check_api(origin, views, base, catalog, start, end):
    """Compare I-0~I-3 with the views derived from ``origin`` (sample or db)."""
    regions = [(r["country_code"], r["name"]) for r in catalog["regions"]]
    items = {
        ITEM_IDS[i["key"]]: (i["item_name"], i["kind_name"], i["rank_name"], i["unit"])
        for i in catalog["items"]
        if i["key"] in ITEM_IDS
    }
    catalog_items = [
        {"itemId": n, "name": v[0], "kind": v[1], "grade": v[2], "unit": v[3]}
        for n, v in sorted(items.items())
    ]

    status, body = get(base, "/api/v1/price-regions")
    area = f"{origin}/I-0"
    check(area, "-", "http", 200, status)
    check(area, "-", "count", len(regions), len(body))
    for (code, name), actual in zip(regions, body):
        check(area, code, "region", {"regionCode": code, "name": name}, actual)

    area = f"{origin}/I-1"
    for code in [None] + [c for c, _ in regions]:
        status, body = get(base, "/api/v1/items" + ("" if code is None else f"?region={code}"))
        check(area, code, "http", 200, status)
        check(area, code, "items", catalog_items, body)

    api_lines = []
    for code, _ in regions:
        status, body = get(base, f"/api/v1/prices/latest?region={code}")
        area = f"{origin}/I-2"
        check(area, code, "http", 200, status)
        envelope(area, code, body, {"region", "baseDate", "items"})
        base_date = max((views[(code, i)][0][0] for i in items if (code, i) in views), default=None)
        check(area, code, "baseDate", base_date, body["baseDate"])
        expected = {
            i: views[(code, i)][0]
            for i in items
            if (code, i) in views and views[(code, i)][0][0] == base_date
        }
        actual = {row["item"]["itemId"]: row for row in body["items"]}
        check(area, code, "itemIds", sorted(expected), sorted(actual))
        for item, (_, price, row_status, comparison) in expected.items():
            row = actual.get(item)
            if row is None:
                continue
            key = f"{code}/{item}"
            check(area, key, "name", items[item][0], row["item"]["name"])
            check(area, key, "unit", items[item][3], row["unit"])
            check(area, key, "price", price, row["price"])
            check(area, key, "status", row_status, row["status"])
            check(area, key, "comparison", comparison, comparison_of(row))

        for item in items:
            key = f"{code}/{item}"
            rows = views.get((code, item), [])
            query = f"/api/v1/prices?itemId={item}&region={code}"
            status, body = get(base, f"{query}&from={start}&to={end}")
            area = f"{origin}/I-3"
            check(area, key, "http", 200, status)
            envelope(area, key, body, {"item", "region", "unit", "latest", "prices"})
            check(area, key, "item", {"itemId": item, "name": items[item][0]}, body["item"])
            check(area, key, "region", code, body["region"])
            check(area, key, "unit", items[item][3], body["unit"])
            check(area, key, "dates", [r[0] for r in rows], [p["date"] for p in body["prices"]])
            actual = {p["date"]: p for p in body["prices"]}
            for day, price, row_status, _ in rows:
                point = actual.get(day, {})
                check(f"{origin}/I-3-daily", f"{key}/{day}", "price+status", (price, row_status),
                      (point.get("price"), point.get("status")))
            api_lines += [f"{code}|{item}|{p['date']}|{p['status']}|{p['price']}" for p in body["prices"]]
            latest = body["latest"]
            if not rows:
                check(area, key, "latest", None, latest)
                continue
            day, price, row_status, comparison = rows[0]
            check(area, key, "latest.date+price+status", (day, price, row_status),
                  (latest["date"], latest["price"], latest["status"]))
            check(area, key, "latest.comparison", comparison, comparison_of(latest))

            # Single-day windows: inclusive bounds, and a day without a source row returns nothing.
            current = date.fromisoformat(start)
            while current <= date.fromisoformat(end):
                iso = current.isoformat()
                status, window = get(base, f"{query}&from={iso}&to={iso}")
                area = f"{origin}/I-3-one-day"
                check(area, f"{key}/{iso}", "http", 200, status)
                check(area, f"{key}/{iso}", "prices",
                      [(r[0], r[1], r[2]) for r in rows if r[0] == iso],
                      [(p["date"], p["price"], p["status"]) for p in window["prices"]])
                check(area, f"{key}/{iso}", "latest.date", rows[0][0], window["latest"]["date"])
                current += timedelta(days=1)
    return api_lines


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--market-rows", required=True)
    parser.add_argument("--catalog", required=True)
    parser.add_argument("--actuals-tsv", required=True)
    parser.add_argument("--markets-tsv", required=True)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--from", dest="start", required=True)
    parser.add_argument("--to", dest="end", required=True)
    args = parser.parse_args()
    if not args.base_url.startswith(("http://127.0.0.1:", "http://localhost:")):
        sys.exit("base URL must be a local address")

    with open(args.catalog, encoding="utf-8") as f:
        catalog = json.load(f)
    sample = from_sample(args.market_rows)
    db, rules = from_db(args.actuals_tsv, args.markets_tsv)

    check("sample-vs-db", "-", "series-days", sorted(sample), sorted(db))
    for key in sorted(set(sample) & set(db)):
        label = "/".join(map(str, key))
        for field in ("status", "price", "valid", "missing", "markets"):
            check("sample-vs-db", label, field, sample[key][field], db[key][field])
    check("sample-vs-db", "-", "calc_rule_version", [CALC_RULE_VERSION], sorted(rules))

    check_api("sample", expected_views(sample), args.base_url, catalog, args.start, args.end)
    api_lines = check_api("db", expected_views(db), args.base_url, catalog, args.start, args.end)

    def lines(days):
        return [
            f"{r}|{i}|{d}|{v['status']}|{shown(v['price'])}"
            for (r, i, d), v in days.items()
            if args.start <= d <= args.end
        ]

    def stored(days):
        return [f"{r}|{i}|{d}|{v['status']}|{v['price']}|{v['valid']}|{v['missing']}"
                for (r, i, d), v in days.items()]

    markets = {(key[0], m) for key, v in sample.items() for m in v["markets"]}
    summary = {
        "seriesDays": {"sample": len(sample), "db": len(db)},
        "series": len({(r, i) for r, i, _ in sample}),
        "regions": len({r for r, _, _ in sample}),
        "dates": sorted({d for _, _, d in sample}),
        "statusDays": dict(sorted(Counter(v["status"] for v in sample.values()).items())),
        "daysWithDashMarket": sum(1 for v in sample.values() if v["missing"]),
        "nonIntegerMedianDays": sum(
            1 for v in sample.values() if v["price"] is not None and v["price"].denominator != 1
        ),
        "validMarketLinks": sum(v["valid"] for v in sample.values()),
        "marketsByStatus": dict(sorted(Counter(m[0] for _, m in markets).items())),
        "regionsWithOnlyUnknownMarkets": sorted(
            r for r in {r for r, _ in markets} if {m[0] for x, m in markets if x == r} == {"UNKNOWN"}
        ),
        "storedValueSha256": {"sample": digest(stored(sample)), "db": digest(stored(db))},
        "displayValueSha256": {
            "sample": digest(lines(sample)),
            "db": digest(lines(db)),
            "api": digest(api_lines),
        },
        "checks": dict(sorted(checks.items())),
        "checksTotal": sum(checks.values()),
        "mismatches": len(mismatches),
    }
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    for line in mismatches[:50]:
        print("MISMATCH", line)
    return 1 if mismatches else 0


if __name__ == "__main__":
    sys.exit(main())
