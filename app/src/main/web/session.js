const screen = document.querySelector('#display');
const status = document.querySelector('#status');
let nativePort;
let terminal;
let desktop;
let sendTerminal;
let palette;

function setStatus(message, isError = false) {
    status.textContent = message;
    status.classList.toggle('error', isError);
}

function applyPalette(next) {
    palette = next;
    document.documentElement.style.colorScheme = next.dark ? 'dark' : 'light';
    for (const color of ['background', 'surface', 'text', 'danger']) {
        document.documentElement.style.setProperty('--' + color, next[color]);
    }
    if (terminal) terminal.options.theme = terminalTheme();
}

function terminalTheme() {
    return {
        background: palette.surface,
        foreground: palette.text,
        cursor: palette.primary,
        cursorAccent: palette.onPrimary,
        selectionBackground: palette.dark ? '#ffffff55' : '#00000033',
    };
}

function socketUrl(path, token) {
    const url = new URL(path, location.origin);
    url.protocol = 'ws:';
    url.searchParams.set('token', token);
    return url;
}

function startTerminal(connection, token) {
    terminal = new Terminal({
        allowProposedApi: false,
        cursorBlink: true,
        convertEol: false,
        fontFamily: 'monospace',
        fontSize: 13,
        theme: terminalTheme(),
    });
    const fit = new FitAddon.FitAddon();
    terminal.loadAddon(fit);
    terminal.open(screen);
    fit.fit();
    const socket = new WebSocket(socketUrl('/ssh', token));
    let connected = false;
    let reportFailure = false;

    function send(type, data = {}) {
        if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify({ type, ...data }));
    }

    socket.onopen = () => send('connect', {
        ...connection,
        rows: terminal.rows,
        cols: terminal.cols,
    });
    socket.onmessage = (event) => {
        const reply = JSON.parse(event.data);
        switch (reply.type) {
        case 'connected':
            connected = true;
            setStatus('Connected');
            break;
        case 'data':
            terminal.write(reply.data);
            break;
        case 'disconnected':
            connected = false;
            setStatus('Disconnected');
            break;
        case 'error':
            reportFailure = true;
            setStatus(reply.message || 'SSH connection failed', true);
            if (reply.code === 'HOST_KEY_UNTRUSTED') {
                nativePort.postMessage(JSON.stringify({
                    type: 'host-key', fingerprint: reply.fingerprint,
                }));
            }
            break;
        }
    };
    socket.onerror = () => {
        reportFailure = true;
        setStatus('Could not reach the local SSH service', true);
    };
    socket.onclose = () => {
        connected = false;
        if (!reportFailure) setStatus('Disconnected');
    };
    sendTerminal = (data) => {
        if (connected) send('data', { data });
    };
    terminal.onData(sendTerminal);
    terminal.onResize(({ rows, cols }) => {
        if (connected) send('resize', { rows, cols });
    });
    new ResizeObserver(() => fit.fit()).observe(screen);
    window.addEventListener('pagehide', () => socket.close(), { once: true });
    setStatus('Connecting to SSH…');
}

async function startDesktop(connection, token) {
    setStatus('Connecting to VNC…');
    const { default: RFB } = await import('/assets/vendor/novnc/core/rfb.js');
    const url = socketUrl('/vnc', token);
    url.searchParams.set('host', connection.host);
    url.searchParams.set('port', connection.port);
    const credentials = { username: connection.username, password: connection.password };
    desktop = new RFB(screen, url.href, { credentials });
    desktop.scaleViewport = true;
    desktop.addEventListener('connect', () => setStatus('Connected'));
    desktop.addEventListener('credentialsrequired', () => {
        setStatus('The VNC server requires different credentials', true);
    });
    desktop.addEventListener('securityfailure', event =>
        setStatus(event.detail.reason || 'VNC authentication failed', true));
    desktop.addEventListener('disconnect', event => {
        if (event.detail.clean) setStatus('Disconnected');
        else if (!status.classList.contains('error')) setStatus('VNC connection ended', true);
    });
    window.addEventListener('pagehide', () => desktop.disconnect(), { once: true });
}

function routeNative(event) {
    const action = JSON.parse(event.data);
    switch (action.type) {
    case 'palette':
        applyPalette(action.palette);
        break;
    case 'focus':
        terminal?.focus();
        break;
    case 'ssh-input':
        sendTerminal?.(action.data);
        break;
    case 'cad':
        desktop?.sendCtrlAltDel();
        break;
    case 'vnc-text':
        if (!desktop) break;
        for (const character of action.data) {
            const point = character.codePointAt(0);
            const keysym = point === 10 ? 0xff0d : point <= 0xff ? point : 0x01000000 | point;
            desktop.sendKey(keysym, null);
        }
        break;
    }
}

window.addEventListener('message', (event) => {
    if (nativePort || event.ports.length !== 1) return;
    const open = JSON.parse(event.data);
    if (open.type !== 'open' || !['ssh', 'vnc'].includes(open.mode)) return;
    nativePort = event.ports[0];
    nativePort.onmessage = routeNative;
    document.body.dataset.mode = open.mode;
    applyPalette(open.palette);
    if (open.mode === 'ssh') {
        startTerminal(open.connection, open.token);
    } else {
        startDesktop(open.connection, open.token).catch(() => setStatus('Could not start VNC', true));
    }
});
