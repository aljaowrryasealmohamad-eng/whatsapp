(function () {
  'use strict';
  var bridge = window.AndroidBridge;
  var supported = !!bridge && typeof HTMLCanvasElement !== 'undefined' &&
    typeof HTMLCanvasElement.prototype.captureStream === 'function';
  if (!bridge) return;
  bridge.capabilities = { screenCapture: supported };
  if (window.__nativeScreenShareAdapterInstalled) return;
  window.__nativeScreenShareAdapterInstalled = true;

  var canvas = null, context = null, stream = null, track = null;
  var image = new Image(), started = false;

  function release() {
    if (stream) stream.getTracks().forEach(function (item) { item.stop(); });
    stream = null;
    track = null;
    started = false;
    if (canvas && canvas.parentNode) canvas.parentNode.removeChild(canvas);
    canvas = null;
    context = null;
  }

  function fail(message) {
    release();
    try { bridge.postMessage(JSON.stringify({ type: 'stopScreenShare' })); } catch (_) {}
    window.dispatchEvent(new CustomEvent('native-screen-share-failed', {
      detail: { message: String(message || 'تعذر إنشاء مسار فيديو الشاشة') }
    }));
  }

  window.__nativeScreenShareFrame = function (jpegBase64) {
    if (!supported || typeof jpegBase64 !== 'string' || !jpegBase64) return;
    if (!canvas) {
      canvas = document.createElement('canvas');
      canvas.width = 1280;
      canvas.height = 720;
      canvas.style.cssText = 'position:fixed;left:-10000px;top:0;width:1px;height:1px;opacity:0;pointer-events:none';
      document.documentElement.appendChild(canvas);
      context = canvas.getContext('2d', { alpha: false, desynchronized: true });
      if (!context) return fail('تعذر إنشاء Canvas لمشاركة الشاشة');
      try {
        stream = canvas.captureStream(15);
        track = stream.getVideoTracks()[0];
        if (!track || track.readyState !== 'live') return fail('مسار فيديو الشاشة غير حي');
      } catch (error) {
        return fail(error && error.message);
      }
    }
    image.onload = function () {
      if (!canvas || !context || !stream) return;
      context.fillStyle = '#000';
      context.fillRect(0, 0, canvas.width, canvas.height);
      var scale = Math.min(canvas.width / image.naturalWidth, canvas.height / image.naturalHeight);
      var drawWidth = image.naturalWidth * scale;
      var drawHeight = image.naturalHeight * scale;
      context.drawImage(image, (canvas.width - drawWidth) / 2, (canvas.height - drawHeight) / 2, drawWidth, drawHeight);
      if (!started && track && track.readyState === 'live') {
        started = true;
        window.dispatchEvent(new CustomEvent('native-screen-share-started', {
          detail: { stream: stream }
        }));
      }
    };
    image.onerror = function () { fail('تعذر فك إطار الشاشة'); };
    image.src = 'data:image/jpeg;base64,' + jpegBase64;
  };

  window.__nativeScreenShareStopped = function () {
    release();
    window.dispatchEvent(new CustomEvent('native-screen-share-stopped'));
  };
})();