#!/usr/bin/env python3
"""Drafts the judged queries the search evaluation runs against.

Writes three files into src/test/resources/search-eval/:

  catalogue-5k.csv.gz   every tenth product of the seeded 50,000 - the quality set
  catalogue-50k.csv.gz  the whole seeded catalogue - the latency set
  queries.json          50 queries with graded relevance per external_id

    python generate_catalogue.py --out /tmp/catalogue-50k.csv --seed 20260916
    python draft_judgments.py /tmp/catalogue-50k.csv

Why judgments come from rules rather than from clicking through results: a
person grading 50 queries by hand grades what the search engine happened to
show them, which flatters whatever engine was used to find the candidates.
Here every grade is a predicate over the product's own fields (category, brand,
name, price), written once per query below, so it can be read, argued with and
corrected - and re-running the script after a correction regenerates the file.

The grades are a draft written by Claude Code, not by the shop's owner. The
output carries "status": "draft" until a person has reviewed it.

Grades: 3 = exactly what was asked for, 2 = a good answer, 1 = acceptable,
unlisted = not relevant.
"""
from __future__ import annotations

import csv
import gzip
import io
import json
import re
import sys
from pathlib import Path

OUT_DIR = Path(__file__).resolve().parent.parent / "src" / "test" / "resources" / "search-eval"


def has(pattern: str):
    rx = re.compile(pattern, re.I)
    return lambda p: bool(rx.search(p["name"]))


def cat(*names: str):
    return lambda p: p["category_name"] in names


def brand(*names: str):
    lowered = {n.lower() for n in names}
    return lambda p: p["brand"].lower() in lowered


def price_between(lo: float | None = None, hi: float | None = None):
    def check(p):
        price = float(p["price"])
        return (lo is None or price >= lo) and (hi is None or price <= hi)
    return check


def all_of(*preds):
    return lambda p: all(f(p) for f in preds)


def any_of(*preds):
    return lambda p: any(f(p) for f in preds)


def nothing(_p):
    return False


SHOES = has(r"shoes|sneakers|derby|loafers|boots")

# (id, text, type, split, [(grade, predicate), ...]) - the first predicate a
# product satisfies decides its grade, so list the strictest first.
QUERIES = [
    # --- exact model codes ---------------------------------------------------
    ("code-iphone15", "iphone15", "code", "tuning",
     [(3, has(r"iphone 15\b")), (1, has(r"iphone"))]),
    ("code-g15", "g15 gaming", "code", "tuning",
     [(3, has(r"\bG15 Gaming")), (2, has(r"\bG15\b")), (1, all_of(cat("Laptops"), has("gaming")))]),
    ("code-ps5", "ps5 game", "code", "tuning",
     [(3, has(r"PS5 Game")), (1, cat("Video Games"))]),
    ("code-35ah", "35ah battery", "code", "tuning",
     [(3, has(r"Battery 35Ah")), (1, has(r"Car Battery"))]),
    ("code-18v", "18v drill", "code", "holdout",
     [(3, has(r"Drill 18V")), (1, has(r"Drill"))]),
    ("code-vivobook14", "vivobook 14", "code", "holdout",
     [(3, has(r"VivoBook 14")), (2, has(r"VivoBook"))]),

    # --- brand only -----------------------------------------------------------
    ("brand-samsung", "samsung", "brand", "tuning", [(3, brand("Samsung"))]),
    ("brand-boat", "boat", "brand", "tuning", [(3, brand("boAt"))]),
    ("brand-hawkins", "hawkins", "brand", "tuning", [(3, brand("Hawkins"))]),
    ("brand-redchief", "red chief", "brand", "tuning", [(3, brand("Red Chief"))]),
    ("brand-yamaha", "yamaha", "brand", "holdout", [(3, brand("Yamaha"))]),

    # --- category only --------------------------------------------------------
    ("cat-laptops", "laptops", "category", "tuning", [(3, cat("Laptops"))]),
    ("cat-pet", "pet supplies", "category", "tuning", [(3, cat("Pet Supplies"))]),
    ("cat-footwear", "footwear", "category", "tuning", [(3, cat("Footwear"))]),
    ("cat-music", "musical instruments", "category", "tuning", [(3, cat("Musical Instruments"))]),
    ("cat-videogames", "video games", "category", "holdout", [(3, cat("Video Games"))]),

    # --- vague needs ------------------------------------------------------------
    ("vague-coffee", "something to keep coffee hot", "vague", "tuning",
     [(2, all_of(has(r"water bottle"), has(r"stainless steel"))),
      (1, any_of(has(r"casserole.*insulated"), has(r"electric kettle"), has(r"water bottle")))]),
    ("vague-mom", "gift for mom", "vague", "tuning",
     [(2, has(r"saree")),
      (1, any_of(cat("Women's Fashion"), all_of(cat("Beauty & Personal Care"), has(r"lipstick|serum|cream"))))]),
    ("vague-car", "keep my car shiny", "vague", "tuning",
     [(3, all_of(cat("Automotive"), has(r"polish|wax|shampoo"))), (1, cat("Automotive"))]),
    ("vague-school", "school supplies", "vague", "tuning",
     [(3, has(r"notebook")), (2, cat("Office Products"))]),
    ("vague-fit", "stay fit at home", "vague", "holdout",
     [(3, has(r"dumbbell|yoga mat|skipping rope")), (2, has(r"gym gloves|wrist support")),
      (1, cat("Sports & Outdoors"))]),
    ("vague-music", "learn to play music", "vague", "holdout",
     [(3, all_of(cat("Musical Instruments"), has(r"beginner"))), (2, cat("Musical Instruments"))]),

    # --- typos ------------------------------------------------------------------
    ("typo-samsung", "samsng phone", "typo", "tuning",
     [(3, all_of(brand("Samsung"), cat("Mobiles"))), (1, brand("Samsung"))]),
    ("typo-headphone", "headfone", "typo", "tuning",
     [(3, has(r"headphone")), (1, has(r"airdopes|headset"))]),
    ("typo-laptopbag", "laptpo bag", "typo", "tuning",
     [(3, has(r"laptop backpack|laptop bag")), (1, cat("Bags & Luggage"))]),
    ("typo-cooker", "prssure cooker", "typo", "tuning",
     [(3, has(r"pressure cooker"))]),
    ("typo-guitar", "guitr", "typo", "holdout",
     [(3, has(r"guitar")), (1, has(r"ukulele"))]),
    ("typo-sneakers", "sneekers", "typo", "holdout",
     [(3, has(r"sneakers")), (1, all_of(cat("Footwear"), SHOES))]),

    # --- price phrases ----------------------------------------------------------
    ("price-phone10k", "phone under 10000", "price", "tuning",
     [(3, all_of(cat("Mobiles"), price_between(hi=10000))),
      (1, all_of(cat("Mobiles"), price_between(hi=12000)))]),
    ("price-shoes2k", "shoes above 2000", "price", "tuning",
     [(3, all_of(cat("Footwear"), SHOES, price_between(lo=2000))),
      (1, all_of(cat("Footwear"), price_between(lo=2000)))]),
    ("price-laptop50k", "laptop under 50000", "price", "tuning",
     [(3, all_of(cat("Laptops"), price_between(hi=50000)))]),
    ("price-mixer", "mixer grinder between 2000 and 5000", "price", "tuning",
     [(3, all_of(has(r"mixer grinder"), price_between(2000, 5000))), (1, has(r"mixer grinder"))]),
    ("price-watch2k", "smartwatch under 2000", "price", "holdout",
     [(3, all_of(has(r"smartwatch|colorfit"), price_between(hi=2000))), (1, has(r"smartwatch|colorfit"))]),
    ("price-headphone5k", "headphones under 5k", "price", "holdout",
     [(3, all_of(has(r"headphone"), price_between(hi=5000))),
      (1, all_of(has(r"airdopes|headphone"), price_between(hi=5000)))]),

    # --- Hinglish and Indian terms ----------------------------------------------
    ("hi-chappal", "chappal", "hinglish", "tuning",
     [(3, has(r"flip flops")), (2, has(r"sandals"))]),
    ("hi-kurta-diwali", "kurta for diwali", "hinglish", "tuning",
     [(3, has(r"kurta")), (2, has(r"kurti|festive edition")), (1, has(r"nehru jacket|lehenga|sherwani"))]),
    ("hi-saree", "saree", "hinglish", "tuning", [(3, has(r"saree"))]),
    ("hi-kurti", "kurti", "hinglish", "tuning",
     [(3, has(r"kurti")), (2, all_of(cat("Women's Fashion"), has(r"kurta")))]),
    ("hi-joote", "joote", "hinglish", "holdout",
     [(3, all_of(cat("Footwear"), SHOES)), (2, cat("Footwear"))]),
    ("hi-tawa", "tawa", "hinglish", "holdout",
     [(3, has(r"\btawa\b")), (1, has(r"kadai"))]),

    # --- several attributes at once ---------------------------------------------
    ("multi-shirt", "navy blue slim fit shirt for men", "multi", "tuning",
     [(3, all_of(cat("Men's Fashion"), has(r"navy blue slim fit shirt"))),
      (2, all_of(cat("Men's Fashion"), has(r"slim fit shirt"))),
      (1, all_of(cat("Men's Fashion"), has(r"shirt")))]),
    ("multi-running", "black running shoes size 9", "multi", "tuning",
     [(3, has(r"black running shoes.*uk 9\b")), (2, has(r"black running shoes")), (1, has(r"running shoes"))]),
    ("multi-dress", "peach maxi dress for women", "multi", "tuning",
     [(3, has(r"peach maxi dress")), (2, has(r"maxi dress")), (1, has(r"dress"))]),
    ("multi-puppy", "puppy food 1.2kg", "multi", "tuning",
     [(3, has(r"puppy food 1\.2kg")), (2, has(r"puppy food")), (1, has(r"food 1\.2kg"))]),
    ("multi-bottle", "blue steel water bottle", "multi", "holdout",
     [(3, all_of(has(r"blue water bottle"), has(r"stainless steel"))),
      (2, any_of(has(r"blue water bottle"), all_of(has(r"water bottle"), has(r"stainless steel")))),
      (1, has(r"water bottle"))]),
    ("multi-gaming", "16gb ram gaming laptop", "multi", "holdout",
     [(3, all_of(cat("Laptops"), has(r"gaming"), has(r"16GB"))),
      (2, all_of(cat("Laptops"), has(r"gaming"))), (1, all_of(cat("Laptops"), has(r"16GB")))]),

    # --- should find nothing ----------------------------------------------------
    ("null-helicopter", "helicopter", "null", "tuning", [(3, nothing)]),
    ("null-washing", "washing machine", "null", "tuning", [(3, nothing)]),
    ("null-airline", "airline ticket", "null", "tuning", [(3, nothing)]),
    ("null-necklace", "diamond necklace", "null", "holdout", [(3, nothing)]),
]


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    with open(sys.argv[1], encoding="utf-8") as handle:
        rows = list(csv.DictReader(handle))
    subset = [row for i, row in enumerate(rows) if i % 10 == 0]
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for name, data in (("catalogue-5k.csv.gz", subset), ("catalogue-50k.csv.gz", rows)):
        # mtime=0 keeps the archive byte-identical between runs, so an
        # unchanged catalogue shows no diff.
        with open(OUT_DIR / name, "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as gz:
            text = io.TextIOWrapper(gz, encoding="utf-8", newline="")
            writer = csv.DictWriter(text, fieldnames=list(rows[0].keys()))
            writer.writeheader()
            writer.writerows(data)
            text.flush()

    queries = []
    for qid, text, qtype, split, rules in QUERIES:
        judgments = {}
        for product in subset:
            for grade, predicate in rules:
                if predicate(product):
                    judgments[product["external_id"]] = grade
                    break
        if qtype != "null" and not any(g >= 2 for g in judgments.values()):
            raise SystemExit(f"{qid}: no product graded 2 or 3 - the rule matches nothing")
        if qtype == "null" and judgments:
            raise SystemExit(f"{qid}: a no-results query has relevant products")
        queries.append({"id": qid, "query": text, "type": qtype, "split": split,
                        "judgments": dict(sorted(judgments.items()))})

    document = {
        "status": "draft",
        "note": "Drafted by Claude Code from the rules in tools/draft_judgments.py; "
                "not yet reviewed by the shop's owner.",
        "catalogue": "catalogue-5k.csv.gz: every tenth row of generate_catalogue.py --seed 20260916 --count 50000",
        "grades": {"3": "exact", "2": "good", "1": "acceptable"},
        "queries": queries,
    }
    with open(OUT_DIR / "queries.json", "w", encoding="utf-8", newline="\n") as handle:
        json.dump(document, handle, indent=1, ensure_ascii=False)
        handle.write("\n")

    for q in queries:
        grades = list(q["judgments"].values())
        print(f"{q['split']:8} {q['type']:9} {q['query']:40} "
              f"3:{grades.count(3):3} 2:{grades.count(2):3} 1:{grades.count(1):3}")
    by_split = {s: sum(1 for q in queries if q["split"] == s) for s in ("tuning", "holdout")}
    print(f"{len(queries)} queries, {by_split}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
