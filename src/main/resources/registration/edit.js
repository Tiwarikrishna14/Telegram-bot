'use strict';
const id = new URLSearchParams(location.search).get('id');
const el = name => document.getElementById(name);
const main = document.querySelector('main');
const field = el('field');
const controls = el('controls');
const key = el('key');
const statusBox = el('status');
const save = el('save');
let bot;
let busy = false;

function commands(list) {
    return list.map(c => c.command + ' ' + c.description).join('\n');
}

function render(data) {
    bot = data;
    main.hidden = false;
    el('title').textContent = '@' + bot.username + ' · ' + bot.status;
    const search = bot.groupSearch;
    el('summary').textContent = [
        'Telegram · ' + bot.displayName,
        'Description — ' + (bot.description ?? 'Not recorded'),
        'Short description — ' + (bot.shortDescription ?? 'Not recorded'),
        'Commands' + (bot.automatic ? ' (automatic)' : ''), commands(bot.commands) || 'None',
        '', 'Platform · ' + bot.mode, 'Welcome — ' + (bot.welcome || 'Default'),
        'Language — ' + (bot.language || 'en'), 'Keyboard — ' + (bot.oneTime ? 'One-time' : 'Persistent'),
        'Typing indicator — ' + (bot.showTyping ? 'On' : 'Off'),
        ...(search ? ['Search defaults — ' + search.defaultScope + ', ' + search.pageSize + ' per page, flagged chats ' + (search.hideFlagged ? 'hidden' : 'shown')] : []),
        ...bot.features.map(f => f.name + ' — ' + (!f.enabled ? 'off' : f.showKeyboard ? 'on with keyboard' : 'on without keyboard'))
    ].join('\n');
}

function choose() {
    const action = field.value;
    controls.replaceChildren();
    save.disabled = busy;
    let hint = '';
    function add(tag) {
        const input = document.createElement(tag);
        controls.append(input);
        input.autocomplete = 'off';
        input.setAttribute('aria-label', field.selectedOptions[0].textContent);
        return input;
    }
    function select(options, current) {
        const menu = add('select');
        for (const [value, label] of options) menu.add(new Option(label, value));
        if (current) menu.value = current;
        if (!options.length) {
            hint = 'No eligible options available.';
            save.disabled = true;
        }
        return menu;
    }
    const text = {
        NAME: [bot.displayName, 64, 'The Telegram username stays unchanged.'],
        DESCRIPTION: [bot.description, 512, 'Leave blank to clear the Telegram description.'],
        SHORT_DESCRIPTION: [bot.shortDescription, 120, 'Leave blank to clear the short description.'],
        WELCOME: [bot.welcome, 3000, 'Leave blank for the default greeting.'],
        LANGUAGE: [bot.language || 'en', 2, 'Two-letter ISO code. Keyboard prompts support en, de, es, fr and hi. Other languages use English prompts.'],
        COMMANDS: [bot.automatic ? '' : commands(bot.commands), 30000,
            'Enter one command and description per line. Clear to restore automatic commands. Enabled commands — ' +
            bot.availableCommands.map(c => c.command).join(', ')]
    };
    if (text[action]) {
        const [value, limit, note] = text[action];
        const input = add(limit > 64 ? 'textarea' : 'input');
        input.rows = 5;
        input.value = value ?? '';
        input.maxLength = limit;
        hint = note;
    } else if (action === 'MODE') {
        select([['WEBHOOK','Webhook'],['LONG_POLLING','Long polling']], bot.mode);
        hint = 'Active bots reconnect immediately. Stopped bots stay stopped.';
    } else if (action === 'TOKEN') {
        add('input').type = 'password';
        hint = 'Enter the replacement BotFather token for this bot. It will be verified before saving.';
    } else if (action === 'TYPING') {
        select([['OFF', 'Off'], ['ON', 'On']], bot.showTyping ? 'ON' : 'OFF');
        hint = 'Show “typing…” in Telegram while the bot prepares a reply.';
    } else if (action === 'KEYBOARD') {
        select([['persistent','Persistent'],['once','One-time']], bot.oneTime ? 'once' : 'persistent');
    } else if (action === 'SEARCH_DEFAULT' || action === 'COPY_SEARCH_SETTINGS') {
        if (!bot.groupSearch) {
            hint = 'Start the bot and enable Group Search to edit its defaults.';
            save.disabled = true;
        } else if (action === 'COPY_SEARCH_SETTINGS') {
            hint = 'Choose an active bot you own with Group Search enabled. Assignments and keyboards stay unchanged.';
            select(bot.sources.map(s => [s.id, '@' + s.username]));
        } else {
            hint = 'Change one default for new searches or reset all three. Saved chats stay unchanged.';
            const menu = select([
                ['', 'Choose a change'], ['ALL', 'All public chats'], ['GROUPS', 'Groups only'],
                ['CHANNELS', 'Channels only'], ['3', '3 per page'], ['5', '5 per page'], ['10', '10 per page'],
                ['HIDE', 'Hide scam or fake chats'], ['SHOW', 'Show flagged chats'], ['RESET', 'Reset search defaults']
            ]);
            save.disabled = true;
            menu.onchange = () => { save.disabled = busy || !menu.value; };
        }
    } else if (action === 'DEFAULTS') {
        hint = 'Restore platform feature assignments, keyboard visibility and Group Search defaults.';
    } else if (action.startsWith('COPY')) {
        hint = 'Choose another active bot you own. Copying a feature includes its keyboard visibility and any Group Search defaults that apply.';
        const source = select(bot.sources.map(s => [s.id, '@' + s.username]));
        if (action === 'COPY_SELECTED' && source.value) {
            const choices = add('div');
            source.onchange = async () => {
                const selected = source.value;
                save.disabled = true;
                choices.textContent = 'Loading enabled features…';
                try {
                    const result = await fetchBot(selected);
                    if (!source.isConnected || source.value !== selected) return;
                    if (!result.ok) throw new Error();
                    const enabled = result.data.features.filter(f => f.enabled);
                    choices.textContent = enabled.length ? '' : 'This bot has no enabled features.';
                    for (const feature of enabled) {
                        const label = document.createElement('label');
                        const check = document.createElement('input');
                        check.type = 'checkbox';
                        check.value = feature.code;
                        label.append(check, feature.name, document.createElement('br'));
                        choices.append(label);
                    }
                    choices.onchange = () => { save.disabled = !choices.querySelector('input:checked'); };
                } catch {
                    if (source.value === selected) choices.textContent = 'Unable to load features. Choose the source again.';
                }
            };
            source.onchange();
            hint += ' Only checked features will be replaced.';
        }
    } else {
        select(bot.features.filter(f => f.enabled !== (action === 'ENABLE')).map(f => [f.code, f.name]));
    }
    if (bot.status !== 'ACTIVE' && ['ENABLE','DISABLE','SHOW_KEYBOARD','HIDE_KEYBOARD','COPY_ALL','COPY_SELECTED','DEFAULTS'].includes(action)) {
        save.disabled = true;
        hint = 'Start this bot to edit features.';
    }
    el('hint').textContent = hint;
}

async function fetchBot(botId, payload) {
    const response = await fetch('/api/bots/registrations/' + botId, {
        method: payload ? 'POST' : 'GET', redirect: 'error', credentials: 'omit',
        headers: {'Content-Type':'application/json', Authorization:'Bearer ' + key.value.trim()},
        body: JSON.stringify(payload)
    });
    return {ok: response.ok, data: await response.json()};
}

async function request(payload) {
    busy = true;
    save.disabled = field.disabled = key.disabled = el('load').disabled = true;
    statusBox.textContent = 'Working…';
    try {
        const {ok, data} = await fetchBot(id, payload);
        if (ok) {
            render(data);
            statusBox.textContent = payload ? 'Change saved.' : 'Settings loaded.';
        } else if (data.error === 'WEBHOOK_CONFIRMATION_REQUIRED' && payload) {
            if (confirm('Replace or remove the existing Telegram webhook? This can disconnect another application.')) {
                return await request({...payload, confirmWebhookTakeover:data.fingerprint});
            }
            statusBox.textContent = 'Cancelled.';
        } else if (data.error === 'SAVED_LOCALLY_SYNC_FAILED') {
            main.hidden = true;
            bot = null;
            statusBox.textContent = 'Saved locally. Synchronization failed and the bot may be offline. Reload and retry the setting. For feature changes, restart the bot to refresh commands.';
        } else {
            statusBox.textContent = data.error || 'Request failed.';
        }
    } catch {
        main.hidden = true;
        bot = null;
        statusBox.textContent = 'Could not verify the result. Reload settings before retrying.';
    } finally {
        busy = false;
        field.disabled = key.disabled = el('load').disabled = false;
        if (bot) choose();
    }
}
field.onchange = choose;
key.oninput = () => { main.hidden = true; bot = null; controls.replaceChildren(); };
el('load').disabled = location.protocol !== 'https:' || !/^[1-9][0-9]{0,18}$/.test(id);
el('load').onclick = () => request();
save.onclick = () => {
    const action = field.value;
    const value = controls.firstElementChild?.value;
    const payload = {field:action, value};
    if (action === 'SEARCH_DEFAULT' && value === 'RESET' && !confirm('Reset the three search defaults for @' + bot.username + '?')) return;
    if (action === 'COPY_SEARCH_SETTINGS') {
        if (!confirm('Replace only the search defaults for @' + bot.username + '?')) return;
        payload.source = value;
        payload.confirmed = true;
    } else if (action.startsWith('COPY') || action === 'DEFAULTS') {
        if (!confirm('Replace ' + (action === 'COPY_SELECTED' ? 'selected' : 'all') + ' feature settings on @' + bot.username + '?')) return;
        payload.confirmed = true;
        payload.source = value;
        if (action === 'COPY_SELECTED') payload.selected = [...controls.querySelectorAll('input:checked')].map(c => c.value);
    }
    if (action === 'TOKEN') {
        controls.firstElementChild.value = '';
        if (!confirm('Replace the saved token for @' + bot.username + '?')) return;
        payload.confirmed = true;
    }
    request(payload);
};
