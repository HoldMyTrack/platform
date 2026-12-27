// The About page's video (templates/pages/about.html): a preview image that links to YouTube.
// This script swaps it for YouTube's player on a press, so nothing loads from YouTube before
// one. Without it, and inside the apps, which leave out data-video, the link opens YouTube.
(function () {
  'use strict';

  document.querySelectorAll('[data-video]').forEach(function (link) {
    link.addEventListener('click', function (event) {
      // A press meant for a new tab or window follows the link.
      if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      event.preventDefault();
      var player = document.createElement('iframe');
      player.className = 'page-video__player';
      player.title = link.getAttribute('data-video-title');
      player.allow = 'autoplay; encrypted-media; fullscreen; picture-in-picture';
      player.src = 'https://www.youtube-nocookie.com/embed/' + link.getAttribute('data-video') + '?autoplay=1&rel=0';
      link.replaceWith(player);
      player.focus();
    });
  });
})();
