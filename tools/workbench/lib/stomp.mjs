// Minimal STOMP 1.2 client over TCP (no dependencies). Enough for the simulated Payment App:
// CONNECT, SEND, SUBSCRIBE with client-individual ACK, MESSAGE, RECEIPT, ERROR, reconnect.
//
// Artemis maps STOMP frames to JMS messages: a frame WITHOUT content-length becomes a TextMessage,
// custom headers become string properties (rtpMessageId, traceparent, ...), and anycast destinations
// are addressed as /queue/<NAME> (the local acceptor sets anycastPrefix=/queue/).
import net from 'node:net';
import { EventEmitter } from 'node:events';

const escape = (v) => String(v).replace(/\\/g, '\\\\').replace(/\r/g, '\\r').replace(/\n/g, '\\n').replace(/:/g, '\\c');
const unescape = (v) => v.replace(/\\(.)/g, (_, c) => ({ r: '\r', n: '\n', c: ':', '\\': '\\' }[c] ?? c));

export class StompClient extends EventEmitter {
  constructor({ host = '127.0.0.1', port = 61613, reconnectMs = 3000 } = {}) {
    super();
    this.host = host;
    this.port = port;
    this.reconnectMs = reconnectMs;
    this.connected = false;
    this.subscriptions = new Map(); // id -> { destination, handler }
    this.nextId = 1;
    this.buffer = Buffer.alloc(0);
    this.closing = false;
  }

  start() {
    this.closing = false;
    this.#open();
    return this;
  }

  stop() {
    this.closing = true;
    this.socket?.end();
  }

  #open() {
    const socket = net.createConnection({ host: this.host, port: this.port });
    this.socket = socket;
    socket.on('connect', () => {
      // Artemis closes a STOMP connection that is silent for its TTL (60 s): send an EOL heart-beat every 10 s.
      this.#write('CONNECT', { 'accept-version': '1.2', host: 'localhost', 'heart-beat': '10000,0' });
      clearInterval(this.beat);
      this.beat = setInterval(() => socket.writable && socket.write('\n'), 10000);
    });
    socket.on('data', (chunk) => {
      this.buffer = Buffer.concat([this.buffer, chunk]);
      this.#drain();
    });
    const lost = (err) => {
      clearInterval(this.beat);
      const was = this.connected;
      this.connected = false;
      if (was) this.emit('disconnected', err?.message ?? 'closed');
      if (!this.closing) setTimeout(() => this.#open(), this.reconnectMs);
    };
    socket.on('error', (e) => this.emit('socket-error', e.message));
    socket.on('close', lost);
  }

  #write(command, headers = {}, body = '') {
    if (body.includes('\0')) throw new Error('STOMP body must not contain NUL');
    const lines = [command, ...Object.entries(headers).map(([k, v]) => `${escape(k)}:${escape(v)}`), '', body];
    this.socket.write(lines.join('\n') + '\0');
  }

  #drain() {
    while (true) {
      // skip heart-beat EOLs between frames
      while (this.buffer.length && (this.buffer[0] === 0x0a || this.buffer[0] === 0x0d)) this.buffer = this.buffer.subarray(1);
      const headerEnd = this.buffer.indexOf('\n\n');
      if (headerEnd < 0) return;
      const head = this.buffer.subarray(0, headerEnd).toString('utf8').replace(/\r/g, '').split('\n');
      const command = head[0];
      const headers = {};
      for (const line of head.slice(1)) {
        const i = line.indexOf(':');
        if (i > 0) {
          const k = unescape(line.slice(0, i));
          if (!(k in headers)) headers[k] = unescape(line.slice(i + 1));
        }
      }
      const bodyStart = headerEnd + 2;
      let bodyEnd;
      if (headers['content-length'] !== undefined) {
        bodyEnd = bodyStart + Number(headers['content-length']);
        if (this.buffer.length < bodyEnd + 1) return;
      } else {
        bodyEnd = this.buffer.indexOf(0, bodyStart);
        if (bodyEnd < 0) return;
      }
      const body = this.buffer.subarray(bodyStart, bodyEnd).toString('utf8');
      this.buffer = this.buffer.subarray(bodyEnd + 1);
      this.#frame(command, headers, body);
    }
  }

  #frame(command, headers, body) {
    if (command === 'CONNECTED') {
      this.connected = true;
      for (const [id, s] of this.subscriptions) this.#write('SUBSCRIBE', { id, destination: s.destination, ack: 'client-individual', 'subscription-type': 'ANYCAST' });
      this.emit('connected');
    } else if (command === 'MESSAGE') {
      const sub = this.subscriptions.get(headers.subscription);
      const ack = () => this.connected && this.#write('ACK', { id: headers.ack });
      const nack = () => this.connected && this.#write('NACK', { id: headers.ack });
      if (!sub) return nack();
      Promise.resolve()
        .then(() => sub.handler({ headers, body }))
        .then(ack, (e) => { this.emit('handler-error', e); nack(); });
    } else if (command === 'ERROR') {
      this.emit('stomp-error', headers.message ?? body);
    }
  }

  subscribe(queue, handler) {
    const id = `sub-${this.nextId++}`;
    const destination = `/queue/${queue}`;
    this.subscriptions.set(id, { destination, handler });
    if (this.connected) this.#write('SUBSCRIBE', { id, destination, ack: 'client-individual', 'subscription-type': 'ANYCAST' });
    return id;
  }

  /** Sends a text message to an anycast queue; headers become JMS string properties. */
  send(queue, body, headers = {}) {
    if (!this.connected) throw new Error('Not connected to the broker (STOMP ' + this.host + ':' + this.port + ')');
    this.#write('SEND', { destination: `/queue/${queue}`, 'destination-type': 'ANYCAST', ...headers }, body);
  }
}
