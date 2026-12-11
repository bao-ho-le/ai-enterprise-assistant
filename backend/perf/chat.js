// Script k6 đo hiệu năng cho 3 kịch bản: DOCUMENT_QA, GENERAL_CHAT, GENERATION (email).
// Chế độ (biến MODE):
//   smoke    : 1 VU, chạy hết bộ câu hỏi 1 lượt, chỉ để kiểm tra mọi thứ chạy được
//   baseline : open model, RATE lượt/phút, đúng 1 VU (Gemini thật, giữ dưới quota)
//   stepped  : closed model, 1 -> 5 -> 10 -> 15 -> 20 VU (dùng với LLM giả)
// Ví dụ:
//   k6 run -e MODE=smoke -e USERNAME=... -e PASSWORD="$PERF_PASSWORD" -e DOC_VERSION_ID=1 perf/chat.js
//   k6 run -e MODE=baseline ... --out csv=perf/results/baseline-r1.csv perf/chat.js
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend, Counter } from 'k6/metrics';
import exec from 'k6/execution';

const BASE = __ENV.BASE_URL || 'http://localhost:8080/api/v1';
const DOC_IDS = String(__ENV.DOC_VERSION_ID || '').split(',').map(Number);  // vd: 1,2,3,4,5,6
const MODE = __ENV.MODE || 'smoke';
const RATE = Number(__ENV.RATE || 4);                     // baseline: số lượt/phút
const DURATION = __ENV.DURATION || '10m';                 // baseline: thời lượng
const TURNS = Number(__ENV.TURNS || 5);                   // số lượt mỗi hội thoại trước khi mở hội thoại mới
const THINK_SECONDS = Number(__ENV.THINK_SECONDS || 1);   // smoke/stepped: thời gian nghỉ giữa 2 lượt của 1 VU

// [{ "type": "DOCUMENT_QA" | "GENERAL_CHAT", "text": "..." }, { "type": "GENERATION", "purpose": "..." }]
const QUESTIONS = JSON.parse(open(__ENV.QUESTIONS || './questions.json'));

// Tách latency request thành công và lỗi (lỗi có thể là HTTP 200 + assistantMessage null)
const latencyOk = new Trend('latency_ok', true);
const latencyFailed = new Trend('latency_failed', true);
const outcomes = new Counter('outcomes');

const SCENARIOS = {
    smoke: { executor: 'shared-iterations', vus: 1, iterations: Number(__ENV.ITERATIONS || QUESTIONS.length), maxDuration: '15m' },
    baseline: {
        executor: 'constant-arrival-rate',
        rate: RATE, timeUnit: '1m', duration: DURATION,
        preAllocatedVUs: 1, maxVUs: 1,
    },
    stepped: {
        executor: 'ramping-vus', startVUs: 1,
        stages: [
            { duration: '4m', target: 1 },                                   // phút đầu là warm-up
            { duration: '30s', target: 5 }, { duration: '3m', target: 5 },
            { duration: '30s', target: 10 }, { duration: '3m', target: 10 },
            { duration: '30s', target: 15 }, { duration: '3m', target: 15 },
            { duration: '30s', target: 20 }, { duration: '3m', target: 20 },
            { duration: '30s', target: 0 },
        ],
        gracefulRampDown: '60s',
    },
};

export const options = {
    scenarios: { main: SCENARIOS[MODE] },
    // Ngưỡng tạm; thay bằng tiêu chí chấp nhận chốt trước khi đo chính thức
    thresholds: { 'checks{check:has answer}': ['rate>0.95'] },
};

export function setup() {
    const res = http.post(`${BASE}/auth/login`,
        JSON.stringify({ userName: __ENV.USERNAME, password: __ENV.PASSWORD }),
        { headers: { 'Content-Type': 'application/json' } });
    if (!check(res, { 'login ok': (r) => r.status === 200 })) {
        exec.test.abort(`Login failed: HTTP ${res.status} ${res.body}`);
    }
    return { token: res.json('accessToken') };
}

// Biến cấp module: mỗi VU có bản riêng
let chatConversationId = null;
let chatTurns = 0;
let generationConversationId = null;

export default function (data) {
    const item = QUESTIONS[exec.scenario.iterationInTest % QUESTIONS.length];
    const requestId = `${MODE}-${exec.vu.idInTest}-${exec.vu.iterationInScenario}`;
    const tags = { kind: item.type, vus: String(exec.instance.vusActive), rid: requestId };
    const params = (name, suffix = '') => ({
        headers: {
            'Content-Type': 'application/json',
            Authorization: `Bearer ${data.token}`,
            'X-Perf-Request-Id': requestId + suffix,
            // LLM giả trả intent theo header này; Gemini thật bỏ qua
            'X-Perf-Intent': item.type === 'GENERAL_CHAT' ? 'GENERAL_CHAT' : 'DOCUMENT_QA',
        },
        tags: { ...tags, name },
    });

    if (item.type === 'GENERATION') {
        runGeneration(item, params);
    } else {
        runChat(item, params);
    }

    if (MODE !== 'baseline') sleep(THINK_SECONDS);
}

function runChat(item, params) {
    // Mở hội thoại mới sau TURNS lượt để memory không vượt ngưỡng nén (16.000 ký tự).
    // Lượt "start" cũng gọi đủ intent/rewrite/answer nhưng gồm thêm tạo hội thoại, nên tag name=start
    // và mặc định loại khỏi phân tích.
    if (chatConversationId === null || chatTurns >= TURNS) {
        const start = http.post(`${BASE}/ai-conversations/document-qa/start`,
            JSON.stringify({ documentVersionIds: DOC_IDS, content: item.text }), params('start', '-start'));
        record(start, params('start').tags, hasChatAnswer);
        chatConversationId = start.status === 200 ? start.json('conversation.id') : null;
        chatTurns = 0;
        return;
    }

    const res = http.post(`${BASE}/ai-conversations/${chatConversationId}/messages`,
        JSON.stringify({ content: item.text }), params('send_message'));
    chatTurns++;
    record(res, params('send_message').tags, hasChatAnswer);
}

function runGeneration(item, params) {
    const inputData = { purpose: item.purpose, tone: 'Formal', length: 'Medium', language: 'Vietnamese' };

    if (generationConversationId === null) {
        const start = http.post(`${BASE}/ai-conversations/generation/start`,
            JSON.stringify({ conversationType: 'EMAIL_GENERATION', inputData }), params('start', '-start'));
        record(start, params('start').tags, (r) => r.json('generation.status') === 'COMPLETED');
        generationConversationId = start.status === 200 ? start.json('conversation.id') : null;
        return;
    }

    const res = http.post(`${BASE}/ai-conversations/${generationConversationId}/generate`,
        JSON.stringify({ inputData }), params('generate'));
    record(res, params('generate').tags, (r) => r.json('status') === 'COMPLETED');
}

function hasChatAnswer(r) {
    // /start bọc kết quả trong "message", /messages trả thẳng
    const content = r.json('message.assistantMessage.content') || r.json('assistantMessage.content');
    return typeof content === 'string' && content.trim().length > 0;
}

// Kiểm tra NỘI DUNG chứ không chỉ HTTP status, rồi ghi latency vào metric ok / failed
function record(res, tags, hasAnswer) {
    const ok = check(res, {
        'status 200': (r) => r.status === 200,
        'has answer': (r) => r.status === 200 && hasAnswer(r),
    }, tags);
    const outcome = res.status !== 200 ? 'http_error' : ok ? 'ok' : 'failed_masked';
    outcomes.add(1, { ...tags, outcome });
    (ok ? latencyOk : latencyFailed).add(res.timings.duration, tags);
}
