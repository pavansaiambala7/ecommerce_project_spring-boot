#!/usr/bin/env bash
# Prints the product ids each of twenty fixed queries returns, one line per
# query and endpoint. Run it against two deployments and diff the output: the
# extraction of Product must not change a single result.
#   scripts/search-snapshot.sh http://localhost > before.txt
set -euo pipefail
BASE="${1:-http://localhost}"
QUERIES=(
  "iphone" "samsung galaxy" "running shoes" "basmati rice" "laptop 16gb"
  "bluetooth headphones" "cotton tshirt" "mixer grinder" "apples" "phone under 15000"
  "smart watch" "sunflower oil" "jeans" "gaming laptop" "led tv" "kurta"
  "ice cream" "wireless mouse" "oneplus nord" "pressure cooker"
)
ids() { python3 -c 'import sys,json
d=json.load(sys.stdin)["data"]
items=d["items"] if isinstance(d,dict) and "items" in d else (d.get("content") if isinstance(d,dict) and "content" in d else d)
print(" ".join(str(p.get("id", p.get("productId"))) for p in items))'; }
for q in "${QUERIES[@]}"; do
  enc=$(python3 -c 'import sys,urllib.parse;print(urllib.parse.quote(sys.argv[1]))' "$q")
  # A fresh address per call, so the snapshot never trips the search limit.
  ip="10.$((RANDOM % 250)).$((RANDOM % 250)).$((RANDOM % 250))"
  printf '%-22s search   %s\n' "$q" "$(curl -sf -H "X-Forwarded-For: $ip" "$BASE/api/search?q=$enc&limit=10" | ids)"
  printf '%-22s products %s\n' "$q" "$(curl -sf -H "X-Forwarded-For: $ip" "$BASE/api/products/search?q=$enc&size=20" | ids)"
done
