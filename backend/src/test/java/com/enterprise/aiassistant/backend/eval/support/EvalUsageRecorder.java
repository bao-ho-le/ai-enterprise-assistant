package com.enterprise.aiassistant.backend.eval.support;

import com.enterprise.aiassistant.backend.ai.analytics.usage.dto.request.AIUsageLogFilterRequest;
import com.enterprise.aiassistant.backend.ai.analytics.usage.dto.request.AIUsageLogRequest;
import com.enterprise.aiassistant.backend.ai.analytics.usage.dto.response.AIUsageDailyResponse;
import com.enterprise.aiassistant.backend.ai.analytics.usage.dto.response.AIUsageLogResponse;
import com.enterprise.aiassistant.backend.ai.analytics.usage.dto.response.AIUsageSummaryResponse;
import com.enterprise.aiassistant.backend.ai.analytics.usage.service.AIUsageLogService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Nhận các bản ghi usage do AIUsageListener (thật) phát ra sau mỗi lượt gọi Gemini và gắn vào test case
// đang chạy (CaseCapture), thay vì ghi bảng ai_usage_logs. Số token lấy đúng từ response của Gemini;
// riêng embedding, AIUsageListener tự ước lượng ~4 ký tự/token vì GoogleAiEmbeddingModel không trả usage.
@Component
public class EvalUsageRecorder implements AIUsageLogService {

    @Override
    public void logAiUsage(AIUsageLogRequest request) {
        CaseCapture capture = CaseCapture.current();
        if (capture == null) {
            return;
        }
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("stage", CaseCapture.llmStage());
        call.put("model", request.getModel());
        call.put("input_tokens", request.getInputTokens());
        call.put("output_tokens", request.getOutputTokens());
        call.put("status", request.getStatus() == null ? null : request.getStatus().name());
        call.put("error", ErrorClassifier.redact(request.getErrorMessage()));
        capture.addUsage(call);
    }

    @Override
    public Page<AIUsageLogResponse> getUsageLogs(AIUsageLogFilterRequest filter, Pageable pageable) {
        throw new UnsupportedOperationException("Not available in evaluation context");
    }

    @Override
    public AIUsageSummaryResponse getSummary() {
        throw new UnsupportedOperationException("Not available in evaluation context");
    }

    @Override
    public List<AIUsageDailyResponse> getDailyUsage(int days) {
        throw new UnsupportedOperationException("Not available in evaluation context");
    }

    @Override
    public List<String> getDistinctModels() {
        throw new UnsupportedOperationException("Not available in evaluation context");
    }
}
