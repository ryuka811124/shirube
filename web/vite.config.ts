import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

const server = `http://127.0.0.1:${process.env.SHIRUBE_PORT ?? 8024}`;

export default defineConfig({
  plugins: [react()],
  worker: { format: "es" },
  test: { include: ["src/**/*.test.ts"] },
  build: { target: "es2023", chunkSizeWarningLimit: 1400 },
  server: { host: "127.0.0.1", port: 5184, proxy: { "/api": { target: server, ws: true }, "/tiles": server } },
});
