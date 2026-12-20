'use strict';
const params = new URLSearchParams(location.search);
const master = params.get('master');
const source = params.get('source');
const form = document.querySelector('form');
const submit = form.querySelector('button');
const statusBox = document.querySelector('#status');
const key = document.querySelector('#key');
const token = document.querySelector('#token');
const mode = document.querySelector('#mode');
let confirmation = null;

document.querySelector('#source').textContent = source
    ? 'Copy enabled features from bot #' + source
    : 'Use the default features.';
submit.disabled = location.protocol !== 'https:' || (source !== null && !/^[1-9][0-9]{0,18}$/.test(source));

form.oninput = () => {
    confirmation = null;
    submit.textContent = 'Register bot';
    statusBox.textContent = '';
};

function link(text, path) {
    const anchor = document.createElement('a');
    anchor.textContent = text;
    anchor.href = 'https://t.me/' + path;
    statusBox.append(anchor);
}

form.onsubmit = async event => {
    event.preventDefault();
    if (submit.disabled) return;
    submit.disabled = true;
    const payload = {token: token.value.trim(), updateMode: mode.value,
        sourceBotId: source, confirmWebhookTakeover: confirmation};
    const authorization = 'Bearer ' + key.value.trim();
    confirmation = null;
    statusBox.textContent = 'Checking with Telegram…';
    try {
        const response = await fetch('/api/bots/registrations', {
            method: 'POST', redirect: 'error', credentials: 'omit',
            headers: {'Content-Type': 'application/json', Authorization: authorization},
            body: JSON.stringify(payload)
        });
        const result = await response.json();
        if (response.ok) {
            form.reset();
            form.hidden = true;
            statusBox.textContent = result.displayName + ' · ' + result.status;
            link('Open @' + result.username, result.username);
            if (/^[A-Za-z0-9_]{1,32}$/.test(master || '')) {
                link('Return to My Bots', master + '?start=result_' + result.botId);
            }
        } else if (result.error === 'WEBHOOK_CONFIRMATION_REQUIRED') {
            confirmation = result.fingerprint;
            statusBox.textContent = 'Another webhook is configured. Taking over stops delivery to it. Confirm only if you control the existing integration and want to replace it.';
            submit.textContent = 'Confirm webhook takeover';
        } else {
            submit.textContent = 'Register bot';
            statusBox.textContent = 'Registration failed. ' + (result.error || 'Check the details and retry.');
        }
    } catch {
        statusBox.textContent = 'Could not verify the result. Check My Bots before retrying.';
        submit.textContent = 'Register bot';
    } finally {
        submit.disabled = false;
    }
};
