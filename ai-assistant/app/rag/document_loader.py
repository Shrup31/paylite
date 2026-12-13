"""Document loader for PDF, Markdown, and plain text policy files."""

import hashlib
import logging
import re
from pathlib import Path

import pymupdf

from app.rag.models import DocumentFailure, FileType, LoadedDocument, LoadedPage

logger = logging.getLogger(__name__)

SUPPORTED_EXTENSIONS: dict[str, FileType] = {
    ".pdf": FileType.PDF,
    ".md": FileType.MARKDOWN,
    ".txt": FileType.TEXT,
}

_VERSION_PATTERN = re.compile(
    r"(?im)^(?:\*\*)?version(?:\*\*)?\s*:\s*\**\s*([0-9]+(?:\.[0-9]+)*)"
)


class DocumentLoadError(Exception):
    """Base exception for document loading failures."""


class UnsupportedFileFormatError(DocumentLoadError):
    """Raised when attempting to load a file with an unsupported extension."""


class EmptyDocumentError(DocumentLoadError):
    """Raised when a document is empty or contains no extractable text."""


class CorruptedDocumentError(DocumentLoadError):
    """Raised when a document cannot be decoded or parsed safely."""


def compute_file_hash(raw_bytes: bytes) -> str:
    """Calculate deterministic SHA-256 hash of raw file contents."""
    return hashlib.sha256(raw_bytes).hexdigest()


def compute_document_id(source_key: str) -> str:
    """Calculate deterministic document ID from the normalized source key."""
    return hashlib.sha256(source_key.encode("utf-8")).hexdigest()[:16]


def _extract_version(text: str) -> str:
    """Extract document version from header metadata if present."""
    match = _VERSION_PATTERN.search(text[:1500])
    return match.group(1) if match else "1.0"


class DocumentLoader:
    """Loads PDF, Markdown, and TXT files into standardized `LoadedDocument` objects."""

    def __init__(self, supported_extensions: dict[str, FileType] | None = None) -> None:
        self.supported_extensions = supported_extensions or dict(SUPPORTED_EXTENSIONS)

    def discover_files(self, target_path: Path | str, recursive: bool = True) -> list[Path]:
        """Discover candidate files from a file path or directory path."""
        path = Path(target_path)
        if not path.exists():
            raise FileNotFoundError(f"Document path does not exist: {path}")

        if path.is_file():
            return [path]

        if not path.is_dir():
            raise DocumentLoadError(f"Path is neither a file nor a directory: {path}")

        pattern = "**/*" if recursive else "*"
        files = [p for p in path.glob(pattern) if p.is_file()]
        return sorted(files, key=lambda p: p.as_posix().lower())

    def load_file(
        self,
        file_path: Path | str,
        base_dir: Path | str | None = None,
    ) -> LoadedDocument:
        """Load and parse a single document file into a `LoadedDocument`.

        Args:
            file_path: Path to the document file.
            base_dir: Optional root directory used to compute stable relative IDs.

        Raises:
            FileNotFoundError: If `file_path` does not exist.
            UnsupportedFileFormatError: If file extension is unsupported.
            EmptyDocumentError: If file is empty or contains no extractable text.
            CorruptedDocumentError: If file cannot be parsed or decoded.
        """
        path = Path(file_path)
        if not path.exists() or not path.is_file():
            raise FileNotFoundError(f"Document file not found: {path}")

        ext = path.suffix.lower()
        file_type = self.supported_extensions.get(ext)
        if file_type is None:
            raise UnsupportedFileFormatError(
                f"Unsupported file format '{ext or '<none>'}' for file '{path.name}'. "
                f"Supported formats: {', '.join(sorted(self.supported_extensions))}"
            )

        try:
            raw_bytes = path.read_bytes()
        except OSError as exc:
            raise CorruptedDocumentError(f"Failed to read file '{path.name}': {exc}") from exc

        if len(raw_bytes) == 0:
            raise EmptyDocumentError(f"Document '{path.name}' is empty (0 bytes).")

        file_hash = compute_file_hash(raw_bytes)
        source_key = self._resolve_source_key(path, base_dir)
        document_id = compute_document_id(source_key)

        if file_type == FileType.PDF:
            pages = self._load_pdf_pages(path)
        else:
            pages = self._load_text_pages(path, raw_bytes)

        first_page_text = pages[0].text if pages else ""
        document_version = _extract_version(first_page_text)

        logger.debug(
            "Loaded document '%s' (%s, %d page unit(s), hash=%s)",
            path.name,
            file_type.value,
            len(pages),
            file_hash[:12],
        )

        return LoadedDocument(
            document_id=document_id,
            source=path.name,
            source_path=str(path.resolve()),
            file_type=file_type,
            file_hash=file_hash,
            document_version=document_version,
            pages=pages,
        )

    def load_documents(
        self,
        target_path: Path | str,
        *,
        recursive: bool = True,
        raise_on_error: bool = False,
    ) -> tuple[list[LoadedDocument], list[DocumentFailure]]:
        """Load one file or all files inside a directory.

        Returns a tuple of `(loaded_documents, failures)`. When `raise_on_error` is
        True, the first loading failure is raised immediately.
        """
        target = Path(target_path)
        files = self.discover_files(target, recursive=recursive)
        base_dir = target if target.is_dir() else None

        loaded: list[LoadedDocument] = []
        failures: list[DocumentFailure] = []

        for file_path in files:
            try:
                loaded.append(self.load_file(file_path, base_dir=base_dir))
            except DocumentLoadError as exc:
                if raise_on_error:
                    raise
                logger.warning("Skipping document '%s': %s", file_path.name, exc)
                failures.append(
                    DocumentFailure(
                        source=file_path.name,
                        source_path=str(file_path.resolve()),
                        error_type=type(exc).__name__,
                        error_message=str(exc),
                    )
                )

        return loaded, failures

    @staticmethod
    def _resolve_source_key(path: Path, base_dir: Path | str | None) -> str:
        """Compute deterministic relative source key for document ID generation."""
        if base_dir is not None:
            try:
                return path.resolve().relative_to(Path(base_dir).resolve()).as_posix()
            except ValueError:
                pass
        return path.name

    @staticmethod
    def _load_pdf_pages(path: Path) -> list[LoadedPage]:
        """Extract text page-by-page from a PDF using PyMuPDF."""
        try:
            with pymupdf.open(str(path)) as pdf_doc:
                if pdf_doc.is_encrypted and not pdf_doc.authenticate(""):
                    raise CorruptedDocumentError(
                        f"PDF '{path.name}' is password-protected and cannot be read."
                    )

                pages: list[LoadedPage] = []
                for page_num, page in enumerate(pdf_doc, start=1):
                    text = page.get_text("text") or ""
                    if text.strip():
                        pages.append(LoadedPage(text=text, page_number=page_num))
        except CorruptedDocumentError:
            raise
        except Exception as exc:
            raise CorruptedDocumentError(
                f"Failed to parse PDF document '{path.name}': {exc}"
            ) from exc

        if not pages:
            raise EmptyDocumentError(
                f"PDF document '{path.name}' contains no extractable text."
            )
        return pages

    @staticmethod
    def _load_text_pages(path: Path, raw_bytes: bytes) -> list[LoadedPage]:
        """Decode Markdown or plain text files as UTF-8 while preserving structure."""
        if b"\x00" in raw_bytes:
            raise CorruptedDocumentError(
                f"Text document '{path.name}' contains null binary bytes and appears corrupted."
            )

        try:
            text = raw_bytes.decode("utf-8-sig")
        except UnicodeDecodeError as exc:
            raise CorruptedDocumentError(
                f"Document '{path.name}' is not valid UTF-8 text: {exc}"
            ) from exc

        if not text.strip():
            raise EmptyDocumentError(
                f"Document '{path.name}' contains only whitespace."
            )

        return [LoadedPage(text=text, page_number=None)]
