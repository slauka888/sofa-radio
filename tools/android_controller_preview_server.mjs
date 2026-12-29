import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { WebSocketServer } from 'ws';

const here = path.dirname(fileURLToPath(import.meta.url));
const htmlPath = path.resolve(here, '../android/app/src/main/assets/controller.html');
const html = fs.readFileSync(htmlPath);
const host = '0.0.0.0';
const port = 8765;
const token = 'ci-preview';

let state = {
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

const server = http.createServer((request, response) => {
  const url = new URL(request.url || '/', 'http://127.0.0.1');
  if (url.pathname === '/' && url.searchParams.get('token') === token) {
    response.writeHead(200, {
      'content-type': 'text/html; charset=utf-8',
      'cache-control': 'no-store',
      'content-length': html.length
    });
    response.end(html);
    return;
  }
  if (url.pathname === '/api/upload' && request.method === 'POST') {
    request.resume();
    request.on('end', () => {
      response.writeHead(200, { 'content-type': 'application/json' });
      response.end(JSON.stringify({ ok: true }));
    });
    return;
  }
  response.writeHead(404, { 'content-type': 'text/plain' });
  response.end('not found');
});

const websocketServer = new WebSocketServer({ noServer: true });
server.on('upgrade', (request, socket, head) => {
  const url = new URL(request.url || '/', 'http://127.0.0.1');
  if (url.pathname !== '/ws' || url.searchParams.get('token') !== token) {
    socket.destroy();
    return;
  }
  websocketServer.handleUpgrade(request, socket, head, websocket => {
    websocketServer.emit('connection', websocket, request);
  });
});

function sendState(websocket) {
  if (websocket.readyState === 1) {
    websocket.send(JSON.stringify({ type: 'state', state }));
  }
}

websocketServer.on('connection', websocket => {
  console.log('preview.websocket.connected');
  sendState(websocket);
  websocket.on('message', raw => {
    let message;
    try { message = JSON.parse(raw.toString()); } catch { return; }
    if (message.action === 'toggle') {
      state = { ...state, playing: !state.playing, playbackRequested: !state.playing };
      sendState(websocket);
    }
    if (message.action === 'next' && state.queue.length) {
      state.currentIndex = (state.currentIndex + 1) % state.queue.length;
      state.currentTrack = state.queue[state.currentIndex].title;
      sendState(websocket);
    }
    if (message.action === 'previous' && state.queue.length) {
      state.currentIndex = (state.currentIndex + state.queue.length - 1) % state.queue.length;
      state.currentTrack = state.queue[state.currentIndex].title;
      sendState(websocket);
    }
    if (message.action === 'play_index' && Number.isInteger(message.index)
        && message.index >= 0 && message.index < state.queue.length) {
      state.currentIndex = message.index;
      state.currentTrack = state.queue[state.currentIndex].title;
      state.playing = true;
      state.playbackRequested = true;
      sendState(websocket);
    }
  });
  websocket.on('close', () => console.log('preview.websocket.closed'));
});

server.listen(port, host, () => {
  console.log('preview.server.ready');
});
