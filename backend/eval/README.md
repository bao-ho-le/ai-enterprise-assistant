# Module đánh giá chất lượng AI (AI Evaluation Module)

Module độc lập để đo chất lượng các thành phần AI của Enterprise AI Assistant bằng **Gemini và Qdrant thật**,
cho ra số liệu tái lập được để đưa vào luận văn. Đây là công cụ thực nghiệm học thuật, không phải nền tảng MLOps.

| Thành phần được đánh giá | Cách đánh giá |
|---|---|
| Phân loại intent | Accuracy, Precision, Recall, Macro-F1, ma trận nhầm lẫn (scikit-learn) |
| Viết lại câu hỏi | Recall/Hit/MRR@K **trước và sau** khi viết lại (đo cặp, sign test) + LLM-as-a-Judge (bổ trợ) |
| Truy xuất (RAG retrieval) | Hit@K, Recall@K, Precision@K, MRR, nDCG@K — xác định, không dùng LLM |
| Document QA | RAGAS (Faithfulness, Answer Relevancy, Context Precision, Context Recall, Answer Correctness) + tỉ lệ từ chối đúng với câu không có đáp án, mệnh đề không có căn cứ, đúng nguồn |
| Sinh nội dung | Rubric 1–5 theo từng loại (LLM-as-a-Judge, JSON có schema) + ràng buộc xác định |
| Hiệu năng | Độ trễ mean/P50/P95/P99 theo từng stage, throughput, tỉ lệ lỗi, token, chi phí ước tính |

---

## 1. Kiến trúc

```
                     ┌──────────────── Java (backend, Maven profile "eval") ────────────────┐
datasets/*.jsonl ──▶ │ AiEvaluationRunner (JUnit, chỉ chạy với -Peval)                        │
corpus/v1/*      ──▶ │  Spring context tối thiểu (EvalContextConfig) gồm BEAN THẬT của app:   │
                     │  GeminiConfig, GeminiEmbeddingModelConfig, QdrantConfig, IntentClassifier│
                     │  QuestionRewriter, DocumentQAConfig/DocumentQAAssistant, PromptBuilder, │
                     │  Email/FormGenerationHandler, TextExtractionService, ChunkingService    │
                     │  + StageTimingPostProcessor (proxy đo thời gian, không đổi kết quả)    │
                     │  + EvalUsageRecorder (nhận usage từ AIUsageListener thật thay vì DB)   │
                     └──────────────────────────────┬──────────────────────────────────────┘
                                                    ▼ results/<run>/<component>.jsonl + runs.jsonl
                     ┌──────────────── Python (eval/python, package evalkit) ───────────────┐
                     │ validate · metrics_retrieval · scoring (sklearn, RAGAS, judge)       │
                     │ experiments (E1–E7) · report (CSV, matplotlib, HTML)                 │
                     └──────────────────────────────┬──────────────────────────────────────┘
                                                    ▼ results/<run>/metrics/*.json, reports/<name>/report.html
```

**Vì sao lai Java + Python?** Java chạy đúng pipeline của ứng dụng (cùng prompt, cùng LangChain4j retriever, cùng
bộ lọc tài liệu, cùng cách chia chunk) nên không phải viết lại logic RAG; Python có hệ sinh thái chuẩn cho chỉ số
(RAGAS, scikit-learn) và biểu đồ. Hai phần nói chuyện qua JSONL nên chấm lại / vẽ lại không cần gọi lại ứng dụng.

**Vì sao không khởi động cả ứng dụng?** Context đánh giá chỉ nạp các bean AI (không cần PostgreSQL, MinIO,
Security). Hai bean phụ thuộc DB được thay bằng bản đánh giá — **phần AI không bị thay**:
- `AIUsageLogService` → `EvalUsageRecorder`: nhận đúng bản ghi usage mà `AIUsageListener` gửi (token lấy từ response Gemini).
- `ConversationMemoryService` → `EvalConversationMemoryService`: memory dựng từ `history` trong dataset bằng `ConversationMemoryHelper` của ứng dụng.

Độ lệch duy nhất so với luồng thật: báo cáo/tóm tắt lấy văn bản tài liệu từ corpus (qua `TextExtractionService`)
thay vì bảng `document_texts`, dựng cùng định dạng `"Document: <title> (v1)\n<toàn văn>\n\n"` như `DocumentContextService`.

### Cách ly khỏi vòng đời test thường
- `AiEvaluationRunner` không khớp mẫu `*Test` / `*IT` nên `mvn test` / `mvn verify` mặc định không chạy nó,
  và lớp bị tắt nếu thiếu `-Deval.enabled=true` (chỉ profile `eval` đặt).
- Luôn ghi vào collection Qdrant **`eval_*`** riêng (`eval_c<chunkSize>`); runner từ chối index vào collection khác.
- Hai thay đổi nhỏ trong code ứng dụng, giữ nguyên mặc định:
  - `DocumentQAConfig`: Top-K đọc từ `ai.document-qa.top-k` (mặc định 5).
  - `SlidingWindowSplitter.CHUNK_SIZE`: đọc system property `chunking.chunk-size` (mặc định 1000).

## 2. Cấu trúc thư mục

```
backend/
├── pom.xml                                   # profile "eval"
├── src/test/java/.../eval/                   # Java runner
│   ├── AiEvaluationRunner.java               # điểm chạy (JUnit + Spring)
│   ├── EvalContextConfig.java                # context tối thiểu với bean thật
│   ├── component/{AiComponents,CorpusComponents,EvalContext}.java
│   └── support/{CaseRunner,CaseCapture,StageTimingPostProcessor,EvalUsageRecorder,...}.java
└── eval/
    ├── README.md                 # tài liệu này
    ├── experiments.json          # định nghĩa E1–E7
    ├── pricing.json              # đơn giá ước tính chi phí (cần điền)
    ├── corpus/v1/                # tài liệu đánh giá + manifest (sha256) + extracted/ (văn bản trích xuất)
    ├── datasets/v1/              # 4 dataset JSONL + README lược đồ
    ├── python/evalkit/           # engine Python (python -m evalkit ...)
    ├── load/k6-document-qa.js    # kiểm thử tải qua REST API
    ├── results/<run>/            # kết quả thô, scored/, metrics/ (tạo khi chạy)
    └── reports/<name>/           # aggregate.csv, charts/, report.html (tạo khi chạy)
```

## 3. Cài đặt

### 3.1 Java runner
- JDK 17+ (máy phát triển dùng 21), Maven 3.9+. **Lưu ý:** `mvnw` hiện thiếu thư mục `.mvn/` nên không chạy được;
  dùng Maven cài sẵn hoặc đặt `EVAL_MVN=<đường dẫn mvn>` cho lệnh Python.
- Khoá Gemini: dùng đúng cấu hình của ứng dụng (`gemini.api-key`, `gemini.llm-model.api-key` trong
  `src/main/resources/application.properties` hoặc biến môi trường `GEMINI_API_KEY`, `GEMINI_LLM_API_KEY`).
  Không ghi khoá vào dataset, kết quả hay mã nguồn; thông báo lỗi được che khoá (`ErrorClassifier.redact`).
- Qdrant: `docker run -d --name qdrant -p 6333:6333 -p 6334:6334 qdrant/qdrant` (hoặc container có sẵn của dự án).
  Chỉ cần cho `index`, `retrieval`, `qa`, `rewrite`, `pipeline`; `intent`, `generation`, `extract` không cần Qdrant.

### 3.2 Python engine
```powershell
cd backend/eval/python
py -3.11 -m venv .venv
.venv\Scripts\activate
pip install -r requirements.txt
$env:GEMINI_API_KEY = "<key>"                 # cho LLM-as-a-Judge và RAGAS
$env:EVAL_JUDGE_MODEL = "gemini-2.5-flash"     # mặc định; nên khác model của ứng dụng (gemini-3.1-flash-lite)
python -m evalkit selftest                     # kiểm thử công thức chỉ số (không gọi API)
python -m evalkit validate                     # kiểm tra dataset
```

## 4. Chạy đánh giá

### 4.1 Chuẩn bị corpus (một lần)
```powershell
cd backend
mvn -Peval test "-Deval.component=extract"     # trích xuất + chia chunk bằng code thật, không gọi API
mvn -Peval test "-Deval.component=index"       # embedding thật + ghi vào Qdrant collection eval_c1000
```
`corpus/v1/manifest.json` lưu SHA-256 từng tài liệu; runner dừng nếu file bị thay đổi mà chưa cập nhật manifest.
File `bao_cao_do_an_c02.docx` được tạo từ báo cáo bằng `python -m evalkit corpus-docx ../../BCDK2_C02.docm`.

### 4.2 Chạy thí nghiệm
```powershell
cd backend/eval/python
python -m evalkit run E1 --mode smoke --rpm 12 --score    # smoke: chỉ các case "smoke": true
python -m evalkit run E5 --mode full --rpm 12             # full: toàn bộ dataset
python -m evalkit run E3 --mode full --with-qa            # thêm biến thể QA đầu-cuối (tốn API hơn)
python -m evalkit score-exp E5 --mode full                # chấm điểm (judge + RAGAS)
python -m evalkit report --mode full --name full          # reports/full/report.html + aggregate.csv
```
Hoặc gọi trực tiếp Java runner: `mvn -Peval test -Deval.component=qa -Deval.mode=smoke -Deval.experiment=my-run -Deval.topK=3`.

| Thí nghiệm | Biến thay đổi | Lượt chạy |
|---|---|---|
| E1 Intent | — | `intent` |
| E2 Rewriting bật/tắt | câu hỏi gốc vs câu đã viết lại (đo cặp trong cùng lượt) | `index,rewrite` |
| E3 Top-K 3/5/10 | K | `retrieval` (tính K sau); `--with-qa`: `qa` với `eval.topK`=3/5/10 |
| E4 Ngưỡng 0.5/0.65/0.75 | ngưỡng cosine | `retrieval` (lọc sau); `--with-qa`: `qa` với `eval.threshold` |
| E5 Chunk 500/1000/1500 | chunk size (index lại vào `eval_c500/1000/1500`) | `index,retrieval`; `--with-qa`: `qa` |
| E6 Sinh nội dung | — | `generation` |
| E7 Hiệu năng | tuần tự vs song song | `pipeline` (concurrency 1; `--with-qa`: 4) + `load/k6-document-qa.js` |

### 4.3 Kiểm soát chi phí và quota
| Tham số (`-D...` của Maven) | Ý nghĩa |
|---|---|
| `eval.mode=smoke\|full` | smoke chỉ chạy case `smoke: true` |
| `eval.ids=QA-001,QA-019`, `eval.limit=N` | chạy chọn lọc / giới hạn số case |
| `eval.component=a,b` | chỉ chạy thành phần cần thiết |
| `eval.rpm=12` | ngân sách request/phút cho model chat; runner giãn cách giữa các case (gói miễn phí: 15 RPM/model) |
| `eval.maxRetries=3` | thử lại khi 429/503, chờ theo gợi ý "retry in Ns" của Gemini (tối đa 90 giây) |
| `eval.maxConsecutiveErrors=3` | dừng nếu nhiều case liên tiếp bị quota/quá tải |
| `eval.force=true` | chạy lại cả case đã thành công (mặc định bỏ qua → chạy tiếp an toàn) |

Phía Python: kết quả judge/RAGAS được cache trong `results/.cache/` theo SHA-256 (model + phiên bản prompt + nội
dung), nên chấm lại / vẽ lại báo cáo không tốn thêm lượt gọi. `EVAL_JUDGE_RPM` (mặc định 8) giới hạn tốc độ judge.

## 5. Phương pháp và định nghĩa chỉ số

### 5.1 Ground truth truy xuất (relevance judgment)
Bằng chứng trong dataset là **trích dẫn nguyên văn** từ tài liệu (không phải chunk id). Một chunk truy xuất được là
*liên quan* nếu thuộc đúng tài liệu và chứa trọn trích dẫn (sau chuẩn hoá: NFC, chữ thường, bỏ ký tự Markdown, gộp
khoảng trắng) hoặc có dãy từ liên tiếp chung ≥ 60% độ dài trích dẫn (trích dẫn bị cắt ở ranh giới chunk). Nhờ vậy
cùng một dataset dùng được cho mọi chunk size. Độ liên quan là nhị phân. Chi tiết: `python/evalkit/relevance.py`.

### 5.2 Top-K và ngưỡng tính sau (post hoc)
Runner lấy danh sách xếp hạng độ sâu 10 **không ngưỡng** bằng đúng `EmbeddingStoreContentRetriever` + bộ lọc
`documentVersionId` như `DocumentQAConfig`. Vì Qdrant trả kết quả theo điểm giảm dần, "lấy K đầu của các hit có
cosine ≥ t" cho kết quả giống chạy lại retriever với `maxResults=K, minScore=t` — nên E3/E4 không cần gọi lại API.
Ảnh hưởng của K/ngưỡng lên **câu trả lời** được đo riêng bằng `--with-qa` (chạy QA đầy đủ cho từng cấu hình).

### 5.3 Chỉ số
- **Truy xuất** (`metrics_retrieval.py`): Hit@K, Recall@K (tỉ lệ bằng chứng được bao phủ), Precision@K, MRR@K,
  nDCG@K (IDCG tính trên các chunk liên quan trong danh sách độ sâu 10), Empty@K (không còn hit sau ngưỡng).
- **Intent**: Accuracy, Precision/Recall/F1 theo lớp, Macro-F1, ma trận nhầm lẫn. Case có lượt gọi Gemini lỗi
  (ứng dụng sẽ fallback GENERAL_CHAT) bị loại khỏi chỉ số và báo riêng trong `status_counts`.
- **RAGAS** (`ragas_eval.py`, chỉ câu có đáp án): Faithfulness (user_input, response, retrieved_contexts);
  ResponseRelevancy (user_input, response + embeddings); LLMContextPrecisionWithReference (user_input,
  retrieved_contexts, reference); LLMContextRecall (user_input, retrieved_contexts, reference); AnswerCorrectness
  (user_input, response, reference + embeddings). Faithfulness cao **không** bảo đảm đúng sự thật — chỉ là bám context.
- **QA bổ sung**: source hit/recall (context dùng để trả lời có chứa bằng chứng không), tỉ lệ từ chối đúng (câu
  không có đáp án), tỉ lệ từ chối sai (câu có đáp án), số mệnh đề không có căn cứ, ảo giác = câu không có đáp án mà
  vẫn trả lời hoặc có mệnh đề không căn cứ.
- **Viết lại câu hỏi**: chỉ số truy xuất trước/sau trên cùng câu hỏi (đo cặp) + sign test hai phía; tỉ lệ đổi khi
  cần đổi và giữ nguyên khi câu đã độc lập; judge chấm intent_preservation / standalone / faithfulness (bổ trợ).
- **Sinh nội dung**: rubric 1–5 theo loại (`rubrics.py`), ràng buộc xác định (ngôn ngữ, không Markdown, phải nhắc
  thông tin bắt buộc, tiêu đề đánh số kết thúc bằng Kết luận).

### 5.4 LLM-as-a-Judge
Gemini qua `google-genai`, `temperature=0`, JSON theo schema, kiểm tra điểm (số nguyên trong thang), gọi lại một lần
nếu sai định dạng, ghi `judge_error` thay vì gán điểm mặc định. Mỗi kết quả lưu `judge_model` và
`judge_prompt_version` (`gen-rubric-v1`, `qa-check-v1`, `rewrite-check-v1`). **Đối chiếu với người:**
```powershell
python -m evalkit human-sample E6_base_full generation --n 40     # CSV chấm mù trong reports/human/
python -m evalkit agreement E6_base_full generation reports/human/E6_base_full_generation_sample.csv
```
Báo cáo tỉ lệ trùng khớp, lệch ≤ 1, MAE, Cohen's kappa có trọng số và danh sách bất đồng. Judge không phải ground truth.

### 5.5 Hiệu năng
Đo bằng `System.nanoTime()` (đơn điệu). Proxy đo thời gian quanh `ChatModel` (nhãn intent / rewrite / generation),
`EmbeddingModel` (embedding) và `EmbeddingStore.search` (retrieval); "context processing/other" = thời gian bước QA
trừ embedding, retrieval và generation. Thời gian chờ giãn cách giữa các case nằm **ngoài** phép đo. Lỗi tách theo
`success / failed / rate_limited / unavailable / timeout`, tính trên mọi lần thử. P99 chỉ báo khi có ≥ 100 mẫu.
Token chat lấy từ response Gemini; token embedding là ước lượng của ứng dụng (ký tự/4).
**Chi phí** = Σ token × đơn giá trong `pricing.json` (để trống = không tính; gói Free Tier có chi phí thực tế 0).

### 5.6 Nguyên tắc thí nghiệm
Mỗi thí nghiệm chỉ đổi **một** biến, các cấu hình khác giữ mặc định của ứng dụng; đổi chunk size thì index lại
collection riêng; đổi embedding model thì phải index lại toàn bộ. Mỗi lượt chạy ghi `runs.jsonl` gồm experiment id,
phiên bản dataset (+SHA-256), corpus, thời điểm, git commit (và cờ source_dirty), model chat/embedding, nhiệt độ,
phiên bản prompt (SHA-256 từng file prompt), chunk size, overlap, Top-K, ngưỡng, collection.

## 6. Trạng thái thực thi (cập nhật 10/12/2026)
- **Đã kiểm chứng:** Java runner biên dịch và chạy với Spring context tối thiểu; component `extract` chạy thành
  công (report 86 chunk, readme 6, langchain4j 46 với chunk 1000); `python -m evalkit selftest` 15/15 đạt; 4 dataset
  qua `validate` (0 lỗi, mọi trích dẫn khớp văn bản trích xuất).
- **Đã thử với Gemini thật:** lượt smoke `intent` ngày 10/12/2026 gọi được Gemini nhưng model `gemini-3.1-flash-lite`
  trả 503 "high demand" liên tục và 429 (Free Tier 15 request/phút); runner phân loại lỗi, thử lại và dừng đúng như
  thiết kế. **Chưa có kết quả đánh giá thật nào** — thư mục `results/` chưa chứa số liệu để báo cáo.
- **Chưa chạy:** các component cần Qdrant (Docker chưa bật), phần Python cần thư viện (RAGAS, scikit-learn,
  pandas, matplotlib, google-genai chưa cài trên máy phát triển), k6.

## 7. Giới hạn đã biết và hướng cải thiện
- Corpus v1 là tài liệu của chính dự án, chưa phải tài liệu doanh nghiệp; nên bổ sung v2 với hợp đồng/quy chế/báo cáo
  thật (đã ẩn danh) để kết quả sát mục tiêu sử dụng.
- Dataset chưa được người thứ hai duyệt; nhãn ambiguous nên có hai người gán nhãn và đo độ đồng thuận.
- Độ liên quan tự động dựa trên trích dẫn là xấp xỉ; có thể bổ sung gán nhãn thủ công cho một mẫu chunk.
- RAGAS dùng prompt tiếng Anh cho dữ liệu tiếng Việt; có thể thử `adapt_prompts` và so sánh với đánh giá của người.
- `SlidingWindowSplitter` cắt theo vị trí ký tự nên có thể tách đôi ký tự ngoài BMP (emoji); runner thay nửa ký tự
  lẻ bằng U+FFFD khi ghi kết quả (đã gặp 1 trường hợp trong `langchain4j_guide.txt`).
- Quota Free Tier giới hạn tốc độ; throughput thực của hệ thống nên đo bằng k6 với khoá trả phí.
