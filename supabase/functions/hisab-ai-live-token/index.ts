// Supabase Edge Function: hisab-ai-live-token
// Mints short-lived, single-use Gemini Live API ephemeral tokens server-side
// so GEMINI_API_KEY is NEVER shipped in the Android APK or exposed to clients.
//
// Deploy:
//   supabase secrets set GEMINI_API_KEY=your_key_here
//   supabase secrets set GEMINI_LIVE_MODEL=gemini-live-1
//   supabase secrets set GEMINI_LIVE_FALLBACK_MODELS=gemini-2.5-flash-native-audio-preview-12-2025
//   supabase functions deploy hisab-ai-live-token
//
// Optional Request JSON:
//   { "languageHint": "bn" | "en" | "auto", "voiceName": "Aoede" }
//
// Response JSON:
//   {
//     "token": "auth_tokens/...",
//     "wsUrl": "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained?access_token=...",
//     "model": "models/gemini-live-1",
//     "apiVersion": "v1beta",
//     "expiresAt": "2027-01-02T12:15:00.000Z",
//     "remainingQuotaToday": 29,
//     "maxQuotaToday": 30
//   }

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const DEFAULT_LIVE_MODEL = "gemini-live-1";
const DEFAULT_FALLBACK_MODELS = "gemini-2.5-flash-native-audio-preview-12-2025";
const DEFAULT_VOICE = "Aoede";
const ALLOWED_VOICES = new Set(["Aoede", "Puck", "Charon", "Kore", "Fenrir", "Leda", "Orus", "Zephyr"]);
const API_VERSION = (Deno.env.get("GEMINI_LIVE_API_VERSION") || "v1beta").trim();
const TOKEN_TTL_SECONDS = 15 * 60;
const NEW_SESSION_TTL_SECONDS = 2 * 60;
const DAILY_LIVE_SESSION_LIMIT = Math.max(
  1,
  Number.parseInt(Deno.env.get("HISAB_AI_LIVE_DAILY_LIMIT") || "30", 10) || 30,
);

// Best-effort in-memory fallback limiter when ai_usage_log table is not yet migrated.
const isolateUsageMap = new Map<string, { day: string; count: number }>();

function jsonResponse(body: Record<string, unknown>, status: number): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}

function normalizeModelName(raw: string): string {
  const clean = raw.trim();
  if (!clean) return `models/${DEFAULT_LIVE_MODEL}`;
  return clean.startsWith("models/") ? clean : `models/${clean}`;
}

function buildModelCandidates(): string[] {
  const primary = normalizeModelName(Deno.env.get("GEMINI_LIVE_MODEL") || DEFAULT_LIVE_MODEL);
  const fallbacks = (Deno.env.get("GEMINI_LIVE_FALLBACK_MODELS") || DEFAULT_FALLBACK_MODELS)
    .split(",")
    .map((m) => m.trim())
    .filter(Boolean)
    .map(normalizeModelName);
  return Array.from(new Set([primary, ...fallbacks]));
}

async function checkAndRecordDailyQuota(
  supabase: ReturnType<typeof createClient>,
  userId: string,
  feature: string,
  limit: number,
): Promise<{ allowed: boolean; remaining: number; used: number }> {
  const today = new Date().toISOString().slice(0, 10);
  const startOfDayIso = `${today}T00:00:00.000Z`;

  // Prefer persistent DB tracking via RLS-protected ai_usage_log table.
  const { count, error: countErr } = await supabase
    .from("ai_usage_log")
    .select("id", { count: "exact", head: true })
    .eq("user_id", userId)
    .eq("feature", feature)
    .gte("created_at", startOfDayIso);

  if (!countErr && typeof count === "number") {
    if (count >= limit) {
      return { allowed: false, remaining: 0, used: count };
    }
    await supabase.from("ai_usage_log").insert({
      user_id: userId,
      feature,
    });
    const used = count + 1;
    return { allowed: true, remaining: Math.max(0, limit - used), used };
  }

  // Fallback per-isolate limiter if migration has not run yet.
  const key = `${userId}:${feature}`;
  const prev = isolateUsageMap.get(key);
  const currentCount = prev && prev.day === today ? prev.count : 0;
  if (currentCount >= limit) {
    return { allowed: false, remaining: 0, used: currentCount };
  }
  const nextCount = currentCount + 1;
  isolateUsageMap.set(key, { day: today, count: nextCount });
  return { allowed: true, remaining: Math.max(0, limit - nextCount), used: nextCount };
}

async function mintGeminiAuthToken(params: {
  apiKey: string;
  model: string;
  voiceName: string;
}): Promise<{ name: string; expireTime: string }> {
  const now = Date.now();
  const expireTime = new Date(now + TOKEN_TTL_SECONDS * 1000).toISOString();
  const newSessionExpireTime = new Date(now + NEW_SESSION_TTL_SECONDS * 1000).toISOString();

  const endpoint = `https://generativelanguage.googleapis.com/${encodeURIComponent(API_VERSION)}/auth_tokens`;
  const payload = {
    uses: 1,
    expireTime,
    newSessionExpireTime,
    bidiGenerateContentSetup: {
      model: params.model,
      generationConfig: {
        responseModalities: ["AUDIO"],
        speechConfig: {
          voiceConfig: {
            prebuiltVoiceConfig: {
              voiceName: params.voiceName,
            },
          },
        },
      },
      inputAudioTranscription: {},
      outputAudioTranscription: {},
    },
  };

  const res = await fetch(endpoint, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "x-goog-api-key": params.apiKey,
    },
    body: JSON.stringify(payload),
  });

  if (!res.ok) {
    const errText = await res.text();
    const err = new Error(`Token mint HTTP ${res.status}: ${errText.slice(0, 260)}`) as Error & { status?: number };
    err.status = res.status;
    throw err;
  }

  const data = await res.json();
  const tokenName = typeof data?.name === "string" ? data.name.trim() : "";
  if (!tokenName) {
    throw new Error("Gemini auth_tokens endpoint returned an empty token.");
  }
  return { name: tokenName, expireTime: typeof data?.expireTime === "string" ? data.expireTime : expireTime };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }
  if (req.method !== "POST") {
    return jsonResponse({ error: "Method not allowed" }, 405);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
  const authHeader = req.headers.get("Authorization") ?? "";
  if (!supabaseUrl || !supabaseAnonKey || !authHeader.startsWith("Bearer ")) {
    return jsonResponse({ error: "Sign in required to start a live voice session.", code: "AUTH_REQUIRED" }, 401);
  }

  const supabase = createClient(supabaseUrl, supabaseAnonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: userData, error: authError } = await supabase.auth.getUser();
  if (authError || !userData?.user) {
    return jsonResponse({ error: "Invalid or expired session. Please sign in again.", code: "AUTH_REQUIRED" }, 401);
  }

  const geminiApiKey = Deno.env.get("GEMINI_API_KEY")?.trim() ?? "";
  if (!geminiApiKey) {
    return jsonResponse(
      { error: "GEMINI_API_KEY secret is not configured in Supabase Edge Functions.", code: "GEMINI_API_KEY_MISSING" },
      503,
    );
  }

  let body: { voiceName?: string; languageHint?: string } = {};
  try {
    const rawText = await req.text();
    if (rawText.trim()) {
      body = JSON.parse(rawText);
    }
  } catch {
    return jsonResponse({ error: "Invalid JSON request body." }, 400);
  }

  const requestedVoice = typeof body.voiceName === "string" ? body.voiceName.trim() : "";
  const envVoice = (Deno.env.get("GEMINI_LIVE_VOICE") || DEFAULT_VOICE).trim();
  const voiceName = ALLOWED_VOICES.has(requestedVoice)
    ? requestedVoice
    : ALLOWED_VOICES.has(envVoice)
      ? envVoice
      : DEFAULT_VOICE;

  const quota = await checkAndRecordDailyQuota(supabase, userData.user.id, "live_voice", DAILY_LIVE_SESSION_LIMIT);
  if (!quota.allowed) {
    return jsonResponse(
      {
        error: "Daily live voice session limit reached. You can continue using Hisab AI text chat.",
        code: "QUOTA_EXHAUSTED",
        remainingQuotaToday: 0,
        maxQuotaToday: DAILY_LIVE_SESSION_LIMIT,
      },
      429,
    );
  }

  const candidates = buildModelCandidates();
  let lastError: (Error & { status?: number }) | null = null;

  for (const model of candidates) {
    try {
      const minted = await mintGeminiAuthToken({
        apiKey: geminiApiKey,
        model,
        voiceName,
      });
      const wsUrl =
        `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.${API_VERSION}` +
        `.GenerativeService.BidiGenerateContentConstrained?access_token=${encodeURIComponent(minted.name)}`;

      return jsonResponse(
        {
          token: minted.name,
          wsUrl,
          model,
          apiVersion: API_VERSION,
          voiceName,
          expiresAt: minted.expireTime,
          remainingQuotaToday: quota.remaining,
          maxQuotaToday: DAILY_LIVE_SESSION_LIMIT,
        },
        200,
      );
    } catch (err) {
      const typed = err as Error & { status?: number };
      lastError = typed;
      const status = typed.status ?? 500;
      // Only fall through to next model on model-not-found / unsupported / overloaded errors.
      if (status !== 404 && status !== 400 && status !== 503) {
        break;
      }
    }
  }

  const status = lastError?.status ?? 502;
  const code = status === 429 ? "QUOTA_EXHAUSTED" : status === 401 || status === 403 ? "PROVIDER_AUTH_FAILED" : "LIVE_UNAVAILABLE";
  return jsonResponse(
    {
      error: lastError?.message || "Live voice service is temporarily unavailable.",
      code,
    },
    status >= 400 && status < 600 ? status : 502,
  );
});
