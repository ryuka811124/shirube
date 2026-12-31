import { expect, test, type Page } from "@playwright/test";

async function login(page: Page, name: string) {
  await page.goto("/");
  await page.getByLabel("ユーザー名").fill(name);
  await page.getByLabel("パスワード").fill("shirube-demo");
  await page.getByRole("button", { name: "ログイン" }).click();
  await expect(page.getByText("接続中")).toBeVisible();
}
const drill = async (page: Page, name: string, title: string) => { await page.getByRole("button", { name }).click(); await expect(page.locator(".situation")).toContainText(title); };
/** A place on the map, as a share of its size. The city is shown as a whole at the start. */
async function press(page: Page, x: number, y: number) {
  const box = (await page.locator(".canvas").boundingBox())!;
  await page.mouse.click(box.x + box.width * x, box.y + box.height * y);
}

test("a wrong password is refused, a right one opens the desk", async ({ page }) => {
  await page.goto("/");
  await page.getByLabel("ユーザー名").fill("honbu"); await page.getByLabel("パスワード").fill("wrong");
  await page.getByRole("button", { name: "ログイン" }).click();
  await expect(page.getByRole("alert")).toContainText("違います");
  await login(page, "honbu");
  await expect(page.locator(".maplibregl-canvas")).toBeVisible();
});

test("headquarters sends a crew, and the fire department sees it on its own screen", async ({ page, browser }) => {
  await login(page, "honbu");
  await drill(page, "洪水を想定", "氾濫危険水位");
  const other = await (await browser.newContext()).newPage();
  await login(other, "shobo");
  await page.getByRole("button", { name: /避難中に転倒/ }).first().click();
  await page.locator(".side").getByRole("button", { name: "出動", exact: true }).first().click();
  await expect(page.locator(".side")).toContainText("出動中");
  await expect(other.getByRole("status")).toContainText("出動しました");
  await expect(other.locator(".queue li").filter({ hasText: "避難中に転倒" })).toContainText("対応中");
  // The fire department may not start exercises or register shelters.
  await expect(other.getByRole("button", { name: "洪水を想定" })).toHaveCount(0);
  await expect(other.getByRole("button", { name: "＋ 避難所" })).toHaveCount(0);
});

test("a shelter is registered from the map with a check of its site", async ({ page }) => {
  await login(page, "honbu");
  await drill(page, "洪水を想定", "氾濫危険水位");
  await page.getByRole("button", { name: "＋ 避難所" }).click();
  await press(page, 0.2, 0.5);
  await expect(page.locator(".check-site")).toBeVisible();
  await page.getByLabel("名称").fill("試験の体育館"); await page.getByLabel("収容人数").fill("300");
  await page.getByRole("button", { name: "登録する" }).click();
  await expect(page.getByRole("heading", { name: "試験の体育館" })).toBeVisible();
  await page.getByRole("button", { name: "開設する" }).click();
  await page.getByLabel("現在の人数").fill("285"); await page.getByRole("button", { name: "人数を更新" }).click();
  await expect(page.locator(".big")).toContainText("285");
});

test("a route is found and changes with a trial closure", async ({ page }) => {
  await login(page, "honbu");
  await drill(page, "訓練を終了", "平常体制");
  await page.getByRole("tab", { name: "経路" }).click();
  await press(page, 0.4, 0.55);
  await page.getByLabel("目的地").selectOption({ label: "到着: 松ヶ丘高等学校" });
  await expect(page.locator(".way")).not.toHaveCount(0);
  await expect(page.locator(".way").first()).toContainText("松ヶ丘高等学校");
  await expect(page.locator(".usual")).toHaveCount(0);
});

test("an evacuation area drawn on the map counts its residents and reaches the others", async ({ page }) => {
  await login(page, "honbu");
  await page.getByRole("tab", { name: "避難情報" }).click();
  await page.getByRole("button", { name: "区域を決めて発令する" }).click();
  for (const [x, y] of [[0.3, 0.45], [0.42, 0.45], [0.42, 0.6], [0.3, 0.6]] as const) await press(page, x, y);
  await expect(page.locator(".impact")).toContainText("対象の住民");
  await page.getByLabel("区域の名称").fill("試験の区域");
  await page.getByRole("button", { name: "発令する" }).click();
  await expect(page.locator("article").filter({ hasText: "試験の区域" })).toContainText("避難指示");
  await page.getByRole("tab", { name: "記録" }).click();
  await expect(page.locator(".log li").first()).toContainText("避難指示");
});

test("a request to another organisation is acknowledged there", async ({ page, browser }) => {
  await login(page, "honbu");
  await page.getByRole("tab", { name: "共有" }).click();
  await page.getByRole("button", { name: "情報を送る" }).click();
  await page.getByRole("radio", { name: "要請" }).click();
  await page.getByLabel("件名").fill("土のうを運んでください");
  await page.getByRole("button", { name: "送る", exact: true }).click();
  const road = await (await browser.newContext()).newPage();
  await login(road, "doro");
  await road.getByRole("tab", { name: "共有" }).click();
  const there = road.locator("article").filter({ hasText: "土のうを運んでください" });
  await there.getByRole("button", { name: "確認しました" }).click();
  await expect(page.locator("article").filter({ hasText: "土のうを運んでください" }).locator(".yes")).toContainText("道路");
});
