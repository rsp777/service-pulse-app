import { test, expect } from '@playwright/test';
import { openAuditApp } from '../src/fixtures/audit-app';

test('selects the service on the active host and submits both IDs', async ({ page }) => {
  await openAuditApp(page);
  await page.goto('http://pulse.test/service-pulse-app/');
  await page.locator('#server-select').selectOption('2');
  await page.locator('[data-page="alerts"]').click();
  await page.locator('#add-alert').click();
  await page.locator('#alert-target-type').selectOption('SERVICE');
  await expect(page.locator('#alert-service')).toHaveValue('2:7');
  await expect(page.locator('#alert-service option[value="1:7"]')).toHaveText('billing on alpha');
  await expect(page.locator('#alert-service option[value="2:7"]')).toHaveText('billing on beta');
  await page.locator('#alert-name').fill('Billing down on beta');
  await page.locator('#alert-condition-value').fill('DOWN');
  const request = page.waitForRequest(r => r.method() === 'POST' && r.url().endsWith('/api/alerts'));
  await page.locator('#alert-form button[type="submit"]').click();
  expect((await request).postDataJSON()).toMatchObject({ targetType: 'SERVICE', serverId: 2, serviceId: 7 });
});

test('edits a scoped rule and a legacy global rule without changing scope', async ({ page }) => {
  const app = await openAuditApp(page);
  const rule = { id: 5, name: 'Billing', targetType: 'SERVICE', serverId: 2, serviceId: 7,
    conditionType: 'SERVICE_STATUS', operator: 'EQUALS', conditionValue: 'DOWN', enabled: true };
  app.beforeApi = async (route, url) => {
    if (url.pathname.endsWith('/api/alerts') && route.request().method() === 'GET') {
      await route.fulfill({ json: [rule] }); return true;
    }
    return false;
  };
  await page.goto('http://pulse.test/service-pulse-app/');
  await page.locator('[data-page="alerts"]').click();
  await page.locator('[data-alert-edit="5"]').click();
  await expect(page.locator('#alert-service')).toHaveValue('2:7');
  await page.locator('#alert-service').selectOption('all:7');
  const request = page.waitForRequest(r => r.method() === 'PUT' && r.url().endsWith('/api/alerts/5'));
  await page.locator('#alert-form button[type="submit"]').click();
  expect((await request).postDataJSON()).toMatchObject({ serverId: null, serviceId: 7 });
  rule.serverId = null as any;
  await page.locator('[data-alert-edit="5"]').click();
  await expect(page.locator('#alert-service')).toHaveValue('all:7');
});

test('an empty service inventory blocks submission', async ({ page }) => {
  const app = await openAuditApp(page); app.servers.forEach(s => { s.services = []; });
  await page.goto('http://pulse.test/service-pulse-app/');
  await page.locator('[data-page="alerts"]').click();
  await page.locator('#add-alert').click();
  await page.locator('#alert-target-type').selectOption('SERVICE');
  await expect(page.locator('#alert-service')).toHaveValue('');
  await expect(page.locator('#alert-service option')).toHaveText('No services registered');
  await page.locator('#alert-name').fill('Missing service');
  await page.locator('#alert-condition-value').fill('DOWN');
  await page.locator('#alert-form button[type="submit"]').click();
  await expect(page.locator('#alert-modal')).toHaveClass(/active/);
  expect(app.requests.filter(r => r.method === 'POST' && r.url.endsWith('/api/alerts'))).toHaveLength(0);
});

test('a deleted service in an existing rule stays unselected and cannot save', async ({ page }) => {
  const app = await openAuditApp(page);
  app.beforeApi = async (route, url) => {
    if (url.pathname.endsWith('/api/alerts')) {
      await route.fulfill({ json: [{ id: 9, name: 'Deleted', targetType: 'SERVICE', serverId: 2, serviceId: 999,
        conditionType: 'SERVICE_STATUS', operator: 'EQUALS', conditionValue: 'DOWN', enabled: true }] }); return true;
    }
    return false;
  };
  await page.goto('http://pulse.test/service-pulse-app/');
  await page.locator('[data-page="alerts"]').click();
  await page.locator('[data-alert-edit="9"]').click();
  await expect(page.locator('#alert-service')).toHaveValue('');
  await page.locator('#alert-form button[type="submit"]').click();
  await expect(page.locator('#alert-modal')).toHaveClass(/active/);
  expect(app.requests.filter(r => r.method === 'PUT')).toHaveLength(0);
});
