"""Recursive character-based text splitter with deterministic chunk metadata."""

from bisect import bisect_right
from datetime import datetime, timezone
import re
from typing import Sequence

from app.rag.models import ChunkMetadata, FileType, LoadedDocument, LoadedPage, TextChunk

_SENTENCE_SPLIT_RE = re.compile(r"(?<=[.!?])\s+")

_Span = tuple[int, int]
_SpanPart = tuple[str, str, tuple[_Span, ...]]


def _trim_to_word_boundary(text: str, max_chars: int) -> str:
    """Return a trailing slice of at most `max_chars`, preferring a word boundary."""
    if max_chars <= 0 or not text:
        return ""
    if len(text) <= max_chars:
        return text

    tail = text[-max_chars:]
    first_space = tail.find(" ")
    if 0 <= first_space < len(tail) - 1:
        trimmed = tail[first_space + 1 :].lstrip()
        if trimmed:
            return trimmed
    return tail


class RecursiveTextSplitter:
    """Splits documents recursively while preserving structure, overlap, and metadata."""

    DEFAULT_SEPARATORS: tuple[str, ...] = ("\n\n", "\n", "__SENTENCE__", " ", "")

    def __init__(
        self,
        chunk_size: int = 800,
        chunk_overlap: int = 150,
        separators: tuple[str, ...] | None = None,
    ) -> None:
        if chunk_size <= 0:
            raise ValueError(f"chunk_size must be positive, got {chunk_size}.")
        if chunk_overlap < 0:
            raise ValueError(f"chunk_overlap must be non-negative, got {chunk_overlap}.")
        if chunk_overlap >= chunk_size:
            raise ValueError(
                f"chunk_overlap ({chunk_overlap}) must be less than chunk_size ({chunk_size})."
            )

        self.chunk_size = chunk_size
        self.chunk_overlap = chunk_overlap
        self.separators = separators or self.DEFAULT_SEPARATORS

    def split_text(self, text: str) -> list[str]:
        """Split a text string into overlapping chunks up to `chunk_size` characters."""
        return [chunk_text for chunk_text, _ in self._split_text_with_spans(text)]

    def split_document(
        self,
        document: LoadedDocument,
        ingested_at: str | None = None,
    ) -> list[TextChunk]:
        """Split a `LoadedDocument` into `TextChunk` items with deterministic metadata."""
        timestamp = ingested_at or datetime.now(timezone.utc).isoformat()
        raw_chunks: list[tuple[int | None, int | None, int | None, str]] = []

        if document.file_type == FileType.PDF and any(
            page.page_number is not None for page in document.pages
        ):
            raw_chunks = self._split_pdf_pages(document.pages)
        else:
            for page in document.pages:
                page_chunks = self.split_text(page.text)
                for chunk_text in page_chunks:
                    if chunk_text.strip():
                        raw_chunks.append(
                            (page.page_number, page.page_number, page.page_number, chunk_text)
                        )

        total_chunks = len(raw_chunks)
        if total_chunks == 0:
            return []

        chunks: list[TextChunk] = []
        for idx, (page_number, page_start, page_end, chunk_text) in enumerate(raw_chunks):
            chunk_id = f"{document.document_id}_c{idx:04d}"
            metadata = ChunkMetadata(
                chunk_id=chunk_id,
                document_id=document.document_id,
                source=document.source,
                file_type=document.file_type,
                page_number=page_number,
                page_start=page_start,
                page_end=page_end,
                chunk_index=idx,
                total_chunks=total_chunks,
                file_hash=document.file_hash,
                ingested_at=timestamp,
                document_version=document.document_version,
                char_count=len(chunk_text),
            )
            chunks.append(TextChunk(chunk_id=chunk_id, text=chunk_text, metadata=metadata))

        return chunks

    def _split_pdf_pages(
        self,
        pages: Sequence[LoadedPage],
    ) -> list[tuple[int | None, int | None, int | None, str]]:
        """Combine consecutive PDF pages continuously and map each chunk to its exact page span."""
        parts: list[str] = []
        page_spans: list[tuple[int, int, int]] = []
        cursor = 0

        for page in pages:
            if not page.text or not page.text.strip():
                continue

            if parts:
                prev = parts[-1]
                # Preserve a single newline transition across pages without inserting
                # artificial paragraph breaks (`\n\n`) at page boundaries.
                joiner = "" if (prev.endswith("\n") or page.text.startswith("\n")) else "\n"
                if joiner:
                    parts.append(joiner)
                    cursor += len(joiner)

            start = cursor
            parts.append(page.text)
            cursor += len(page.text)
            if page.page_number is not None:
                page_spans.append((start, cursor, page.page_number))

        if not parts:
            return []

        combined_text = "".join(parts)
        page_starts = [span[0] for span in page_spans]
        raw_chunks: list[tuple[int | None, int | None, int | None, str]] = []

        for chunk_text, chunk_spans in self._split_text_with_spans(combined_text):
            if not chunk_text.strip():
                continue
            page_start, page_end = self._resolve_page_range(
                chunk_spans=chunk_spans,
                page_spans=page_spans,
                page_starts=page_starts,
                combined_text=combined_text,
            )
            raw_chunks.append((page_start, page_start, page_end, chunk_text))

        return raw_chunks

    @staticmethod
    def _resolve_page_range(
        *,
        chunk_spans: tuple[_Span, ...],
        page_spans: list[tuple[int, int, int]],
        page_starts: list[int],
        combined_text: str,
    ) -> tuple[int | None, int | None]:
        """Determine exact `(page_start, page_end)` from non-whitespace span intersections."""
        if not page_spans or not chunk_spans:
            return None, None

        contributing: list[int] = []
        for span_start, span_end in chunk_spans:
            if span_start >= span_end:
                continue
            idx = max(0, bisect_right(page_starts, span_start) - 1)
            while idx < len(page_spans) and page_spans[idx][0] < span_end:
                p_start, p_end, page_num = page_spans[idx]
                ov_start = max(span_start, p_start)
                ov_end = min(span_end, p_end)
                if ov_start < ov_end and combined_text[ov_start:ov_end].strip():
                    contributing.append(page_num)
                idx += 1

        if not contributing:
            return None, None
        return min(contributing), max(contributing)

    def _split_text_with_spans(
        self,
        text: str,
    ) -> list[tuple[str, tuple[_Span, ...]]]:
        """Split `text` into `(chunk_text, source_spans)` using the recursive algorithm."""
        cleaned = text.strip()
        if not cleaned:
            return []

        leading_ws = len(text) - len(text.lstrip())
        if len(cleaned) <= self.chunk_size:
            return [(cleaned, ((leading_ws, leading_ws + len(cleaned)),))]

        pieces = self._split_into_atomic_pieces(
            cleaned,
            sep_index=0,
            outer_joiner="",
            base_offset=leading_ws,
        )
        return self._merge_pieces_with_overlap(pieces)

    def _split_into_atomic_pieces(
        self,
        text: str,
        sep_index: int,
        outer_joiner: str,
        base_offset: int = 0,
    ) -> list[_SpanPart]:
        """Recursively break `text` into `(piece, joiner_before, spans)` units <= `chunk_size`."""
        if len(text) <= self.chunk_size:
            return (
                [(text, outer_joiner, ((base_offset, base_offset + len(text)),))]
                if text.strip()
                else []
            )

        if sep_index >= len(self.separators):
            return self._char_fallback_pieces(text, outer_joiner, base_offset)

        sep = self.separators[sep_index]
        if sep == "":
            return self._char_fallback_pieces(text, outer_joiner, base_offset)

        raw_parts: list[tuple[str, int]] = []
        if sep == "__SENTENCE__":
            pos = 0
            for match in _SENTENCE_SPLIT_RE.finditer(text):
                part = text[pos : match.start()]
                if part and part.strip():
                    raw_parts.append((part, base_offset + pos))
                pos = match.end()
            tail_part = text[pos:]
            if tail_part and tail_part.strip():
                raw_parts.append((tail_part, base_offset + pos))
            joiner = " "
        else:
            pos = 0
            sep_len = len(sep)
            while True:
                idx = text.find(sep, pos)
                if idx == -1:
                    part = text[pos:]
                    if part and part.strip():
                        raw_parts.append((part, base_offset + pos))
                    break
                part = text[pos:idx]
                if part and part.strip():
                    raw_parts.append((part, base_offset + pos))
                pos = idx + sep_len
            joiner = sep

        if len(raw_parts) <= 1:
            return self._split_into_atomic_pieces(
                text,
                sep_index + 1,
                outer_joiner,
                base_offset,
            )

        result: list[_SpanPart] = []
        for idx, (part, part_offset) in enumerate(raw_parts):
            effective_joiner = outer_joiner if idx == 0 else joiner
            if len(part) <= self.chunk_size:
                result.append(
                    (part, effective_joiner, ((part_offset, part_offset + len(part)),))
                )
            else:
                result.extend(
                    self._split_into_atomic_pieces(
                        part,
                        sep_index + 1,
                        effective_joiner,
                        part_offset,
                    )
                )
        return result

    def _char_fallback_pieces(
        self,
        text: str,
        outer_joiner: str,
        base_offset: int = 0,
    ) -> list[_SpanPart]:
        """Split unbroken strings into slices small enough to preserve overlap."""
        step = max(1, self.chunk_size - self.chunk_overlap)
        pieces: list[_SpanPart] = []
        for i in range(0, len(text), step):
            slice_text = text[i : i + step]
            if slice_text.strip():
                pieces.append(
                    (
                        slice_text,
                        outer_joiner if i == 0 else "",
                        ((base_offset + i, base_offset + i + len(slice_text)),),
                    )
                )
        return pieces

    def _merge_pieces_with_overlap(
        self,
        pieces: list[_SpanPart],
    ) -> list[tuple[str, tuple[_Span, ...]]]:
        """Merge atomic pieces into chunks <= `chunk_size` maintaining `chunk_overlap`."""
        chunks: list[tuple[str, tuple[_Span, ...]]] = []
        current_parts: list[_SpanPart] = []

        for piece, joiner, spans in pieces:
            if not current_parts:
                current_parts.append((piece, "", spans))
                continue

            candidate = self._render_parts(current_parts) + joiner + piece
            if len(candidate) <= self.chunk_size:
                current_parts.append((piece, joiner, spans))
                continue

            rendered = self._render_parts(current_parts)
            emitted = rendered.strip()
            if emitted:
                chunks.append((emitted, self._extract_trimmed_spans(current_parts, rendered)))

            current_parts = self._build_overlap_seed(
                rendered=rendered,
                emitted=emitted,
                current_parts=current_parts,
                next_joiner=joiner,
                next_piece=piece,
            )
            if current_parts:
                overlap_joiner = joiner if joiner in ("\n\n", "\n", " ") else ""
                candidate_with_overlap = (
                    self._render_parts(current_parts) + overlap_joiner + piece
                )
                if len(candidate_with_overlap) <= self.chunk_size:
                    current_parts.append((piece, overlap_joiner, spans))
                else:
                    current_parts = [(piece, "", spans)]
            else:
                current_parts = [(piece, "", spans)]

        final_rendered = self._render_parts(current_parts)
        final_chunk = final_rendered.strip()
        if final_chunk:
            chunks.append(
                (final_chunk, self._extract_trimmed_spans(current_parts, final_rendered))
            )

        return chunks

    def _build_overlap_seed(
        self,
        rendered: str,
        emitted: str,
        current_parts: list[_SpanPart],
        next_joiner: str,
        next_piece: str,
    ) -> list[_SpanPart]:
        """Select trailing context up to `chunk_overlap` chars to seed the next chunk."""
        if self.chunk_overlap == 0 or not emitted:
            return []

        max_allowed = max(0, self.chunk_size - len(next_piece) - len(next_joiner))
        target_overlap = min(self.chunk_overlap, max_allowed)
        if target_overlap <= 0:
            return []

        # Prefer keeping whole trailing pieces if they fit within target_overlap.
        kept: list[_SpanPart] = list(current_parts)
        while len(kept) > 1 and len(self._render_parts(kept)) > target_overlap:
            kept.pop(0)
            kept[0] = (kept[0][0], "", kept[0][2])

        if len(kept) == 1 and len(kept[0][0]) <= target_overlap:
            return kept

        if len(kept) > 1 and len(self._render_parts(kept)) <= target_overlap:
            return kept

        overlap_text = _trim_to_word_boundary(emitted, target_overlap)
        if not overlap_text:
            return []

        r_strip = len(rendered) - len(rendered.rstrip())
        win_end = len(rendered) - r_strip
        win_start = win_end - len(overlap_text)
        return self._slice_parts(current_parts, win_start, win_end)

    @classmethod
    def _extract_trimmed_spans(
        cls,
        parts: list[_SpanPart],
        rendered: str,
    ) -> tuple[_Span, ...]:
        """Return exact source spans corresponding to `rendered.strip()`."""
        l_strip = len(rendered) - len(rendered.lstrip())
        r_strip = len(rendered) - len(rendered.rstrip())
        sliced = cls._slice_parts(parts, l_strip, len(rendered) - r_strip)
        return tuple(span for _, _, part_spans in sliced for span in part_spans)

    @staticmethod
    def _slice_parts(
        parts: list[_SpanPart],
        win_start: int,
        win_end: int,
    ) -> list[_SpanPart]:
        """Slice `(piece, joiner, spans)` list to `[win_start, win_end)` in rendered coordinates."""
        if win_start >= win_end or not parts:
            return []

        sliced: list[_SpanPart] = []
        cursor = 0
        for idx, (piece_text, joiner_text, piece_spans) in enumerate(parts):
            if idx > 0:
                j_start = cursor
                j_end = cursor + len(joiner_text)
                cursor = j_end
                if not sliced and j_start <= win_start < j_end:
                    j_ov_end = min(j_end, win_end)
                    j_slice = joiner_text[win_start - j_start : j_ov_end - j_start]
                    if j_slice:
                        sliced.append((j_slice, "", ()))
                effective_joiner = joiner_text if sliced else ""
            else:
                effective_joiner = ""

            p_start = cursor
            p_end = cursor + len(piece_text)
            cursor = p_end

            ov_start = max(p_start, win_start) - p_start
            ov_end = min(p_end, win_end) - p_start
            if ov_start < ov_end:
                sub_text = piece_text[ov_start:ov_end]
                if len(piece_spans) == 1 and (piece_spans[0][1] - piece_spans[0][0]) == len(piece_text):
                    base_s = piece_spans[0][0]
                    sub_spans: tuple[_Span, ...] = ((base_s + ov_start, base_s + ov_end),)
                else:
                    sub_spans = piece_spans
                sliced.append((sub_text, effective_joiner, sub_spans))

        return sliced

    @staticmethod
    def _render_parts(parts: list[_SpanPart]) -> str:
        """Render `(piece, joiner, spans)` tuples back into a single text block."""
        if not parts:
            return ""
        out = [parts[0][0]]
        for piece, joiner, _ in parts[1:]:
            out.append(joiner + piece)
        return "".join(out)
