// Kiểm thử tải cơ bản qua REST API THẬT của ứng dụng (E7, phần throughput ở tầng API).
// Yêu cầu: backend đang chạy, đã có một hội thoại DOCUMENT_QA có tài liệu đính kèm (READY) thuộc user của token.
//
//   k6 run -e BASE_URL=http://localhost:8080/api/v1 -e TOKEN=<access token> -e CONVERSATION_ID=<id> \
//          -e SEARCH_KEYWORD="refresh token" load/k6-document-qa.js
//
// Không đặt token vào file này. Mỗi tin nhắn gọi Gemini 3 lần (intent, viết lại, trả lời): với gói miễn
// phí (15 request/phút cho model chat) giữ RATE thấp, nếu không phần lớn lỗi sẽ là 429 của Gemini chứ không
// phải giới hạn của hệ thống. Kết quả xuất ra results/load/ bằng --summary-export.
import http from 'k6/http';
import { check } from 'k6';
import { Trend, Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1';
const TOKEN = __ENV.TOKEN;
const CONVERSATION_ID = __ENV.CONVERSATION_ID;
const KEYWORD = __ENV.SEARCH_KEYWORD || 'refresh token';

const chatLatency = new Trend('document_qa_latency_ms', true);
const searchLatency = new Trend('semantic_search_latency_ms', true);
const failures = new Rate('failed_requests');

export const options = {
  scenarios: {
    semantic_search: {          // chỉ embedding + Qdrant, không gọi model chat
      executor: 'constant-arrival-rate', exec: 'search',
      rate: Number(__ENV.SEARCH_RATE || 30), timeUnit: '1m', duration: __ENV.DURATION || '2m',
      preAllocatedVUs: 5, maxVUs: 20,
    },
    document_qa: {              // luồng chat đầy đủ: intent -> rewrite -> RAG
      executor: 'constant-arrival-rate', exec: 'chat',
      rate: Number(__ENV.CHAT_RATE || 4), timeUnit: '1m', duration: __ENV.DURATION || '2m',
      preAllocatedVUs: 2, maxVUs: 8,
    },
  },
  thresholds: { failed_requests: ['rate<0.05'] },
};

function headers() {
  if (!TOKEN) { throw new Error('Set -e TOKEN=<access token>'); }
  // JwtAuthenticationFilter đọc access token từ header "Authorization: Bearer <token>".
  return { headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${TOKEN}` }, timeout: '120s' };
}

export function search() {
  const res = http.get(`${BASE_URL}/search/semantic?keyword=${encodeURIComponent(KEYWORD)}&topK=10`, headers());
  searchLatency.add(res.timings.duration);
  failures.add(!check(res, { 'search 200': (r) => r.status === 200 }));
}

export function chat() {
  if (!CONVERSATION_ID) { throw new Error('Set -e CONVERSATION_ID=<document QA conversation id>'); }
  const body = JSON.stringify({ content: 'Refresh token có thời hạn hiệu lực bao lâu?' });
  const res = http.post(`${BASE_URL}/ai-conversations/${CONVERSATION_ID}/messages`, body, headers());
  chatLatency.add(res.timings.duration);
  failures.add(!check(res, { 'chat 200': (r) => r.status === 200 || r.status === 201 }));
}
