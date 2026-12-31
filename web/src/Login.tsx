import { useState } from "react";
import { Problem, post } from "./api";
import { open } from "./store";

export function Login() {
  const [login, setLogin] = useState("");
  const [password, setPassword] = useState("");
  const [problem, setProblem] = useState("");
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    setBusy(true); setProblem("");
    try { await post("/login", { login, password }); await open(); } catch (e) { setProblem(e instanceof Problem ? e.message : "ログインできませんでした"); setBusy(false); }
  };
  return (
    <main className="login">
      <form onSubmit={(e) => { e.preventDefault(); void submit(); }}>
        <img src="/icon.svg" width={52} height={52} alt="" />
        <h1>Shirube<small>災害対応・避難調整システム</small></h1>
        <label>ユーザー名<input value={login} onChange={(e) => setLogin(e.target.value)} autoComplete="username" autoFocus required /></label>
        <label>パスワード<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required /></label>
        {problem && <p className="problem" role="alert">{problem}</p>}
        <button className="primary" disabled={busy}>ログイン</button>
        <p className="fine">汐浜市は架空の都市です。地形・道路・浸水想定はすべて計算で作られています。</p>
      </form>
    </main>
  );
}
