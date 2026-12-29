import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { setTimeout as delay } from 'node:timers/promises';

const output = path.resolve('artifacts/android-phone');
fs.mkdirSync(output, { recursive: true });

function adb(args, options = {}) {
  return execFileSync('adb', args, {
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
    timeout: 30000,
    ...options
  });
}

function screenshot(name, minimumBytes = 1) {
  const png = execFileSync('adb', ['exec-out', 'screencap', '-p'], {
    maxBuffer: 32 * 1024 * 1024,
    timeout: 30000
  });
  if (png.length < minimumBytes) {
    throw new Error(name + ' looks blank or incomplete (' + png.length + ' bytes; expected at least ' + minimumBytes + ').');
  }
  fs.writeFileSync(path.join(output, name), png);
}

function readDiagnostics() {
  return adb([
    'shell', 'run-as', 'com.sofaradio.tv',
    'cat', 'files/diagnostics/events.jsonl'
  ]);
}

async function waitForEvent(eventName, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  const marker = '"event":"' + eventName + '"';
  while (Date.now() < deadline) {
    try {
      const log = readDiagnostics();
      if (log.includes(marker)) return log;
    } catch {
      // The app may not have created its first diagnostics file yet.
    }
    await delay(1000);
  }
  if (eventName === 'phone.controller_queue_opened') {
    const xml = dumpWindowHierarchy();
    if (xml) fs.writeFileSync(path.join(output, 'phone-system-window-debug.xml'), xml, 'utf8');
  }
  const lastLog = (() => { try { return readDiagnostics(); } catch { return '(diagnostics file unavailable)'; } })();
  fs.writeFileSync(path.join(output, 'phone-diagnostics-timeout-debug.txt'), lastLog, 'utf8');
  throw new Error('Timed out waiting for local diagnostics event: ' + eventName);
}

function parseDisplaySize() {
  const raw = adb(['shell', 'wm', 'size']);
  const match = raw.match(/Physical size:\s*(\d+)x(\d+)/);
  if (!match) throw new Error('Unable to parse Android emulator display size: ' + raw);
  return { width: Number(match[1]), height: Number(match[2]) };
}

function parseDensity() {
  const raw = adb(['shell', 'wm', 'density']);
  const match = raw.match(/Physical density:\s*(\d+)/);
  if (!match) throw new Error('Unable to parse Android emulator density: ' + raw);
  return Number(match[1]);
}

function launchPhone(previewUrl) {
  const args = ['shell', 'am', 'start', '-W', '-n', 'com.sofaradio.tv/.MainActivity'];
  if (previewUrl) {
    args.push('--es', 'sofaradio.debug.preview_url', previewUrl);
  }
  const result = adb(args);
  if (!result.includes('Activity: com.sofaradio.tv/.PhoneControllerActivity')) {
    throw new Error('PhoneControllerActivity did not launch:\n' + result);
  }
}

function verifyPhoneActivity() {
  const activities = adb(['shell', 'dumpsys', 'activity', 'activities']);
  if (!activities.includes('com.sofaradio.tv/.PhoneControllerActivity')) {
    throw new Error('PhoneControllerActivity is not the foreground activity.');
  }
}

function dumpWindowHierarchy() {
  try {
    adb(['shell', 'uiautomator', 'dump', '/sdcard/sofa-window.xml'], { timeout: 20000 });
    return adb(['shell', 'cat', '/sdcard/sofa-window.xml'], { timeout: 10000 });
  } catch {
    return '';
  }
}

async function dismissEmulatorSystemDialogs() {
  const xml = dumpWindowHierarchy();
  const launcherNotResponding = xml.includes("Pixel Launcher isn't responding")
    || xml.includes('Pixel Launcher не отвечает');
  if (!launcherNotResponding) return false;

  const nodes = xml.match(/<node\\b[^>]*>/g) || [];
  const waitNode = nodes.find(node => /text="(?:Wait|Подождать|Ожидать)"/.test(node));
  const bounds = waitNode && waitNode.match(/bounds="\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]"/);
  if (!bounds) {
    fs.writeFileSync(path.join(output, 'phone-system-dialog.xml'), xml, 'utf8');
    throw new Error('Launcher ANR dialog appeared but its Wait button could not be located.');
  }

  const x = Math.round((Number(bounds[1]) + Number(bounds[3])) / 2);
  const y = Math.round((Number(bounds[2]) + Number(bounds[4])) / 2);
  adb(['shell', 'input', 'tap', String(x), String(y)]);
  await delay(1500);
  verifyPhoneActivity();
  console.log('Dismissed emulator launcher ANR prompt using its Wait button.');
  return true;
}

async function main() {
  const apk = path.resolve('artifacts/apk/app-debug.apk');
  if (!fs.existsSync(apk)) throw new Error('Debug APK is missing: ' + apk);

  adb(['install', '-r', apk]);
  adb(['shell', 'am', 'force-stop', 'com.sofaradio.tv']);
  launchPhone(null);
  await delay(5000);
  verifyPhoneActivity();
  screenshot('phone-discovery.png');

  adb(['shell', 'am', 'force-stop', 'com.sofaradio.tv']);
  launchPhone('http://10.0.2.2:8765/?token=ci-preview');
  await delay(5000);
  verifyPhoneActivity();

  let events = await waitForEvent('phone.controller_websocket_connected', 30000);
  events = await waitForEvent('phone.controller_page_loaded', 10000);
  await delay(1500); // Let Chromium/WebView finish its first visual commit.
  screenshot('phone-webview-controller.png', 100000);

  await dismissEmulatorSystemDialogs();
  const { width, height } = parseDisplaySize();
  const density = parseDensity();
  const queueTapY = height - Math.round(68 * density / 160);
  adb(['shell', 'input', 'tap', String(Math.round(width / 2)), String(queueTapY)]);

  events = await waitForEvent('phone.controller_queue_opened', 10000);
  await delay(1200); // Wait for the bottom-sheet max-height transition to finish.
  events = readDiagnostics();
  const queueTransitions = events.split(/\\r?\\n/).filter(Boolean)
    .map(line => JSON.parse(line))
    .filter(row => row.event === 'phone.controller_queue_opened' || row.event === 'phone.controller_queue_closed');
  if (queueTransitions.length === 0 || queueTransitions[queueTransitions.length - 1].event !== 'phone.controller_queue_opened') {
    throw new Error('The queue did not remain open after the test tap.');
  }
  screenshot('phone-webview-queue-open.png', 250000);
  fs.writeFileSync(path.join(output, 'phone-diagnostics-events.jsonl'), events, 'utf8');

  const runnerTemp = process.env.RUNNER_TEMP;
  if (runnerTemp) {
    const serverLog = path.join(runnerTemp, 'sofa-radio-preview-server.log');
    if (fs.existsSync(serverLog)) {
      fs.copyFileSync(serverLog, path.join(output, 'phone-preview-server.log'));
    }
  }

  for (const required of [
    'phone-discovery.png',
    'phone-webview-controller.png',
    'phone-webview-queue-open.png'
  ]) {
    const target = path.join(output, required);
    if (!fs.existsSync(target) || fs.statSync(target).size === 0) {
      throw new Error('Expected screenshot was not created: ' + required);
    }
  }

  console.log('Android phone native discovery and connected WebView preview passed.');
  console.log('Verified phone.controller_websocket_connected and phone.controller_queue_opened.');
}

main().catch(error => {
  console.error(error && error.stack ? error.stack : String(error));
  process.exitCode = 1;
});
