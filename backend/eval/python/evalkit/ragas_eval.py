"""Đánh giá RAG bằng RAGAS (phiên bản ghim trong requirements.txt, API ragas 0.2.x).

Chỉ số và trường đầu vào cần thiết:
  Faithfulness                    (user_input, response, retrieved_contexts): tỉ lệ mệnh đề trong câu trả
                                   lời suy ra được từ context. Cao KHÔNG có nghĩa là đúng sự thật — nếu
                                   context sai/thiếu mà câu trả lời bám context thì vẫn cao.
  ResponseRelevancy               (user_input, response) + embeddings: câu trả lời có đúng trọng tâm câu
                                   hỏi không (sinh câu hỏi ngược từ câu trả lời rồi so cosine).
  LLMContextPrecisionWithReference(user_input, retrieved_contexts, reference): các context hữu ích có
                                   được xếp hạng cao không.
  LLMContextRecall                (user_input, retrieved_contexts, reference): các ý của câu trả lời tham
                                   chiếu có được context hỗ trợ không.
  AnswerCorrectness               (user_input, response, reference) + embeddings: độ đúng so với câu trả
                                   lời tham chiếu (kết hợp factual + semantic similarity).
Chỉ chấm các câu HỎI CÓ ĐÁP ÁN (answerable); câu không có đáp án được đánh giá riêng bằng tỉ lệ từ chối
trả lời (abstention). Prompt nội bộ của RAGAS bằng tiếng Anh, áp dụng cho dữ liệu tiếng Việt — đây là
một giới hạn cần nêu khi diễn giải kết quả.
Kết quả mỗi case được cache theo SHA-256 của (model, metric, input) để không chấm lại.
"""
from __future__ import annotations

import hashlib
import json
import os

from . import paths
from .judge import judge_model

METRIC_NAMES = ["faithfulness", "answer_relevancy", "llm_context_precision_with_reference",
                "context_recall", "answer_correctness"]
EMBEDDING_MODEL = os.environ.get("EVAL_EMBEDDING_MODEL", "models/gemini-embedding-001")


def _cache_key(model: str, sample: dict) -> str:
    return hashlib.sha256(json.dumps([model, EMBEDDING_MODEL, METRIC_NAMES, sample], ensure_ascii=False,
                                     sort_keys=True).encode("utf-8")).hexdigest()


def evaluate_rows(samples: list[dict], max_workers: int = 2) -> dict[str, dict]:
    """samples: [{"case_id", "user_input", "response", "retrieved_contexts", "reference"}]
    -> {case_id: {metric: score|None, "ragas_error": str|None}}"""
    model = judge_model()
    cache_dir = paths.CACHE / "ragas"
    cache_dir.mkdir(parents=True, exist_ok=True)
    results: dict[str, dict] = {}
    pending = []
    for sample in samples:
        payload = {k: sample[k] for k in ("user_input", "response", "retrieved_contexts", "reference")}
        file = cache_dir / f"{_cache_key(model, payload)}.json"
        if file.exists():
            results[sample["case_id"]] = json.loads(file.read_text(encoding="utf-8"))
        else:
            pending.append((sample, file))
    if not pending:
        return results

    api_key = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY")
    if not api_key:
        raise RuntimeError("Set GEMINI_API_KEY to run RAGAS with Gemini as the evaluator LLM.")
    from langchain_google_genai import ChatGoogleGenerativeAI, GoogleGenerativeAIEmbeddings
    from ragas import EvaluationDataset, RunConfig, SingleTurnSample, evaluate
    from ragas.embeddings import LangchainEmbeddingsWrapper
    from ragas.llms import LangchainLLMWrapper
    from ragas.metrics import (AnswerCorrectness, Faithfulness, LLMContextPrecisionWithReference,
                               LLMContextRecall, ResponseRelevancy)

    llm = LangchainLLMWrapper(ChatGoogleGenerativeAI(model=model, temperature=0, google_api_key=api_key))
    embeddings = LangchainEmbeddingsWrapper(GoogleGenerativeAIEmbeddings(model=EMBEDDING_MODEL, google_api_key=api_key))
    metrics = [Faithfulness(), ResponseRelevancy(), LLMContextPrecisionWithReference(), LLMContextRecall(),
               AnswerCorrectness()]
    dataset = EvaluationDataset([
        SingleTurnSample(user_input=s["user_input"], response=s["response"],
                         retrieved_contexts=s["retrieved_contexts"] or ["(no passages were retrieved)"],
                         reference=s["reference"])
        for s, _ in pending
    ])
    outcome = evaluate(dataset=dataset, metrics=metrics, llm=llm, embeddings=embeddings,
                       run_config=RunConfig(max_workers=max_workers, timeout=240, max_retries=6, max_wait=90),
                       raise_exceptions=False, show_progress=True)
    frame = outcome.to_pandas()
    for index, (sample, file) in enumerate(pending):
        record = {}
        errors = []
        for name in METRIC_NAMES:
            value = frame.iloc[index].get(name) if name in frame.columns else None
            if value is None or value != value:      # NaN = RAGAS không chấm được (lỗi gọi model / parse)
                record[name] = None
                errors.append(name)
            else:
                record[name] = float(value)
        record["ragas_error"] = ("not scored: " + ", ".join(errors)) if errors else None
        record["ragas_judge_model"] = model
        results[sample["case_id"]] = record
        if not errors:                              # chỉ cache kết quả đầy đủ, case lỗi sẽ được chấm lại
            file.write_text(json.dumps(record, ensure_ascii=False), encoding="utf-8")
    return results
