"""Tạo file .docx của corpus từ báo cáo .docm: chỉ bỏ phần macro VBA (vbaProject.bin, vbaData.xml) và
đổi content type chính sang .docx để extractor DOCX của ứng dụng đọc được; nội dung giữ nguyên."""
from __future__ import annotations

import hashlib
import re
import zipfile
from pathlib import Path

_SKIP = {"word/vbaProject.bin", "word/vbaData.xml", "word/_rels/vbaProject.bin.rels"}


def docm_to_docx(source: Path, target: Path) -> str:
    target.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(source) as src, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as out:
        for info in src.infolist():
            if info.filename in _SKIP:
                continue
            data = src.read(info.filename)
            if info.filename == "[Content_Types].xml":
                text = data.decode("utf-8").replace(
                    "application/vnd.ms-word.document.macroEnabled.main+xml",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml")
                text = re.sub(r'<Override PartName="/word/vbaData.xml"[^>]*/>', "", text)
                text = re.sub(r'<Default Extension="bin"[^>]*/>', "", text)
                data = text.encode("utf-8")
            if info.filename == "word/_rels/document.xml.rels":
                data = re.sub(r'<Relationship [^>]*vbaProject[^>]*/>', "", data.decode("utf-8")).encode("utf-8")
            out.writestr(info.filename, data)
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    return f"{target} sha256={digest} (update corpus/v1/manifest.json only if you intend to change the corpus, then re-index)"
