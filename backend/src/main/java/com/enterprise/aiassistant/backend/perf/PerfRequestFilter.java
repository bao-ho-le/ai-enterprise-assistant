package com.enterprise.aiassistant.backend.perf;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

// Chỉ bật ở profile "perf" (đo hiệu năng). k6 gửi kèm 2 header:
//   X-Perf-Request-Id: mã của request, để ghép thời gian từng lượt gọi model (AIUsageListener ghi log)
//                      với đúng request HTTP khi phân tích
//   X-Perf-Intent:     intent mà PerfFakeChatModel trả về (DOCUMENT_QA / GENERAL_CHAT); Gemini thật bỏ qua
// Filter đặt 2 giá trị vào MDC (cùng thread với lời gọi model) và ghi thời gian xử lý toàn request phía server.
@Component
@Profile("perf")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PerfRequestFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_MDC = "perfRequestId";
    public static final String INTENT_MDC = "perfIntent";

    static final String REQUEST_ID_HEADER = "X-Perf-Request-Id";
    static final String INTENT_HEADER = "X-Perf-Intent";

    private static final Logger PERF_LOG = LoggerFactory.getLogger("perf");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String requestId = request.getHeader(REQUEST_ID_HEADER);

        if (requestId == null) {
            chain.doFilter(request, response);
            return;
        }

        MDC.put(REQUEST_ID_MDC, requestId);
        putIfPresent(INTENT_MDC, request.getHeader(INTENT_HEADER));
        long start = System.nanoTime();

        try {
            chain.doFilter(request, response);
        } finally {
            PERF_LOG.debug("request requestId={} method={} uri={} status={} durationMs={}",
                    requestId, request.getMethod(), request.getRequestURI(), response.getStatus(),
                    (System.nanoTime() - start) / 1_000_000);
            MDC.remove(REQUEST_ID_MDC);
            MDC.remove(INTENT_MDC);
        }
    }

    private static void putIfPresent(String key, String value) {
        if (value != null && !value.isBlank()) {
            MDC.put(key, value);
        }
    }
}
