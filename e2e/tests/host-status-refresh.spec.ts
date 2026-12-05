import { test, expect, Page } from '@playwright/test';
import { openAuditApp } from '../src/fixtures/audit-app';

const inventory = (app: Awaited<ReturnType<typeof openAuditApp>>) => app.requests.filter(r => r.url.endsWith('/api/servers'));

async function boot(page: Page, app: Awaited<ReturnType<typeof openAuditApp>>) {
  await page.goto('http://pulse.test/service-pulse-app/');
  await expect.poll(() => app.requests.filter(r => r.url.endsWith('/events/unread')).length).toBe(1);
  await expect(page.locator('#server-select')).toHaveValue('1');
}

test('refreshes Dashboard and Inventory status without clearing selection or an open form', async ({ page }) => {
  await page.clock.install();
  const app = await openAuditApp(page); await boot(page, app);
  await page.locator('#server-select').selectOption('2');
  await expect(page.locator('#selected-meta')).toContainText('ONLINE');
  await page.locator('[data-page="servers"]').click();
  await page.locator('[data-server-edit="2"]').click();
  await page.locator('#hostname').fill('Unsaved name');
  const healthCalls = app.requests.filter(r => r.url.includes('/service-health-status/')).length;
  app.servers[1].status = 'OFFLINE';
  await page.clock.fastForward(10001);
  await expect(page.locator('#selected-meta')).toContainText('OFFLINE');
  await expect(page.locator('#server-table tr').filter({ hasText: 'beta' })).toContainText('OFFLINE');
  await expect(page.locator('#server-select')).toHaveValue('2');
  await expect(page.locator('#hostname')).toHaveValue('Unsaved name');
  expect(app.requests.filter(r => r.url.includes('/service-health-status/'))).toHaveLength(healthCalls);
});

test('transient inventory failures preserve the previous persisted state', async ({ page }) => {
  await page.clock.install();
  const app = await openAuditApp(page); await boot(page, app);
  app.beforeApi = async (route, url) => {
    if (!url.pathname.endsWith('/api/servers')) return false;
    await route.fulfill({ status: 503, json: {} }); return true;
  };
  await page.clock.fastForward(10001);
  await expect.poll(() => inventory(app).length).toBe(2);
  await expect(page.locator('#selected-meta')).toContainText('ONLINE');
});

test('slow polls do not overlap and time out before the next scheduled request', async ({ page }) => {
  await page.clock.install();
  const app = await openAuditApp(page); await boot(page, app);
  let release!: () => void;
  const gate = new Promise<void>(resolve => { release = resolve; });
  app.beforeApi = async (route, url) => {
    if (!url.pathname.endsWith('/api/servers')) return false;
    await gate; await route.fulfill({ json: app.servers }).catch(() => {}); return true;
  };
  await page.clock.fastForward(10001);
  await expect.poll(() => inventory(app).length).toBe(2);
  await page.clock.fastForward(7000);
  expect(inventory(app)).toHaveLength(2);
  await page.clock.fastForward(1001);
  await expect(page.locator('#selected-meta')).toContainText('ONLINE');
  release();
});

test('a stale poll cannot replace status from a newer full inventory load', async ({ page }) => {
  await page.clock.install();
  const app = await openAuditApp(page); await boot(page, app);
  let release!: () => void;
  const gate = new Promise<void>(resolve => { release = resolve; });
  let hold = true;
  app.beforeApi = async (route, url) => {
    if (!url.pathname.endsWith('/api/servers') || !hold) return false;
    hold = false; await gate; await route.fulfill({ json: app.servers.map(s => ({ ...s, status: 'OFFLINE' })) }); return true;
  };
  await page.clock.fastForward(10001);
  await expect.poll(() => inventory(app).length).toBe(2);
  await page.evaluate(() => (window as any).loadServers());
  const oldResponse = page.waitForResponse(r => r.url().endsWith('/api/servers'));
  release(); await oldResponse;
  await expect(page.locator('#selected-meta')).toContainText('ONLINE');
});

test('page exit stops scheduled inventory requests', async ({ page }) => {
  await page.clock.install();
  const app = await openAuditApp(page); await boot(page, app);
  await page.evaluate(() => window.dispatchEvent(new Event('pagehide')));
  await page.clock.fastForward(60000);
  expect(inventory(app)).toHaveLength(1);
});
