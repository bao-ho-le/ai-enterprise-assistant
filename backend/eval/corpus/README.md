# Corpus đánh giá

`v1/manifest.json` liệt kê tài liệu, `numeric_id` cố định (ghi vào payload Qdrant `documentId`/`documentVersionId`),
MIME/phần mở rộng (phải là loại ứng dụng hỗ trợ: pdf, docx, txt, xlsx) và SHA-256 để phát hiện tài liệu bị đổi.

| doc_id | File | Nguồn |
|---|---|---|
| `report` | `bao_cao_do_an_c02.docx` | `BCDK2_C02.docm` ở thư mục gốc repo, chuyển sang .docx (chỉ bỏ macro) bằng `python -m evalkit corpus-docx ../../BCDK2_C02.docm` |
| `readme` | `project_readme.txt` | Bản sao `README.md` gốc tại thời điểm tạo v1 |
| `langchain4j` | `langchain4j_guide.txt` | Bản sao `LANGCHAIN4J.md` gốc tại thời điểm tạo v1 |

`extracted/` do component `extract` của Java runner sinh ra (văn bản + chunk theo đúng extractor/chunking của ứng
dụng); dùng để viết trích dẫn bằng chứng và để `python -m evalkit validate` kiểm tra dataset.

Nếu tài liệu thay đổi: tạo corpus phiên bản mới (`v2/`) thay vì sửa `v1/`, cập nhật SHA-256, chạy lại `extract`,
`index` (collection mới) và `validate`.
