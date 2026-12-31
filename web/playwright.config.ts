import { defineConfig } from "@playwright/test";

/** scripts/e2e.sh starts the server on this port, with its own database, before the tests. */
export default defineConfig({
  testDir: "e2e",
  workers: 1,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: [["list"]],
  use: {
    baseURL: `http://127.0.0.1:${process.env.SHIRUBE_PORT ?? 8025}`,
    locale: "ja-JP",
    timezoneId: "Asia/Tokyo",
    viewport: { width: 1600, height: 900 },
    // The Chrome already on the computer; E2E_CHANNEL=chromium uses Playwright's own browser.
    channel: process.env.E2E_CHANNEL ?? "chrome",
    launchOptions: { args: ["--lang=ja", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] },
    trace: "retain-on-failure",
  },
});
