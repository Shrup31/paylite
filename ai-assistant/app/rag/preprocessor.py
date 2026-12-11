"""Text preprocessing utilities for cleaning policy documents safely."""

import re
import unicodedata

from app.rag.document_loader import EmptyDocumentError
from app.rag.models import LoadedDocument, LoadedPage

# Control characters excluding tab (\x09) and newline (\x0a)
_CONTROL_CHARS_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_ZERO_WIDTH_RE = re.compile(r"[\ufeff\u200b\u200c\u200d\ufffd]")
_MULTI_BLANK_LINES_RE = re.compile(r"\n{3,}")
_LINE_INDENT_AND_BODY_RE = re.compile(r"^( *)(.*)$")
_INTERNAL_WHITESPACE_RE = re.compile(r"[ \t]{2,}")


class TextPreprocessor:
    """Cleans extracted document text while preserving policy structure and Unicode."""

    def clean(self, text: str) -> str:
        """Normalize whitespace, control artifacts, and blank lines in extracted text."""
        if not text:
            return ""

        normalized = unicodedata.normalize("NFC", text)
        normalized = normalized.replace("\r\n", "\n").replace("\r", "\n")
        normalized = _CONTROL_CHARS_RE.sub("", normalized)
        normalized = _ZERO_WIDTH_RE.sub("", normalized)

        cleaned_lines: list[str] = []
        for raw_line in normalized.split("\n"):
            stripped_right = raw_line.rstrip(" \t")
            if not stripped_right.strip():
                cleaned_lines.append("")
                continue

            match = _LINE_INDENT_AND_BODY_RE.match(stripped_right.replace("\t", "    "))
            if match is None:
                cleaned_lines.append(stripped_right)
                continue

            indent, body = match.groups()
            # Preserve shallow indentation (e.g., nested lists) while collapsing inner spaces.
            preserved_indent = indent if len(indent) <= 8 else "    "
            collapsed_body = _INTERNAL_WHITESPACE_RE.sub(" ", body.strip())
            cleaned_lines.append(f"{preserved_indent}{collapsed_body}")

        joined = "\n".join(cleaned_lines)
        joined = _MULTI_BLANK_LINES_RE.sub("\n\n", joined)
        return joined.strip()

    def preprocess_document(self, document: LoadedDocument) -> LoadedDocument:
        """Clean every page of a `LoadedDocument`, dropping pages empty after cleaning."""
        cleaned_pages: list[LoadedPage] = []
        for page in document.pages:
            cleaned_text = self.clean(page.text)
            if cleaned_text:
                cleaned_pages.append(
                    LoadedPage(text=cleaned_text, page_number=page.page_number)
                )

        if not cleaned_pages:
            raise EmptyDocumentError(
                f"Document '{document.source}' has no remaining text after preprocessing."
            )

        return document.model_copy(update={"pages": cleaned_pages})
