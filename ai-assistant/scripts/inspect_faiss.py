
import faiss
import json
from pathlib import Path

# Resolve project root independently of terminal working directory
PROJECT_ROOT = Path(__file__).resolve().parents[1]

index_path = PROJECT_ROOT / "faiss_index" / "index.faiss"
mapping_path = PROJECT_ROOT / "faiss_index" / "id_mapping.json"

if not index_path.exists():
    raise FileNotFoundError(f"FAISS index not found: {index_path}")

index = faiss.read_index(str(index_path))

print("========== FAISS INSPECTION ==========")
print("Index path:", index_path)
print("Total vectors:", index.ntotal)
print("Vector dimension:", index.d)
print("Index type:", type(index).__name__)

if mapping_path.exists():
    with open(mapping_path, "r", encoding="utf-8") as f:
        mapping = json.load(f)

    print("Mapping entries:", len(mapping))
else:
    print("Mapping file not found!")

print("======================================")
