import WebKit

/// Settings' avatar made small before the page sends it, as Android's AvatarImage: at most 512
/// pixels on its long side, so a camera photo isn't past the server's limit, as PNG when any pixel
/// is see-through and as JPEG otherwise, which has no alpha (#999). iOS hands the
/// picked file to the page itself, so this runs in it, ahead of the page's own listener, which
/// submits the form. An image the page can't decode goes as picked, for the server to judge.
@MainActor
enum AvatarScript {
    static let script = WKUserScript(source: source, injectionTime: .atDocumentStart, forMainFrameOnly: true)

    static let source = """
    (() => {
      let small = null;
      let latest = 0;
      document.addEventListener('change', (event) => {
        const input = event.target;
        if (!input.matches || !input.matches('#avatar-form input[type=file]')) return;
        const file = input.files[0];
        if (!file || file === small) return;
        event.stopImmediatePropagation();
        const pick = ++latest;
        const send = () => input.dispatchEvent(new Event('change', { bubbles: true }));
        createImageBitmap(file).then((image) => {
          const scale = Math.min(1, 512 / Math.max(image.width, image.height));
          const canvas = document.createElement('canvas');
          canvas.width = Math.max(1, Math.round(image.width * scale));
          canvas.height = Math.max(1, Math.round(image.height * scale));
          const context = canvas.getContext('2d');
          context.drawImage(image, 0, 0, canvas.width, canvas.height);
          const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data;
          let png = false;
          for (let i = 3; i < pixels.length && !png; i += 4) png = pixels[i] < 255;
          const type = png ? 'image/png' : 'image/jpeg';
          return new Promise((done) => canvas.toBlob((blob) => done({ blob, type, name: png ? 'avatar.png' : 'avatar.jpg' }), type, 0.9));
        }).then(({ blob, type, name }) => {
          if (!blob) throw new Error('not encoded');
          if (pick !== latest) return;
          const files = new DataTransfer();
          files.items.add(new File([blob], name, { type }));
          input.files = files.files;
        }).catch(() => {}).finally(() => {
          // Another photo was picked meanwhile: that one goes.
          if (pick !== latest) return;
          small = input.files[0];
          send();
        });
      }, true);
    })();
    """
}
