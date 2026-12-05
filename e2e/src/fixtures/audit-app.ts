import { Page, Route } from '@playwright/test';
import { readFile } from 'fs/promises';
import path from 'path';

// Serve the real UI with deterministic API data; block all external requests.
export async function openAuditApp(page: Page) {
  const service = { id: 7, serviceName: 'billing', serviceType: 'OTHER' };
  const app = {
    servers: [
      { id: 1, hostname: 'alpha', ipAddress: '192.0.2.1', status: 'ONLINE', services: [service] },
      { id: 2, hostname: 'beta', ipAddress: '192.0.2.2', status: 'ONLINE', services: [service] },
    ],
    health: { 1: 'UP', 2: 'DOWN' } as Record<number, string>,
    configurations: [
      { id: 11, serverId: 1, serviceId: 7, serviceType: 'SYSTEMD', status: 'UP', healthCheckUrl: '' },
      { id: 12, serverId: 2, serviceId: 7, serviceType: 'OTHER', status: 'DOWN', healthCheckUrl: '' },
    ] as any[],
    conditions: [{ id: 1, typeName: 'Alpha' }, { id: 2, typeName: 'Beta' }],
    mappings: {
      1: [{ id: 101, conditionKey: 'alpha-key', conditionValue: 'UP', description: 'Alpha mapping' }],
      2: [{ id: 202, conditionKey: 'beta-key', conditionValue: 'DOWN', description: 'Beta mapping' }],
    } as Record<number, any[]>,
    requests: [] as { method: string; url: string }[],
    beforeApi: null as null | ((route: Route, url: URL) => Promise<boolean>),
  };
  await page.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.hostname !== 'pulse.test') return route.abort();
    const relative = url.pathname.replace(/^\/service-pulse-app\//, '');
    if (relative.startsWith('api/')) {
      app.requests.push({ method: route.request().method(), url: url.href });
      if (app.beforeApi && await app.beforeApi(route, url)) return;
      let data: any = [];
      if (relative === 'api/servers') data = app.servers;
      const health = relative.match(/^api\/service-health-status\/server\/(\d+)$/);
      if (health) data = [{ service, status: app.health[Number(health[1])] }];
      if (relative === 'api/server-service-configurations') data = app.configurations;
      const configurations = relative.match(/^api\/server-service-configurations\/server\/(\d+)$/);
      if (configurations) data = app.configurations.filter(c => Number(c.serverId) === Number(configurations[1]));
      if (relative === 'api/alerts/condition-types') data = app.conditions;
      const mappings = relative.match(/^api\/alerts\/condition-types\/(\d+)\/mappings$/);
      if (mappings) data = app.mappings[Number(mappings[1])] || [];
      const deletion = relative.match(/^api\/alerts\/condition-mappings\/(\d+)$/);
      if (deletion && route.request().method() === 'DELETE') {
        Object.keys(app.mappings).forEach(id => {
          app.mappings[Number(id)] = app.mappings[Number(id)].filter(m => m.id !== Number(deletion[1]));
        });
      }
      return route.fulfill({ json: data });
    }
    const resource = path.resolve(__dirname, '../../../src/main/resources/static', relative || 'index.html');
    const contentType = resource.endsWith('.js') ? 'text/javascript' : resource.endsWith('.css') ? 'text/css' : 'text/html';
    try { await route.fulfill({ body: await readFile(resource), contentType }); }
    catch { await route.fulfill({ status: 404, body: '' }); }
  });
  return app;
}
