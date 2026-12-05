import { test, expect, Page } from '@playwright/test';
import { openAuditApp } from '../src/fixtures/audit-app';

async function openRegistry(page: Page) {
  await page.goto('http://pulse.test/service-pulse-app/');
  await expect(page.locator('#indicator-7')).toHaveText('UP');
  await page.locator('[data-page="services"]').click();
}

function row(page: Page, host: string) {
  return page.locator('#all-services-table tbody tr').filter({ has: page.getByRole('cell', { name: host, exact: true }) });
}

test('shared service retains opposite health statuses for its two hosts', async ({ page }) => {
  await openAuditApp(page);
  await openRegistry(page);
  await expect(row(page, 'alpha').locator('.status')).toHaveText('UP');
  await expect(row(page, 'beta').locator('.status')).toHaveText('DOWN');

  await page.locator('[data-page="dashboard"]').click();
  await page.locator('#server-select').selectOption('2');
  await expect(page.locator('#indicator-7')).toHaveText('DOWN');
  await page.locator('[data-page="services"]').click();
  await expect(row(page, 'alpha').locator('.status')).toHaveText('UP');
  await expect(row(page, 'beta').locator('.status')).toHaveText('DOWN');
});

test('filtering a host uses that hosts status', async ({ page }) => {
  await openAuditApp(page);
  await openRegistry(page);
  await page.locator('#service-filter-server').selectOption('2');
  await expect(page.locator('#all-services-table tbody tr')).toHaveCount(1);
  await expect(row(page, 'beta').locator('.status')).toHaveText('DOWN');
});

for (const missing of ['configuration', 'status']) {
  test('missing ' + missing + ' stays UNKNOWN instead of copying the selected host', async ({ page }) => {
    const app = await openAuditApp(page);
    if (missing === 'configuration') app.configurations = app.configurations.filter(c => c.serverId !== 2);
    else app.configurations[1].status = null;
    await openRegistry(page);
    await expect(row(page, 'alpha').locator('.status')).toHaveText('UP');
    await expect(row(page, 'beta').locator('.status')).toHaveText('UNKNOWN');
  });
}

test('numeric and string IDs resolve the same host-service key', async ({ page }) => {
  const app = await openAuditApp(page);
  app.configurations = app.configurations.map(c => ({ ...c, serverId: String(c.serverId), serviceId: String(c.serviceId) }));
  await openRegistry(page);
  await expect(row(page, 'alpha').locator('.status')).toHaveText('UP');
  await expect(row(page, 'alpha').locator('.type-badge')).toHaveText('Systemd');
  await expect(row(page, 'beta').locator('.status')).toHaveText('DOWN');
});

test('cached configurations preserve host ownership when a refresh fails', async ({ page }) => {
  const app = await openAuditApp(page);
  await openRegistry(page);
  await expect(row(page, 'beta').locator('.status')).toHaveText('DOWN');
  app.beforeApi = async (route, url) => {
    if (url.pathname.endsWith('/api/server-service-configurations')) {
      await route.fulfill({ status: 503, json: { message: 'Unavailable' } });
      return true;
    }
    return false;
  };
  await page.locator('[data-page="dashboard"]').click();
  await page.locator('#server-select').selectOption('2');
  await expect(page.locator('#indicator-7')).toHaveText('DOWN');
  await page.locator('[data-page="services"]').click();
  await expect(row(page, 'alpha').locator('.status')).toHaveText('UP');
  await expect(row(page, 'beta').locator('.status')).toHaveText('DOWN');
});
