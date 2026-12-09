import os
import json
import time
from typing import Optional
from fastapi import FastAPI, HTTPException, Header, Depends
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field
from google import genai
from google.genai import types

PORT = int(os.getenv("PORT", "10000"))
ORG_API_KEY = os.getenv("ORG_API_KEY", "change-me-org-secret-2026")
GEMINI_API_KEY = os.getenv("GEMINI_API_KEY", "")

# Active Gemini Flash-Lite fallback chain (auto-switches on 503/429/404)
FALLBACK_MODELS = [
    m.strip()
    for m in os.getenv(
        "GEMINI_MODELS",
        "gemini-3.5-flash-lite,gemini-3.1-flash-lite,gemini-2.5-flash-lite",
    ).split(",")
    if m.strip()
]

WORK_STYLE_RULES = """
- Always maintain a respectful, solution-oriented, and accountable corporate voice.
- Lead with the key action, decision, or deadline first (BLUF - Bottom Line Up Front).
- Avoid slang or informal abbreviations in workplace replies.
"""

PERSONAL_STYLE_RULES = """
- Keep messages warm, natural, and conversational—never stiff or overly formal.
- Sound like a real person chatting on WhatsApp with family or friends.
- Preserve the user's exact meaning while fixing grammar and clarity.
"""

app = FastAPI(
    title="English Tuition - Organization Edition (v3.3)",
    description=(
        "AI writing & communication coach with auto-retry, Work/Personal modes, "
        "grammar/tone analysis, drafts, two-way translation, and smart chat replies."
    ),
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


def verify_org_key(x_org_key: Optional[str] = Header(default=None)):
    if not x_org_key or x_org_key.strip() != ORG_API_KEY:
        raise HTTPException(
            status_code=401,
            detail="Invalid or missing X-Org-Key header.",
        )


def get_gemini_client():
    api_key = os.getenv("GEMINI_API_KEY", GEMINI_API_KEY)
    if not api_key:
        raise HTTPException(
            status_code=500,
            detail="GEMINI_API_KEY is not configured on the server.",
        )
    return genai.Client(api_key=api_key)


def get_style_rules(mode: str) -> str:
    return PERSONAL_STYLE_RULES if mode.lower() == "personal" else WORK_STYLE_RULES


def call_gemini_with_retry(contents: str, schema_cls):
    client = get_gemini_client()
    config = types.GenerateContentConfig(
        response_mime_type="application/json",
        response_schema=schema_cls,
        temperature=0.3,
    )
    last_error = None
    for model_name in FALLBACK_MODELS:
        for attempt in range(3):
            try:
                response = client.models.generate_content(
                    model=model_name,
                    contents=contents,
                    config=config,
                )
                return json.loads(response.text)
            except Exception as e:
                last_error = e
                err_str = str(e)
                if any(code in err_str for code in ("503", "429", "UNAVAILABLE", "RESOURCE_EXHAUSTED")):
                    time.sleep(1.0 * (attempt + 1))
                    continue
                if "404" in err_str or "NOT_FOUND" in err_str:
                    break
                raise HTTPException(status_code=502, detail=f"Gemini API error: {err_str}")
    raise HTTPException(status_code=502, detail=f"Gemini API error after retries: {last_error}")


# ---------- Schemas ----------

class AnalyzeRequest(BaseModel):
    text: str = Field(..., min_length=1)
    target_language: str = "English"
    audience: str = "General Workplace"
    mode: str = "Work"


class AnalyzeResponse(BaseModel):
    communication_score: int
    coaching_tip: str
    corrected_text: str
    executive_tone: str
    diplomatic_tone: str
    professional_tone: str
    concise_draft: str


class DraftRequest(BaseModel):
    prompt: str = Field(..., min_length=1)
    target_language: str = "English"
    audience: str = "General Workplace"
    mode: str = "Work"


class DraftResponse(BaseModel):
    executive_draft: str
    client_ready_draft: str
    diplomatic_draft: str
    short_draft: str


class TranslateRequest(BaseModel):
    text: str = Field(..., min_length=1)
    target_language: str = "English"
    audience: str = "General Workplace"
    mode: str = "Work"


class TranslateResponse(BaseModel):
    detected_language: str
    natural_translation: str
    polite_translation: str
    casual_translation: str


class ReplyRequest(BaseModel):
    conversation: str = ""
    user_note: str = ""
    intent: str = ""
    target_language: str = "English"
    audience: str = "General Workplace"
    mode: str = "Work"


class ReplyResponse(BaseModel):
    executive_reply: str
    diplomatic_reply: str
    friendly_reply: str
    short_reply: str


# ---------- Routes ----------

@app.get("/health")
def health():
    return {
        "status": "ok",
        "app": "English Tuition - Organization Edition v3.3",
        "models": FALLBACK_MODELS,
    }


@app.post("/analyze", response_model=AnalyzeResponse, dependencies=[Depends(verify_org_key)])
def analyze_text(req: AnalyzeRequest):
    rules = get_style_rules(req.mode)
    prompt = f"""You are an AI English & communication coach.
Mode: {req.mode}
Style Guide:
{rules}

Target Language: {req.target_language}
Audience: {req.audience}
User's raw message (may be English, Hinglish, Hindi, Marathi, or another language):
\"\"\"{req.text}\"\"\"

Return JSON with:
- communication_score: integer 1 to 10 rating clarity and tone of the original message
- coaching_tip: 1 short actionable sentence to improve
- corrected_text: grammatically correct, natural version in {req.target_language}
- executive_tone: {'crisp, leadership-ready version' if req.mode.lower() == 'work' else 'clear, natural everyday version'} in {req.target_language}
- diplomatic_tone: polite, tactful, and considerate version in {req.target_language}
- professional_tone: {'balanced workplace version' if req.mode.lower() == 'work' else 'warm, friendly chat version'} in {req.target_language}
- concise_draft: shortest clear version in {req.target_language}
"""
    return call_gemini_with_retry(prompt, AnalyzeResponse)


@app.post("/draft", response_model=DraftResponse, dependencies=[Depends(verify_org_key)])
def create_draft(req: DraftRequest):
    rules = get_style_rules(req.mode)
    prompt = f"""You are an AI writing assistant.
Mode: {req.mode}
Style Guide:
{rules}

Target Language: {req.target_language}
Audience: {req.audience}
Short idea or rough note:
\"\"\"{req.prompt}\"\"\"

Write 4 ready-to-send drafts in {req.target_language}:
- executive_draft: {'clear, direct, leadership-ready' if req.mode.lower() == 'work' else 'natural, well-written personal message'}
- client_ready_draft: {'polished, warm, and professional for clients' if req.mode.lower() == 'work' else 'warm, caring message for friends/family'}
- diplomatic_draft: soft, polite, and tactful
- short_draft: brief 1-2 sentence message suitable for WhatsApp/chat
"""
    return call_gemini_with_retry(prompt, DraftResponse)


@app.post("/translate", response_model=TranslateResponse, dependencies=[Depends(verify_org_key)])
def translate_text(req: TranslateRequest):
    prompt = f"""You are an accurate multilingual translator fluent in English, Hinglish (Hindi written in Roman script), Hindi, Marathi, Arabic, Spanish, and French.

Target Language: {req.target_language}
Context Mode: {req.mode}
Text to translate:
\"\"\"{req.text}\"\"\"

Return JSON with:
- detected_language: short name of the source language (e.g., Hinglish, Hindi, English, Marathi)
- natural_translation: accurate, natural-sounding translation in {req.target_language}
- polite_translation: polite, respectful translation in {req.target_language}
- casual_translation: short, everyday conversational translation in {req.target_language}
"""
    return call_gemini_with_retry(prompt, TranslateResponse)


@app.post("/reply", response_model=ReplyResponse, dependencies=[Depends(verify_org_key)])
def suggest_reply(req: ReplyRequest):
    if not req.conversation.strip() and not req.user_note.strip():
        raise HTTPException(status_code=400, detail="Conversation or user_note is required.")
    rules = get_style_rules(req.mode)
    intent_line = f"Desired Reply Direction / Intent: {req.intent}" if req.intent.strip() else ""
    prompt = f"""You are a smart chat & email reply assistant.
Mode: {req.mode}
Style Guide:
{rules}

Target Language: {req.target_language}
Audience: {req.audience}
{intent_line}
Recent messages visible on screen:
\"\"\"{req.conversation}\"\"\"

Optional rough note from the user about what they want to say:
\"\"\"{req.user_note}\"\"\"

Generate 4 natural, context-aware replies in {req.target_language} answering the latest incoming message:
- executive_reply: {'clear, decisive, and professional' if req.mode.lower() == 'work' else 'clear and natural'}
- diplomatic_reply: polite, thoughtful, and tactful
- friendly_reply: warm, natural, and conversational
- short_reply: quick 1-line reply for fast chatting
"""
    return call_gemini_with_retry(prompt, ReplyResponse)


@app.get("/", response_class=HTMLResponse)
def web_ui():
    return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>English Tuition — Writing Coach</title>
<style>
  body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #f4f6f9; color: #0f172a; margin: 0; padding: 20px; }
  .wrap { max-width: 760px; margin: 0 auto; }
  .card { background: #fff; border-radius: 14px; padding: 20px; margin-bottom: 16px; box-shadow: 0 2px 10px rgba(15,23,42,0.06); }
  h1 { margin: 0 0 4px; font-size: 22px; }
  .sub { color: #64748b; font-size: 13px; margin: 0; }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 12px; margin-bottom: 12px; }
  label { display: block; font-size: 12px; font-weight: 600; color: #475569; margin-bottom: 4px; }
  input, select, textarea { width: 100%; box-sizing: border-box; padding: 10px; border: 1px solid #cbd5e1; border-radius: 8px; font-size: 14px; }
  textarea { min-height: 110px; resize: vertical; }
  .btns { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
  button { border: none; border-radius: 8px; padding: 11px 14px; font-size: 14px; font-weight: 600; cursor: pointer; }
  .btn-mic { background: #fef3c7; color: #92400e; }
  .btn-fix { background: #2563eb; color: #fff; flex: 1; }
  .btn-draft { background: #0f766e; color: #fff; flex: 1; }
  .btn-transl { background: #0284c7; color: #fff; flex: 1; }
  .err { color: #dc2626; font-size: 13px; margin-top: 10px; }
  .score { background: #eff6ff; border: 1px solid #bfdbfe; border-radius: 10px; padding: 12px; margin-bottom: 12px; }
  .res-item { border: 1px solid #e2e8f0; border-radius: 10px; padding: 12px; margin-bottom: 10px; }
  .res-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px; }
  .res-title { font-size: 12px; font-weight: 700; color: #1d4ed8; text-transform: uppercase; }
  .mini-btn { background: #f1f5f9; color: #0f172a; padding: 5px 10px; font-size: 12px; margin-left: 6px; }
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <h1>English Tuition — Writing Coach v3.3</h1>
    <p class="sub">Work &amp; Personal Tones, Grammar Fix, Drafts, Translation &amp; Pronunciation</p>
  </div>
  <div class="card">
    <div class="grid">
      <div>
        <label>Team Access Key</label>
        <input id="orgKey" type="password" placeholder="Enter key" />
      </div>
      <div>
        <label>Mode</label>
        <select id="mode">
          <option value="Work">💼 Work</option>
          <option value="Personal">😊 Personal</option>
        </select>
      </div>
      <div>
        <label>Target Language</label>
        <select id="lang">
          <option>English</option><option>Hindi</option><option>Marathi</option><option>Arabic</option><option>Spanish</option><option>French</option>
        </select>
      </div>
      <div>
        <label>Audience</label>
        <select id="audience">
          <option>CEO / Leadership</option><option>External Client</option><option>General Workplace</option><option>Internal Team</option><option>HR</option>
        </select>
      </div>
    </div>
    <label>Type or speak your message / short draft idea</label>
    <textarea id="inputText" placeholder="e.g. tum kitne baje tak aa rahi ho..."></textarea>
    <div class="btns">
      <button class="btn-mic" onclick="startSpeech()">🎤 Speak</button>
      <button class="btn-fix" onclick="runApi('analyze')">✨ Fix</button>
      <button class="btn-draft" onclick="runApi('draft')">📝 Draft</button>
      <button class="btn-transl" onclick="runApi('translate')">🌐 Translate</button>
    </div>
    <div id="status" class="err"></div>
  </div>
  <div id="output" class="card" style="display:none;"></div>
</div>
<script>
const keyEl = document.getElementById('orgKey');
keyEl.value = localStorage.getItem('et_org_key') || '';
keyEl.addEventListener('input', () => localStorage.setItem('et_org_key', keyEl.value.trim()));

function speak(text) {
  window.speechSynthesis.cancel();
  const u = new SpeechSynthesisUtterance(text);
  u.lang = 'en-IN';
  window.speechSynthesis.speak(u);
}
function copyText(text) {
  navigator.clipboard.writeText(text);
}
function startSpeech() {
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SR) { alert('Voice input requires Chrome.'); return; }
  const r = new SR();
  r.lang = 'en-IN';
  r.onresult = (e) => { document.getElementById('inputText').value = e.results[0][0].transcript; };
  r.start();
}
async function runApi(action) {
  const status = document.getElementById('status');
  const out = document.getElementById('output');
  const text = document.getElementById('inputText').value.trim();
  const key = keyEl.value.trim();
  if (!text) { status.textContent = 'Please type or speak a message first.'; return; }
  status.style.color = '#1d4ed8';
  status.textContent = '⏳ Thinking...';
  out.style.display = 'none';
  try {
    const common = {
      target_language: document.getElementById('lang').value,
      audience: document.getElementById('audience').value,
      mode: document.getElementById('mode').value
    };
    const body = action === 'draft' ? { prompt: text, ...common } : { text, ...common };
    const res = await fetch('/' + action, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Org-Key': key },
      body: JSON.stringify(body)
    });
    const data = await res.json();
    if (!res.ok) throw new Error(data.detail || 'Request failed');
    status.textContent = '';
    let html = '';
    if (action === 'analyze') {
      html += `<div class="score"><strong>Communication Score: ${data.communication_score}/10</strong><br/>💡 ${data.coaching_tip}</div>`;
      for (const [t, c] of [['Corrected', data.corrected_text], ['Executive / Natural', data.executive_tone], ['Diplomatic / Polite', data.diplomatic_tone], ['Professional / Friendly', data.professional_tone], ['Short', data.concise_draft]]) {
        html += renderItem(t, c);
      }
    } else if (action === 'draft') {
      for (const [t, c] of [['Executive / Natural Draft', data.executive_draft], ['Client / Warm Draft', data.client_ready_draft], ['Diplomatic Draft', data.diplomatic_draft], ['Short Reply', data.short_draft]]) {
        html += renderItem(t, c);
      }
    } else {
      html += `<div class="score"><strong>Detected: ${data.detected_language}</strong></div>`;
      for (const [t, c] of [['Natural Translation', data.natural_translation], ['Polite Translation', data.polite_translation], ['Casual Translation', data.casual_translation]]) {
        html += renderItem(t, c);
      }
    }
    out.innerHTML = html;
    out.style.display = 'block';
  } catch (e) {
    status.style.color = '#dc2626';
    status.textContent = 'Error: ' + e.message;
  }
}
function renderItem(title, content) {
  const safe = content.replace(/`/g, "\\\\`").replace(/"/g, "&quot;");
  return `<div class="res-item"><div class="res-head"><span class="res-title">${title}</span><div><button class="mini-btn" onclick="speak(\`${safe}\`)">🔊 Listen</button><button class="mini-btn" onclick="copyText(\`${safe}\`)">📋 Copy</button></div></div><div>${content}</div></div>`;
}
</script>
</body>
</html>
"""
