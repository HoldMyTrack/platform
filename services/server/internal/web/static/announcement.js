// The announcement form and its preview (docs/SPEC.md FR-11.5): the browser asks before leaving
// one that isn't sent. A page opened on a draft, which is in its address, carries data-draft; a
// new or saved announcement is only at risk once its words are changed. Back after sending opens
// the same address, which is remembered as sent; a Send that is refused leads to another one.
(function () {
  'use strict';

  var form = document.querySelector('[data-announcement]');
  if (!form) return;
  var SENT_KEY = 'hmt.announcementSent';
  var address = location.pathname + location.search;
  var leaving = false; // with the draft: to its preview, back from it, or sent

  function changed() {
    return Array.prototype.some.call(form.elements, function (field) {
      return field.type !== 'hidden' && field.defaultValue !== undefined && field.value !== field.defaultValue;
    });
  }

  function sent() {
    try {
      return sessionStorage.getItem(SENT_KEY) === address;
    } catch (e) {
      return false;
    }
  }

  function keepSent() {
    try {
      sessionStorage.setItem(SENT_KEY, address);
    } catch (e) {
      // Storage is blocked: the browser then asks once too often.
    }
  }

  document.addEventListener('submit', function (event) {
    // The preview's other button goes back to the form by GET.
    var by = event.submitter;
    if (event.target === form && form.method === 'post' && !(by && by.name === 'back')) keepSent();
    // The language menu comes back to this address, so it keeps the draft as it was loaded.
    if (event.target === form || (event.target.getAttribute('action') === '/language' && !changed())) leaving = true;
  });

  // Back can bring the page back as it was left.
  window.addEventListener('pageshow', function () { leaving = false; });

  window.addEventListener('beforeunload', function (event) {
    if (leaving || (!changed() && (!form.hasAttribute('data-draft') || sent()))) return;
    event.preventDefault();
    event.returnValue = '';
  });
})();
