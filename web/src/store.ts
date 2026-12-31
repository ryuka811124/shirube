import { useSyncExternalStore } from "react";
import { Problem, get } from "./api";
import type { State } from "./types";

/** What every screen shows. The server sends the parts that changed; after a lost connection all of it is read again. */
type Phase = "loading" | "login" | "ready";
export interface Toast { id: number; text: string; bad: boolean }
interface Store { phase: Phase; state: State | null; live: boolean; toasts: Toast[] }

let store: Store = { phase: "loading", state: null, live: false, toasts: [] };
const listeners = new Set<() => void>();
const set = (part: Partial<Store>) => { store = { ...store, ...part }; listeners.forEach((l) => l()); };
export const useStore = <T>(pick: (s: Store) => T): T => useSyncExternalStore((l) => { listeners.add(l); return () => listeners.delete(l); }, () => pick(store));

let toastId = 0;
export function toast(text: string, bad = false) {
  const id = ++toastId;
  set({ toasts: [...store.toasts.slice(-2), { id, text, bad }] });
  setTimeout(() => set({ toasts: store.toasts.filter((t) => t.id !== id) }), bad ? 7000 : 5000);
}
/** Runs something the user asked for and says what went wrong. */
export async function attempt<T>(work: () => Promise<T>): Promise<T | undefined> {
  try { return await work(); } catch (e) {
    if (e instanceof Problem && e.status === 401) set({ phase: "login", state: null });
    else toast(e instanceof Problem ? e.message : "処理できませんでした", true);
    return undefined;
  }
}

let socket: WebSocket | null = null;
let retry = 0;

export async function open() {
  try { set({ state: await get<State>("/state"), phase: "ready" }); connect(); } catch (e) {
    if (e instanceof Problem && e.status === 401) set({ phase: "login", state: null });
    else setTimeout(open, 2000);
  }
}
export function close() { const s = socket; socket = null; s?.close(); set({ phase: "login", state: null, live: false }); }

export function apply(state: State, topic: string, data: unknown): State {
  return topic in state && topic !== "user" ? { ...state, [topic]: data } : state;
}

interface Change { topic: string; data: unknown; note?: string | null }
/** Changes that came in while the whole state was being read are newer than it: they go on top. */
export const catchUp = (state: State, missed: Change[]): State => missed.reduce((s, c) => apply(s, c.topic, c.data), state);

function connect() {
  if (socket) return;
  const s = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/api/live`);
  socket = s;
  let missed: Change[] | null = null;
  s.onmessage = (m) => {
    const c = JSON.parse(m.data as string) as Change;
    if (c.topic === "hello") {
      // Something may have changed between reading and listening, or while the connection was lost.
      const since: Change[] = missed = [];
      get<State>("/state").then((state) => { set({ state: catchUp(state, since), live: true }); missed = null; }, () => s.close());
      retry = 0;
    } else if (store.state) {
      missed?.push(c);
      set({ state: apply(store.state, c.topic, c.data) });
      if (c.note) toast(c.note);
    }
  };
  s.onclose = () => {
    if (socket !== s) return;
    socket = null; set({ live: false });
    setTimeout(() => { if (store.phase === "ready") connect(); }, Math.min(1000 * 2 ** retry++, 15000));
  };
}
