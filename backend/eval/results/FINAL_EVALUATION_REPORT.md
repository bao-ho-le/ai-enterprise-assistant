# Báo cáo đánh giá chất lượng AI — Enterprise AI Assistant

Lượt chạy ngày 10/12/2026, nhánh `vo`, commit `e3f36ca6` (cờ `source_dirty = true`: tooling đánh giá có sửa đổi chưa commit, code ứng dụng không đổi). Mọi số liệu dưới đây được tính từ kết quả chạy thật trong `backend/eval/results/`; không có số liệu nào được ước lượng hay điền tay.

> **Đọc trước khi dùng số liệu:**
> 1. **Model chat được đánh giá là `gemini-3.5-flash-lite`, KHÔNG phải model của ứng dụng (`gemini-3.1-flash-lite`).** Model của ứng dụng trả HTTP 503 ("high demand") ở mọi lần thử trong ngày nên không đánh giá được. Model thay thế chỉ được ghi đè trong context đánh giá (`-Deval.chatModel`); `application.properties` không đổi. Mọi kết quả intent / generation / QA / rewrite / pipeline là của **gemini-3.5-flash-lite** chạy trên prompt, retriever và pipeline thật của ứng dụng.
> 2. **LLM-as-a-Judge và RAGAS: BLOCKED.** Không có model judge khác model chat còn dùng được (chi tiết ở mục A.3). Các chỉ số cần judge (rubric 1–5 cho generation, judge-correct, unsupported claims, toàn bộ chỉ số RAGAS) **chưa có**; báo cáo chỉ dùng chỉ số xác định (deterministic).
> 3. **E2 (rewrite full), E7 (pipeline full) và một phần E5 BLOCKED** vì hết quota embedding Free Tier trong ngày (1.000 request/ngày). Với E2 và E7 có kết quả smoke (đã chạy thành công, nêu riêng).
> 4. Dataset do tác giả module soạn (`human_verified = false`), chưa được thành viên nhóm duyệt.

---

## A. Environment

### A.1 Phần mềm
| Thành phần | Phiên bản / trạng thái |
|---|---|
| Java | 21.0.10 (Oracle) |
| Maven | 3.9.16 (bản cache `~/.m2/wrapper/dists`; `mvnw` của dự án hỏng do thiếu `.mvn/`) |
| Python | 3.11.0rc2, venv `backend/eval/python/.venv` |
| Thư viện Python | pandas 2.2.3, numpy 1.26.4, scikit-learn 1.5.2, matplotlib 3.9.2, ragas 0.2.15, langchain-core 0.3.63, langchain-google-genai 2.0.10, google-genai 1.20.0 |
| Qdrant | 1.18.3 (Docker container `qdrant`), REST 6333 + gRPC 6334 |
| Collection của ứng dụng | `document_chunks` (186 point) — **không bị đụng tới** |
| Collection đánh giá | `eval_c1000` (138 point), `eval_c500` (337 point), `eval_c1500` (0 point — index thất bại, xem E5) |

### A.2 Model theo vai trò
| Vai trò | Model | Ghi chú |
|---|---|---|
| Chat của ứng dụng (production) | `gemini-3.1-flash-lite` | **Không đánh giá được** — 503 UNAVAILABLE ở mọi lần thử (19:4x, 20:14, 21:10 ngày 10/12) |
| Chat dùng trong đánh giá | `gemini-3.5-flash-lite` | Ghi đè chỉ trong runner; `runs.jsonl` ghi `application_chat_model = gemini-3.1-flash-lite`, `chat_model_overridden_for_evaluation = true` |
| Embedding | `gemini-embedding-001` (3072 chiều, Cosine) | Giống ứng dụng |
| Judge / RAGAS | **BLOCKED** | Xem A.3 |
| Nhiệt độ chat | 0.2 (cấu hình của ứng dụng) | |

### A.3 Kiểm tra model judge (mỗi model 1–2 request)
| Model | Kết quả |
|---|---|
| gemini-2.5-flash, gemini-2.5-flash-lite | 404 — không còn cấp cho key mới |
| gemini-3.5-flash, gemini-3.6-flash | Chạy được nhưng Free Tier chỉ **20 request/ngày** → đã hết quota (gemini-3.6-flash: reset sau ~18 giờ) |
| gemini-3.7-flash, gemini-3.8-flash, gemini-flash-latest, gemini-3.1-flash-lite | 503 UNAVAILABLE |
| gemini-3-flash-preview | 504 DEADLINE_EXCEEDED |
| gemini-omni-1.2-flash | 429 (hạn mức token = 0 ở Free Tier) |
| gemini-flash-lite-latest | Chạy được, nhưng là bí danh dòng Flash-Lite → không bảo đảm khác model chat; không dùng để tránh tự chấm |

Kết luận: không có judge khác model chat với đủ quota (cần khoảng 170 lượt judge + khoảng 900 lượt cho RAGAS). Theo nguyên tắc, không tạo điểm judge thay thế; các chỉ số đó để trống.

### A.4 Cấu hình truy xuất (mặc định của ứng dụng)
Chunk 1000 ký tự, overlap 200, Top-K của QA = 5, ngưỡng cosine 0.65 (relevance 0.825), độ sâu danh sách xếp hạng cho E3/E4 = 10. Giãn cách chat 12 request/phút (Free Tier 15), ngân sách embedding 25.000 token/phút (Free Tier 30.000).

---

## B. Dataset (phiên bản v1)

| Dataset | Số mẫu | Smoke | Phân bố |
|---|---:|---:|---|
| `document_qa.jsonl` | 102 | 16 | factual 56, table_numeric 21, multi_evidence 8, multi_section 5, unanswerable 12 → **90 answerable / 12 unanswerable**; 98 tiếng Việt, 4 tiếng Anh; độ khó easy/medium/hard |
| `intent_classification.jsonl` | 111 | 16 | DOCUMENT_QA 30, SUMMARY 28, GENERAL_CHAT 28, CONVERSATION_SUMMARY 25; độ khó clear 90 / confusable 17 / ambiguous 4 |
| `question_rewriting.jsonl` | 32 | 11 | pronoun 14, follow_up 6, ordinal 3, context_dependent 3, no_rewrite_needed 4, language_preservation 2 |
| `content_generation.jsonl` | 40 | 9 | EMAIL 12, SUMMARY 10, REPORT 9, FORM 9 |

- Corpus v1: báo cáo đồ án (`report`, 86 chunk ở 1000 ký tự), README (`readme`, 6 chunk), hướng dẫn LangChain4j (`langchain4j`, 46 chunk); có SHA-256 trong `corpus/v1/manifest.json`.
- `python -m evalkit validate`: 0 lỗi; mọi trích dẫn bằng chứng khớp nguyên văn văn bản do extractor của ứng dụng trích ra.
- Rubric (chưa dùng được do judge BLOCKED): EMAIL = requirement_compliance, tone_style, completeness, language_quality, formatting; REPORT = requirement_compliance, factual_grounding, completeness, structure_formatting, language_quality; SUMMARY = coverage, factual_grounding, conciseness, format_compliance, language_quality; FORM = purpose_fit, field_coverage, usability_structure, language_quality (thang 1–5, `gen-rubric-v1`).
- Ràng buộc xác định cho generation: `language`, `no_markdown`, `must_mention` (chuỗi con chính xác), `numbered_sections`.

---

## C. Execution Summary

### C.1 Smoke tests (model chat đánh giá: gemini-3.5-flash-lite)
| Component | Run | Mẫu | Thành công | Lỗi | Bỏ qua | Trạng thái |
|---|---|---:|---:|---:|---:|---|
| Extract | `B-extract` | 3 tài liệu | 3 | 0 | 0 | PASS |
| Index | `B-index` → `eval_c1000` | 138 chunk | 138 | 0 | 0 | PASS (lần đầu 429 do hạn mức token/phút, đã thêm ngân sách token) |
| Retrieval | `E3_c1000_smoke` | 16 | 16 | 0 | 0 | PASS |
| Intent | `E1-m35lite_base_smoke` | 16 | 16 | 0 | 0 | PASS (16/16 đúng nhãn) |
| Generation | `E6-m35lite_base_smoke` | 9 | 9 | 0 | 0 | PASS (chạy được; có vi phạm ràng buộc, xem E) |
| QA | `E3-m35lite_k5_smoke` | 16 | 16 | 0 | 0 | PASS |
| Rewrite | `E2-m35lite_base_smoke` | 11 | 11 | 0 | 0 | PASS |
| Pipeline | `E7-m35lite_seq_smoke` | 16 | 16 | 0 | 0 | PASS (14 vào DOCUMENT_QA, 1 GENERAL_CHAT, 1 CONVERSATION_SUMMARY) |

### C.2 Full evaluation E1–E7
| Thí nghiệm | Run (`results/...`) | Tổng | Thành công | Lỗi | Lần thử | Thời gian | Trạng thái |
|---|---|---:|---:|---:|---:|---:|---|
| E1 Intent | `E1-m35lite_base_full` | 111 | 111 | 0 | 111 | 639 s | COMPLETED |
| E2 Rewrite | `E2-m35lite_base_full` | 32 | 0 | 3 | 12 | 171 s | **BLOCKED** — hết quota embedding/ngày (cần truy xuất trước/sau); runner dừng sau 3 case lỗi liên tiếp |
| E3 Top-K — retrieval | `E3-m35lite_c1000_full` | 102 (90 chấm) | 102 | 0 | 102 | 45 s | COMPLETED |
| E3 — QA đầu-cuối (K=5, cấu hình ứng dụng) | `E3-m35lite_k5_full` | 102 | 102 | 0 | 103 | 650 s | COMPLETED (QA-001 gặp 429 lần đầu, thử lại đạt) |
| E3 — QA K=3, K=10 | — | — | — | — | — | — | Không chạy (biến thể tuỳ chọn `--with-qa`; hết quota embedding) |
| E4 Ngưỡng — retrieval | `E4-m35lite_c1000_full` | 102 (90 chấm) | 102 | 0 | 102 | 46 s | COMPLETED |
| E4 — QA theo ngưỡng | — | — | — | — | — | — | Không chạy (tuỳ chọn; hết quota) |
| E5 Chunk 500 | `E5-m35lite_c500_full` (+ index `eval_c500`, 337 chunk, 305 s) | 102 (90 chấm) | 102 | 0 | 102 | 46 s | COMPLETED |
| E5 Chunk 1000 | `E5-m35lite_c1000_full` | 102 | 51 | 3 | 65 | 168 s | **PARTIAL** (hết quota sau 54 case). Bảng so sánh dùng `E3-m35lite_c1000_full` — cùng collection, cùng cấu hình; đã kiểm tra 51/51 case chung có thứ hạng giống hệt |
| E5 Chunk 1500 | — | — | 0 | — | — | — | **BLOCKED** — index `eval_c1500` thất bại (429 quota embedding/ngày), collection rỗng |
| E6 Generation | `E6-m35lite_base_full` | 40 | 40 | 0 | 40 | 322 s | COMPLETED (chỉ chỉ số xác định; rubric judge BLOCKED) |
| E7 Pipeline (tuần tự) | `E7-m35lite_seq_full` | 102 | 0 | 3 | 12 | 205 s | **BLOCKED** — hết quota embedding/ngày |
| E7 Pipeline song song / k6 | — | — | — | — | — | — | Không chạy (cần gói trả phí; k6 chưa cài) |

Quota gây chặn: `embed_content_free_tier_requests`, **1.000 request/ngày** cho `gemini-embedding-001` (mỗi đoạn trong một lệnh batch tính là một request); `retryDelay` 62.658 s → reset khoảng 14:57 ngày 11/12/2026 (giờ máy). Các case đã thành công được giữ nguyên; chạy lại cùng lệnh sẽ tự bỏ qua case đã xong.

---

## D. Metrics

### D.1 E1 — Phân loại intent (n = 111, model gemini-3.5-flash-lite)
| Lớp | Precision | Recall | F1 | Support |
|---|---:|---:|---:|---:|
| DOCUMENT_QA | 1.000 | 1.000 | 1.000 | 30 |
| SUMMARY | 1.000 | 1.000 | 1.000 | 28 |
| GENERAL_CHAT | 1.000 | 1.000 | 1.000 | 28 |
| CONVERSATION_SUMMARY | 1.000 | 1.000 | 1.000 | 25 |
| **Accuracy / Macro-F1** | | | **1.000 / 1.000** | 111 |

Theo độ khó: clear 90/90, confusable 17/17, ambiguous 4/4. Ma trận nhầm lẫn là đường chéo thuần [[30,0,0,0],[0,28,0,0],[0,0,28,0],[0,0,0,25]] (`reports/full-m35lite/charts/intent_cm_E1-m35lite_base_full.png`).

### D.2 E3/E4 — Truy xuất, chunk 1000 (90 câu có đáp án; 12 câu không có đáp án không tính)
| K | Ngưỡng cosine | Hit@K | Recall@K | Precision@K | MRR@K | nDCG@K | Empty |
|---:|---|---:|---:|---:|---:|---:|---:|
| 1 | không | 0.722 | 0.691 | 0.722 | 0.722 | 0.722 | 0.000 |
| 3 | không | 0.900 | 0.883 | 0.344 | 0.804 | 0.800 | 0.000 |
| 5 | không | 0.967 | 0.956 | 0.233 | 0.819 | 0.839 | 0.000 |
| 10 | không | 0.978 | 0.967 | 0.134 | 0.820 | 0.851 | 0.000 |
| 3 | 0.50 | 0.900 | 0.883 | 0.344 | 0.804 | 0.800 | 0.000 |
| 5 | 0.50 | 0.967 | 0.956 | 0.233 | 0.819 | 0.839 | 0.000 |
| 3 | **0.65 (ứng dụng)** | 0.889 | 0.867 | 0.413 | 0.793 | 0.786 | 0.044 |
| **5** | **0.65 (ứng dụng)** | **0.911** | **0.894** | **0.341** | **0.798** | **0.806** | **0.044** |
| 10 | 0.65 | 0.911 | 0.894 | 0.295 | 0.798 | 0.814 | 0.044 |
| 3 | 0.75 | 0.233 | 0.219 | 0.196 | 0.220 | 0.190 | 0.756 |
| 5 | 0.75 | 0.233 | 0.219 | 0.196 | 0.220 | 0.193 | 0.756 |
| 10 | 0.75 | 0.233 | 0.219 | 0.195 | 0.220 | 0.193 | 0.756 |

E4 (`E4-m35lite_c1000_full`) chạy độc lập và cho kết quả **trùng 1440/1440 dòng** với E3 → truy xuất tái lập được. Theo loại câu hỏi (K=5, không ngưỡng): factual (56) Recall 0.946 / MRR 0.782; table_numeric (21) 1.000 / 0.851; multi_evidence (8) 1.000 / 0.938; multi_section (5) 0.800 / 0.900.

### D.3 E5 — Kích thước chunk (90 câu có đáp án)
| Chunk | Số chunk | Hit@5 (không ngưỡng) | Recall@5 | MRR@5 | nDCG@5 | Recall@5 (cos ≥ 0.65) | Empty (≥ 0.65) | Recall@5 (cos ≥ 0.75) |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 500 | 337 | 0.989 | 0.966 | 0.818 | 0.810 | 0.955 | 0.011 | 0.444 |
| 1000 | 138 | 0.967 | 0.956 | 0.819 | 0.839 | 0.894 | 0.044 | 0.219 |
| 1500 | — | BLOCKED | | | | | | |

### D.4 E3 — Document QA đầu-cuối (K=5, ngưỡng 0.65, chunk 1000)
| Chỉ số | Giá trị | n |
|---|---:|---:|
| Source hit rate (context dùng để trả lời chứa bằng chứng) | 0.911 | 90 |
| Source recall (tỉ lệ bằng chứng có trong context) | 0.894 | 90 |
| Từ chối sai (câu có đáp án mà trả lời "không đủ thông tin") | 0.100 (9/90: 8 từ chối hoàn toàn + 1 trả lời một phần, QA-089) | 90 |
| Trả lời khi không có bằng chứng trong context | 0 trường hợp | 90 |
| Từ chối đúng (câu không có đáp án) | 1.000 (12/12) | 12 |
| Ảo giác ở câu không có đáp án | 0.000 (0/12) | 12 |
| RAGAS (Faithfulness, Answer Relevancy, Context Precision/Recall, Answer Correctness) | **BLOCKED** (cần LLM judge) | — |
| Judge-correct, unsupported claims | **BLOCKED** | — |

Phát hiện từ chối dùng bộ nhận diện cụm từ (`constraints.looks_like_abstention`) vì judge BLOCKED. Đã đọc tay 12 câu trả lời cho câu không có đáp án (đều từ chối) và 9 câu bị tính là từ chối sai: 8 câu từ chối hoàn toàn; QA-089 trả lời đúng nửa đầu (ngưỡng 0,65) và nói thiếu thông tin cho nửa sau, nên bộ nhận diện tính là từ chối. 81 câu còn lại có trả lời; độ đúng của nội dung chưa được chấm (judge/RAGAS BLOCKED).

### D.5 E6 — Sinh nội dung (n = 40; chỉ ràng buộc xác định)
| Loại | n | Tỉ lệ đạt ràng buộc |
|---|---:|---:|
| EMAIL | 12 | 0.722 |
| REPORT | 9 | 0.889 |
| SUMMARY | 10 | 0.967 |
| FORM | 9 | 1.000 |
| **Tổng** | 40 | **0.874** |

| Ràng buộc | Tỉ lệ đạt |
|---|---:|
| language | 1.000 |
| no_markdown | 1.000 |
| numbered_sections (REPORT) | 0.889 |
| must_mention | 0.440 |

Điểm rubric 1–5: **BLOCKED** (judge). Token: input 236.126, output 26.002 cho 40 case.

### D.6 E2 — Viết lại câu hỏi (chỉ có smoke, n = 11; full BLOCKED)
| Chỉ số | Câu gốc | Câu đã viết lại | Cải thiện / xấu đi / như cũ | Sign test p |
|---|---:|---:|---|---:|
| Recall@1 | 0.636 | 0.909 | 3 / 0 / 8 | 0.25 |
| Recall@3 | 0.818 | 1.000 | 2 / 0 / 9 | 0.50 |
| Recall@5 | 0.818 | 1.000 | 2 / 0 / 9 | 0.50 |

Đổi câu khi cần: 9/9; giữ nguyên câu đã độc lập: 2/2. Nhóm follow_up: Recall@5 0.333 → 1.000 (n=3). Mẫu smoke nhỏ nên p-value không có ý nghĩa thống kê; cần chạy full.

### D.7 Hiệu năng (độ trễ mỗi case, đã loại thời gian chờ giãn cách)
| Component (run full) | n | Mean | P50 | P95 | P99 | Stage chính (P50 / P95) |
|---|---:|---:|---:|---:|---:|---|
| Intent (E1) | 111 | 3.030 ms | 1.615 ms | 6.891 ms | 22.583 ms | LLM intent 1.614 / 6.871 ms |
| Retrieval (E3) | 102 | 438 ms | 424 ms | 461 ms | 1.060 ms | embedding 413 / 446 ms; Qdrant 10 / 14 ms |
| QA (E3 K=5) | 102 | 3.150 ms | 1.583 ms | 11.522 ms | 19.494 ms | embedding 419 / 456; Qdrant 7 / 12; generation 1.135 / 11.087 ms; xử lý context ~1 ms |
| Generation (E6) | 40 | 7.310 ms | 5.739 ms | 14.454 ms | — (n < 100) | generation 5.738 / 13.825 ms |
| Pipeline (E7 **smoke**, n = 16) | 16 | 12.861 ms | 8.899 ms | 37.270 ms | — | intent 1.230; rewrite 2.772; embedding 434; Qdrant 10; generation 1.796 ms (P50) |

- Tỉ lệ lỗi cuối: 0% ở E1, E3, E4, E6 và E5-c500. Lỗi tạm thời đã được thử lại: 1/103 lần thử (QA).
- Throughput khi có giãn cách 12 RPM: intent 0,17 case/giây, QA 0,16, generation 0,12. Con số này phản ánh hạn mức API, không phải năng lực hệ thống. Retrieval không giãn cách: 2,28 case/giây.
- Token: intent trung bình 280 input / 11,5 output; QA 1.454 / 33; generation 5.903 / 650.
- **Chi phí:** `pricing.json` chưa có đơn giá đã xác minh nên **không tính chi phí ước lượng**. Chi phí thực tế phát sinh bằng 0 vì chạy Free Tier; đây không phải giá trị ước lượng cho gói trả phí.

---

## E. Error Analysis

| Nhóm lỗi | Số lần / trường hợp | Chi tiết |
|---|---|---|
| API 503 (quá tải) | Mọi lần thử `gemini-3.1-flash-lite` | Lý do phải dùng model thay thế |
| Rate limit / quota | (1) Embedding 30.000 token/phút khi index → đã xử lý bằng ngân sách token + thử lại. (2) **Embedding 1.000 request/ngày** → chặn E2, E7, E5 (c1000 một phần, c1500). (3) Judge model 20 request/ngày. (4) 1 lần 429 chat ở QA-001 (thử lại đạt) | Không có lỗi nào bị tính là thành công |
| Timeout | 0 trong các lượt runner; `gemini-3-flash-preview` 504 khi thử làm judge | |
| Dataset | Không phát hiện lỗi dữ liệu; ràng buộc `must_mention` quá chặt về định dạng (xem dưới) | Không sửa ground truth |
| Parsing / serialization | 1 ký tự bị tách đôi surrogate trong chunk LangChain4j (đã thay U+FFFD khi ghi kết quả); 1 lỗi sắp xếp K trong biểu đồ (đã sửa, chấm lại) | Không ảnh hưởng số liệu |
| Truy xuất sai | 8/90 câu không có bằng chứng trong top-5 ở ngưỡng 0.65: QA-002, QA-030, QA-032, QA-053, QA-058, QA-059, QA-081, QA-082 (4 câu bị ngưỡng lọc hết context) | Xem dưới |
| Ảo giác / trả lời không căn cứ | 0 câu trả lời khi thiếu bằng chứng; 12/12 câu không có đáp án đều từ chối | Theo bộ nhận diện + đọc tay; judge BLOCKED |
| Logic | Viết lại sai tham chiếu (RW-007, smoke); báo cáo sinh tiêu đề tiếng Anh, thiếu Kết luận (GEN-013, GEN-021) | |
| Hạ tầng | 0 (Qdrant, Docker, Maven ổn định) | |

**Ví dụ tiêu biểu**

- **Truy xuất trượt vì ngưỡng:**
  - QA-030 ("loại nào bắt buộc phải đính kèm tài liệu nguồn"): chunk đúng ở hạng 7, điểm cao nhất chỉ 0,63 < 0,65. Không còn context nào → mô hình trả lời "không chứa đủ thông tin".
  - QA-053, QA-058, QA-059 (bảng và đoạn văn trong README) có cùng hiện tượng: câu hỏi ngắn, embedding điểm thấp.
- **Truy xuất trượt vì xếp hạng:**
  - QA-002 (PostgreSQL), QA-032 (2 chế độ tìm kiếm), QA-081, QA-082: có 2–5 context nhưng không chứa đoạn bằng chứng, nên mô hình từ chối.
  - Cả 9 câu từ chối sai đều trùng với truy xuất trượt, trừ QA-089 (câu ghép hai ý: có một phần bằng chứng nhưng mô hình vẫn từ chối).
- **Trung thành với bằng chứng:** không có câu nào trả lời khi context thiếu bằng chứng. Hành vi "nói không đủ thông tin" của prompt `document-qa.txt` hoạt động đúng, và lỗi chính của QA đến từ khâu truy xuất.
- **Generation:**
  - `must_mention` chỉ đạt 44%. Phần lớn là do mô hình **diễn đạt lại** dữ liệu đầu vào chứ không bỏ sót nội dung: "5 ngày" thành "năm ngày", "14/02" thành "14 tháng 02", "ERP" thành "hệ thống hoạch định nguồn lực doanh nghiệp".
  - Vì so khớp chuỗi chính xác nên chỉ số này đánh giá thấp mức tuân thủ thực tế. Cần rubric của judge hoặc người chấm để kết luận.
  - Lỗi thật:
    - GEN-011 không nhắc tài khoản `lan.nguyen`.
    - GEN-013 và GEN-021 (báo cáo tiếng Việt) dùng tiêu đề tiếng Anh ("Executive Summary", ...) và GEN-021 không có mục Kết luận.
    - Ở smoke, GEN-022 viết **tiếng Việt không dấu** (tỉ lệ chữ có dấu 2,7%) dù prompt yêu cầu có dấu.
- **Rewrite (smoke):** RW-007 hiểu "phần đó" là `summarizedContext` thay vì "memory hội thoại", vẫn truy xuất đúng nhưng sai nghĩa. RW-004 bỏ mất ngữ cảnh ("Access token sinh ra từ đâu?").

---

## F. Discussion

- **Hiệu quả truy xuất:**
  - Với cấu hình của ứng dụng (chunk 1000, K=5, cosine ≥ 0,65), 91% câu có bằng chứng trong top-5 (Recall@5 = 0,894, MRR = 0,798).
  - Chỉ 72% câu có bằng chứng ở hạng 1, nên việc đưa 5 đoạn vào prompt là cần thiết.
  - Tăng K từ 5 lên 10 hầu như không cải thiện (Recall 0,956 → 0,967 khi không có ngưỡng).
- **Ảnh hưởng của ngưỡng:**
  - Ngưỡng 0,65 làm mất 6 điểm Recall@5 so với không ngưỡng (0,956 → 0,894) và khiến 4,4% câu hỏi không còn context nào.
  - Ngưỡng 0,5 không khác "không ngưỡng" trên tập này (mọi hit đều ≥ 0,5).
  - Ngưỡng 0,75 loại 76% câu hỏi về rỗng (Recall@5 = 0,219), quá chặt với `gemini-embedding-001` trên tiếng Việt.
  - Trên dữ liệu này, 0,5–0,6 cho Recall tốt hơn 0,65. Tuy vậy chưa đo được đánh đổi về độ chính xác câu trả lời (QA theo ngưỡng chưa chạy), nên đây là gợi ý cần kiểm chứng.
- **Kích thước chunk:**
  - Chunk 500 có Recall@5 cao hơn (0,966 so với 0,956) và chịu được ngưỡng tốt hơn nhiều (Recall@5 ở 0,65: 0,955 so với 0,894). Lý do là đoạn ngắn tập trung hơn nên cosine cao hơn.
  - Đổi lại, số chunk tăng 2,4 lần (337 so với 138) và nDCG@5 thấp hơn chút (0,810 so với 0,839).
  - Chưa có kết quả cho chunk 1500.
- **Trả lời dựa trên bằng chứng:** model chat thay thế không trả lời khi thiếu bằng chứng và từ chối đúng 12/12 câu ngoài phạm vi. Tỉ lệ từ chối sai 10% hoàn toàn bắt nguồn từ truy xuất. Chưa đo được độ đúng và độ trung thành của nội dung trả lời (RAGAS, judge BLOCKED).
- **Phân loại intent:** đạt 111/111. Kết quả này cho thấy prompt phân loại và schema enum hoạt động tốt với `gemini-3.5-flash-lite`. Nhưng dataset do tác giả soạn có nhiều câu "rõ ràng" (90/111) và chỉ 4 câu mơ hồ, nên 100% không nên hiểu là mô hình không bao giờ sai. Cần thêm câu khó và người gán nhãn thứ hai.
- **Chất lượng generation:** định dạng tốt (không Markdown 100%, ngôn ngữ đúng 100% trên full). Các điểm yếu thấy được: diễn đạt lại số liệu, tiêu đề báo cáo tiếng Anh, thỉnh thoảng thiếu mục Kết luận. Chất lượng nội dung (độ đầy đủ, bám nguồn) chưa có điểm do judge BLOCKED.
- **Giới hạn của kết quả:**
  - Model chat là `gemini-3.5-flash-lite`, không phải model của ứng dụng.
  - Corpus là tài liệu của chính dự án.
  - Dataset chưa được người duyệt.
  - Độ liên quan khi truy xuất được suy ra tự động từ trích dẫn.
  - RAGAS và judge chưa chạy.
  - E2, E7 chỉ có smoke; E5 thiếu chunk 1500.
  - Độ trễ đo trên Free Tier (hàng đợi phía Google, có đuôi dài: P99 của intent 22,6 giây).

---

## G. Reproducibility

### G.1 Biến môi trường (PowerShell; không ghi khoá vào file)
```powershell
cd D:\Projects\ai-enterprise-assistant\backend\eval\python
$env:GEMINI_API_KEY   = "<key của gemini.llm-model.api-key>"
$env:EVAL_MVN         = "$HOME\.m2\wrapper\dists\apache-maven-3.9.16-bin\5grr65jo27hi51sujmtcldfovl\apache-maven-3.9.16\bin\mvn.cmd"
$env:EVAL_CHAT_MODEL  = "gemini-3.5-flash-lite"   # bỏ dòng này để đánh giá model của ứng dụng
$env:EVAL_EMBED_TPM   = "25000"
$env:EVAL_JUDGE_MODEL = "<model judge khác model chat, khi có quota>"
$env:PYTHONIOENCODING = "utf8"
```

### G.2 Lệnh đã chạy (theo thứ tự)
```powershell
# Java runner (thư mục backend)
mvn -o -Peval test "-Deval.component=extract" "-Deval.experiment=B-extract"
mvn -o -Peval test "-Deval.component=index"   "-Deval.experiment=B-index" "-Deval.embedTpm=25000"
# Smoke (thư mục backend/eval/python)
.venv\Scripts\python -m evalkit run E3 --mode smoke
.venv\Scripts\python -m evalkit run E1 --mode smoke --tag m35lite
.venv\Scripts\python -m evalkit run E6 --mode smoke --tag m35lite
.venv\Scripts\python -m evalkit run E3 --mode smoke --tag m35lite --with-qa --only k5
.venv\Scripts\python -m evalkit run E2 --mode smoke --tag m35lite
.venv\Scripts\python -m evalkit run E7 --mode smoke --tag m35lite
# Full
.venv\Scripts\python -m evalkit run E1 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E6 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E3 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E3 --mode full --tag m35lite --with-qa --only k5
.venv\Scripts\python -m evalkit run E4 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E5 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E2 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E7 --mode full --tag m35lite
# Chấm điểm xác định + báo cáo
.venv\Scripts\python -m evalkit score <run...> --no-judge --no-ragas
.venv\Scripts\python -m evalkit report --runs E1-m35lite_base_full E2-m35lite_base_full E3-m35lite_c1000_full E3-m35lite_k5_full E4-m35lite_c1000_full E5-m35lite_c500_full E5-m35lite_c1000_full E6-m35lite_base_full E7-m35lite_seq_full --name full-m35lite
```

### G.3 Tiếp tục phần BLOCKED (sau khi quota embedding reset, khoảng 15:00 ngày 11/12/2026)
Các lệnh dưới đây tự bỏ qua case đã thành công:
```powershell
.venv\Scripts\python -m evalkit run E5 --mode full --tag m35lite --only c1000 c1500
.venv\Scripts\python -m evalkit run E2 --mode full --tag m35lite
.venv\Scripts\python -m evalkit run E7 --mode full --tag m35lite
```
Khi có model judge khác model chat với đủ quota (hoặc khoá trả phí): bỏ `--no-judge --no-ragas` trong lệnh `score`.

Ngân sách trong một ngày Free Tier:
- Embedding: tối đa 1.000 đoạn/ngày, tính cả index (138 chunk với c1000, 337 với c500, khoảng 230 với c1500) lẫn truy vấn.
- Chat: E7 cần khoảng 280 request.

### G.4 Truy xuất kết quả
- **Theo từng lượt chạy** (`results/<run>/`):
  - Kết quả thô từng case: `<component>.jsonl`, mỗi lần thử một dòng, có `status`, `attempt`, `timings_ms`, `usage`.
  - Metadata: `runs.jsonl` gồm experiment id, git commit, SHA-256 của dataset, model theo vai trò, phiên bản prompt, chunk/overlap/top-k/ngưỡng/collection, thời gian.
  - Kết quả đã chấm: `scored/*.jsonl` và `metrics/*.json`.
- **Chung:**
  - Index: `results/index/eval_c1000.json`, `eval_c500.json` (số chunk, thời gian, token).
  - Log từng bước: `results/logs/`.
  - CSV, biểu đồ, HTML: `reports/full-m35lite/` (`aggregate.csv`, `charts/*.png`, `report.html`).

### G.5 Thay đổi trong module đánh giá ở lượt này (chưa commit)
- `eval.chatModel`: ghi đè model chat chỉ trong runner, kèm metadata.
- `eval.embedTpm`: chia lô embedding theo ngân sách token và thử lại khi 429.
- Không giãn cách theo request/phút với component không gọi chat.
- Python:
  - `--tag` / `--only` cho thí nghiệm; `EVAL_CHAT_MODEL`, `EVAL_EMBED_TPM`.
  - Model judge mặc định đổi thành `gemini-3.5-flash-lite`. Lượt này chưa dùng judge; lần sau phải đặt `EVAL_JUDGE_MODEL` khác model chat.
  - Thêm cụm "không chứa đủ" vào bộ nhận diện câu từ chối.
  - Sửa thứ tự K trong bảng và biểu đồ.

Không đổi code ứng dụng, dataset, ground truth hay rubric.
