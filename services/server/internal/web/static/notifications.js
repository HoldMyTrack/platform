// The header's bell (templates/header.html, docs/SPEC.md FR-9.7), on every page: what finished
// for the account, from GET /v2/notifications, and a pop-up for each one that finishes while the
// site is open; `passing` holds those that only pop up, such as a saved route edit. Read every POLL_MS while imports are in flight (upload.js's `data-in-flight`),
// at once when the last of them ends or a track stops being Pending (the map's useDataRefresh.ts),
// and every IDLE_MS otherwise.
//
// Opening the list clears the counter (POST /v2/notifications/seen) and leaves each row's unread
// mark, which a click on the row clears (POST /v2/notifications/read).
//
// SINCE_KEY holds when the newest notification this tab knows of was announced, in sessionStorage: it
// lasts from page to page but not past the tab or a sign-out, so what finished on the way to another page still
// pops up, and what finished while the site was closed doesn't. PASSING_KEY is the same for those
// that only pop up, as the highest id: one can be read after a newer announcement was, and
// unlike a listed one it would then show nowhere.
//
// The words are the server's: the notifications' own from the API, the rest rendered into
// <script class="bell-menu__strings">.
(function () {
  'use strict';

  var POLL_MS = 2000;
  var IDLE_MS = 20000;
  var TOAST_MS = 6000;
  var MAX_TOASTS = 3;
  var SINCE_KEY = 'hmt.notificationsSince';
  var PASSING_KEY = 'hmt.notificationsPassing';

  // Signed out, nothing is known: what finishes until the next sign-in finished while away.
  function forgetSince() {
    try {
      sessionStorage.removeItem(SINCE_KEY);
      sessionStorage.removeItem(PASSING_KEY);
    } catch (e) {
      // Storage is blocked, so nothing was kept.
    }
  }

  var toasts = document.createElement('div');
  toasts.className = 'toasts';
  toasts.setAttribute('role', 'status');
  document.body.appendChild(toasts);

  // What a page itself has to say (the map's ui/popUp.ts), in the demo too, which has no bell. Said
  // again, it takes the place of the one still showing.
  window.addEventListener('hmt:pop-up', function (event) {
    Array.from(toasts.children).forEach(function (box) {
      if (box.dataset.said === event.detail.text) box.closeToast();
    });
    toast({ text: event.detail.text, close: event.detail.close, items: [] }, true);
    toasts.firstChild.dataset.said = event.detail.text;
  });

  var menu = document.querySelector('[data-bell-menu]');
  if (!menu) {
    forgetSince();
    return;
  }
  var uploads = document.querySelector('[data-upload-menu]');
  var strings = JSON.parse(menu.querySelector('.bell-menu__strings').textContent);
  var trigger = menu.querySelector('.bell-menu__trigger');
  var count = menu.querySelector('.bell-menu__count');
  var alertDot = menu.querySelector('.bell-menu__alert');
  var list = menu.querySelector('.bell-menu__list');
  var empty = menu.querySelector('.bell-menu__empty');
  var readAll = menu.querySelector('.bell-menu__read-all');
  var more = menu.querySelector('.bell-menu__more');

  var first = []; // the newest page, as last read
  var older = []; // the pages Show more added
  var next = ''; // what the page after the last one shown is asked by
  var unread = 0; // how many are unread, on every page
  var latest; // the newest announcement read, what Mark all as read reaches to
  var loading = false; // Show more has been asked and not answered
  var olderRead = 0; // when the pages Show more added were last read
  var starts = 0; // how often the list has started again from its newest page
  var expanded = {}; // ids of the rows whose files are shown
  var drawn = ''; // what the list was last drawn from
  var since = readSince();
  var passed = readPassed(); // the highest id of a `passing` one known
  var timer = null;
  var busy = false;
  var again = false;

  function readSince() {
    try {
      return sessionStorage.getItem(SINCE_KEY);
    } catch (e) {
      return null;
    }
  }

  function keepSince(at) {
    since = at;
    try {
      sessionStorage.setItem(SINCE_KEY, at);
    } catch (e) {
      // Storage is blocked: pop-ups then start afresh on every page.
    }
  }

  function readPassed() {
    try {
      return Number(sessionStorage.getItem(PASSING_KEY));
    } catch (e) {
      return 0;
    }
  }

  function keepPassed(passing) {
    passed = passing.reduce(function (top, n) { return Math.max(top, n.id); }, passed);
    try {
      sessionStorage.setItem(PASSING_KEY, String(passed));
    } catch (e) {
      // Storage is blocked, as in keepSince.
    }
  }

  function el(tag, className, text) {
    var e = document.createElement(tag);
    if (className) e.className = className;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  // A data download that is one file is fetched by the click itself; one of several has no id, and
  // opens Settings.
  function downloads(target) {
    return target.kind === 'data_download' && !!target.id;
  }

  // Points a link at a target. `download` keeps the page where it is, its unsaved work unasked
  // about.
  function lead(a, target) {
    a.href = href(target);
    if (downloads(target)) a.download = '';
  }

  // A link's click. A refused download shows nothing on the page, so it is asked about first, and
  // Settings opened instead: it says what became of it, or asks to sign in.
  function follow(event, a, target) {
    lead(a, target);
    if (!downloads(target) || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    var file = el('a');
    lead(file, target);
    fetch(file.href, { method: 'HEAD', credentials: 'same-origin' }).then(function (res) {
      if (res.ok) file.click();
      else location.assign(href({ kind: target.kind }));
    }).catch(function () {
      location.assign(href({ kind: target.kind }));
    });
  }

  // Where a target leads on the web; null for a kind this page doesn't know.
  function href(target) {
    if (!target) return null;
    if (downloads(target)) return '/v2/account/exports/' + encodeURIComponent(target.id) + '/parts/1';
    // The time makes it a page load from Settings too, asked for again at each click: to the
    // address it is at, a browser would only scroll, to what the page said before.
    if (target.kind === 'data_download') return '/settings?at=' + Date.now() + '#download-data';
    if (target.kind === 'page') return target.id;
    if (target.kind === 'trips') return '/?tab=trips';
    if (target.kind === 'private_locations') return '/?private-locations';
    if (target.kind === 'library') return '/library?sort=added_desc';
    if (target.kind === 'track') return '/?track=' + encodeURIComponent(target.id) + (target.day ? '&day=' + encodeURIComponent(target.day) : '');
    return null;
  }

  // Reads the list again once the server has taken the write, and not when it hasn't: with the
  // list open and something new, a failing write would otherwise repeat as fast as it's refused.
  function post(path, body) {
    return fetch(path, {
      method: 'POST',
      credentials: 'same-origin',
      keepalive: true, // a click that marks read may be leaving the page
      headers: { 'Content-Type': 'application/json' },
      body: body && JSON.stringify(body),
    }).then(function (res) {
      if (res.ok) refresh();
    }).catch(function () {
      // The next read shows it as it was.
    });
  }

  // `n` is as it was drawn. Each poll brings new objects and an unchanged list isn't drawn again,
  // so the one to change is looked up; one announced again since has more to show than `n` did,
  // and is left to the server.
  function markRead(n) {
    var current = shown().filter(function (x) { return x.id === n.id; })[0] || n;
    if (current.read) return;
    if (current.announced_at === n.announced_at) {
      current.read = true;
      current.new = false;
      unread = Math.max(0, unread - 1);
      render();
    }
    post('/v2/notifications/read', { id: n.id, through: n.announced_at });
  }

  // ---- The list ---------------------------------------------------------------------------

  function when(at) {
    return new Date(at).toLocaleString(document.documentElement.lang || undefined, { dateStyle: 'medium', timeStyle: 'short' });
  }

  function details(n) {
    var box = el('div', 'notice__details');
    var items = el('ul', 'notice__items');
    n.items.forEach(function (item) {
      var li = el('li', 'notice__item notice__item--' + item.status);
      if (item.title) {
        var to = href(item.target);
        var title = el(to ? 'a' : 'span', '', item.title);
        if (to) title.href = to;
        li.appendChild(title);
      }
      li.appendChild(el('span', 'notice__reason', item.text));
      items.appendChild(li);
    });
    box.appendChild(items);
    var to = href(n.target);
    if (to && n.target.kind === 'library') {
      var link = el('a', 'notice__link', strings.library);
      link.href = to;
      box.appendChild(link);
    }
    return box;
  }

  // A row with files to name opens them in place; one without opens its target.
  function main(n) {
    var to = href(n.target);
    var expands = n.items.length > 0;
    var m = el(expands ? 'button' : to ? 'a' : 'div', 'notice__main');
    if (expands) {
      m.type = 'button';
      m.setAttribute('aria-expanded', String(!!expanded[n.id]));
    } else if (to) lead(m, n.target);
    m.appendChild(el('span', 'notice__text', n.text));
    var time = el('time', 'notice__time', when(n.at));
    time.dateTime = n.at;
    m.appendChild(time);
    m.addEventListener('click', function (event) {
      if (expands) expanded[n.id] = !expanded[n.id];
      else if (to) follow(event, m, n.target);
      markRead(n);
      render();
    });
    return m;
  }

  var CHECK = 'M20 6 9 17l-5-5';
  function checkIcon() {
    var ns = 'http://www.w3.org/2000/svg';
    var svg = document.createElementNS(ns, 'svg');
    var attrs = { viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', 'stroke-width': '2', 'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true' };
    Object.keys(attrs).forEach(function (k) { svg.setAttribute(k, attrs[k]); });
    var path = document.createElementNS(ns, 'path');
    path.setAttribute('d', CHECK);
    svg.appendChild(path);
    return svg;
  }

  function row(n) {
    var li = el('li', 'notice' + (n.read ? '' : ' notice--unread') + (n.failed ? ' notice--failed' : ''));
    li.dataset.id = n.id;
    var line = el('div', 'notice__row');
    line.appendChild(main(n));
    if (!n.read) {
      var read = el('button', 'notice__read');
      read.type = 'button';
      read.title = strings.read;
      read.setAttribute('aria-label', strings.read + ': ' + n.text);
      read.appendChild(checkIcon());
      read.addEventListener('click', function () { markRead(n); });
      line.appendChild(read);
    }
    li.appendChild(line);
    if (expanded[n.id]) li.appendChild(details(n));
    return li;
  }

  function shown() {
    var ids = {};
    first.forEach(function (n) { ids[n.id] = true; });
    return first.concat(older.filter(function (n) { return !ids[n.id]; }));
  }

  function render() {
    var rows = shown();
    empty.hidden = rows.length > 0;
    readAll.hidden = unread === 0;
    more.hidden = !next;
    // Drawn again only when something changed, so a poll never takes the focus or a click away;
    // a change gives the focus back to the same row.
    var now = JSON.stringify([rows, expanded]);
    if (now === drawn) return;
    drawn = now;
    var held = document.activeElement && list.contains(document.activeElement) ? document.activeElement.closest('.notice').dataset.id : null;
    list.replaceChildren.apply(list, rows.map(row));
    if (held) {
      var back = list.querySelector('.notice[data-id="' + held + '"] .notice__main');
      if (back) back.focus();
    }
  }

  function renderBell(unseen, failure) {
    count.hidden = unseen === 0;
    count.textContent = unseen > 99 ? '99+' : String(unseen);
    count.classList.toggle('bell-menu__count--failed', failure);
    alertDot.hidden = !failure || unseen > 0;
    var label = failure ? strings.failure : strings.label;
    if (unseen > 0) label = strings.counter.replace('{n}', String(unseen)) + (failure ? '. ' + strings.failure : '');
    trigger.setAttribute('aria-label', label);
  }

  // ---- The pop-ups ------------------------------------------------------------------------

  // A success goes after TOAST_MS of being looked at: the time stands still while the pointer or
  // the focus is on it, and while the tab is hidden or an open header menu is over it. A failure stays until closed.
  // `passing` is one the bell doesn't list; with no `id`, it is the page's own.
  function toast(n, passing) {
    var box = el('div', 'toast' + (n.failed ? ' toast--failed' : '') + (passing ? ' toast--passing' : ''));
    if (n.id) box.dataset.id = n.id;
    var to = href(n.target);
    // One with files to name opens the list, where they are; one that leads nowhere only closes.
    var opensList = n.items.length > 0;
    var m = el(opensList ? 'button' : to ? 'a' : 'div', 'notice__main', n.text);
    if (opensList) m.type = 'button';
    else if (to) lead(m, n.target);
    m.addEventListener('click', function (event) {
      if (opensList) {
        expanded[n.id] = true;
        menu.open = true;
      } else if (to) follow(event, m, n.target);
      if (n.id) markRead(n);
      close();
    });
    box.appendChild(m);
    var x = el('button', 'toast__close', '×');
    x.type = 'button';
    x.setAttribute('aria-label', n.close || strings.close);
    x.addEventListener('click', close);
    box.appendChild(x);

    var left = TOAST_MS;
    var ticking = n.failed ? null : setInterval(function () {
      if (document.hidden || covered(box) || box.matches(':hover') || box.contains(document.activeElement)) return;
      left -= 250;
      if (left <= 0) close();
    }, 250);
    function close() {
      clearInterval(ticking);
      box.remove();
    }
    box.closeToast = close;
    toasts.prepend(box);
    // The oldest success the bell lists gives way first, then the oldest failure, which the bell
    // keeps marked; one shown nowhere else goes last, and not while a menu hides it.
    while (toasts.children.length > MAX_TOASTS) {
      var given = oldest('.toast:not(.toast--failed):not(.toast--passing)') || oldest('.toast--failed') || oldest('.toast');
      if (given.matches('.toast--passing') && covered(given)) break;
      given.closeToast();
    }
  }

  // Whether an open header menu is drawn over any of a pop-up.
  function covered(box) {
    var open = document.querySelector('.header-menu[open] > .header-menu__dropdown');
    if (!open) return false;
    var m = open.getBoundingClientRect();
    var r = box.getBoundingClientRect();
    return m.left < r.right && r.left < m.right && m.top < r.bottom && r.top < m.bottom;
  }

  // The newest is on top, so the oldest is the last.
  function oldest(selector) {
    return Array.from(toasts.querySelectorAll(selector)).pop();
  }

  function popUp(listed, passing) {
    var newest = listed.reduce(function (latest, n) {
      return !latest || Date.parse(n.announced_at) > Date.parse(latest) ? n.announced_at : latest;
    }, '');
    // Another page of this tab may have read since: Back can restore this one as it was left.
    var kept = readSince();
    if (kept !== null) since = kept;
    passed = Math.max(passed, readPassed());
    var fresh = passing.filter(function (n) { return n.id > passed; });
    keepPassed(passing);
    if (since === null) {
      // The tab's first read: all of it finished before the site was opened.
      keepSince(newest);
      return;
    }
    var known = since ? Date.parse(since) : 0;
    // The open list shows what it lists, and only a pop-up shows the rest.
    var due = listed.filter(function (n) { return n.new && !n.quiet && !menu.open && Date.parse(n.announced_at) > known; }).concat(fresh);
    // Oldest first, so the newest ends up on top; toast keeps to MAX_TOASTS. Those one read
    // announced share its time.
    due.sort(function (a, b) {
      return Date.parse(a.announced_at) - Date.parse(b.announced_at) || Date.parse(a.at) - Date.parse(b.at) || a.id - b.id;
    }).forEach(function (n) { toast(n, fresh.indexOf(n) >= 0); });
    if (newest && Date.parse(newest) > known) keepSince(newest);
  }

  // ---- Reading ----------------------------------------------------------------------------

  // The newest page, read again. What it pushes off moves to the pages Show more added; with
  // more new than a page holds nothing joins up, so the list starts again from it. One gone from
  // among the rest was withdrawn, not pushed off.
  function takeNewest(body) {
    var ids = {};
    body.notifications.forEach(function (n) { ids[n.id] = true; });
    var joins = first.length === 0 || first.some(function (n) { return ids[n.id]; });
    if (!joins) {
      older = [];
      loading = false;
      starts += 1;
    } else if (older.length > 0 || loading) {
      var last = body.notifications[body.notifications.length - 1];
      first.forEach(function (n) {
        if (!ids[n.id] && order(n, last) < 0) ids[n.id] = 'pushed';
      });
      older = first.filter(function (n) { return ids[n.id] === 'pushed'; }).concat(older.filter(function (n) { return !ids[n.id]; }));
    }
    first = body.notifications;
    if (older.length === 0 && !loading) next = body.next || '';
  }

  function read(before) {
    return fetch('/v2/notifications' + (before ? '?before=' + encodeURIComponent(before) : ''), { credentials: 'same-origin', headers: { Accept: 'application/json' } })
      .then(function (res) {
        // Signed out in another tab, or the session ended.
        if (res.status === 401) {
          forgetSince();
          since = null;
          passed = 0;
        }
        return res.ok ? res.json() : null;
      });
  }

  // Below 0 when `a` is listed under `b`.
  function order(a, b) {
    return Date.parse(a.at) - Date.parse(b.at) || a.id - b.id;
  }

  // Reads the rows Show more added again, from the cursor after the newest page, so what was
  // edited or withdrawn there shows: while the list is open, as it opens and then at most every
  // IDLE_MS. It ends at the last row shown, wherever that falls in a page, so `next` still holds.
  // What was read here and the server hasn't heard of yet stays read. Dropped if Show more, or a
  // list that started again, changed them meanwhile.
  function readOlder(cursor) {
    if (!menu.open || older.length === 0 || loading || Date.now() - olderRead < IDLE_MS) return null;
    var was = older;
    var asked = starts;
    var end = was[was.length - 1];
    var rows = [];
    function page(before) {
      if (!before) return done();
      return read(before).then(function (body) {
        if (!body) return;
        rows = rows.concat(body.notifications);
        var last = rows[rows.length - 1];
        return last && order(last, end) > 0 ? page(body.next) : done();
      });
    }
    function done() {
      if (older !== was || asked !== starts || loading) return;
      var known = {};
      was.forEach(function (n) { known[n.id] = n; });
      older = rows.filter(function (n) { return order(n, end) >= 0; });
      older.forEach(function (n) {
        var k = known[n.id];
        if (!k || !k.read || k.announced_at !== n.announced_at) return;
        n.read = true;
        n.new = false;
      });
      olderRead = Date.now();
      render();
    }
    return page(cursor);
  }

  // One read at a time; one asked for meanwhile runs after it, so it sees what prompted it.
  function refresh() {
    if (busy) {
      again = true;
      return;
    }
    busy = true;
    clearTimeout(timer);
    read('').then(function (body) {
      if (!body) return;
      takeNewest(body);
      unread = body.unread;
      latest = body.latest;
      popUp(first, body.passing);
      render();
      renderBell(body.unseen, body.unread_failure);
      // What lands while the list is open has been seen.
      if (menu.open && body.unseen > 0) seen();
      return readOlder(body.next);
    }).catch(function () {
      // The next tick tries again.
    }).then(function () {
      busy = false;
      if (again) {
        again = false;
        refresh();
      } else schedule();
    });
  }

  function seen() {
    post('/v2/notifications/seen');
  }

  function inFlight() {
    return uploads ? Number(uploads.getAttribute('data-in-flight')) > 0 : false;
  }

  function schedule() {
    clearTimeout(timer);
    timer = setTimeout(function () {
      if (document.hidden) schedule();
      else refresh();
    }, inFlight() ? POLL_MS : IDLE_MS);
  }

  more.addEventListener('click', function () {
    more.disabled = true;
    loading = true;
    var asked = starts;
    read(next).then(function (body) {
      // An answer to a list that has started again since would leave a gap.
      if (!body || asked !== starts) return;
      older = older.concat(body.notifications);
      next = body.next || '';
      olderRead = Date.now();
      render();
    }).catch(function () {
      // The button stays, to try again.
    }).then(function () {
      if (asked === starts) loading = false;
      more.disabled = false;
    });
  });

  readAll.addEventListener('click', function () {
    first.concat(older).forEach(function (n) {
      n.read = true;
      n.new = false;
    });
    unread = 0;
    render();
    trigger.focus();
    post('/v2/notifications/read', { through: latest });
  });

  menu.addEventListener('toggle', function () {
    if (!menu.open) return;
    olderRead = 0;
    toasts.querySelectorAll('.toast:not(.toast--passing)').forEach(function (box) { box.closeToast(); });
    seen();
  });

  window.addEventListener('hmt:imports-in-flight', refresh);
  window.addEventListener('hmt:notifications-changed', refresh);

  document.addEventListener('visibilitychange', function () {
    if (!document.hidden) refresh();
  });

  refresh();
})();
