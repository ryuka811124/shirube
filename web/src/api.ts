export class Problem extends Error { constructor(public status: number, message: string) { super(message); } }

async function call<T>(method: string, path: string, body?: unknown): Promise<T> {
  let r: Response;
  try {
    r = await fetch(`/api${path}`, { method, headers: body === undefined ? {} : { "Content-Type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch { throw new Problem(0, "サーバーに接続できません"); }
  if (r.status === 204) return undefined as T;
  const text = await r.text();
  if (!r.ok) {
    let message = "処理できませんでした";
    try { message = (JSON.parse(text) as { message: string }).message; } catch { /* no JSON: keep the general message */ }
    throw new Problem(r.status, message);
  }
  return JSON.parse(text) as T;
}
export const get = <T>(path: string) => call<T>("GET", path);
export const post = <T = void>(path: string, body: unknown = {}) => call<T>("POST", path, body);
export const patch = (path: string, body: unknown) => call<void>("PATCH", path, body);
export const put = (path: string, body: unknown) => call<void>("PUT", path, body);
export const del = (path: string) => call<void>("DELETE", path);
