import { test, expect, Page } from '@playwright/test';
import { openAuditApp } from '../src/fixtures/audit-app';

function gate() {
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  return { pending, release };
}

async function openConditions(page: Page) {
  await page.goto('http://pulse.test/service-pulse-app/');
  await expect(page.locator('#indicator-7')).toHaveText('UP');
  await page.locator('[data-page="alerts"]').click();
  await page.locator('[data-alert-tab="conditions"]').click();
  await expect(page.locator('[data-view-mappings="1"]')).toBeVisible();
  // Await each real loader promise so late-response assertions cannot pass early.
  await page.evaluate(() => {
    const original = (window as any).loadConditionMappings;
    (window as any).mappingLoads = [];
    (window as any).loadConditionMappings = (...args: any[]) => {
      const pending = original(...args);
      (window as any).mappingLoads.push(pending);
      return pending;
    };
  });
}

async function loaded(page: Page, index: number) {
  await page.evaluate(index => (window as any).mappingLoads[index], index);
}

test('late Alpha response cannot replace Beta rows or dispatch an Alpha deletion', async ({ page }) => {
  const app = await openAuditApp(page);
  const alpha = gate();
  app.beforeApi = async (route, url) => {
    if (url.pathname.endsWith('/condition-types/1/mappings')) {
      await alpha.pending;
      await route.fulfill({ json: app.mappings[1] });
      return true;
    }
    return false;
  };
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 1);
  alpha.release();
  await loaded(page, 0);
  await expect(page.locator('#selected-condition-type-title')).toHaveText('Mappings for: Beta');
  await expect(page.locator('#condition-mappings-list')).toContainText('beta-key');
  await expect(page.locator('[data-delete-mapping="101"]')).toHaveCount(0);
  page.once('dialog', async dialog => {
    expect(dialog.message()).toContain('Beta');
    expect(dialog.message()).toContain('beta-key');
    await dialog.accept();
  });
  await page.locator('[data-delete-mapping="202"]').click();
  await expect.poll(() => app.requests.filter(r => r.method === 'DELETE').map(r => r.url)).toEqual([
    'http://pulse.test/service-pulse-app/api/alerts/condition-mappings/202',
  ]);
});

test('pending switch removes old Delete controls and disables Add mapping', async ({ page }) => {
  const app = await openAuditApp(page);
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await loaded(page, 0);
  const beta = gate();
  app.beforeApi = async (_route, url) => {
    if (url.pathname.endsWith('/condition-types/2/mappings')) await beta.pending;
    return false;
  };
  await page.locator('[data-view-mappings="2"]').click();
  await expect(page.locator('#selected-condition-type-title')).toHaveText('Mappings for: Beta');
  await expect(page.locator('[data-delete-mapping]')).toHaveCount(0);
  await expect(page.locator('#add-condition-mapping-btn')).toBeDisabled();
  await expect(page.locator('#condition-mappings-list')).toContainText('Loading');
  beta.release();
  await loaded(page, 1);
  await expect(page.locator('[data-delete-mapping="202"]')).toBeVisible();
  await expect(page.locator('#add-condition-mapping-btn')).toBeEnabled();
});

test('returning to Alpha still ignores an earlier Alpha request', async ({ page }) => {
  const app = await openAuditApp(page);
  const oldAlpha = gate();
  let alphaRequests = 0;
  app.beforeApi = async (route, url) => {
    if (!url.pathname.endsWith('/condition-types/1/mappings')) return false;
    const first = ++alphaRequests === 1;
    if (first) await oldAlpha.pending;
    await route.fulfill({ json: [{ id: first ? 111 : 112,
      conditionKey: first ? 'old-alpha' : 'latest-alpha', conditionValue: 'UP' }] });
    return true;
  };
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 1);
  await page.locator('[data-view-mappings="1"]').click();
  await loaded(page, 2);
  oldAlpha.release();
  await loaded(page, 0);
  await expect(page.locator('#condition-mappings-list')).toContainText('latest-alpha');
  await expect(page.locator('[data-delete-mapping="111"]')).toHaveCount(0);
});

test('stale request failure cannot overwrite Beta or show its error', async ({ page }) => {
  const app = await openAuditApp(page);
  const alpha = gate();
  app.beforeApi = async (route, url) => {
    if (!url.pathname.endsWith('/condition-types/1/mappings')) return false;
    await alpha.pending;
    await route.fulfill({ status: 503, json: { message: 'Old Alpha failed' } });
    return true;
  };
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 1);
  alpha.release();
  await loaded(page, 0);
  await expect(page.locator('#condition-mappings-list')).toContainText('beta-key');
  await expect(page.locator('#notice')).not.toContainText('Old Alpha failed');
});

test('a retained stale Delete handler cannot prompt or mutate another selection', async ({ page }) => {
  const app = await openAuditApp(page);
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await loaded(page, 0);
  const stale = await page.locator('[data-delete-mapping="101"]').elementHandle();
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 1);
  let dialogs = 0;
  page.on('dialog', async dialog => { dialogs++; await dialog.accept(); });
  await stale!.evaluate((element: any) => element.onclick(new MouseEvent('click')));
  expect(dialogs).toBe(0);
  expect(app.requests.filter(r => r.method === 'DELETE')).toHaveLength(0);
});

test('cancelling a condition-owned deletion dispatches no request', async ({ page }) => {
  const app = await openAuditApp(page);
  await openConditions(page);
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 0);
  page.once('dialog', async dialog => {
    expect(dialog.message()).toContain('Beta');
    await dialog.dismiss();
  });
  await page.locator('[data-delete-mapping="202"]').click();
  expect(app.requests.filter(r => r.method === 'DELETE')).toHaveLength(0);
  await expect(page.locator('[data-delete-mapping="202"]')).toBeEnabled();
});

test('delayed Alpha deletion does not refresh or replace a later Beta selection', async ({ page }) => {
  const app = await openAuditApp(page);
  const deletion = gate();
  app.beforeApi = async (_route, url) => {
    if (url.pathname.endsWith('/condition-mappings/101')) await deletion.pending;
    return false;
  };
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await loaded(page, 0);
  page.once('dialog', dialog => dialog.accept());
  const pendingDelete = page.locator('[data-delete-mapping="101"]')
    .evaluate((element: any) => element.onclick(new MouseEvent('click')));
  await expect.poll(() => app.requests.filter(r => r.method === 'DELETE').length).toBe(1);
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 1);
  const betaRequests = app.requests.filter(r => r.url.endsWith('/condition-types/2/mappings')).length;
  deletion.release();
  await pendingDelete;
  await expect(page.locator('#selected-condition-type-title')).toHaveText('Mappings for: Beta');
  await expect(page.locator('#condition-mappings-list')).toContainText('beta-key');
  expect(app.requests.filter(r => r.url.endsWith('/condition-types/2/mappings'))).toHaveLength(betaRequests);
});

test('latest load failure removes old rows and leaves mutation controls disabled', async ({ page }) => {
  const app = await openAuditApp(page);
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await loaded(page, 0);
  app.beforeApi = async (route, url) => {
    if (!url.pathname.endsWith('/condition-types/2/mappings')) return false;
    await route.fulfill({ status: 503, json: { message: 'Beta unavailable' } });
    return true;
  };
  await page.locator('[data-view-mappings="2"]').click();
  await loaded(page, 1);
  await expect(page.locator('[data-delete-mapping]')).toHaveCount(0);
  await expect(page.locator('#selected-condition-type-title')).toHaveText('Mappings for: Beta');
  await expect(page.locator('#add-condition-mapping-btn')).toBeDisabled();
  await expect(page.locator('#condition-mappings-list')).toContainText('unavailable');
});

test('ownership is checked again after confirmation', async ({ page }) => {
  const app = await openAuditApp(page);
  await openConditions(page);
  await page.locator('[data-view-mappings="1"]').click();
  await loaded(page, 0);
  await page.evaluate(() => {
    window.confirm = () => { (window as any).loadConditionMappings(2, 'Beta'); return true; };
  });
  await page.locator('[data-delete-mapping="101"]')
    .evaluate((element: any) => element.onclick(new MouseEvent('click')));
  await loaded(page, 1);
  expect(app.requests.filter(r => r.method === 'DELETE')).toHaveLength(0);
  await expect(page.locator('#condition-mappings-list')).toContainText('beta-key');
});
