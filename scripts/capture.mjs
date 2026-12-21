import assert from 'node:assert/strict';
import { mkdir } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { chromium } from '../.local/node_modules/playwright-core/index.mjs';

const base = process.env.TIDE_BASE_URL || 'http://127.0.0.1:8080';
const browser = await chromium.launch({
  executablePath: process.env.TIDE_BROWSER,
  channel: process.env.TIDE_BROWSER ? undefined : 'msedge',
  headless: true,
  args: ['--no-proxy-server']
});
const output = new URL('../docs/assets/', import.meta.url);
await mkdir(output, { recursive: true });
const suffix = randomUUID().slice(0, 8);
const errors = [];
async function shot(page, name, fullPage = false) {
  await page.evaluate(() => document.fonts.ready);
  await page.screenshot({ path: fileURLToPath(new URL(name + '.png', output)),
    fullPage, animations: 'disabled' });
}
async function signIn(page, username, organizerCode) {
  const login = page.locator('#login');
  await login.waitFor({ state: 'visible' });
  await login.locator('input[name=username]').fill(username);
  if (organizerCode) await login.locator('input[name=organizerCode]').fill(organizerCode);
  await login.getByRole('button', { name: '登录', exact: true }).click();
  await login.waitFor({ state: 'hidden' });
}
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1120 }, locale: 'zh-CN' });
  page.on('pageerror', error => errors.push(String(error)));
  await page.goto(base + '/#/');
  await page.getByRole('link', { name: /在海风里听爵士/ }).waitFor();
  await shot(page, 'home-desktop');
  await page.getByRole('button', { name: '音乐', exact: true }).click();
  await page.waitForFunction(() => document.querySelectorAll('.card').length === 1);
  await page.getByRole('searchbox', { name: '搜索演出' }).fill('没有这个演出');
  await page.getByText('没有找到符合条件的演出。').waitFor();
  await page.getByRole('searchbox').fill('');
  await page.getByRole('button', { name: '全部演出', exact: true }).click();
  await page.getByRole('link', { name: /潮声来信/ }).click();
  await page.getByRole('heading', { name: '选票预约' }).waitFor();
  await shot(page, 'show-detail');

  await page.getByRole('radio').nth(1).check();
  await page.getByRole('button', { name: '立即抢票' }).click();
  await signIn(page, 'visitor-' + suffix);
  await page.getByRole('heading', { name: '预约成功' }).waitFor({ timeout: 20000 });
  await page.getByText('学生票 · ¥38').waitFor();
  await shot(page, 'order-confirmed');
  await page.locator('nav').getByRole('link', { name: '我的订单' }).click();
  await page.getByRole('heading', { name: '潮声来信' }).waitFor();
  await shot(page, 'orders');
  await page.locator('nav').getByRole('link', { name: '主办方' }).click();
  await page.getByRole('main').getByRole('button', { name: '登录', exact: true }).click();
  await signIn(page, 'host-' + suffix, process.env.ORGANIZER_CODE || 'tide-host');
  await page.getByRole('columnheader', { name: '数据库余票' }).waitFor();
  await shot(page, 'organizer');

  const mobile = await browser.newPage({ viewport: { width: 390, height: 1040 }, isMobile: true,
    deviceScaleFactor: 1, hasTouch: true, locale: 'zh-CN' });
  mobile.on('pageerror', error => errors.push(String(error)));
  await mobile.goto(base + '/#/');
  await mobile.getByRole('link', { name: /潮声来信/ }).waitFor();
  assert.equal(await mobile.evaluate(() => document.documentElement.scrollWidth), 390);
  await shot(mobile, 'home-mobile');
  await mobile.getByRole('link', { name: /候潮的人/ }).click();
  await mobile.getByRole('button', { name: '即将开票' }).waitFor();
  assert.equal(await mobile.getByRole('button', { name: '即将开票' }).isDisabled(), true);
  assert.equal(await mobile.evaluate(() => document.documentElement.scrollWidth), 390);
  assert.deepEqual(errors, []);
  console.log('Browser: search, filter, tier choice, demo sign-in, confirmed order, order history, organizer stats, and 390px layout passed.');
} finally {
  await browser.close();
}
