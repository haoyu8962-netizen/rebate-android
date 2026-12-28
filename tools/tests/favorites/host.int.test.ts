// Run only in test/spec/catalog/android-favorites in an isolated platform test checkout.
// The two listeners are loopback only. Only the disposable test outbox and demo union are used.
import { randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, it, vi } from 'vitest';
import { acquireTestRedis } from '@couli/db/testing';
import { FixedClock } from '../../../../apps/api/src/modules/platform/clock/index.ts';
import * as catalog from '../../../../apps/api/src/modules/catalog/index.ts';
import { DemoUnionAdapter, DemoUnionError } from '../../../../apps/api/src/modules/union/index.ts';
import { deleteFavoritesForUser } from '../../../../apps/api/src/modules/catalog/favorites/deletion.ts';
import { openKit, closeKit } from '../../identity/registration/kit.ts';
import { memoryLogger, phone } from '../../identity/sms-codes/kit.ts';
import { buildApp, outbox } from '../../identity/sms-codes/http-kit.ts';
import { rowsOf, seedOne } from '../favorites/db-kit.ts';

import { REDIS, type RedisHandle } from '../../../../apps/api/src/modules/platform/index.ts';
import {
  detailCacheDropper,
  PRODUCT_CACHE_NAMESPACE,
} from '../../../../apps/api/src/modules/catalog/infra/product-cache.ts';

const host = '127.0.0.1';
const appId = 'couli';
// The shared SMS kit accepts a FixedClock. The device's request timestamps advance in real time.
class DeviceClock extends FixedClock {
  override now() {
    return new Date();
  }
}
// Keep the test-kit boundary. Importing bootstrap here would compile application-only decorators in test.
type App = Awaited<ReturnType<typeof buildApp>> & {
  listen(port: number, address: string): Promise<unknown>;
  getHttpServer(): import('node:http').Server;
  getHttpAdapter(): {
    getInstance(): {
      addHook(
        name: 'onResponse',
        callback: (
          req: { method: string; url: string },
          reply: { statusCode: number },
        ) => Promise<void>,
      ): void;
    };
  };
};

const clock = new DeviceClock(new Date());
function portOf(server: import('node:http').Server) {
  const addr = server.address();
  if (!addr || typeof addr === 'string' || addr.address !== host)
    throw new Error('Expected test loopback');
  return addr.port;
}

it('AC-S1-139 Android → API → disposable PostgreSQL', async () => {
  const ready = process.env.ANDROID_FAVORITES_READY;
  if (!ready) throw new Error('Expected a fresh path for the test port numbers');
  const directory = mkdtempSync(join(tmpdir(), 'android-favorites-'));
  const kit = await openKit();
  let redis;
  let application: App | undefined;
  let controller: ReturnType<typeof createServer> | undefined;
  let timer;
  const db = kit.db.withSchema('app');
  const numbers = [phone(), phone()];
  const quotes = vi.spyOn(catalog, 'createDemoRebateQuoter');
  const original = DemoUnionAdapter.prototype.getItem;
  let missing = '';
  vi.spyOn(DemoUnionAdapter.prototype, 'getItem').mockImplementation(function (
    this: DemoUnionAdapter,
    ref,
    ctx,
  ) {
    if (missing && ref.platform === 'taobao' && String(ref.item_id) === missing) {
      return Promise.reject(new DemoUnionError('demo_delisted', 'synthetic off shelf', 'taobao'));
    }
    return original.call(this, ref, ctx);
  });
  try {
    // Platform global setup removes TEST_PG_ADMIN_URL before workers start. Verify the test role instead.
    if (new URL(kit.database.urlFor('couli_app')).hostname !== host)
      throw new Error('Expected local test DB');
    const redisUrl = process.env.TEST_REDIS_URL;
    if (!redisUrl || new URL(redisUrl).hostname !== host)
      throw new Error('Expected local test Redis');
    redis = await acquireTestRedis();
    // Same field key lifecycle and in-process test sender as identity/sms-login/http.int.test.ts
    // The test helper exposes a subset of the NestFastifyApplication it creates.
    const app = (application = (await buildApp(
      kit.db,
      directory,
      redis.url,
      clock,
      memoryLogger().logger,
    )) as App);
    const stats = { put: 0, del: 0, list: 0, batch: 0, detail: 0, full: 0 };
    const fastify = app.getHttpAdapter().getInstance();
    fastify.addHook('onResponse', async (req, reply) => {
      const path = req.url.split('?')[0]!;
      if (path === '/v1/me/favorites') stats.list++;
      if (path === '/v1/me/favorites/batch-delete') stats.batch++;
      if (path.startsWith('/v1/me/favorites/taobao/')) {
        if (req.method === 'PUT') stats.put++;
        if (req.method === 'DELETE') stats.del++;
        if (reply.statusCode === 400) stats.full++;
      }
      if (path.startsWith('/v1/products/') && !path.endsWith('/search')) stats.detail++;
    });
    await app.init();
    // Product and price fixtures follow catalog/detail/route.int.test.ts. No real union.
    const now = clock.now();
    await db
      .updateTable('platforms')
      .set({ search_support: 'supported', key_stability: 'stable_24h', updated_at: now })
      .where('code', '=', 'taobao')
      .execute();
    const settings = [
      ['search.enabled.taobao', true],
      ['tech_fee_bp', { taobao: 0, jd: 0, pdd: 0 }],
      ['rebate.taobao.compare_rate_ratio_bp', 5000],
      [quotes.mock.calls[0]![0].ruleConfigKey, { reserve_bp: 0, self_share_bp: 10000 }],
      ['favorites.max_per_user', 3],
    ] as const;
    await db
      .insertInto('config_items')
      .values(
        settings.map(([key, value]) => ({
          app_id: appId,
          key,
          value,
          updated_by: 'android-test',
        })),
      )
      .onConflict((oc) =>
        oc.columns(['app_id', 'key']).doUpdateSet((eb) => ({ value: eb.ref('excluded.value') })),
      )
      .execute();
    const id = randomUUID();
    await db
      .insertInto('union_accounts')
      .values({
        id,
        app_id: appId,
        platform: 'taobao',
        account_name: 'synthetic',
        status: 'active',
        auth_status: 'active',
        created_at: now,
        updated_at: now,
      })
      .execute();
    await db
      .insertInto('union_pids')
      .values({
        id: randomUUID(),
        app_id: appId,
        platform: 'taobao',
        union_account_id: id,
        site_id: 'synthetic',
        pid: 'synthetic',
        pid_scene: 'query',
        status: 'active',
        hjy_ignore_confirmed_at: now,
        hjy_ignore_evidence_path: 'https://example.test/android',
        created_at: now,
        updated_at: now,
      })
      .execute();
    await app.listen(0, host);
    const apiPort = portOf(app.getHttpServer());
    const headers = {
      'X-App-Id': appId,
      'X-Platform': 'android',
      'X-App-Version': '1.0.0',
      'X-Channel': 'official',
      'X-Trace-Id': randomUUID(),
      'X-Device-Id': randomUUID(),
    };
    const keys: string[] = [];
    const rawIds = new Map<string, string>();
    let cursor: string | null = null;
    const seen = new Set<string>();
    do {
      const params = new URLSearchParams({ platform: 'taobao', q: '演示商品', limit: '20' });
      if (cursor) params.set('cursor', cursor);
      const response = await fetch(
        'http://' + host + ':' + apiPort + '/v1/products/search?' + params,
        { headers },
      );
      const body = (await response.json()) as {
        code: number;
        data: {
          fields?: string[];
          reason?: string;
          items: { link_id: string; product_key: string; item_ref: string }[];
          next_cursor: string | null;
        };
      };
      expect(
        body.code,
        'demo search ' + JSON.stringify(body.data?.fields ?? body.data?.reason ?? 'none'),
      ).toBe(0);
      for (const item of body.data.items) {
        if (keys.includes(item.product_key)) continue;
        // The synthetic off-shelf event later needs the source identifier. Read it from
        // the search link without supplying it to the detail or favorites handlers.
        const link = await db
          .selectFrom('links')
          .select('raw_item_id')
          .where('app_id', '=', appId)
          .where('link_id', '=', item.link_id)
          .executeTakeFirstOrThrow();
        if (!link.raw_item_id) throw new Error('Demo item has no identifier');
        const productKey = item.product_key;
        if (!item.item_ref) throw new Error('Demo search card has no item_ref');
        // The first detail access must resolve the item_ref from the public search API.
        // Drop its cache entry so subsequent key-only reads exercise product_refs fallback.
        const query = new URLSearchParams({ item_ref: item.item_ref });
        const detailResponse = await fetch(
          'http://' +
            host +
            ':' +
            apiPort +
            '/v1/products/' +
            encodeURIComponent(productKey) +
            '?' +
            query,
          { headers: { ...headers, 'X-Trace-Id': randomUUID() } },
        );
        const detail = (await detailResponse.json()) as { code: number };
        expect(detail.code, 'search card to guest detail').toBe(0);
        expect(detailResponse.status).toBe(200);
        await detailCacheDropper(
          app.get<RedisHandle>(REDIS).namespace(PRODUCT_CACHE_NAMESPACE),
          memoryLogger().logger,
        )(appId, productKey);
        rawIds.set(productKey, link.raw_item_id);
        keys.push(productKey);
      }
      cursor = body.data.next_cursor;
      if (cursor && seen.has(cursor)) throw new Error('Repeated demo cursor');
      if (cursor) seen.add(cursor);
    } while (cursor && keys.length < 21);
    expect(keys.length, 'demo products').toBeGreaterThanOrEqual(5);
    const initialDetails = stats.detail;
    expect(initialDetails).toBe(keys.length);
    console.log(`API search to detail OK (${initialDetails} items)`);
    // Historical list includes some references no longer listed by the demo union.
    while (keys.length < 21) keys.splice(4, 0, 'tb:historical-' + keys.length);
    let first: string;
    const ids = async () =>
      (await db.selectFrom('users').select('id').where('app_id', '=', appId).execute()).map(
        (r) => r.id,
      );
    const counts = async () => (await rowsOf(kit.db, appId, first)).map((r) => r.product_key);
    const events: string[] = [];
    const sequence = [
      'start',
      'sms-a',
      'empty',
      'once',
      'removed',
      'cap',
      'hide',
      'confirmed',
      'batch',
      'sms-b',
      'isolated',
      'pages',
      'replay',
      'cleanup',
      'done',
    ];
    async function step(name: string) {
      expect(name, 'client and fixture out of sync').toBe(sequence[events.length]);
      let value = {};
      switch (name) {
        case 'start':
          value = { phones: numbers, keys };
          break;
        case 'sms-a':
        case 'sms-b': {
          const sent = outbox(app).filter(
            (m) => m.phone === numbers[name === 'sms-a' ? 0 : 1] && m.purpose === 'login',
          );
          expect(sent.length).toBe(1);
          value = { code: sent[0]!.code };
          break;
        }
        case 'empty': {
          const users = await ids();
          expect(users.length).toBe(1);
          first = users[0]!;
          expect(await counts()).toHaveLength(0);
          break;
        }
        case 'once':
          expect(stats.put).toBe(1);
          expect(await counts()).toEqual([keys[0]]);
          break;
        case 'removed':
          expect(await counts()).toHaveLength(0);
          break;
        case 'cap':
          expect(stats.full).toBe(1);
          expect((await counts()).sort()).toEqual(keys.slice(0, 3).sort());
          missing = rawIds.get(keys[2]!)!;
          await detailCacheDropper(
            app.get<RedisHandle>(REDIS).namespace(PRODUCT_CACHE_NAMESPACE),
            memoryLogger().logger,
          )(appId, keys[2]!);
          break;
        case 'hide':
          expect(await counts()).toHaveLength(3);
          break;
        case 'confirmed':
          expect((await counts()).sort()).toEqual(keys.slice(0, 2).sort());
          break;
        case 'batch':
          expect(await counts()).toHaveLength(0);
          expect(stats.batch).toBe(2);
          break;
        case 'isolated': {
          const other = (await ids()).filter((id) => id !== first);
          expect(other).toHaveLength(1);
          expect(await counts()).toHaveLength(0);
          expect((await rowsOf(kit.db, appId, other[0]!)).map((r) => r.product_key)).toEqual([
            keys[0],
          ]);
          missing = '';
          // Seed one historical page beyond the reduced cap independently of the write API.
          for (let i = 0; i < 21; i++)
            await seedOne(kit.db, {
              appId,
              userId: first,
              productKey: keys[i]!,
              createdAt: new Date(now.getTime() - i * 1000),
            });
          break;
        }
        case 'pages':
          expect(await counts()).toHaveLength(21);
          break;
        case 'replay':
          expect(await counts()).toHaveLength(19);
          expect(stats.batch).toBe(4);
          break;
        case 'cleanup': {
          const other = (await ids()).find((id) => id !== first);
          const clear = () =>
            db
              .transaction()
              .execute((trx) =>
                deleteFavoritesForUser(trx, { appId, userId: first, at: clock.now() }),
              );
          await clear();
          await clear();
          expect(await counts()).toHaveLength(0);
          expect(await rowsOf(kit.db, appId, other!)).toHaveLength(1);
          break;
        }
        case 'done':
          expect(await counts()).toHaveLength(0);
          break;
        default:
          throw new Error('Unexpected test step');
      }
      events.push(name);
      console.log('Android fixture check', name, 'OK');
      return value;
    }
    const { promise: result, resolve: finish, reject: fail } = Promise.withResolvers<void>();
    const control = (controller = createServer(async (req, res) => {
      if (req.method !== 'POST' || !req.url?.match(/^\/[a-z-]+$/)) {
        res.writeHead(404).end();
        return;
      }
      const name = req.url.slice(1);
      try {
        const value = await step(name);
        res
          .writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' })
          .end(JSON.stringify(value));
        if (name === 'done') finish();
      } catch (e) {
        res.writeHead(400).end();
        fail(e);
      }
    }));
    await new Promise<void>((resolve, reject) =>
      control.once('error', reject).listen(0, host, resolve),
    );
    writeFileSync(ready, JSON.stringify({ api: apiPort, fixture: portOf(control) }), {
      flag: 'wx',
      mode: 0o600,
    });
    console.log('Android loopback ready');
    timer = setTimeout(() => fail(new Error('No completion from device')), 480_000);
    await result;
    expect(events).toEqual(sequence);
    expect(stats).toEqual({
      put: 6,
      del: 1,
      list: 6,
      batch: 4,
      detail: initialDetails + 7,
      full: 1,
    });
    console.log('HTTP totals', JSON.stringify(stats));
  } finally {
    clearTimeout(timer);
    controller?.closeAllConnections();
    controller?.close();
    await application?.close();
    await closeKit(kit);
    await redis?.stop();
    vi.restoreAllMocks();
    rmSync(directory, { recursive: true, force: true });
  }
}, 540_000);
