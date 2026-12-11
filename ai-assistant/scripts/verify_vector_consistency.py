
import json
from pathlib import Path

import chromadb
import faiss

from app.config.settings import get_settings

# Load settings
settings = get_settings()

# Project root
ROOT = Path(__file__).resolve().parents[1]

# Load FAISS index
index_path = ROOT / "faiss_index" / "index.faiss"

index = faiss.read_index(str(index_path))

# Load FAISS mapping
mapping_path = ROOT / "faiss_index" / "id_mapping.json"

with open(mapping_path, "r", encoding="utf-8") as f:
    mapping = json.load(f)

chunk_ids = mapping["chunk_ids"]

# Connect to ChromaDB
client = chromadb.PersistentClient(
    path=str(settings.resolved_chroma_persist_dir)
)

collection = client.get_collection(
    name=settings.chroma_collection
)

# Fetch total ChromaDB chunks
total_chunks = collection.count()

# Retrieve all IDs from ChromaDB
records = collection.get(
    include=[]
)

chroma_ids = set(records["ids"])
faiss_ids = set(chunk_ids)

# Compare IDs
missing_ids = faiss_ids - chroma_ids
extra_ids = chroma_ids - faiss_ids

# Verify consistency
print("\n========== VECTOR CONSISTENCY ==========")

print("FAISS vectors:", index.ntotal)
print("FAISS mapping IDs:", len(chunk_ids))
print("ChromaDB chunks:", total_chunks)

print("Matched IDs:", len(faiss_ids & chroma_ids))
print("Missing IDs:", len(missing_ids))
print("Extra IDs:", len(extra_ids))

if (
    index.ntotal == len(chunk_ids)
    and len(chunk_ids) == total_chunks
    and not missing_ids
    and not extra_ids
):
    print("\nRESULT: ALL CHECKS PASSED")

else:
    print("\nRESULT: CONSISTENCY ISSUE FOUND")

    if missing_ids:
        print("\nMissing IDs:")
        for chunk_id in missing_ids:
            print(chunk_id)

    if extra_ids:
        print("\nExtra IDs:")
        for chunk_id in extra_ids:
            print(chunk_id)

print("========================================")
