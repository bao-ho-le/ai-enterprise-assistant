package com.enterprise.aiassistant.backend.eval.support;

import com.enterprise.aiassistant.backend.ai.chat.conversation.entity.AIConversation;
import com.enterprise.aiassistant.backend.ai.chat.memory.helper.ConversationMemoryHelper;
import com.enterprise.aiassistant.backend.ai.chat.memory.service.ConversationMemoryService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Memory hội thoại cho đánh giá Question Rewriting: dựng từ các lượt (user, assistant) trong dataset bằng
// chính ConversationMemoryHelper của ứng dụng (appendTurn + buildContext), nên chuỗi đưa vào prompt
// question-rewrite.txt có cùng định dạng với lúc chạy thật (khi lịch sử chưa vượt ngưỡng nén memory).
@Component
public class EvalConversationMemoryService implements ConversationMemoryService {

    private final ConversationMemoryHelper memoryHelper;
    private final Map<Long, String> contexts = new ConcurrentHashMap<>();

    public EvalConversationMemoryService(ConversationMemoryHelper memoryHelper) {
        this.memoryHelper = memoryHelper;
    }

    // turns: mỗi phần tử là [userMessage, assistantResponse]
    public String prepare(Long conversationId, List<String[]> turns) {
        String pending = null;
        for (String[] turn : turns) {
            pending = memoryHelper.appendTurn(pending, turn[0], turn[1]);
        }
        String context = memoryHelper.buildContext(null, pending);
        contexts.put(conversationId, context);
        return context;
    }

    public void clear(Long conversationId) {
        contexts.remove(conversationId);
    }

    @Override
    public String buildMemoryContext(Long conversationId) {
        return contexts.getOrDefault(conversationId, memoryHelper.emptyContext());
    }

    @Override
    public void appendTurn(AIConversation conversation, String userMessage, String assistantResponse) {
        // Đánh giá không lưu lại lượt hội thoại.
    }
}
