// Supabase Edge Function: hisab-ai
// Server-side Gemini proxy for Hisab-হিসাব so GEMINI_API_KEY is NEVER shipped in the APK.
//
// Deploy:
//   supabase secrets set GEMINI_API_KEY=your_key_here
//   supabase functions deploy hisab-ai
//
// Request JSON:
//   {
//     "mode": "agent" | "budget",
//     "prompt": "...",
//     "systemInstruction": "...",
//     "responseSchema": { ... }
//   }
//
// Response JSON:
//   { "text": "{...}", "model": "gemini-2.5-flash" }

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const PRIMARY_MODEL = Deno.env.get("GEMINI_PRIMARY_MODEL") || "gemini-2.5-flash";
const FALLBACK_MODEL = Deno.env.get("GEMINI_FALLBACK_MODEL") || "gemini-2.5-flash-lite";

async function callGemini(params: {
  apiKey: string;
  model: string;
  prompt: string;
  systemInstruction: string;
  responseSchema?: Record<string, unknown>;
  maxOutputTokens: number;
}): Promise<string> {
  const url =
    `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(params.model)}:generateContent` +
    `?key=${encodeURIComponent(params.apiKey)}`;

  const body: Record<string, unknown> = {
    contents: [{ role: "user", parts: [{ text: params.prompt }] }],
    generationConfig: {
      responseMimeType: "application/json",
      maxOutputTokens: params.maxOutputTokens,
      ...(params.responseSchema ? { responseSchema: params.responseSchema } : {}),
    },
  };

  if (params.systemInstruction) {
    body.systemInstruction = {
      parts: [{ text: params.systemInstruction }],
    };
  }

  const res = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });

  if (!res.ok) {
    const errText = await res.text();
    const err = new Error(`Gemini HTTP ${res.status}: ${errText.slice(0, 300)}`) as Error & { status?: number };
    err.status = res.status;
    throw err;
  }

  const payload = await res.json();
  const parts = payload?.candidates?.[0]?.content?.parts;
  if (!Array.isArray(parts)) {
    throw new Error("Gemini returned no candidates.");
  }
  const text = parts
    .map((p: { text?: string }) => (typeof p?.text === "string" ? p.text : ""))
    .join("")
    .trim();

  if (!text) {
    throw new Error("Gemini returned an empty response.");
  }
  return text;
}

const DAILY_TEXT_LIMIT = Math.max(
  1,
  Number.parseInt(Deno.env.get("HISAB_AI_TEXT_DAILY_LIMIT") || "120", 10) || 120,
);
const isolateTextQuota = new Map<string, { day: string; count: number }>();

async function checkTextQuota(
  supabase: ReturnType<typeof createClient>,
  userId: string,
): Promise<boolean> {
  const today = new Date().toISOString().slice(0, 10);
  const startOfDayIso = `${today}T00:00:00.000Z`;
  const { count, error } = await supabase
    .from("ai_usage_log")
    .select("id", { count: "exact", head: true })
    .eq("user_id", userId)
    .eq("feature", "text_chat")
    .gte("created_at", startOfDayIso);

  if (!error && typeof count === "number") {
    if (count >= DAILY_TEXT_LIMIT) return false;
    await supabase.from("ai_usage_log").insert({ user_id: userId, feature: "text_chat" });
    return true;
  }

  const prev = isolateTextQuota.get(userId);
  const cur = prev && prev.day === today ? prev.count : 0;
  if (cur >= DAILY_TEXT_LIMIT) return false;
  isolateTextQuota.set(userId, { day: today, count: cur + 1 });
  return true;
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  if (req.method !== "POST") {
    return new Response(JSON.stringify({ error: "Method not allowed" }), {
      status: 405,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  // Verify the caller holds a valid Supabase user session JWT.
  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
  const authHeader = req.headers.get("Authorization") ?? "";
  if (!supabaseUrl || !supabaseAnonKey || !authHeader.startsWith("Bearer ")) {
    return new Response(JSON.stringify({ error: "Sign in required to use Hisab AI." }), {
      status: 401,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  const supabase = createClient(supabaseUrl, supabaseAnonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: userData, error: authError } = await supabase.auth.getUser();
  if (authError || !userData?.user) {
    return new Response(JSON.stringify({ error: "Invalid or expired session. Please sign in again." }), {
      status: 401,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  const geminiApiKey = Deno.env.get("GEMINI_API_KEY")?.trim() ?? "";
  if (!geminiApiKey) {
    return new Response(
      JSON.stringify({ error: "GEMINI_API_KEY secret is not configured in Supabase Edge Functions." }),
      {
        status: 503,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      },
    );
  }

  const allowed = await checkTextQuota(supabase, userData.user.id);
  if (!allowed) {
    return new Response(
      JSON.stringify({ error: "Daily AI chat limit reached. Please try again tomorrow." }),
      {
        status: 429,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      },
    );
  }

  let body: {
    mode?: string;
    prompt?: string;
    systemInstruction?: string;
    responseSchema?: Record<string, unknown>;
  };
  try {
    body = await req.json();
  } catch {
    return new Response(JSON.stringify({ error: "Invalid JSON request body." }), {
      status: 400,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  const prompt = (body.prompt ?? "").toString().trim();
  if (!prompt || prompt.length > 24000) {
    return new Response(JSON.stringify({ error: "Prompt must be between 1 and 24000 characters." }), {
      status: 400,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }

  const systemInstruction = (body.systemInstruction ?? "").toString().slice(0, 6000);
  const maxOutputTokens = body.mode === "budget" ? 4096 : 8192;

  try {
    const text = await callGemini({
      apiKey: geminiApiKey,
      model: PRIMARY_MODEL,
      prompt,
      systemInstruction,
      responseSchema: body.responseSchema,
      maxOutputTokens,
    });
    return new Response(JSON.stringify({ text, model: PRIMARY_MODEL }), {
      status: 200,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  } catch (err) {
    const status = (err as { status?: number })?.status ?? 500;
    const transient = status === 429 || status === 503 || status === 504;
    if (!transient) {
      return new Response(
        JSON.stringify({ error: err instanceof Error ? err.message : "AI request failed." }),
        {
          status: status >= 400 && status < 600 ? status : 500,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        },
      );
    }
    try {
      const text = await callGemini({
        apiKey: geminiApiKey,
        model: FALLBACK_MODEL,
        prompt,
        systemInstruction,
        responseSchema: body.responseSchema,
        maxOutputTokens,
      });
      return new Response(JSON.stringify({ text, model: FALLBACK_MODEL }), {
        status: 200,
        headers: { ...corsHeaders, "Content-Type": "application/json" },
      });
    } catch (fallbackErr) {
      const fStatus = (fallbackErr as { status?: number })?.status ?? 503;
      return new Response(
        JSON.stringify({ error: fallbackErr instanceof Error ? fallbackErr.message : "AI service unavailable." }),
        {
          status: fStatus >= 400 && fStatus < 600 ? fStatus : 503,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        },
      );
    }
  }
});
