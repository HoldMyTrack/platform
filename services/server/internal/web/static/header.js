// The header's menus (templates/header.html): <details> dropdowns, which open and close with
// no script. This makes them behave like menus too: opening one closes the others, and a tap
// or click outside, or Escape, closes whichever is open. It listens in the capture phase, so a
// tap the map handles still closes them. Both page shells load it (layout.html, app/app.html).
(function () {
  'use strict';

  var menus = Array.prototype.slice.call(document.querySelectorAll('.page-header details.header-menu'));

  menus.forEach(function (menu) {
    menu.addEventListener('toggle', function () {
      if (!menu.open) return;
      menus.forEach(function (other) {
        if (other !== menu) other.open = false;
      });
    });
  });

  document.addEventListener(
    'click',
    function (event) {
      menus.forEach(function (menu) {
        if (menu.open && !menu.contains(event.target)) menu.open = false;
      });
    },
    true,
  );

  document.addEventListener('keydown', function (event) {
    if (event.key !== 'Escape') return;
    menus.forEach(function (menu) {
      if (!menu.open) return;
      menu.open = false;
      menu.querySelector('summary').focus();
    });
  });
})();

// A deleted account's unsaved drawings go with it (docs/SPEC.md FR-1.12). Deleting is a form
// post that ends signed out, so the submit notes whose it is for the page a deletion lands on; a
// mistyped email lands elsewhere and nothing is removed. The keys are apps/web's draw/drafts.ts's.
(function () {
  var NOTE = 'hmt.deletingAccount';
  try {
    var account = document.querySelector('[data-draw-account]');
    var form = document.querySelector('form[action="/settings/delete"]');
    if (form && account) {
      form.addEventListener('submit', function () {
        try {
          sessionStorage.setItem(NOTE, account.getAttribute('data-draw-account'));
        } catch (e) {
          // Storage refused: no drawing was kept either.
        }
      });
    }
    if (location.pathname === '/signin' && new URLSearchParams(location.search).has('deleted')) {
      var deleted = sessionStorage.getItem(NOTE);
      if (deleted) {
        Object.keys(localStorage).forEach(function (key) {
          if (key.indexOf('hmt_draw_draft:' + deleted + ':') === 0) localStorage.removeItem(key);
        });
        // Tells a tab still drawing for the account, which would store its drawing again (draw/useDraw.ts).
        localStorage.setItem('hmt_deleted_account', deleted);
        localStorage.removeItem('hmt_deleted_account');
      }
      sessionStorage.removeItem(NOTE);
    }
  } catch (e) {
    // Storage refused: no drawing was kept either.
  }
})();
