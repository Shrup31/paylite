
import json
from pathlib import Path

mapping_path = (
    Path(__file__).resolve().parents[1]
    / "faiss_index"
    / "id_mapping.json"
)

with open(mapping_path, "r", encoding="utf-8") as f:
    mapping = json.load(f)

print("Mapping type:", type(mapping).__name__)
print("Top-level entries:", len(mapping))

print("\nMapping structure:")

if isinstance(mapping, dict):
    for key, value in mapping.items():
        print(f"\nKey: {key}")
        print("Value type:", type(value).__name__)

        if isinstance(value, list):
            print("Number of items:", len(value))
        elif isinstance(value, dict):
            print("Nested entries:", len(value))

        print("Sample:", str(value)[:300])

elif isinstance(mapping, list):
    print("Total items:", len(mapping))
    print("Sample:", mapping[:3])
