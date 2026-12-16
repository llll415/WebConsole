import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import '@xterm/xterm/css/xterm.css';
import './app.css';

const HISTORY_KEY = 'webconsole.history.v1';
const MAX_HISTORY = 200;
const MAX_LINE = 4096;

const terminal = new Terminal({
  cursorBlink: true,
  cursorStyle: 'block',
  fontFamily: '"Cascadia Mono", "JetBrains Mono", Consolas, "Courier New", monospace',
  fontSize: 14,
  lineHeight: 1.15,
  letterSpacing: 0,
  scrollback: 10000,
  convertEol: false,
  allowTransparency: false,
  theme: {
    background: '#0b0e14',
    foreground: '#d6deeb',
    cursor: '#7ee787',
    cursorAccent: '#0b0e14',
    selectionBackground: '#2d3f5e',
    black: '#1b1f27',
    red: '#ff6b6b',
    green: '#7ee787',
    yellow: '#e3b341',
    blue: '#79b8ff',
    magenta: '#d2a8ff',
    cyan: '#56d4dd',
    white: '#d6deeb',
    brightBlack: '#6b7280',
    brightRed: '#ff8a8a',
    brightGreen: '#9ef0a6',
    brightYellow: '#f0cc6a',
    brightBlue: '#9ecbff',
    brightMagenta: '#e2c5ff',
    brightCyan: '#7ce7ef',
    brightWhite: '#ffffff'
  }
});

const fitAddon = new FitAddon();
terminal.loadAddon(fitAddon);
terminal.open(document.getElementById('terminal'));

function fit() {
  try {
    fitAddon.fit();
  } catch (ignored) {
    // The element can be zero-sized during initial layout.
  }
}

fit();
terminal.focus();

class ConsoleUI {
  constructor(term) {
    this.term = term;
    this.prompt = '\x1b[38;5;114m>\x1b[0m ';
    this.promptWidth = 2;

    this.line = '';
    this.cursor = 0;

    this.history = this.loadHistory();
    this.historyIndex = this.history.length;
    this.draft = '';

    this.connected = false;
    this.session = null;
    this.lastSeq = 0;

    this.completionId = 0;
    this.pendingCompletion = null;

    this.pasting = false;
    this.pasteBuffer = '';

    this.sendCommand = null;
    this.sendComplete = null;

    term.onData((data) => this.onData(data));
    term.attachCustomKeyEventHandler((event) => this.onKeyDown(event));

    this.renderInput();
  }

  bind(sendCommand, sendComplete) {
    this.sendCommand = sendCommand;
    this.sendComplete = sendComplete;
  }

  setConnected(connected, firstConnect) {
    if (this.connected === connected) {
      return;
    }
    this.connected = connected;

    if (connected) {
      if (firstConnect) {
        this.printOutput([
          '\x1b[90m[webconsole] connected. Type a command and press Enter. ' +
          'Tab completes, Ctrl+C clears the line.\x1b[0m'
        ]);
      }
      this.term.focus();
    } else {
      this.pendingCompletion = null;
      this.printOutput(['\x1b[31m[webconsole] disconnected; reconnecting...\x1b[0m']);
    }
  }

  onKeyDown(event) {
    if (event.type !== 'keydown') {
      return true;
    }
    if ((event.ctrlKey || event.metaKey) && !event.altKey) {
      const key = event.key.toLowerCase();
      if (key === 'c') {
        // Leave Ctrl+C alone when there is a selection so it can copy.
        if (this.term.hasSelection()) {
          return true;
        }
        event.preventDefault();
        this.cancelLine();
        return false;
      }
      if (key === 'd') {
        // Never forward Ctrl+D as EOF/end-of-input. There is no PTY here.
        event.preventDefault();
        return false;
      }
    }
    return true;
  }

  onFrame(frame) {
    if (!frame || typeof frame !== 'object') {
      return;
    }

    switch (frame.type) {
      case 'welcome':
        if (frame.session && frame.session !== this.session) {
          if (this.session !== null) {
            this.printOutput(['\x1b[90m[webconsole] new server session\x1b[0m']);
          }
          this.session = frame.session;
          this.lastSeq = 0;
        }
        break;
      case 'history':
      case 'log':
        this.handleLines(frame);
        break;
      case 'complete':
        this.handleComplete(frame);
        break;
      case 'error':
        this.printOutput([
          '\x1b[31m[webconsole] ' + this.sanitizeText(frame.message || 'error') + '\x1b[0m'
        ]);
        break;
      case 'status':
        this.printOutput([
          '\x1b[90m[webconsole] ' + this.sanitizeText(frame.message || '') + '\x1b[0m'
        ]);
        break;
      default:
        break;
    }
  }

  handleLines(frame) {
    if (frame.session && frame.session !== this.session) {
      if (this.session !== null) {
        this.printOutput(['\x1b[90m[webconsole] new server session\x1b[0m']);
      }
      this.session = frame.session;
      this.lastSeq = 0;
    }

    const firstSeq = Number(frame.firstSeq) || 0;
    const lines = Array.isArray(frame.lines) ? frame.lines : [];
    const output = [];

    for (let i = 0; i < lines.length; i++) {
      const seq = firstSeq + i;
      if (seq <= this.lastSeq) {
        continue;
      }
      output.push(String(lines[i]));
      this.lastSeq = seq;
    }

    if (output.length > 0) {
      this.printOutput(output);
    }
  }

  printOutput(lines) {
    this.term.write('\r\x1b[0J');
    if (lines && lines.length > 0) {
      let text = '';
      for (const line of lines) {
        text += line + '\r\n';
      }
      this.term.write(text);
    }
    this.renderInput();
  }

  renderInput() {
    if (this.pendingCompletion &&
        (this.pendingCompletion.line !== this.line || this.pendingCompletion.cursor !== this.cursor)) {
      this.pendingCompletion = null;
    }
    const cols = Math.max(1, this.term.cols);
    const maxCols = Math.max(1, cols - this.promptWidth - 2);
    const window = this.windowFor(this.line, this.cursor, maxCols);

    const left = window.start > 0 ? '<' : '';
    const right = window.end < this.line.length ? '>' : '';
    const visible = this.line.slice(window.start, window.end);
    const cursorColumn = this.promptWidth + left.length +
      this.displayWidth(this.line.slice(window.start, this.cursor));
    const column = Math.max(1, Math.min(cols, cursorColumn + 1));

    this.term.write(
      '\r\x1b[0J' + this.prompt + left + visible + right + '\x1b[' + column + 'G'
    );
  }

  windowFor(line, cursor, maxCols) {
    let start = cursor;
    let end = cursor;
    let width = 0;

    const leftBudget = Math.floor(maxCols / 2);
    while (start > 0) {
      const prev = this.prevIndex(line, start);
      const charWidth = this.codePointWidth(line.codePointAt(prev));
      if (width + charWidth > leftBudget) {
        break;
      }
      start = prev;
      width += charWidth;
    }

    while (end < line.length) {
      const charWidth = this.codePointWidth(line.codePointAt(end));
      if (width + charWidth > maxCols) {
        break;
      }
      end = this.nextIndex(line, end);
      width += charWidth;
    }

    while (end === line.length && start > 0) {
      const prev = this.prevIndex(line, start);
      const charWidth = this.codePointWidth(line.codePointAt(prev));
      if (width + charWidth > maxCols) {
        break;
      }
      start = prev;
      width += charWidth;
    }

    while (start === 0 && end < line.length) {
      const charWidth = this.codePointWidth(line.codePointAt(end));
      if (width + charWidth > maxCols) {
        break;
      }
      end = this.nextIndex(line, end);
      width += charWidth;
    }

    return { start, end };
  }

  onResize() {
    this.renderInput();
  }

  onData(data) {
    if (this.pasting) {
      const end = data.indexOf('\x1b[201~');
      if (end >= 0) {
        this.insertText(this.pasteBuffer + data.slice(0, end));
        this.pasting = false;
        this.pasteBuffer = '';
        this.processData(data.slice(end + 6));
      } else {
        this.pasteBuffer += data;
      }
      return;
    }

    this.processData(data);
  }

  processData(data) {
    let i = 0;

    while (i < data.length) {
      const rest = data.slice(i);

      if (rest.startsWith('\x1b[200~')) {
        const end = data.indexOf('\x1b[201~', i + 6);
        if (end >= 0) {
          this.insertText(data.slice(i + 6, end));
          i = end + 6;
        } else {
          this.pasting = true;
          this.pasteBuffer = data.slice(i + 6);
          return;
        }
        continue;
      }

      if (rest.startsWith('\x1b[')) {
        const match = /^\x1b\[[0-9;?]*[ -/]*[@-~]/.exec(rest);
        if (match) {
          this.handleEscape(match[0]);
          i += match[0].length;
          continue;
        }
      }

      if (rest.startsWith('\x1bO')) {
        const sequence = rest.slice(0, 3);
        this.handleEscape(sequence);
        i += 3;
        continue;
      }

      if (rest[0] === '\x1b') {
        i++;
        continue;
      }

      const char = data[i];
      if (char === '\r' || char === '\n') {
        this.submit();
        i++;
        continue;
      }
      if (char === '\x7f' || char === '\b') {
        this.backspace();
        i++;
        continue;
      }
      if (char === '\t') {
        this.requestCompletion();
        i++;
        continue;
      }
      if (char === '\x03') {
        if (!this.term.hasSelection()) {
          this.cancelLine();
        }
        i++;
        continue;
      }
      if (char === '\x04') {
        // Ignored on purpose.
        i++;
        continue;
      }
      if (char === '\x01') {
        this.home();
        i++;
        continue;
      }
      if (char === '\x05') {
        this.end();
        i++;
        continue;
      }
      if (char === '\x02') {
        this.moveLeft();
        i++;
        continue;
      }
      if (char === '\x06') {
        this.moveRight();
        i++;
        continue;
      }
      if (char === '\x0b') {
        this.killToEnd();
        i++;
        continue;
      }
      if (char === '\x15') {
        this.killToStart();
        i++;
        continue;
      }
      if (char === '\x17') {
        this.killWordBefore();
        i++;
        continue;
      }
      if (char === '\x0c') {
        this.clearScreen();
        i++;
        continue;
      }
      if (char === '\x10') {
        this.historyUp();
        i++;
        continue;
      }
      if (char === '\x0e') {
        this.historyDown();
        i++;
        continue;
      }
      if (char.charCodeAt(0) < 0x20) {
        i++;
        continue;
      }

      const codePoint = data.codePointAt(i);
      const text = String.fromCodePoint(codePoint);
      this.insertText(text);
      i += text.length;
    }
  }

  handleEscape(sequence) {
    switch (sequence) {
      case '\x1b[A':
      case '\x1bOA':
        this.historyUp();
        break;
      case '\x1b[B':
      case '\x1bOB':
        this.historyDown();
        break;
      case '\x1b[C':
      case '\x1bOC':
        this.moveRight();
        break;
      case '\x1b[D':
      case '\x1bOD':
        this.moveLeft();
        break;
      case '\x1b[H':
      case '\x1bOH':
      case '\x1b[1~':
      case '\x1b[7~':
        this.home();
        break;
      case '\x1b[F':
      case '\x1bOF':
      case '\x1b[4~':
      case '\x1b[8~':
        this.end();
        break;
      case '\x1b[3~':
        this.deleteForward();
        break;
      case '\x1b[1;5C':
      case '\x1b[1;2C':
        this.moveWordRight();
        break;
      case '\x1b[1;5D':
      case '\x1b[1;2D':
        this.moveWordLeft();
        break;
      case '\x1b[Z':
        this.requestCompletion();
        break;
      case '\x1b[5~':
        this.term.scrollPages(-1);
        break;
      case '\x1b[6~':
        this.term.scrollPages(1);
        break;
      default:
        break;
    }
  }

  insertText(text) {
    let clean = '';
    for (const char of text) {
      const codePoint = char.codePointAt(0);
      if (char === '\r' || char === '\n') {
        clean += ' ';
      } else if (char === '\t') {
        clean += '    ';
      } else if (codePoint >= 0x20 && codePoint !== 0x7F) {
        clean += char;
      }
    }

    if (clean.length === 0) {
      return;
    }

    const room = MAX_LINE - this.line.length;
    if (room <= 0) {
      return;
    }
    if (clean.length > room) {
      clean = clean.slice(0, room);
    }

    this.line = this.line.slice(0, this.cursor) + clean + this.line.slice(this.cursor);
    this.cursor += clean.length;
    this.renderInput();
  }

  submit() {
    const command = this.line;

    if (command.length === 0) {
      this.renderInput();
      return;
    }

    if (!this.connected) {
      this.printOutput(['\x1b[31m[webconsole] not connected.\x1b[0m']);
      return;
    }

    this.term.write('\r\x1b[0J' + this.prompt + this.sanitizeText(command) + '\r\n');

    if (this.history.length === 0 || this.history[this.history.length - 1] !== command) {
      this.history.push(command);
      if (this.history.length > MAX_HISTORY) {
        this.history.shift();
      }
      this.saveHistory();
    }

    this.line = '';
    this.cursor = 0;
    this.historyIndex = this.history.length;
    this.draft = '';
    this.renderInput();

    if (this.sendCommand) {
      this.sendCommand(command);
    }
  }

  requestCompletion() {
    if (!this.connected || !this.sendComplete) {
      return;
    }
    this.completionId++;
    this.pendingCompletion = { id: this.completionId, line: this.line, cursor: this.cursor };
    this.sendComplete(this.completionId, this.line, this.cursor);
  }

  handleComplete(frame) {
    if (!this.pendingCompletion || frame.id !== this.pendingCompletion.id) {
      return;
    }
    this.pendingCompletion = null;

    const items = Array.isArray(frame.items)
      ? frame.items.filter((item) => typeof item === 'string' && item.length > 0)
      : [];

    if (items.length === 0) {
      this.term.write('\x07');
      return;
    }

    let start = Number(frame.start);
    let end = Number(frame.end);
    if (!Number.isFinite(start)) {
      start = this.cursor;
    }
    if (!Number.isFinite(end)) {
      end = start;
    }
    start = Math.max(0, Math.min(start, this.line.length));
    end = Math.max(start, Math.min(end, this.line.length));

    if (items.length === 1) {
      this.replaceRange(start, end, items[0]);
      return;
    }

    const current = this.line.slice(start, end);
    const prefix = this.commonPrefix(items);
    if (prefix.length > current.length && prefix.startsWith(current)) {
      this.replaceRange(start, end, prefix);
      return;
    }

    this.listSuggestions(items);
  }

  replaceRange(start, end, text) {
    this.line = this.line.slice(0, start) + text + this.line.slice(end);
    this.cursor = start + text.length;
    this.renderInput();
  }

  commonPrefix(items) {
    if (items.length === 0) {
      return '';
    }
    let prefix = items[0];
    for (let i = 1; i < items.length; i++) {
      while (prefix.length > 0 && !items[i].startsWith(prefix)) {
        prefix = prefix.slice(0, -1);
      }
      if (prefix.length === 0) {
        break;
      }
    }
    return prefix;
  }

  listSuggestions(items) {
    const max = Math.min(items.length, 200);
    const shown = items.slice(0, max).map((item) => this.sanitizeText(item));
    const width = Math.max(...shown.map((item) => this.displayWidth(item)));
    const columnWidth = width + 2;
    const columns = Math.max(1, Math.floor((this.term.cols - 1) / columnWidth));
    const rows = Math.ceil(shown.length / columns);
    const lines = [];

    for (let row = 0; row < rows; row++) {
      let line = '';
      for (let column = 0; column < columns; column++) {
        const index = column * rows + row;
        if (index >= shown.length) {
          break;
        }
        const item = shown[index];
        line += item;
        if (index + rows < shown.length) {
          line += ' '.repeat(Math.max(1, columnWidth - this.displayWidth(item)));
        }
      }
      lines.push('\x1b[36m' + line.trimEnd() + '\x1b[0m');
    }

    if (items.length > max) {
      lines.push('\x1b[90m... and ' + (items.length - max) + ' more\x1b[0m');
    }

    this.printOutput(lines);
  }

  backspace() {
    if (this.cursor === 0) {
      return;
    }
    const previous = this.prevIndex(this.line, this.cursor);
    this.line = this.line.slice(0, previous) + this.line.slice(this.cursor);
    this.cursor = previous;
    this.renderInput();
  }

  deleteForward() {
    if (this.cursor >= this.line.length) {
      return;
    }
    const next = this.nextIndex(this.line, this.cursor);
    this.line = this.line.slice(0, this.cursor) + this.line.slice(next);
    this.renderInput();
  }

  moveLeft() {
    if (this.cursor > 0) {
      this.cursor = this.prevIndex(this.line, this.cursor);
      this.renderInput();
    }
  }

  moveRight() {
    if (this.cursor < this.line.length) {
      this.cursor = this.nextIndex(this.line, this.cursor);
      this.renderInput();
    }
  }

  moveWordLeft() {
    let index = this.cursor;
    while (index > 0 && this.isSpaceAt(index - 1)) {
      index--;
    }
    while (index > 0 && !this.isSpaceAt(index - 1)) {
      index--;
    }
    this.cursor = index;
    this.renderInput();
  }

  moveWordRight() {
    let index = this.cursor;
    while (index < this.line.length && this.isSpaceAt(index)) {
      index++;
    }
    while (index < this.line.length && !this.isSpaceAt(index)) {
      index++;
    }
    this.cursor = index;
    this.renderInput();
  }

  home() {
    this.cursor = 0;
    this.renderInput();
  }

  end() {
    this.cursor = this.line.length;
    this.renderInput();
  }

  killToStart() {
    this.line = this.line.slice(this.cursor);
    this.cursor = 0;
    this.renderInput();
  }

  killToEnd() {
    this.line = this.line.slice(0, this.cursor);
    this.renderInput();
  }

  killWordBefore() {
    let index = this.cursor;
    while (index > 0 && this.isSpaceAt(index - 1)) {
      index--;
    }
    while (index > 0 && !this.isSpaceAt(index - 1)) {
      index--;
    }
    this.line = this.line.slice(0, index) + this.line.slice(this.cursor);
    this.cursor = index;
    this.renderInput();
  }

  cancelLine() {
    this.line = '';
    this.cursor = 0;
    this.historyIndex = this.history.length;
    this.draft = '';
    this.printOutput(['\x1b[90m^C\x1b[0m']);
  }

  clearScreen() {
    this.term.clear();
    this.renderInput();
  }

  historyUp() {
    if (this.history.length === 0) {
      return;
    }
    if (this.historyIndex === this.history.length) {
      this.draft = this.line;
    }
    if (this.historyIndex > 0) {
      this.historyIndex--;
      this.line = this.history[this.historyIndex];
      this.cursor = this.line.length;
      this.renderInput();
    }
  }

  historyDown() {
    if (this.historyIndex < this.history.length) {
      this.historyIndex++;
      this.line = this.historyIndex === this.history.length
        ? this.draft
        : this.history[this.historyIndex];
      this.cursor = this.line.length;
      this.renderInput();
    }
  }

  loadHistory() {
    try {
      const raw = localStorage.getItem(HISTORY_KEY);
      const parsed = raw ? JSON.parse(raw) : [];
      if (Array.isArray(parsed)) {
        return parsed.filter((item) => typeof item === 'string').slice(-MAX_HISTORY);
      }
    } catch (ignored) {
      // localStorage may be unavailable.
    }
    return [];
  }

  saveHistory() {
    try {
      localStorage.setItem(HISTORY_KEY, JSON.stringify(this.history));
    } catch (ignored) {
      // Ignore quota/security errors.
    }
  }

  isSpaceAt(index) {
    const char = this.line[index];
    return char === ' ' || char === '\t';
  }

  prevIndex(text, index) {
    if (index <= 0) {
      return 0;
    }
    const low = text.charCodeAt(index - 1);
    if (low >= 0xDC00 && low <= 0xDFFF && index >= 2) {
      const high = text.charCodeAt(index - 2);
      if (high >= 0xD800 && high <= 0xDBFF) {
        return index - 2;
      }
    }
    return index - 1;
  }

  nextIndex(text, index) {
    if (index >= text.length) {
      return text.length;
    }
    const high = text.charCodeAt(index);
    if (high >= 0xD800 && high <= 0xDBFF && index + 1 < text.length) {
      const low = text.charCodeAt(index + 1);
      if (low >= 0xDC00 && low <= 0xDFFF) {
        return index + 2;
      }
    }
    return index + 1;
  }

  displayWidth(text) {
    let width = 0;
    for (let i = 0; i < text.length;) {
      const codePoint = text.codePointAt(i);
      width += this.codePointWidth(codePoint);
      i += codePoint > 0xFFFF ? 2 : 1;
    }
    return width;
  }

  codePointWidth(codePoint) {
    if (codePoint === 0) {
      return 0;
    }
    if (
      (codePoint >= 0x0300 && codePoint <= 0x036F) ||
      (codePoint >= 0x1AB0 && codePoint <= 0x1AFF) ||
      (codePoint >= 0x1DC0 && codePoint <= 0x1DFF) ||
      (codePoint >= 0x20D0 && codePoint <= 0x20FF) ||
      (codePoint >= 0xFE20 && codePoint <= 0xFE2F) ||
      (codePoint >= 0x200B && codePoint <= 0x200F) ||
      (codePoint >= 0x202A && codePoint <= 0x202E) ||
      (codePoint >= 0x2060 && codePoint <= 0x206F) ||
      codePoint === 0xFEFF
    ) {
      return 0;
    }
    if (
      (codePoint >= 0x1100 && codePoint <= 0x115F) ||
      (codePoint >= 0x2329 && codePoint <= 0x232A) ||
      (codePoint >= 0x2E80 && codePoint <= 0x303E) ||
      (codePoint >= 0x3041 && codePoint <= 0x33FF) ||
      (codePoint >= 0x3400 && codePoint <= 0x4DBF) ||
      (codePoint >= 0x4E00 && codePoint <= 0x9FFF) ||
      (codePoint >= 0xA000 && codePoint <= 0xA4CF) ||
      (codePoint >= 0xA960 && codePoint <= 0xA97F) ||
      (codePoint >= 0xAC00 && codePoint <= 0xD7A3) ||
      (codePoint >= 0xF900 && codePoint <= 0xFAFF) ||
      (codePoint >= 0xFE10 && codePoint <= 0xFE19) ||
      (codePoint >= 0xFE30 && codePoint <= 0xFE6F) ||
      (codePoint >= 0xFF00 && codePoint <= 0xFF60) ||
      (codePoint >= 0xFFE0 && codePoint <= 0xFFE6) ||
      (codePoint >= 0x1F300 && codePoint <= 0x1F64F) ||
      (codePoint >= 0x1F680 && codePoint <= 0x1F6FF) ||
      (codePoint >= 0x1F900 && codePoint <= 0x1F9FF) ||
      (codePoint >= 0x1FA70 && codePoint <= 0x1FAFF) ||
      (codePoint >= 0x20000 && codePoint <= 0x3FFFD)
    ) {
      return 2;
    }
    return 1;
  }

  sanitizeText(text) {
    return String(text)
      .replace(/\x1b\[[0-9;?]*[ -/]*[@-~]/g, '')
      .replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g, '')
      .replace(/[\r\n]+/g, ' ');
  }
}

const ui = new ConsoleUI(terminal);

// Paste is inserted into the single input line instead of being interpreted as
// a burst of key presses. Capture phase so xterm's own paste handler does not
// forward newlines as Enter.
const textarea = terminal.textarea;
if (textarea) {
  textarea.addEventListener('paste', (event) => {
    const text = event.clipboardData ? event.clipboardData.getData('text') : '';
    event.preventDefault();
    event.stopPropagation();
    if (text) {
      ui.insertText(text);
    }
  }, true);
}

terminal.onResize(() => ui.onResize());

let resizeTimer = 0;
const scheduleFit = () => {
  if (resizeTimer) {
    return;
  }
  resizeTimer = setTimeout(() => {
    resizeTimer = 0;
    fit();
  }, 50);
};

if (window.ResizeObserver) {
  new ResizeObserver(scheduleFit).observe(document.getElementById('terminal'));
}
window.addEventListener('resize', scheduleFit);

document.addEventListener('pointerdown', () => terminal.focus(), { passive: true });

let socket = null;
let reconnectDelay = 1000;
let reconnectTimer = 0;
let firstConnect = true;

function connect() {
  const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
  const url = protocol + '//' + location.host + '/ws';

  socket = new WebSocket(url);

  socket.onopen = () => {
    reconnectDelay = 1000;
    ui.setConnected(true, firstConnect);
    firstConnect = false;
  };

  socket.onmessage = (event) => {
    try {
      ui.onFrame(JSON.parse(event.data));
    } catch (ignored) {
      // Ignore malformed frames.
    }
  };

  socket.onclose = () => {
    socket = null;
    ui.setConnected(false);
    scheduleReconnect();
  };

  socket.onerror = () => {
    if (socket) {
      try {
        socket.close();
      } catch (ignored) {
        // Already closed.
      }
    }
  };
}

function scheduleReconnect() {
  if (reconnectTimer) {
    return;
  }
  reconnectTimer = setTimeout(() => {
    reconnectTimer = 0;
    connect();
  }, reconnectDelay);
  reconnectDelay = Math.min(reconnectDelay * 2, 10000);
}

ui.bind(
  (command) => {
    if (socket && socket.readyState === WebSocket.OPEN) {
      socket.send(JSON.stringify({ type: 'command', command }));
    }
  },
  (id, line, cursor) => {
    if (socket && socket.readyState === WebSocket.OPEN) {
      socket.send(JSON.stringify({ type: 'complete', id, line, cursor }));
    }
  }
);

connect();
