import { API_URL } from './env';

export type SseEvent = { at: number; event: string; data: any };

/** Opens an SSE stream like the UI does (bearer header), collecting named events until close(). */
export async function openStream(path: string, token?: string) {
  const ctl = new AbortController();
  const events: SseEvent[] = [];
  const headers: Record<string, string> = { Accept: 'text/event-stream' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(API_URL + path, { headers, signal: ctl.signal });
  if (res.status !== 200 || !res.body) throw new Error(`stream ${path} -> ${res.status}`);
  const reader = res.body.getReader();
  const dec = new TextDecoder();
  let buf = '';
  const pump = (async () => {
    try {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        buf += dec.decode(value, { stream: true });
        let i: number;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const block = buf.slice(0, i); buf = buf.slice(i + 2);
          let event = 'message'; const data: string[] = [];
          for (const line of block.split('\n')) {
            if (line.startsWith('event:')) event = line.slice(6).trim();
            else if (line.startsWith('data:')) data.push(line.slice(5).trimStart());
          }
          if (!data.length) continue; // comment / heartbeat
          let parsed: any = data.join('\n');
          try { parsed = JSON.parse(parsed); } catch { /* text */ }
          events.push({ at: Date.now(), event, data: parsed });
        }
      }
    } catch { /* aborted */ }
  })();
  return { events, close: async () => { ctl.abort(); await pump; } };
}
