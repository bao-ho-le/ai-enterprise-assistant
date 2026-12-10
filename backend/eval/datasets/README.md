# Dataset đánh giá — phiên bản v1

Tất cả file là JSONL (UTF-8, mỗi dòng một object). `smoke: true` đánh dấu tập nhỏ để chạy thử (16 + 16 + 11 + 9 case).
Kiểm tra dataset trước khi chạy: `python -m evalkit validate` (trong `backend/eval/python`).

**Trạng thái xác minh:** dữ liệu do tác giả module soạn. Mọi trích dẫn bằng chứng (`quote`) được kiểm tra tự động là
khớp nguyên văn (sau chuẩn hoá khoảng trắng/Markdown) với văn bản do chính extractor của ứng dụng trích ra từ corpus.
Câu trả lời tham chiếu, nhãn intent và câu viết lại tham chiếu **chưa được người thứ hai duyệt** (`human_verified: false`).
Trước khi đưa số liệu vào luận văn, một thành viên nhóm cần duyệt và đổi `verification.status` / `human_verified`.

| File | Số case | Phân bố |
|---|---|---|
| `document_qa.jsonl` | 102 | factual 56, table_numeric 21, multi_evidence 8, multi_section 5, unanswerable 12; 98 tiếng Việt, 4 tiếng Anh |
| `intent_classification.jsonl` | 111 | DOCUMENT_QA 30, SUMMARY 28, GENERAL_CHAT 28, CONVERSATION_SUMMARY 25; độ khó clear / confusable / ambiguous |
| `question_rewriting.jsonl` | 32 | pronoun 14, follow_up 6, ordinal 3, context_dependent 3, no_rewrite_needed 4, language_preservation 2 |
| `content_generation.jsonl` | 40 | EMAIL 12, SUMMARY 10, REPORT 9, FORM 9 |

## Lược đồ

### document_qa.jsonl
```json
{"id": "QA-019", "question": "...", "language": "vi", "category": "table_numeric", "difficulty": "easy",
 "answerable": true, "reference_answer": "...",
 "evidence": [{"doc_id": "report", "section": "3.4.11", "quote": "token_hash VARCHAR(512) NOT NULL, UNIQUE"}],
 "attached_docs": ["report"], "smoke": true, "verification": {...}}
```
- `evidence[].quote` là ground truth của truy xuất, **không dùng chunk id** (chunk id đổi khi đổi chunk size).
  `section` chỉ để người đọc tra cứu (DOCX không có số trang ổn định khi trích xuất).
- `attached_docs`: các tài liệu "đính kèm hội thoại" → bộ lọc `documentVersionId` khi truy xuất, giống ứng dụng.
- Câu `unanswerable`: không có bằng chứng; câu trả lời đúng là nói rõ không đủ thông tin.

### intent_classification.jsonl
`{"id", "message", "expected_intent", "language", "difficulty", "note", "smoke", "verification"}` — nhãn theo định
nghĩa trong `src/main/resources/prompts/intent-classification.txt`; câu `ambiguous` có `note` giải thích lý do chọn nhãn.

### question_rewriting.jsonl
`{"id", "rewrite_type", "history": [{"user", "assistant"}], "question", "reference_rewrite", "should_change",
"attached_docs", "evidence", "smoke", "verification"}` — `history` được đưa vào memory bằng `ConversationMemoryHelper`
của ứng dụng; `evidence` dùng để đo Recall@K trước/sau khi viết lại.

### content_generation.jsonl
`{"id", "type": EMAIL|REPORT|SUMMARY|FORM, "input": {...trường của DTO...}, "source_docs", "constraints",
"criteria", "reference_facts", "smoke", "verification"}`
- `input` dùng đúng tên trường của `EmailGenerationInput`, `ReportGenerationInput`, `SummaryGenerationInput`, `FormGenerationInput`.
- `constraints` (kiểm tra xác định): `language`, `no_markdown`, `must_mention`, `numbered_sections`.
- `criteria`: tên tiêu chí rubric 1–5 (định nghĩa trong `python/evalkit/rubrics.py`).

## Mở rộng dataset
Thêm phiên bản mới (`v2/`) thay vì sửa `v1/` để kết quả cũ vẫn đối chiếu được. Với tài liệu mới: thêm vào
`corpus/<v>/manifest.json`, chạy component `extract`, viết trích dẫn từ `corpus/<v>/extracted/*.pages.txt`, rồi `validate`.
