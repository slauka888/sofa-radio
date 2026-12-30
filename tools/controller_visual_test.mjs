import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const here = path.dirname(fileURLToPath(import.meta.url));
const htmlPath = path.resolve(here, '../android/app/src/main/assets/controller.html');
const outputDir = path.resolve(here, '../artifacts/controller-visual');
fs.mkdirSync(outputDir, { recursive: true });

const previewState = {
  currentTrack: 'Late Night Radio — A Long Evening Mix',
  playing: true,
  playbackRequested: true,
  preparing: false,
  currentIndex: 2,
  queue: [
    { title: 'Khruangbin — Friday Morning', format: 'MP3' },
    { title: 'Men I Trust — Show Me How', format: 'MP3' },
    { title: 'Tycho — A Walk', format: 'MP3' },
    { title: 'Bonobo — Kerala', format: 'MP3' },
    { title: 'Nujabes — Feather (feat. Cise Starr & Akin)', format: 'MP3' },
    { title: 'Boards of Canada — Dayvan Cowboy', format: 'MP3' },
    { title: 'Massive Attack — Teardrop', format: 'MP3' },
    { title: 'Long Example Track Name That Must Wrap Without Breaking The Layout', format: 'MP3' }
  ]
};

const browser = await chromium.launch({ headless: true });
const errors = [];
const diagnosticEvents = [];
try {
  const sizes = [
    { name: '320x720', width: 320, height: 720 },
    { name: '360x800', width: 360, height: 800 },
    { name: '390x844', width: 390, height: 844 },
    { name: '430x932', width: 430, height: 932 },
    { name: '768x1024', width: 768, height: 1024 }
  ];

  for (const size of sizes) {
    const page = await browser.newPage({
      viewport: { width: size.width, height: size.height },
      deviceScaleFactor: 1
    });
    page.on('pageerror', error => errors.push(size.name + ': ' + error.message));
    page.on('console', message => {
      if (message.type() === 'info' && message.text().startsWith('SOFA_RADIO_EVENT:')) {
        diagnosticEvents.push(message.text().substring('SOFA_RADIO_EVENT:'.length));
      }
    });
    await page.addInitScript(state => {
      window.__SOFA_RADIO_TEST_STATE__ = state;
      window.__SOFA_RADIO_SENT_COMMANDS__ = [];
      class PreviewWebSocket {
        static CONNECTING = 0;
        static OPEN = 1;
        static CLOSING = 2;
        static CLOSED = 3;
        constructor(url) {
          this.url = url;
          this.readyState = PreviewWebSocket.CONNECTING;
          setTimeout(() => {
            this.readyState = PreviewWebSocket.OPEN;
            if (this.onopen) this.onopen();
            setTimeout(() => {
              if (this.onmessage) {
                this.onmessage({
                  data: JSON.stringify({
                    type: 'state',
                    state: window.__SOFA_RADIO_TEST_STATE__
                  })
                });
              }
            }, 25);
          }, 20);
        }
        send(raw) {
          try { window.__SOFA_RADIO_SENT_COMMANDS__.push(JSON.parse(raw)); }
          catch (error) { window.__SOFA_RADIO_SENT_COMMANDS__.push({ raw }); }
        }
        close() {
          this.readyState = PreviewWebSocket.CLOSED;
          if (this.onclose) this.onclose();
        }
      }
      window.WebSocket = PreviewWebSocket;
    }, previewState);

    await page.goto(pathToFileURL(htmlPath).href + '?token=visual-test');
    await page.addStyleTag({ content: '.queue-sheet { transition: none !important; }' });
    await page.locator('#status-label').waitFor({ state: 'visible' });
    await page.evaluate(() => document.fonts.ready);
    assert.equal(await page.evaluate(() => document.fonts.check('400 16px "Plus Jakarta Sans"')), true,
      size.name + ' did not load the bundled Plus Jakarta Sans font');
    await page.waitForFunction(() => document.querySelector('#status').dataset.state === 'connected');
    await page.waitForFunction(() => document.querySelectorAll('.track-row').length === 8);
    assert.equal(await page.locator('#current').innerText(), previewState.currentTrack);
    assert.equal(await page.locator('#queue-toggle').getAttribute('aria-expanded'), 'false');

    const width = await page.evaluate(() => ({
      viewport: window.innerWidth,
      document: document.documentElement.scrollWidth
    }));
    assert.ok(width.document <= width.viewport, size.name + ' has horizontal overflow: ' + JSON.stringify(width));
    const buttonBounds = await page.locator('.transport-button').evaluateAll(buttons =>
      buttons.map(button => {
        const rect = button.getBoundingClientRect();
        return { left: rect.left, right: rect.right, width: rect.width, height: rect.height };
      })
    );
    for (const bounds of buttonBounds) {
      assert.ok(bounds.left >= 0 && bounds.right <= size.width,
        size.name + ' has a transport button clipped at the screen edge: ' + JSON.stringify(bounds));
      assert.ok(bounds.width >= 48 && bounds.height >= 48,
        size.name + ' has a transport button smaller than 48 CSS px: ' + JSON.stringify(bounds));
    }

    await page.locator('[data-action="toggle"]').click();
    const lastCommand = await page.evaluate(() => window.__SOFA_RADIO_SENT_COMMANDS__.at(-1));
    assert.deepEqual(lastCommand, { action: 'toggle' }, 'Play/Pause must remain host-authoritative');

    await page.screenshot({
      path: path.join(outputDir, 'controller-' + size.name + '-closed.png'),
      fullPage: true,
      animations: 'disabled'
    });

    await page.locator('#queue-toggle').click();
    assert.equal(await page.locator('#queue-toggle').getAttribute('aria-expanded'), 'true');
    assert.equal(await page.locator('.track-row[aria-current="true"]').count(), 1);
    assert.equal(await page.locator('.track-current').innerText(), 'СЕЙЧАС');
    await page.screenshot({
      path: path.join(outputDir, 'controller-' + size.name + '-queue-open.png'),
      fullPage: true,
      animations: 'disabled'
    });

    assert.equal(await page.locator('.track-row').first().evaluate(row => row.tagName), 'BUTTON',
      size.name + ' queue rows must be real buttons');
    assert.equal(await page.locator('.track-format').first().innerText(), 'MP3',
      size.name + ' queue rows should show the file format');
    await page.locator('.track-row').nth(3).click();
    const queueSelection = await page.evaluate(() => window.__SOFA_RADIO_SENT_COMMANDS__.at(-1));
    assert.deepEqual(queueSelection, { action: 'play_index', index: 3 },
      size.name + ' selecting a queue row must request that exact track');

    const layout = await page.evaluate(() => {
      const kicker = document.querySelector('.section-kicker').getBoundingClientRect();
      const player = document.querySelector('.player-card').getBoundingClientRect();
      const toggle = document.querySelector('#queue-toggle').getBoundingClientRect();
      const play = document.querySelector('#toggle-button').getBoundingClientRect();
      return {
        kickerBottom: Math.round(kicker.bottom),
        playerTop: Math.round(player.top),
        topGap: Math.round(player.top - kicker.bottom),
        playerBottom: Math.round(player.bottom),
        queueTop: Math.round(toggle.top),
        playBottom: Math.round(play.bottom),
        viewportHeight: window.innerHeight
      };
    });
    assert.ok(layout.topGap <= 32,
      size.name + ' has excessive blank space between the header and player: ' + JSON.stringify(layout));
    assert.ok(layout.playBottom < layout.queueTop,
      size.name + ' queue sheet overlaps primary controls: ' + JSON.stringify(layout));

    await page.locator('#queue-toggle').click();
    assert.equal(await page.locator('#queue-toggle').getAttribute('aria-expanded'), 'false');

    const toggleBox = await page.locator('#queue-toggle').boundingBox();
    assert.ok(toggleBox, size.name + ' queue toggle should have a bounding box');
    const centerX = toggleBox.x + toggleBox.width / 2;
    const centerY = toggleBox.y + toggleBox.height / 2;
    await page.mouse.move(centerX, centerY + 20);
    await page.mouse.down();
    await page.mouse.move(centerX, centerY - 20, { steps: 5 });
    await page.mouse.up();
    assert.equal(await page.locator('#queue-toggle').getAttribute('aria-expanded'), 'true',
      size.name + ' swipe up should expand the queue without a duplicate click toggle');

    const expandedBox = await page.locator('#queue-toggle').boundingBox();
    const expandedX = expandedBox.x + expandedBox.width / 2;
    const expandedY = expandedBox.y + expandedBox.height / 2;
    await page.mouse.move(expandedX, expandedY - 20);
    await page.mouse.down();
    await page.mouse.move(expandedX, expandedY + 20, { steps: 5 });
    await page.mouse.up();
    assert.equal(await page.locator('#queue-toggle').getAttribute('aria-expanded'), 'false',
      size.name + ' swipe down should collapse the queue');

    await page.close();
  }

  const qrPage = await browser.newPage({
    viewport: { width: 390, height: 844 },
    deviceScaleFactor: 1
  });
  qrPage.on('pageerror', error => errors.push('qr: ' + error.message));
  const roomToken = 'abcDEF_0123456789-token';
  const roomUrl = 'http://192.168.1.40:8787/?token=' + roomToken;
  await qrPage.addInitScript(() => {
    Object.defineProperty(navigator, 'userAgent', {
      configurable: true,
      value: 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36'
    });
    window.__QR_FETCH_URLS__ = [];
    window.fetch = async input => {
      const url = String(input);
      window.__QR_FETCH_URLS__.push(url);
      if (url.endsWith('/latest')) {
        return {
          ok: true,
          json: async () => ({
            tag_name: 'v0.5.0',
            draft: false,
            prerelease: false,
            assets: [{
              name: 'sofa-radio.apk',
              browser_download_url: 'https://github.com/slauka888/sofa-radio/releases/download/v0.5.0/sofa-radio.apk'
            }]
          })
        };
      }
      return {
        ok: true,
        json: async () => [{
          tag_name: 'v0.6.0-preview.191',
          draft: false,
          prerelease: true,
          assets: [{
            name: 'sofa-radio.apk',
            browser_download_url: 'https://github.com/slauka888/sofa-radio/releases/download/v0.6.0-preview.191/sofa-radio.apk'
          }]
        }]
      };
    };
  });
  const qrHtml = pathToFileURL(path.resolve(here, '../qr/index.html')).href;
  await qrPage.goto(qrHtml + '#room=' + encodeURIComponent(roomUrl));
  await qrPage.locator('#preview-link').waitFor({ state: 'visible' });
  assert.equal(await qrPage.locator('#join-section').isVisible(), true,
    'Android QR page should offer direct room connection');
  assert.equal(await qrPage.locator('#stable-version').innerText(), 'v0.5.0');
  assert.equal(await qrPage.locator('#preview-version').innerText(), 'v0.6.0-preview.191');
  const joinHref = await qrPage.locator('#join-link').getAttribute('href');
  assert.ok(joinHref.startsWith('sofaradio://join?room='),
    'QR page must pass the local room link into the Android app');
  assert.ok(decodeURIComponent(joinHref).includes(roomToken),
    'The app deep link should contain the TV room token');
  const qrRequests = await qrPage.evaluate(() => window.__QR_FETCH_URLS__);
  assert.ok(qrRequests.every(url => !url.includes('abcDEF_0123456789-token')),
    'The TV room token must never be sent to GitHub Pages or release APIs');
  await qrPage.screenshot({
    path: path.join(outputDir, 'qr-entry-android.png'),
    fullPage: true,
    animations: 'disabled'
  });
  await qrPage.close();

  const invalidQrPage = await browser.newPage({ viewport: { width: 390, height: 844 } });
  await invalidQrPage.addInitScript(() => {
    Object.defineProperty(navigator, 'userAgent', {
      configurable: true,
      value: 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36'
    });
    window.fetch = async url => ({
      ok: true,
      json: async () => String(url).endsWith('/latest')
        ? { tag_name: 'v0.5.0', assets: [] }
        : []
    });
  });
  await invalidQrPage.goto(qrHtml + '#room=' + encodeURIComponent(
    'http://8.8.8.8:8787/?token=' + roomToken));
  await invalidQrPage.locator('#stable-link').waitFor({ state: 'visible' });
  assert.equal(await invalidQrPage.locator('#join-link').getAttribute('href'), 'sofaradio://join',
    'A public IP address from a QR code must not be opened as a room');
  await invalidQrPage.screenshot({
    path: path.join(outputDir, 'qr-entry-invalid-room.png'),
    fullPage: true,
    animations: 'disabled'
  });
  await invalidQrPage.close();

  assert.deepEqual(errors, [], 'Browser runtime errors were reported');
  for (const expected of ['websocket.connect_started', 'websocket.connected', 'command.toggle', 'queue.opened', 'queue.closed']) {
    assert.ok(diagnosticEvents.includes(expected), 'Missing structured diagnostic event: ' + expected);
  }
  console.log('Controller visual checks passed for 5 viewport sizes.');
  console.log('Structured controller diagnostic events were verified.');
  console.log('Screenshots saved to ' + outputDir);
} finally {
  await browser.close();
}
