
import chromadb
from app.config.settings import get_settings

settings = get_settings()

client = chromadb.PersistentClient(
    path=str(settings.resolved_chroma_persist_dir)
)

collection = client.get_collection(
    name=settings.chroma_collection
)

# Fetch total chunks
total_chunks = collection.count()

# Fetch first 5 records
records = collection.get(
    limit=5,
    include=["documents", "metadatas"]
)

# Save output to a text file
output_file = "chroma_output.txt"

with open(output_file, "w", encoding="utf-8") as file:

    file.write(f"Total stored chunks: {total_chunks}\n")

    for i, chunk_id in enumerate(records["ids"]):
        file.write("\n-------------------------\n")
        file.write(f"Chunk ID: {chunk_id}\n")
        file.write(f"Metadata: {records['metadatas'][i]}\n")
        file.write(f"Text: {records['documents'][i]}\n")

print(f"Output successfully saved to: {output_file}")
