// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.remote

import android.content.Context
import androidx.annotation.StringRes
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.Protocol
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.months
import com.nubusoft.replayer.ui.countForm
import com.nubusoft.replayer.ui.isTv
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone page served at "/", in the app's language (standard F19): its texts are the app's own. No settings in the markup, only in the API responses. The key comes from the
 * URL fragment (never sent to the server by the browser) and is attached as a Bearer header on every request.
 */
object RemotePage {
    /** What the page may do (standard F12b): run its own script and style, held to their hashes, ask this server and show the pictures that came with its answer. */
    fun policy(page: String): String {
        fun hash(tag: String) = java.security.MessageDigest.getInstance("SHA-256").digest(page.substringAfter("<$tag>").substringBefore("</$tag>").toByteArray())
            .let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
        return "default-src 'none'; script-src 'sha256-${hash("script")}'; style-src 'sha256-${hash("style")}'; connect-src 'self'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
    }

    /** [words]: the app's texts in [language]. */
    fun html(words: Context, language: String): String {
        /** A text as a JavaScript string. */
        fun js(@StringRes id: Int): String = JSONObject.quote(words.getString(id))
        /** A text with a count, for the page's `count`: its form for 1 and the other. */
        fun counted(@StringRes id: Int): String = "[${js(countForm(id, 1))}, ${js(countForm(id, 0))}]"
        /** A text in the markup. */
        fun text(@StringRes id: Int): String = words.getString(id).replace("&", "&amp;").replace("<", "&lt;")
        return """
        <!DOCTYPE html>
        <html lang="$language">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Replayer</title>
        <style>
          /* The app's theme: the values come with the settings (PageTheme.kt); these are the default one's. */
          :root { --bg: #0b0c0e; --surface: #17191c; --field: #22252a; --line: #30343a; --text: #ffffff; --accent-fill: #6d5df6; --on-accent: #ffffff;
                  --accent-text: #b8b0fa; --error: #ff5c5c; --ok: #7ee787; --scheme: dark; --r-card: 12px; --r-field: 8px; --r-button: 999px; --font: system-ui, sans-serif;
                  --soft: color-mix(in srgb, var(--text) 70%, transparent); color-scheme: var(--scheme); accent-color: var(--accent-fill); }
          body { font-family: var(--font); background: var(--bg); color: var(--text); margin: 0; padding: 24px 16px 64px; }
          h1 { font-size: 20px; margin: 0 0 4px; }
          h2 { font-size: 15px; margin: 24px 0 8px; color: var(--soft); text-transform: uppercase; letter-spacing: .04em; }
          p.hint { color: var(--soft); font-size: 13px; margin: 0 0 12px; }
          /* The card's notice follows its buttons, which have space above them only. */
          #trakt { margin-bottom: 12px; }
          label { display: block; font-size: 13px; margin: 10px 0 4px; }
          input, textarea { font-family: inherit; width: 100%; box-sizing: border-box; background: var(--field); border: 1px solid var(--line); color: var(--text);
                  border-radius: var(--r-field); padding: 10px 12px; font-size: 15px; }
          button { background: var(--accent-fill); color: var(--on-accent); font-family: inherit; border: none; border-radius: var(--r-button); padding: 10px 16px;
                   font-size: 15px; margin-top: 12px; }
          a.button { display: inline-block; background: var(--accent-fill); color: var(--on-accent); border-radius: var(--r-button); padding: 10px 16px;
                     font-size: 15px; margin-top: 12px; text-decoration: none; }
          button.secondary { background: transparent; border: 1px solid var(--line); color: var(--text); margin-left: 8px; }
          .order { display: flex; align-items: center; margin-bottom: 8px; font-size: 15px; }
          .order span { flex: 1; }
          .order button { margin-top: 0; }
          button.back { background: transparent; color: var(--accent-text); padding: 8px 0; margin: 8px 0; }
          .list { background: var(--surface); border: 1px solid var(--line); border-radius: var(--r-card); overflow: hidden; margin-top: 16px; }
          button.row { display: flex; justify-content: space-between; width: 100%; background: transparent; color: var(--text);
                       border-radius: 0; padding: 16px; margin: 0; font-size: 16px; text-align: left; }
          button.row + button.row { border-top: 1px solid var(--line); }
          .card { background: var(--surface); border: 1px solid var(--line); border-radius: var(--r-card); padding: 16px; margin-bottom: 16px; }
          .addon { display: flex; gap: 12px; align-items: center; margin-top: 16px; }
          .addon img, .addon i { width: 40px; height: 40px; flex: none; object-fit: contain; }
          .addon i { background: var(--soft); mask: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M20.5 11H19V7c0-1.1-.9-2-2-2h-4V3.5C13 2.12 11.88 1 10.5 1S8 2.12 8 3.5V5H4c-1.1 0-1.99.9-1.99 2v3.8H3.5c1.49 0 2.7 1.21 2.7 2.7s-1.21 2.7-2.7 2.7H2V20c0 1.1.9 2 2 2h3.8v-1.5c0-1.49 1.21-2.7 2.7-2.7 1.49 0 2.7 1.21 2.7 2.7V22H17c1.1 0 2-.9 2-2v-4h1.5c1.38 0 2.5-1.12 2.5-2.5S21.88 11 20.5 11z'/%3E%3C/svg%3E"); }
          .addon p { margin: 0; }
          p.code { color: var(--accent-text); font-size: 28px; font-weight: 700; margin: 8px 0; }
          .saved { color: var(--ok); font-size: 13px; }
          .error { color: var(--error); font-size: 13px; }
          #status { position: sticky; top: 0; background: var(--bg); margin: 0; }
          #status:not(:empty) { padding: 8px 0; }
          p:empty { margin: 0; }
          select { font-family: inherit; width: 100%; box-sizing: border-box; background: var(--field); border: 1px solid var(--line); color: var(--text);
                   border-radius: var(--r-field); padding: 10px 12px; font-size: 15px; }
          label.check { display: flex; gap: 8px; align-items: center; font-size: 15px; }
          label.check input { width: auto; }
          dialog { box-sizing: border-box; max-width: 560px; background: var(--surface); color: var(--text); border: 1px solid var(--line); border-radius: var(--r-card); }
          dialog::backdrop { background: rgb(0 0 0 / 60%); }
          pre { white-space: pre-wrap; overflow-wrap: anywhere; }
        </style>
        </head>
        <body>
        <h1>Replayer</h1>
        <p class="hint">${text(R.string.phone_only_while)}</p>
        <p id="status"></p>
        <div id="root">${text(R.string.phone_loading)}</div>
        <script>
        const key = location.hash.slice(1);
        const fill = (text, ...values) => text.replace(/%([1-9])\${'$'}[sd]/g, (_, n) => values[n - 1]);
        const count = ([one, other], n) => fill(n === 1 ? one : other, n);
        // What a service said about a key, in words. saving: it was a new one.
        const verdict = ({service, result}, saving) => fill({
          OK: ${js(R.string.service_ok)},
          NOT_PREMIUM: ${js(R.string.service_not_premium)},
          REFUSED: saving ? ${js(R.string.service_refused_unsaved)} : ${js(R.string.service_refused)},
          UNKNOWN: saving ? ${js(R.string.service_unknown_saved)} : ${js(R.string.service_unknown)},
        }[result], service);
        // Too big, it would be cut off while on its way, and look like a lost connection.
        const MAX_BODY = 128 * 1024;
        // What the page itself says went wrong. Any other error's message is the browser's: never shown.
        class Said extends Error {}
        const reason = e => e instanceof Said ? e.message : ${js(R.string.remote_error_internal)};
        const api = async (method, body) => {
          const text = body && JSON.stringify(body);
          if (text && new Blob([text]).size > MAX_BODY) throw new Said(${js(R.string.remote_error_size)});
          return ask(method, text);
        };
        const ask = (method, body) => fetch('/api/settings', {
          method, headers: {'Authorization': 'Bearer ' + key, 'Content-Type': 'application/json; charset=utf-8'},
          body,
        }).catch(() => { throw new Said(${js(R.string.phone_unreachable)}); }).then(async r => {
          if (!r.ok) {
            const answer = await r.json().catch(() => ({}));
            throw new Said((answer.checked || []).map(c => verdict(c, true)).join(' ') || answer.error ||
              ({401: ${js(R.string.phone_scan_again)}, 403: ${js(R.string.remote_over)}}[r.status] || (r.status < 500 ? ${js(R.string.remote_error_rejected)} : ${js(R.string.remote_error_internal)})));
          }
          return r.json();
        });

        function el(tag, props, ...children) {
          const e = document.createElement(tag);
          Object.assign(e, props);
          children.forEach(c => e.append(c));
          return e;
        }

        const select = (options, value, onchange) => {
          const e = el('select', {onchange: () => onchange(e.value)});
          options.forEach(([v, label]) => e.append(el('option', {value: v, selected: String(v) === String(value)}, label)));
          // One that isn't among them (a limit as a percentage) shows as none.
          if (!options.some(([v]) => String(v) === String(value))) e.selectedIndex = -1;
          return e;
        };
        const check = (text, checked, onchange) => {
          const box = el('input', {type: 'checkbox', checked, onchange: () => onchange(box.checked)});
          return el('label', {className: 'check'}, box, text);
        };
        const question = (title, body, accept, onaccept) => {
          const dialog = el('dialog', {onclose: () => dialog.remove()}, el('strong', {}, title), body,
            el('button', {onclick: () => { dialog.close(); onaccept(); }}, accept),
            el('button', {className: 'secondary', autofocus: true, onclick: () => dialog.close()}, ${js(R.string.cancel)}));
          document.body.append(dialog);
          dialog.showModal();
        };
        // A setting's name with what it does, above its choices.
        const about = (name, help) => [el('label', {}, name), el('p', {className: 'hint'}, help)];
        // Audio and subtitles by preference: one row each to move or remove, and a form for a new one.
        const newCombo = {audio: 'original', onlyOriginal: false, subtitles: ''};
        const combos = (choices, list, onchange) => {
          const audios = [['original', ${js(R.string.combo_original)}], ...choices], subs = [['', ${js(R.string.combo_no_subtitles)}], ...choices];
          const named = (options, code) => (options.find(([c]) => c === code) || [code, code])[1];
          const swap = i => { const l = list.slice(); [l[i - 1], l[i]] = [l[i], l[i - 1]]; onchange(l); };
          const button = (text, label, onclick) => el('button', {className: 'secondary', ariaLabel: label, onclick}, text);
          const only = check(${js(R.string.combo_only_original)}, newCombo.onlyOriginal, v => { newCombo.onlyOriginal = v; });
          const showOnly = () => { only.style.display = newCombo.audio === 'original' ? 'none' : ''; };
          showOnly();
          return el('div', {}, ...list.map((c, i) => {
            const name = named(audios, c.audio) + (c.onlyOriginal ? ' (' + ${js(R.string.combo_only_original_short)} + ')' : '') + ' · ' +
              (c.subtitles ? ${js(R.string.subtitles)} + ': ' : '') + named(subs, c.subtitles);
            return el('div', {className: 'order'}, el('span', {}, (i + 1) + '. ' + name),
              i > 0 ? button('↑', ${js(R.string.combo_move_up)} + ' ' + name, () => swap(i)) : '',
              i < list.length - 1 ? button('↓', ${js(R.string.combo_move_down)} + ' ' + name, () => swap(i + 1)) : '',
              button(${js(R.string.remove)}, ${js(R.string.remove)} + ' ' + name, () => onchange(list.filter(x => x !== c))));
          }),
            el('label', {}, ${js(R.string.combo_new)} + ': ' + ${js(R.string.combo_audio)}),
            select(audios, newCombo.audio, v => { newCombo.audio = v; showOnly(); }), only,
            el('label', {}, ${js(R.string.combo_new)} + ': ' + ${js(R.string.subtitles)}),
            select(subs, newCombo.subtitles, v => { newCombo.subtitles = v; }),
            el('button', {onclick: () => {
              const c = {...newCombo, onlyOriginal: newCombo.onlyOriginal && newCombo.audio !== 'original'};
              if (!list.some(x => x.audio === c.audio && x.onlyOriginal === c.onlyOriginal && x.subtitles === c.subtitles)) onchange([...list, c]);
            }}, ${js(R.string.combo_add)}));
        };
        const card = (title, hint, ...children) =>
          el('div', {className: 'card'}, el('h2', {}, title), hint ? el('p', {className: 'hint'}, hint) : '', ...children);
        const NOTICE = ${js(R.string.catalog_notice)};
        const COLOURS = {white: ${js(R.string.colour_white)}, yellow: ${js(R.string.colour_yellow)}, cyan: ${js(R.string.colour_cyan)}, green: ${js(R.string.colour_green)}, magenta: ${js(R.string.colour_magenta)}, red: ${js(R.string.colour_red)}, blue: ${js(R.string.colour_blue)}, black: ${js(R.string.colour_black)}};
        const OPENINGS = {random: ${js(R.string.opening_random)}, soft: ${js(R.string.opening_soft)}, cinema: ${js(R.string.opening_cinema)}, horizon: ${js(R.string.opening_horizon)}, heartbeat: ${js(R.string.opening_heartbeat)}, neon: ${js(R.string.opening_neon)}, wood: ${js(R.string.opening_wood)}, titan: ${js(R.string.opening_titan)}, silent: ${js(R.string.opening_silent)}};
        const FONTS = {default: ${js(R.string.font_default)}, condensed: ${js(R.string.font_condensed)}, serif: ${js(R.string.font_serif)}, mono: ${js(R.string.font_mono)}, casual: ${js(R.string.font_casual)}};
        // What has been typed and not saved yet, by field: the page is rebuilt after every save, and this survives it.
        const drafts = {};
        const input = (id, value, props) => {
          const number = props.type === 'number';
          // As on the TV (cleanText). Not the browser's own number field: it hides from the page what isn't a number.
          const e = el('input', {id, value: id in drafts ? drafts[id] : value, ...props, maxLength: 2048, ...(number ? {type: 'text', inputMode: 'numeric'} : {})});
          e.oninput = () => {
            if (number) e.value = e.value.replace(/[^0-9]/g, '');
            drafts[id] = e.value;
          };
          return e;
        };
        let poll = null, last = null;
        // The form that adds an addon: null while it is closed, and empty until its kind is chosen.
        let addonForm = null;
        // A folder's place is written as in an address, with %, : and / of its names as %XX.
        const shownPath = path => path.split('/').map(p => { try { return decodeURIComponent(p); } catch (_) { return p; } }).join(' / ');
        const typedPath = text => text.trim().split('/').filter(p => p).map(p => p.replace(/%/g, '%25').replace(/:/g, '%3A')).join('/');
        const placeOf = f => (last.network.find(s => s.id === f.server) || {name: ''}).name + (f.path && ' / ' + shownPath(f.path));
        // A new folder: a server and the path typed.
        const folderServer = {};
        const folderForm = (id, button, onadd) => {
          const server = () => last.network.some(s => s.id === folderServer[id]) ? folderServer[id] : last.network[0].id;
          const path = input(id, '', {autocomplete: 'off', autocapitalize: 'none'});
          return [el('label', {}, ${js(R.string.network_servers)}), select(last.network.map(s => [s.id, s.name]), server(), v => { folderServer[id] = v; }),
            el('label', {htmlFor: id}, ${js(R.string.network_folder_path)}), path, el('p', {className: 'hint'}, ${js(R.string.network_folder_path_help)}),
            el('button', {onclick: () => { onadd({server: server(), path: typedPath(path.value)}, [id]); }}, button)];
        };
        // A stored day (YYYY-MM-DD) as it is read: in the app's language, not the browser's (B485d).
        const MONTHS = ${JSONArray(months(language))};
        const dayText = stored => {
          const [year, month, day] = stored.split('-').map(Number);
          const ago = days => { const d = new Date(); d.setDate(d.getDate() - days); return d.getFullYear() === year && d.getMonth() + 1 === month && d.getDate() === day; };
          if (ago(0)) return ${js(R.string.date_today)};
          if (ago(1)) return ${js(R.string.date_yesterday)};
          return ${if (language == "es") "day + ' ' + MONTHS[month - 1] + ' ' + year" else "MONTHS[month - 1] + ' ' + day + ', ' + year"};
        };
        // A stored moment (ISO 8601): of today only the time, as this device writes it (B996).
        const momentText = stored => {
          const d = new Date(stored), time = d.toLocaleTimeString([], {hour: 'numeric', minute: '2-digit'});
          return d.toDateString() === new Date().toDateString() ? time : dayText([d.getFullYear(), d.getMonth() + 1, d.getDate()].join('-')) + ', ' + time;
        };
        const ownLibrary = () => last.networkLibrary.map(({id, server, path, mode, headers}) => ({id, server, path, mode, headers}));
        function libraryFolder(f) {
          const change = values => save({networkLibrary: ownLibrary().map(x => x.id === f.id ? {...x, ...values} : x)});
          const r = f.result;
          const said = f.exploring !== undefined ? count(${counted(R.string.network_library_exploring)}, f.exploring) : !r ? '' : r.reason ? r.message :
            fill(${js(R.string.network_library_result)}, count(${counted(R.string.collection_titles)}, r.titles), count(${counted(R.string.network_library_left_out)}, r.leftOut) + (r.unread ? ' · ' + count(${counted(R.string.network_library_unread)}, r.unread) : ''), dayText(r.day));
          const names = el('textarea', {readOnly: true, rows: 8, value: f.unmatched.join('\n'), onfocus: () => names.select()});
          return el('div', {}, el('label', {}, placeOf(f)), el('p', {className: r && r.reason && f.exploring === undefined ? 'error' : 'hint'}, said),
            select([['manual', ${js(R.string.network_library_manual)}], ['catalog', ${js(R.string.network_library_auto)}]], f.mode, v => change({mode: v})),
            check(${js(R.string.network_library_headers)}, f.headers, v => change({headers: v})),
            f.unmatched.length ? el('details', {}, el('summary', {}, ${js(R.string.network_library_unmatched)}), names) : '',
            f.exploring === undefined ? el('button', {onclick: () => save({explore: f.id})}, ${js(R.string.network_library_explore)})
              : el('button', {className: 'secondary', onclick: () => save({cancelExplore: f.id})}, ${js(R.string.cancel)}),
            el('button', {className: 'secondary', onclick: () => question(fill(${js(R.string.network_remove_title)}, placeOf(f).split(' / ').pop()),
              el('p', {}, ${js(R.string.network_library_remove_body)}), ${js(R.string.remove)}, () => save({networkLibrary: ownLibrary().filter(x => x.id !== f.id)}))}, ${js(R.string.remove)}));
        }
        // While a folder is explored only what is said of it changes. again: what has just been asked for may not have begun.
        let libraryPoll = null;
        function showLibrary(folders, again) {
          clearTimeout(libraryPoll);
          const box = document.getElementById('library');
          if (!box) return; // another section is open
          last.networkLibrary = folders;
          folders.forEach((f, i) => {
            const now = JSON.stringify(f), old = box.children[i];
            if (old && old.dataset.shown === now) return;
            const e = libraryFolder(f);
            e.dataset.shown = now;
            if (old) old.replaceWith(e); else box.append(e);
          });
          while (box.children.length > folders.length) box.lastChild.remove();
          if (again && folders.length || folders.some(f => f.exploring !== undefined))
            libraryPoll = setTimeout(() => api('GET').then(d => showLibrary(d.networkLibrary)).catch(() => showLibrary(last.networkLibrary)), 3000);
        }
        // Trakt by itself (B993 to B996): only this card changes while it waits for the person or syncs.
        const PROBLEMS = {network: ${js(R.string.trakt_problem_network)}, response: ${js(R.string.trakt_problem_response)}, rate: ${js(R.string.trakt_problem_rate)}, full: ${js(R.string.trakt_problem_full)}, lost: ${js(R.string.trakt_problem_lost)}, refused: ${js(R.string.trakt_problem_refused)}, denied: ${js(R.string.trakt_problem_denied)}, expired: ${js(R.string.trakt_problem_expired)}, not_revoked: ${js(R.string.trakt_problem_not_revoked)}};
        const traktState = t => {
          const act = action => () => save({trakt: {action}});
          const button = (text, onclick, secondary, disabled) => el('button', {className: secondary ? 'secondary' : '', onclick, disabled: !!disabled}, text);
          const hint = text => el('p', {className: 'hint'}, text);
          const cancel = button(${js(R.string.cancel)}, act('cancel'), true);
          const problem = t.problem ? [el('p', {className: t.problem === 'full' ? 'hint' : 'error'}, PROBLEMS[t.problem])] : [];
          switch (t.state) {
            case 'starting': return [hint(${js(R.string.trakt_starting)}), cancel];
            case 'code': return [el('p', {}, fill(${js(R.string.trakt_code_help)}, t.url)), el('p', {className: 'code'}, t.code),
              // A link, not a window opened by script, which may take the place of this page, and the code with it.
              el('a', {className: 'button', href: t.url, target: '_blank', rel: 'noopener noreferrer'}, ${js(R.string.trakt_open)}), cancel];
            case 'choose': return [el('p', {}, ${js(R.string.trakt_choose)}),
              button(${js(R.string.trakt_merge)}, act('merge')), hint(${js(R.string.trakt_merge_help)}),
              button(${js(R.string.trakt_discard)}, () => question(${js(R.string.trakt_discard)}, el('p', {}, ${js(R.string.trakt_discard_warning)}), ${js(R.string.trakt_discard_confirm)}, act('discard')), true), hint(${js(R.string.trakt_discard_help)}),
              button(${js(R.string.trakt_unlink)}, act('unlink'), true), hint(${js(R.string.trakt_unlink_help)})];
            case 'linked': return [el('p', {}, t.first ? ${js(R.string.trakt_first_sync)} : t.busy ? ${js(R.string.trakt_syncing)} : ${js(R.string.trakt_linked)}),
              hint(t.synced ? fill(${js(R.string.trakt_last_sync)}, momentText(t.synced)) : ${js(R.string.trakt_never_synced)}), ...problem,
              button(${js(R.string.trakt_sync_now)}, act('sync'), false, t.busy), button(${js(R.string.trakt_unlink)}, act('unlink'), true), hint(${js(R.string.trakt_unlink_help)})];
            default: return [...problem, button(${js(R.string.trakt_link)}, act('link'))];
          }
        };
        let traktPoll = null;
        function showTrakt(t) {
          clearTimeout(traktPoll);
          const box = document.getElementById('trakt');
          if (!t || !box) return; // another section is open, or there is no Trakt
          last.trakt = t;
          const now = JSON.stringify(t);
          if (box.dataset.shown !== now) { box.dataset.shown = now; box.replaceChildren(...traktState(t)); }
          if (t.busy || t.state === 'starting' || t.state === 'code')
            traktPoll = setTimeout(() => api('GET').then(d => showTrakt(d.trakt)).catch(() => showTrakt(last.trakt)), 3000);
        }
        // The section open, or null for the list of them.
        let section = history.state && history.state.section;
        function show(name) {
          section = name;
          if (!last) return;
          document.getElementById('status').textContent = '';
          render(last);
          scrollTo(0, 0);
        }
        addEventListener('popstate', e => show(e.state && e.state.section));

        // While the TV syncs the catalog only this card changes, so nobody is interrupted while typing.
        function showSync(catalog) {
          clearTimeout(poll);
          last.catalog = catalog;
          const again = () => { poll = setTimeout(() => api('GET').then(d => showSync(d.catalog)).catch(again), 3000); };
          if (catalog.syncing) again();
          const adding = document.getElementById('add-provider');
          if (adding) adding.disabled = catalog.syncing && addonForm === 'nebula';
          // Only there once a Nebula provider is, and the update only while it is on.
          const refresh = document.getElementById('refresh'), remove = document.getElementById('remove-nebula');
          if (remove) remove.disabled = catalog.syncing;
          if (refresh) {
            refresh.disabled = catalog.syncing;
            refresh.textContent = catalog.syncing ? ${js(R.string.catalog_updating)} : ${js(R.string.catalog_update)};
          }
          const updated = catalog.updated, when = document.getElementById('catalog-updated');
          if (when) when.textContent = !updated ? '' : updated.titles === undefined ? fill(${js(R.string.catalog_updated_on)}, dayText(updated.day)) :
            fill(${js(R.string.catalog_updated_titles)}, dayText(updated.day), count(${counted(R.string.collection_titles)}, updated.titles));
          const failure = catalog.failure, why = document.getElementById('sync-error');
          if (why) { why.textContent = failure ? failure.message : ''; why.className = failure && failure.byHand ? 'error' : 'hint'; }
        }

        function render(doc) {
          last = doc;
          Object.entries(doc.theme.css).forEach(([name, value]) => document.documentElement.style.setProperty(name, value));
          const root = document.getElementById('root');
          const focused = document.activeElement && document.activeElement.id;
          root.innerHTML = '';
          // The TV's own Settings sections, in its order.
          const groups = {};
          const put = (group, c) => { (groups[group] = groups[group] || []).push(c); };

          const rb = doc.origin;
          const catalogs = change => save({origin: {url: rb.url, enabled: rb.enabled, nebula: rb.nebula, ...change}});
          // What is asked before any of them goes, whatever its kind.
          const remove = (name, id, onremove) => el('button', {id, className: 'secondary', onclick: () =>
            question(fill(${js(R.string.network_remove_title)}, name), el('p', {}, ${js(R.string.addon_remove_body)}), ${js(R.string.remove)}, onremove)}, ${js(R.string.remove)});
          const ownAddons = () => doc.addons.map(({id, enabled, off}) => ({id, enabled, off}));
          const refused = (is, name) => is ? el('p', {className: 'error'}, fill(${js(R.string.service_refused)}, name)) : '';
          function addonRow(a, i) {
            const change = values => save({addons: ownAddons().map(x => x.id === a.id ? {...x, ...values} : x)});
            const move = by => { const list = ownAddons(); [list[i], list[i + by]] = [list[i + by], list[i]]; save({addons: list}); };
            const part = (name, label) => a.gives.includes(name) ? check(label, !a.off.includes(name), v => change({off: v ? a.off.filter(x => x !== name) : [...a.off, name]})) : '';
            const arrow = (text, label, by) => el('button', {className: 'secondary', ariaLabel: label + ' ' + a.name, onclick: () => move(by)}, text);
            return [
              el('div', {className: 'addon'}, a.logo ? el('img', {src: a.logo, alt: ''}) : el('i'), el('div', {}, el('strong', {}, a.name),
                el('p', {className: 'hint'}, ${js(R.string.addon_kind_stremio)} + ' · ' + a.host), a.description ? el('p', {className: 'hint'}, a.description) : '')),
              check(${js(R.string.provider_enabled)}, a.enabled, v => change({enabled: v})),
              ...(a.enabled ? [
                part('titles', ${js(R.string.addon_titles)}), part('files', ${js(R.string.addon_files)}),
                i > 0 ? arrow('↑', ${js(R.string.combo_move_up)}, -1) : '', i < doc.addons.length - 1 ? arrow('↓', ${js(R.string.combo_move_down)}, 1) : '',
                checkButton({addon: a.id}),
              ] : []),
              refused(a.refused, a.name),
              remove(a.name, 'remove-' + a.id, () => save({addons: ownAddons().filter(x => x.id !== a.id)})),
              a.needsTmdb ? el('p', {className: 'hint'}, ${js(R.string.addon_needs_tmdb)}) : '',
            ];
          }
          put(${js(R.string.addons)}, card(${js(R.string.addons)}, ${js(R.string.addon_help)},
            !doc.catalog.nebula && !rb.url && !doc.addons.length ? el('p', {}, ${js(R.string.addon_none)}) : '',
            ...(doc.catalog.nebula ? [
              el('label', {}, 'Nebula'),
              check(${js(R.string.provider_enabled)}, rb.nebula, v => catalogs({nebula: v})),
              // One that is off is asked for nothing: only its switch and its removal.
              rb.nebula ? el('button', {id: 'refresh', onclick: () => save({catalog: {refresh: true}})}) : '',
              remove('Nebula', 'remove-nebula', () => save({catalog: {removeNebula: true}})),
              el('p', {id: 'catalog-updated', className: 'hint'}),
              el('p', {id: 'sync-error'}),
            ] : []),
            ...(rb.url ? [
              el('label', {}, 'Origin · ' + rb.url.replace('https://', '')),
              check(${js(R.string.provider_enabled)}, rb.enabled, v => catalogs({enabled: v})),
              rb.enabled ? checkButton({service: 'ORIGIN'}) : '',
              refused(rb.refused, 'Origin'),
              remove('Origin', 'remove-origin', () => catalogs({url: '', enabled: false})),
            ] : []),
            ...doc.addons.flatMap(addonRow),
            ...(doc.catalog.nebula && rb.nebula ? [
              ...about(${js(R.string.catalog_background)}, ${js(if (isTv(words)) R.string.catalog_background_help_tv else R.string.catalog_background_help)}),
              check(${js(R.string.catalog_background_on)}, doc.catalog.backgroundSync, v => save({catalog: {backgroundSync: v}})),
            ] : []),
            ...(addonForm === null ? [el('div', {}, el('button', {id: 'add-addon', className: 'secondary', onclick: () => { addonForm = ''; render(last); }}, ${js(R.string.addon_add)}))] : addAddon()),
          ));

          // It asks the kind first, and then what that kind needs.
          function addAddon() {
            const kinds = {nebula: 'Nebula', origin: 'Origin', stremio: ${js(R.string.addon_kind_stremio)}};
            const url = input('addonUrl', '', {placeholder: 'https://…', inputMode: 'url', autocapitalize: 'none'});
            const key = input('addonKey', '', {type: 'password', autocomplete: 'new-password', placeholder: ${js(R.string.debrid_key)}});
            const close = () => { addonForm = null; delete drafts.addonUrl; delete drafts.addonKey; render(last); };
            const send = {
              nebula: () => [{catalog: {importUrl: url.value, acceptNotice: true}}, ${js(R.string.provider_adding)}],
              origin: () => [{origin: {url: url.value, key: key.value.trim(), enabled: true, nebula: rb.nebula}, catalog: {acceptNotice: true}}],
              stremio: () => [{addons: [...ownAddons(), {address: url.value}], catalog: {acceptNotice: true}}, ${js(R.string.provider_adding)}],
            };
            return [
              el('label', {}, ${js(R.string.phone_type)}),
              el('div', {className: 'order'}, ...Object.entries(kinds).map(([kind, name]) =>
                el('button', {id: 'kind-' + kind, className: addonForm === kind ? '' : 'secondary', ariaPressed: String(addonForm === kind), onclick: () => {
                  if (addonForm === kind) return;
                  addonForm = kind; delete drafts.addonUrl; delete drafts.addonKey; render(last);
                }}, name))),
              ...(addonForm ? [
                (addonForm === 'nebula' ? doc.catalog.nebula : addonForm === 'origin' && rb.url) ? el('p', {className: 'hint'}, ${js(R.string.provider_add_help)}) : '',
                el('label', {htmlFor: 'addonUrl'}, addonForm === 'stremio' ? ${js(R.string.addon_address)} : ${js(R.string.provider_url)}), url,
                ...(addonForm === 'stremio' ? [el('p', {className: 'hint'}, ${js(R.string.addon_warning)}), doc.tmdb.hasKey ? '' : el('p', {className: 'hint'}, ${js(R.string.addon_tmdb_hint)})] : []),
                ...(addonForm === 'origin' ? [el('label', {htmlFor: 'addonKey'}, ${js(R.string.provider_key)}), key] : []),
                el('button', {id: 'add-provider', onclick: () => {
                  if (!url.value.trim()) return;
                  // Asked once, as on the TV, which refuses to add one without it.
                  if (!last.catalog.noticeAccepted && !confirm(NOTICE)) return;
                  const [what, busy] = send[addonForm]();
                  save(what, ['addonUrl', 'addonKey'], busy, () => { addonForm = null; });
                }}, ${js(R.string.provider_add_confirm)}),
              ] : []),
              el('button', {className: 'secondary', onclick: close}, ${js(R.string.cancel)}),
            ];
          }

          put(${js(R.string.content_providers)}, card(${js(R.string.content_providers)}, '', ...doc.debrid.flatMap(d => {
            const id = 'debrid-' + d.id;
            const field = input(id, '', {type: 'password', placeholder: d.hasKey ? ${js(R.string.phone_unchanged)} : ${js(R.string.debrid_key)}});
            return [
              ...about(d.label, fill(${js(R.string.debrid_help)}, d.keyPage)),
              field,
              el('button', {onclick: () => { if (field.value.trim()) save({debrid: {[d.id]: field.value}}, [id], ${js(R.string.service_checking)}); }}, ${js(R.string.save)}),
              d.hasKey ? checkButton({service: d.id}) : '',
              d.hasKey ? el('button', {className: 'secondary', onclick: () => save({debrid: {[d.id]: ''}}, [id])}, ${js(R.string.remove)}) : '',
            ];
          })));

          const servers = doc.usenet;
          const forms = el('div', {});
          const total = input('usenetLimit',doc.usenetLimit,{type:'number'});
          forms.append(card(${js(R.string.usenet_total)}, '', total,
            el('button', {onclick: () => save({usenetLimit:Number(total.value)},['usenetLimit'])}, ${js(R.string.save)})));
          function serverForm(server, index) {
            const ids = [];
            const field = (value, type = 'text') => {
              const id = 'usenet-' + (server.id || 'new') + '-' + ids.length;
              ids.push(id);
              return input(id,value,{type, autocomplete:'off'});
            };
            const name = field(server.name), host = field(server.host), port = field(server.port, 'number');
            const user = field(server.user), password = field('', 'password');
            const connections = field(server.connections, 'number');
            const role = select([['parallel', ${js(R.string.usenet_parallel)}], ['backup', ${js(R.string.usenet_backup)}]], server.role, () => {});
            const enabled = el('input', {type: 'checkbox', checked: server.enabled});
            const ask = checkButton(() => ({service: 'USENET', server: typed()}));
            const showAsk = () => { ask.style.display = enabled.checked ? '' : 'none'; };
            enabled.onchange = showAsk;
            showAsk();
            const typed = () => {
              const updated = {...server, name: name.value.trim() || host.value.trim(), host: host.value.trim(),
                port: Number(port.value), user: user.value.trim(), connections: Number(connections.value),
                role: role.value, enabled: enabled.checked};
              if (password.value) updated.password = password.value;
              return updated;
            };
            const submit = () => {
              const usenet = servers.slice();
              usenet[index] = typed();
              save({usenet}, ids);
            };
            forms.append(card(server.name || ${js(R.string.usenet_add)}, '',
              el('label', {}, ${js(R.string.usenet_name)}), name, el('label', {}, ${js(R.string.usenet_host)}), host, el('label', {}, ${js(R.string.usenet_port)}), port,
              el('label', {}, ${js(R.string.usenet_user)}), user, el('label', {}, server.id ? ${js(R.string.usenet_keep)} : ${js(R.string.usenet_password)}), password,
              el('label', {}, ${js(R.string.usenet_connections)}), connections, el('label', {}, ${js(R.string.phone_priority)}), role,
              el('label', {className: 'check'}, enabled, ${js(R.string.provider_enabled)}),
              el('button', {onclick: submit}, ${js(R.string.save)}),
              ask,
              server.id ? el('button', {onclick: () => save({usenet: servers.filter(s => s.id !== server.id)})}, ${js(R.string.remove)}) : ''));
          }
          servers.forEach(serverForm);
          const add = el('button', {onclick: () => {
            add.disabled = true;
            serverForm({name:'', host:'', port:563, user:'', connections:doc.usenetDefaultConnections, role:'parallel', enabled:true}, servers.length);
          }}, ${js(R.string.usenet_add)});
          put(${js(R.string.content_providers)}, card('Usenet', ${js(R.string.usenet_help)}, forms, add));

          const PROTOCOLS = ${JSONArray(Protocol.entries.map { JSONArray(listOf(it.id, it.label, it.port)) })};
          const network = doc.network;
          const nets = el('div', {});
          function networkForm(server, index) {
            const ids = [];
            const field = (label, value, type = 'text') => {
              const id = 'network-' + (server.id || 'new') + '-' + ids.length;
              ids.push(id);
              const e = input(id, value, {type, autocomplete: 'off'});
              return [el('label', {htmlFor: id}, label), e];
            };
            const name = field(${js(R.string.network_name)}, server.name), host = field(${js(R.string.network_host)}, server.host);
            const port = field(${js(R.string.network_port)}, server.port || '', 'number'), path = field(${js(R.string.network_path)}, server.path);
            const user = field(${js(R.string.network_user)}, server.user), password = field(${js(R.string.network_password)}, '', 'password');
            const domain = field(${js(R.string.network_domain)}, server.domain);
            const warning = el('p', {className: 'error'}, ${js(R.string.network_ftp_warning)});
            const own = () => PROTOCOLS.find(([id]) => id === protocol.value)[2];
            const typed = () => {
              const updated = {...server, name: name[1].value.trim() || host[1].value.trim(), protocol: protocol.value, host: host[1].value.trim(),
                port: port[1].value ? Number(port[1].value) : null, path: path[1].value.trim(), user: user[1].value.trim(),
                domain: protocol.value === 'smb' ? domain[1].value.trim() : ''};
              if (password[1].value) updated.password = password[1].value;
              return updated;
            };
            const placeOfServer = s => JSON.stringify([s.protocol, s.host, s.port || PROTOCOLS.find(([id]) => id === s.protocol)[2]]);
            // Accepted here: it goes with the server when it is saved, and at once if it is saved already.
            let accepted = null;
            const accept = async (asked, fingerprint) => {
              accepted = {place: placeOfServer(asked), fingerprint};
              await checkServer(asked, fingerprint);
              if (!server.id || placeOfServer(server) !== accepted.place) return;
              const status = document.getElementById('status'), {className, textContent} = status;
              try {
                render(await api('POST', {network: network.map(s => s.id === server.id ? {...s, accept: fingerprint} : s)}));
                Object.assign(status, {className, textContent});
              } catch (e) {
                Object.assign(status, {className: 'error', textContent: reason(e)});
              }
            };
            // Of what is typed, which stays as it is: the page isn't drawn again.
            const checkServer = async (asked, accept) => {
              const status = document.getElementById('status');
              const say = (className, text) => { status.className = className; status.textContent = text; };
              say('saved', ${js(R.string.service_checking)});
              try {
                const {networkCheck: result} = await api('POST', {check: {network: asked, accept}});
                if (!protocol.isConnected || JSON.stringify(typed()) !== JSON.stringify(asked)) return say('', '');
                if (!result.fingerprint) return result.message ? say('error', result.message) : say('saved', fill(${js(R.string.service_ok)}, asked.name));
                say('', '');
                question(${js(R.string.network_trust_title)}, el('pre', {}, result.kind + '\n' + result.fingerprint), ${js(R.string.network_trust_accept)},
                  () => accept(asked, result.fingerprint));
              } catch (e) {
                say('error', reason(e));
              }
            };
            const show = () => {
              const t = typed();
              warning.style.display = t.protocol === 'ftp' ? '' : 'none';
              domain.forEach(e => { e.style.display = t.protocol === 'smb' ? '' : 'none'; });
              port[1].placeholder = own();
              const same = server.id && t.protocol === server.protocol && t.host === server.host && (t.port || own()) === (server.port || own()) && t.user === server.user;
              password[0].textContent = same ? ${js(R.string.usenet_keep)} : ${js(R.string.network_password)};
            };
            const protocol = select(PROTOCOLS, server.protocol, show);
            [host, port, user].forEach(f => f[1].addEventListener('input', show));
            show();
            nets.append(card(server.id ? server.name + ' · ' + PROTOCOLS.find(([id]) => id === server.protocol)[1] : ${js(R.string.network_add)}, '',
              ...name, protocol, warning, ...host, ...port, ...path, ...user, ...password, ...domain,
              el('button', {onclick: () => {
                const list = network.slice();
                list[index] = typed();
                if (accepted && accepted.place === placeOfServer(list[index])) list[index].accept = accepted.fingerprint;
                save({network: list}, ids);
              }}, ${js(R.string.save)}),
              el('button', {className: 'secondary', onclick: () => checkServer(typed())}, ${js(R.string.service_check)}),
              server.trusted ? el('button', {className: 'secondary', onclick: () =>
                save({network: network.map(s => s.id === server.id ? {...s, forgetTrust: true} : s)})}, ${js(R.string.network_forget_trust)}) : '',
              server.id ? el('button', {className: 'secondary', onclick: () =>
                question(fill(${js(R.string.network_remove_title)}, server.name), el('p', {}, ${js(R.string.network_remove_body)}), ${js(R.string.remove)},
                  () => save({network: network.filter(s => s.id !== server.id)}))}, ${js(R.string.remove)}) : ''));
          }
          network.forEach(networkForm);
          const addNetwork = el('button', {disabled: network.length >= ${NetworkServer.MAX}, onclick: () => {
            addNetwork.disabled = true;
            networkForm({name: '', protocol: PROTOCOLS[0][0], host: '', port: null, path: '', user: '', domain: ''}, network.length);
          }}, ${js(R.string.network_add)});
          put(${js(R.string.content_providers)}, card(${js(R.string.network_servers)}, ${js(R.string.network_help)}, nets, addNetwork));
          if (network.length) {
            const favourites = doc.networkFavourites;
            put(${js(R.string.content_providers)}, card(${js(R.string.network_favourites)}, '',
              ...favourites.map(f => el('div', {className: 'order'}, el('span', {}, placeOf(f)),
                el('button', {className: 'secondary', ariaLabel: ${js(R.string.remove)} + ' ' + placeOf(f), onclick: () => save({networkFavourites: favourites.filter(x => x !== f)})}, ${js(R.string.remove)}))),
              ...folderForm('favourite-path', ${js(R.string.network_favourite_add)}, (f, ids) => save({networkFavourites: [...favourites, f]}, ids))));
            put(${js(R.string.content_providers)}, card(${js(R.string.network_library_title)}, ${js(R.string.network_library_help)}, el('div', {id: 'library'}),
              ...folderForm('library-path', ${js(R.string.network_library_add)}, (f, ids) => save({networkLibrary: [...ownLibrary(), f]}, ids))));
          }
          const tmdbInput = input('tmdb', '', {type: 'password', placeholder: doc.tmdb.hasKey ? ${js(R.string.phone_unchanged)} : ${js(R.string.tmdb_key)}});
          put('TMDB', card('TMDB', ${js(R.string.tmdb_help)},
            tmdbInput,
            el('button', {onclick: () => { if (tmdbInput.value.trim()) save({tmdb: {key: tmdbInput.value}}, ['tmdb'], ${js(R.string.service_checking)}); }}, ${js(R.string.save)}),
            doc.tmdb.hasKey ? checkButton({service: 'TMDB'}) : '',
            doc.tmdb.hasKey ? el('button', {className: 'secondary', onclick: () => save({tmdb: {key: ''}}, ['tmdb'])}, ${js(R.string.remove)}) : '',
          ));

          if (doc.trakt) put(${js(R.string.trakt)}, card(${js(R.string.trakt)}, ${js(R.string.trakt_help)}, el('p', {className: 'hint'}, ${js(R.string.trakt_privacy)}),
            el('div', {id: 'trakt'}), el('p', {className: 'hint'}, ${js(R.string.trakt_notice)})));

          put(${js(R.string.interface_title)}, card(${js(R.string.interface_title)}, '',
            ...(doc.language ? [...about(${js(R.string.language)}, ${js(R.string.language_help)}),
              select([['', ${js(R.string.language_auto)}], ['es', ${js(R.string.language_es)}], ['en', ${js(R.string.language_en)}]], doc.language.tag, v => save({language: {tag: v}}))] : []),
            ...about(${js(R.string.text_size)}, ${js(R.string.text_size_help)}),
            select(doc.app.textSizes.map(v => [v, v + ' %']), doc.app.textSize, v => save({app: {textSize: Number(v)}})),
            ...(doc.app.opening !== undefined ? [...about(${js(R.string.opening)}, ${js(R.string.phone_opening_help)}),
              select(doc.app.openings.map(v => [v, OPENINGS[v] || v]), doc.app.opening, v => save({app: {opening: v}}))] : []),
            ...about(${js(R.string.interface_mode)}, ${js(R.string.interface_help)} + ' ' + ${js(R.string.phone_interface_closes)}),
            select([['AUTO', ${js(R.string.interface_auto)}], ['TV', ${js(R.string.interface_tv)}], ['TOUCH', ${js(R.string.interface_touch)}]], doc.interface.mode, v => save({interface: {mode: v}})),
          ));

          const themeFile = el('input', {type: 'file', accept: '.tokens,.json,application/design-tokens+json,application/json', onchange: () => {
            const f = themeFile.files[0];
            if (!f) return;
            // Without its spaces, so a file set out for reading fits too. One that isn't JSON goes as it is: the TV says what is wrong.
            f.text().then(text => { try { return JSON.stringify(JSON.parse(text)); } catch (_) { return text; } })
              .then(text => save({theme: {import: text, fileName: f.name}}));
          }});
          themeFile.style.display = 'none';
          put(${js(R.string.interface_title)}, card(${js(R.string.theme)}, ${js(R.string.theme_help)},
            select(doc.theme.choices, doc.theme.id, v => save({theme: {id: v}})),
            ...about(${js(R.string.theme_file)}, ${js(R.string.theme_file_help)} + ' ' + ${js(R.string.phone_theme_replaces)}),
            themeFile,
            el('button', {className: 'secondary', onclick: () => {
              const url = URL.createObjectURL(new Blob([doc.theme.file], {type: 'application/design-tokens+json'}));
              const a = el('a', {href: url, download: doc.theme.fileName});
              document.body.append(a); a.click(); a.remove();
              setTimeout(() => URL.revokeObjectURL(url), 60000);
            }}, ${js(R.string.theme_export)}),
            el('button', {className: 'secondary', onclick: () => themeFile.click()}, ${js(R.string.theme_import)}),
            doc.theme.imported ? el('button', {className: 'secondary', onclick: () => save({theme: {remove: doc.theme.id}})}, ${js(R.string.remove)}) : '',
          ));

          const LOGOS = {SPAIN: ${js(R.string.logo_spain)}, ORIGINAL: ${js(R.string.logo_original)}, LATIN_AMERICA: ${js(R.string.logo_latin)}, ENGLISH: ${js(R.string.logo_english)}, TEXT: ${js(R.string.logo_text)}};
          const logos = doc.tmdb.logos;
          const logoUp = i => { const l = logos.slice(); [l[i - 1], l[i]] = [l[i], l[i - 1]]; save({tmdb: {logos: l}}); };
          const arrow = (text, label, onclick) => el('button', {className: 'secondary', ariaLabel: label, onclick}, text);
          put('TMDB', card(${js(R.string.logo_order)}, ${js(R.string.logo_order_help)},
            ...logos.map((k, i) => el('div', {className: 'order'}, el('span', {}, (i + 1) + '. ' + LOGOS[k]),
              i > 0 ? arrow('↑', ${js(R.string.combo_move_up)} + ' ' + LOGOS[k], () => logoUp(i)) : '',
              i < logos.length - 1 ? arrow('↓', ${js(R.string.combo_move_down)} + ' ' + LOGOS[k], () => logoUp(i + 1)) : '')),
          ));

          const pb = doc.playback;
          put(${js(R.string.playback)}, card(${js(R.string.playback)}, ${js(R.string.playback_help)},
            ...about(${js(R.string.combos)}, ${js(R.string.combos_help)}),
            combos(doc.languageChoices, pb.combos, v => save({playback: {combos: v}})),
            ...about(${js(R.string.forced_subtitles)}, ${js(R.string.forced_subtitles_help)}),
            check(${js(R.string.forced_subtitles_on)}, pb.forcedSubtitles, v => save({playback: {forcedSubtitles: v}})),
            el('label', {}, ${js(R.string.max_quality)}),
            select([['', ${js(R.string.quality_device)}], ['FHD', '1080p'], ['UHD', '4K']], pb.maxQuality, v => save({playback: {maxQuality: v}})),
            el('label', {}, ${js(R.string.prefer)}),
            check('Atmos', pb.preferAtmos, v => save({playback: {preferAtmos: v}})),
            check('Remux', pb.preferRemux, v => save({playback: {preferRemux: v}})),
            ...about(${js(R.string.prepare)}, ${js(R.string.prepare_help)}),
            check(${js(R.string.prepare_on)}, pb.prepare, v => save({playback: {prepare: v}})),
            ...(pb.preview === undefined ? [] : [
              ...about(${js(R.string.preview)}, ${js(R.string.preview_help)}),
              check(${js(R.string.preview_on)}, pb.preview, v => save({playback: {preview: v}})),
            ]),
            ...about(${js(R.string.addon_ahead)}, ${js(R.string.addon_ahead_help)}),
            check(${js(R.string.addon_ahead_on)}, pb.addonAhead, v => save({playback: {addonAhead: v}})),
            ...(pb.engine ? [...about(${js(R.string.player_engine)}, ${js(R.string.player_engine_help)}),
            select([['EXO', 'ExoPlayer'], ['MPV', ${js(R.string.engine_mpv)}]], pb.engine, v => save({playback: {engine: v}}))] : []),
            ...about(${js(R.string.audio_decoding)}, ${js(R.string.audio_decoding_help)}),
            select([['AUTO', ${js(R.string.audio_decoding_auto)}], ['DEVICE', ${js(R.string.audio_decoding_device)}], ['SOFTWARE', ${js(R.string.audio_decoding_software)}]], pb.audioDecoding, v => save({playback: {audioDecoding: v}})),
            ...about(${js(R.string.volume_boost)}, ${js(R.string.volume_boost_help)}),
            select(pb.volumeBoostOptions.map(v => [v, v + ' %']), pb.volumeBoost, v => save({playback: {volumeBoost: Number(v)}})),
            ...about(${js(R.string.dv_profile7)}, ${js(R.string.dv_profile7_help)}),
            check(${js(R.string.dv_convert)}, pb.dolbyVisionConvert, v => save({playback: {dolbyVisionConvert: v}})),
            ...about(${js(R.string.stereo_2d)}, ${js(R.string.stereo_2d_help)}),
            check(${js(R.string.forced_subtitles_on)}, pb.stereo2d, v => save({playback: {stereo2d: v}})),
            ...(pb.matchFrameRate === undefined ? [] : [
              ...about(${js(R.string.match_frame_rate)}, ${js(R.string.match_frame_rate_help)}),
              check(${js(R.string.match_frame_rate_on)}, pb.matchFrameRate, v => save({playback: {matchFrameRate: v}})),
              ...about(${js(R.string.match_resolution)}, ${js(R.string.match_resolution_help)}),
              check(${js(R.string.match_frame_rate_on)}, pb.matchResolution, v => save({playback: {matchResolution: v}})),
            ]),
          ));

          const sb = doc.subtitles, o = sb.options;
          const pct = list => list.map(v => [v, v + ' %']);
          const named = (list, names) => list.map(v => [v, names[v] || v]);
          const sub = (name, num) => v => save({subtitles: {[name]: num ? Number(v) : v}});
          put(${js(R.string.subtitles)}, card(${js(R.string.subtitles)}, ${js(R.string.subtitles_help)},
            el('label', {}, ${js(R.string.subtitle_size)}), select(pct(o.size), sb.size, sub('size', true)),
            el('label', {}, ${js(R.string.subtitle_text_colour)}), select(named(o.colour, COLOURS), sb.text, sub('text')),
            el('label', {}, ${js(R.string.subtitle_text_opacity)}), select(pct(o.textOpacity), sb.textOpacity, sub('textOpacity', true)),
            el('label', {}, ${js(R.string.subtitle_background_colour)}), select(named(o.colour, COLOURS), sb.background, sub('background')),
            el('label', {}, ${js(R.string.subtitle_background_opacity)}), select(pct(o.backgroundOpacity), sb.backgroundOpacity, sub('backgroundOpacity', true)),
            el('label', {}, ${js(R.string.subtitle_font)}), select(named(o.font, FONTS), sb.font, sub('font')),
            ...about(${js(R.string.subtitles_ass)}, ${js(R.string.subtitles_ass_help)}),
            check(${js(R.string.subtitles_ass_file_style)},
              sb.assFileStyle, v => save({subtitles: {assFileStyle: v}})),
          ));

          const amount = bytes => {
            const kb = bytes > 0 && bytes < 1024 ? 1 : Math.round(bytes / 2 ** 10), mb = Math.round(bytes / 2 ** 20);
            if (kb < 1000) return kb + ' KB';
            return mb < 1000 ? mb + ' MB' : (Math.round(bytes * 10 / 2 ** 30) / 10).toLocaleString(document.documentElement.lang) + ' GB';
          };
          put(${js(R.string.storage)}, card(${js(R.string.storage)}, ${js(R.string.storage_help)},
            el('label', {}, ${js(R.string.storage_limit)}),
            select(doc.app.diskLimits.map(v => [v, amount(v)]), doc.app.diskLimit, v => save({app: {diskLimit: Number(v)}})),
            ...Object.entries({artwork: ${js(R.string.artwork)}, nzb: 'NZB', parts: ${js(R.string.parts)}}).flatMap(([kind, name]) => [
              el('label', {}, name + ': ' + amount(doc.app.diskUsedBy[kind])),
              el('button', {className: 'secondary', onclick: () => save({app: {emptyStorage: kind}})}, ${js(R.string.storage_empty)}),
            ]),
          ));

          if (doc.app.updateCheck !== undefined) put(${js(R.string.update_section)}, card(${js(R.string.update_section)}, ${js(R.string.update_check_help)},
            check(${js(R.string.update_check)}, doc.app.updateCheck, v => save({app: {updateCheck: v}})),
            ...about(${js(R.string.update_source)}, ${js(R.string.update_source_help)}),
            input('updateSource', doc.app.updateSource, {placeholder: 'https://…', inputMode: 'url', autocapitalize: 'none', ariaLabel: ${js(R.string.update_source)}}),
            el('p', {className: 'hint'}, ${js(R.string.update_source_warning)}),
            el('button', {onclick: () => save({app: {updateSource: document.getElementById('updateSource').value}}, ['updateSource'])}, ${js(R.string.save)}),
          ));

          if (groups[section]) {
            root.append(el('button', {className: 'back', onclick: () => history.back()}, '‹ ' + ${js(R.string.nav_settings)}), ...groups[section]);
          } else {
            root.append(el('div', {className: 'list'}, ...Object.keys(groups).map(name =>
              el('button', {className: 'row', onclick: () => {
                // The same address: its fragment carries the key. Only so that the phone's Back returns to the list.
                history.pushState({section: name}, '');
                show(name);
              }}, el('span', {}, name), el('span', {}, '›')))));
          }
          showSync(doc.catalog);
          showLibrary(doc.networkLibrary, true);
          showTrakt(doc.trakt);
          const back = focused && document.getElementById(focused);
          if (back && back.tagName === 'INPUT') { back.focus(); back.setSelectionRange(back.value.length, back.value.length); }
        }

        // fields: the text boxes this saves. What is typed in them meanwhile is newer, so it stays.
        function save(partial, fields = [], busyText, onsaved) {
          const status = document.getElementById('status');
          status.className = 'saved';
          status.textContent = busyText || '';
          const sent = fields.map(id => [id, drafts[id]]);
          api('POST', partial).then(doc => {
            sent.forEach(([id, value]) => { if (drafts[id] === value) delete drafts[id]; });
            if (onsaved) onsaved();
            const checked = doc.checked || [];
            status.className = checked.every(c => c.result === 'OK') ? 'saved' : 'error';
            if (partial.language) { location.reload(); return; }
            status.textContent = checked.map(c => verdict(c, !partial.check)).join(' ');
            render(doc);
          }).catch(e => {
            // Back to what the TV has: a refused choice must not look saved.
            render(last);
            status.className = 'error';
            status.textContent = reason(e);
          });
        }

        // Asks a service about what is saved (or about a Usenet server as typed); saves nothing.
        const checkButton = body => el('button', {className: 'secondary', onclick: () => save({check: typeof body === 'function' ? body() : body}, [], ${js(R.string.service_checking)})}, ${js(R.string.service_check)});

        api('GET').then(render).catch(e => {
          document.getElementById('root').textContent = reason(e);
        });
        </script>
        </body>
        </html>
    """.trimIndent()
    }
}
