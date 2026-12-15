import { commitAttachments, createIssue, installationToken, updateIssueBody } from './github.js';
import {
  HttpError,
  buildIssueBody,
  issueTitle,
  parseBugReportRequest
} from './validation.js';

const RATE_LIMIT_WINDOW_MS = 10 * 60 * 1000;
const RATE_LIMIT_MAX = 10;
const rateBuckets = new Map();

function rateLimitCheck(request) {
  const ip = request.headers.get('cf-connecting-ip') ||
    (request.headers.get('x-forwarded-for') || '').split(',')[0].trim() ||
    'unknown';
  const now = Date.now();
  let bucket = rateBuckets.get(ip);
  if (!bucket || now - bucket.startedAt >= RATE_LIMIT_WINDOW_MS) {
    bucket = { startedAt: now, count: 0 };
    rateBuckets.set(ip, bucket);
  }
  bucket.count += 1;
  if (rateBuckets.size > 1000) {
    for (const [key, value] of rateBuckets) {
      if (now - value.startedAt >= RATE_LIMIT_WINDOW_MS) rateBuckets.delete(key);
    }
  }
  return bucket.count <= RATE_LIMIT_MAX;
}

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8' }
  });
}

function withCors(response, request) {
  const headers = new Headers(response.headers);
  headers.set('Access-Control-Allow-Origin', '*');
  headers.set('Access-Control-Allow-Methods', 'POST, OPTIONS');
  headers.set('Access-Control-Allow-Headers', 'Content-Type');
  return new Response(response.body, { status: response.status, headers });
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return withCors(new Response(null, { status: 204 }), request);
    }
    if (request.method !== 'POST') {
      return withCors(json({ ok: false, error: 'POST is required' }, 405), request);
    }
    try {
      if (!rateLimitCheck(request)) {
        const response = json({ ok: false, error: 'Too many requests' }, 429);
        response.headers.set('Retry-After', String(Math.floor(RATE_LIMIT_WINDOW_MS / 1000)));
        return withCors(response, request);
      }
      const report = await parseBugReportRequest(request);
      const token = await installationToken(env);
      const issue = await createIssue(
        token,
        env,
        issueTitle(report),
        buildIssueBody(report)
      );
      const links = await commitAttachments(token, env, issue.number, report.files);
      await updateIssueBody(token, env, issue.number, buildIssueBody(report, links));
      return withCors(json({
        ok: true,
        issueNumber: issue.number,
        issueUrl: issue.html_url
      }, 201), request);
    } catch (error) {
      // Log only the error name and message. Never log env values or tokens.
      console.error('Bug report failed', {
        name: error?.name,
        message: error?.message
      });
      const knownError = error instanceof HttpError;
      const status = knownError ? error.status : 500;
      // Внутренние ошибки (5xx) не раскрывают детали GitHub/конфигурации клиенту.
      const message = status >= 500
        ? 'Bug report service error'
        : (knownError ? error.message : 'Bug report request failed');
      return withCors(json({ ok: false, error: message }, status), request);
    }
  }
};
