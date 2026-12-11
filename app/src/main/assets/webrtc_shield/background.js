// WebRTC Shield, AdBlock/Anti-Tracker, URL Stripper & Article Extractor

let config = {
  slow3g: false,
  slow3gDelay: 1200,
  blockWebRtc: true,
  antiFingerprinting: true,
  emulateScreen: true,
  emulatedResolution: '1920x1080',
  adBlockEnabled: true,
  stripTrackingParams: true
};

const BLOCKED_DOMAINS = [
  // Russian trackers & ad networks
  'mc.yandex.ru', 'mc.yandex.com', 'metrika.yandex.ru', 'an.yandex.ru',
  'ads.adfox.ru', 'direct.yandex.ru', 'top-fwz1.mail.ru', 'top.mail.ru',
  'ad.mail.ru', 'target.my.com', 'counter.yadro.ru', 'tns-counter.ru',
  'counter.rambler.ru', 'smi2.ru', 'lentainform.com', 'mgid.com',
  'ad.adriver.ru', 'content.adriver.ru', 'mc.webvisor.org',
  // Global trackers & ad networks
  'google-analytics.com', 'googletagmanager.com', 'googlesyndication.com',
  'doubleclick.net', 'googleadservices.com', 'adservice.google.com',
  'connect.facebook.net', 'pixel.facebook.com', 'analytics.tiktok.com',
  'bat.bing.com', 'scorecardresearch.com', 'quantserve.com',
  'hotjar.com', 'mixpanel.com', 'segment.io', 'amplitude.com',
  'sentry.io', 'chartbeat.com', 'taboola.com', 'outbrain.com',
  'criteo.com', 'pubmatic.com', 'rubiconproject.com', 'openx.net',
  'adnxs.com', 'amazon-adsystem.com', 'clarity.ms', 'newrelic.com'
];

const BLOCKED_PATH_PATTERNS = [
  'vk.com/rtrg',
  'facebook.com/tr',
  'yastatic.net/pcode',
  'rambler.ru/top100'
];

const TRACKING_PARAMS = new Set([
  'utm_source', 'utm_medium', 'utm_campaign', 'utm_term', 'utm_content',
  'utm_id', 'utm_cid', 'utm_reader', 'utm_name',
  'yclid', 'ysclid', 'ymclid', 'fbclid', 'gclid', 'dclid',
  'gbraid', 'wbraid', 'msclkid', 'mc_cid', 'mc_eid',
  'igshid', 'si', 'ref_src', 'ref_url', 'spm',
  '_hsenc', '_hsmi', 'vero_id', 'oly_enc_id', 'oly_anon_id',
  'rb_clickid', 'etext', 'ttclid', 'twclid', 'zanpid'
]);

function isTrackerOrAd(urlStr, requestType) {
  if (requestType === 'main_frame') return false;
  try {
    const parsed = new URL(urlStr);
    const host = parsed.hostname.toLowerCase();
    for (let i = 0; i < BLOCKED_DOMAINS.length; i++) {
      const domain = BLOCKED_DOMAINS[i];
      if (host === domain || host.endsWith('.' + domain)) {
        return true;
      }
    }
    const lowerUrl = urlStr.toLowerCase();
    for (let i = 0; i < BLOCKED_PATH_PATTERNS.length; i++) {
      if (lowerUrl.indexOf(BLOCKED_PATH_PATTERNS[i]) !== -1) {
        return true;
      }
    }
  } catch (e) {}
  return false;
}

function cleanTrackingUrl(urlStr) {
  if (!urlStr || urlStr.indexOf('?') === -1) return null;
  try {
    const parsed = new URL(urlStr);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null;
    let changed = false;
    const keys = Array.from(parsed.searchParams.keys());
    for (let i = 0; i < keys.length; i++) {
      const k = keys[i];
      const kl = k.toLowerCase();
      if (TRACKING_PARAMS.has(kl) || kl.startsWith('utm_')) {
        parsed.searchParams.delete(k);
        changed = true;
      }
    }
    if (!changed) return null;
    return parsed.toString();
  } catch (e) {
    return null;
  }
}

const EXTRACT_ARTICLE_JS = `
(function() {
  try {
    var titleEl = document.querySelector('article h1, main h1, h1');
    var title = (titleEl && titleEl.innerText) ? titleEl.innerText.trim() : (document.title || '');
    var container = document.querySelector('article, [role="main"], main, .article, .post-content, .article__body, .entry-content') || document.body;
    if (!container) {
      return { title: title, url: location.href, text: '' };
    }
    var clone = container.cloneNode(true);
    var removeSel = 'script, style, noscript, nav, footer, aside, iframe, form, button, .ad, .ads, .advertisement, .banner, .popup, .comments, .social, .share';
    var toRemove = clone.querySelectorAll(removeSel);
    for (var i = 0; i < toRemove.length; i++) {
      if (toRemove[i].parentNode) toRemove[i].parentNode.removeChild(toRemove[i]);
    }
    var blocks = clone.querySelectorAll('h1, h2, h3, h4, p, li, blockquote');
    var lines = [];
    for (var j = 0; j < blocks.length; j++) {
      var txt = (blocks[j].innerText || blocks[j].textContent || '').replace(/\\s+/g, ' ').trim();
      if (txt.length >= 2) {
        if (lines.length === 0 || lines[lines.length - 1] !== txt) {
          lines.push(txt);
        }
      }
    }
    var fullText = lines.join('\\n\\n');
    if (fullText.length < 100 && clone.innerText) {
      fullText = clone.innerText.replace(/\\n{3,}/g, '\\n\\n').trim();
    }
    return { title: title, url: location.href, text: fullText };
  } catch (err) {
    return { title: document.title || '', url: location.href, text: (document.body && document.body.innerText) ? document.body.innerText : '' };
  }
})();
`;

function handleExtractArticle() {
  if (typeof browser === 'undefined' || !browser.tabs) return;
  browser.tabs.query({ active: true }).then(function(tabs) {
    if (!tabs || tabs.length === 0) return;
    const tab = tabs[0];
    browser.tabs.executeScript(tab.id, { code: EXTRACT_ARTICLE_JS }).then(function(results) {
      const data = (results && results[0]) ? results[0] : { title: tab.title || '', url: tab.url || '', text: '' };
      if (nativePort) {
        nativePort.postMessage({
          type: 'articleExtracted',
          title: data.title || tab.title || '',
          url: data.url || tab.url || '',
          text: data.text || ''
        });
      }
    }).catch(function(err) {
      if (nativePort) {
        nativePort.postMessage({
          type: 'articleExtracted',
          title: tab.title || '',
          url: tab.url || '',
          text: ''
        });
      }
    });
  }).catch(function() {});
}

function applyConfig(data) {
  if (!data || typeof data !== 'object') return;
  if (typeof data.slow3g === 'boolean') config.slow3g = data.slow3g;
  if (typeof data.slow3gDelay === 'number') config.slow3gDelay = Math.max(0, data.slow3gDelay);

  if (typeof data.blockWebRtc === 'boolean') config.blockWebRtc = data.blockWebRtc;
  if (typeof data.antiFingerprinting === 'boolean') config.antiFingerprinting = data.antiFingerprinting;
  if (typeof data.emulateScreen === 'boolean') config.emulateScreen = data.emulateScreen;
  if (typeof data.emulatedResolution === 'string') config.emulatedResolution = data.emulatedResolution;
  if (typeof data.adBlockEnabled === 'boolean') config.adBlockEnabled = data.adBlockEnabled;
  if (typeof data.stripTrackingParams === 'boolean') config.stripTrackingParams = data.stripTrackingParams;

  try {
    if (typeof browser !== 'undefined' && browser.privacy && browser.privacy.network) {
      if (browser.privacy.network.peerConnectionEnabled) {
        browser.privacy.network.peerConnectionEnabled.set({ value: !config.blockWebRtc });
      }
    }
  } catch (e) {}

  try {
    if (typeof browser !== 'undefined' && browser.storage && browser.storage.local) {
      browser.storage.local.set({
        blockWebRtc: config.blockWebRtc,
        antiFingerprinting: config.antiFingerprinting,
        emulateScreen: config.emulateScreen,
        emulatedResolution: config.emulatedResolution,
        adBlockEnabled: config.adBlockEnabled,
        stripTrackingParams: config.stripTrackingParams
      });
    }
  } catch (e) {}
  console.log('Config updated:', config);
}

// Intercept network requests: AdBlock, URL tracker stripping, and optional slow3g simulation
if (typeof browser !== 'undefined' && browser.webRequest && browser.webRequest.onBeforeRequest) {
  browser.webRequest.onBeforeRequest.addListener(
    function(details) {
      if (!details || !details.url) return {};
      const url = details.url;
      if (url.startsWith('resource://') ||
          url.startsWith('moz-extension://') ||
          url.startsWith('about:') ||
          url.startsWith('data:') ||
          url.startsWith('blob:')) {
        return {};
      }

      if (config.adBlockEnabled && isTrackerOrAd(url, details.type)) {
        return { cancel: true };
      }

      if (config.stripTrackingParams && (details.type === 'main_frame' || details.type === 'sub_frame')) {
        const cleaned = cleanTrackingUrl(url);
        if (cleaned && cleaned !== url) {
          return { redirectUrl: cleaned };
        }
      }

      if (config.slow3g && config.slow3gDelay > 0) {
        return new Promise(function(resolve) {
          setTimeout(function() {
            resolve({});
          }, config.slow3gDelay);
        });
      }
      return {};
    },
    { urls: ['<all_urls>'] },
    ['blocking']
  );
}

// 1. Native Messaging (Direct Port communication with Kotlin GeckoRuntime)
let nativePort = null;

function connectNativePort() {
  if (typeof browser === 'undefined' || !browser.runtime || !browser.runtime.connectNative) {
    return;
  }
  try {
    nativePort = browser.runtime.connectNative('browser');
    nativePort.onMessage.addListener(function(msg) {
      if (msg && msg.action === 'extractArticle') {
        handleExtractArticle();
        return;
      }
      applyConfig(msg);
    });
    nativePort.onDisconnect.addListener(function() {
      nativePort = null;
      setTimeout(connectNativePort, 2000);
    });
    nativePort.postMessage({ type: 'getConfig' });
  } catch (e) {
    console.warn('connectNative error:', e);
    queryNativeConfig();
  }
}

function queryNativeConfig() {
  if (typeof browser === 'undefined' || !browser.runtime || !browser.runtime.sendNativeMessage) {
    return;
  }
  try {
    browser.runtime.sendNativeMessage('browser', { type: 'getConfig' })
      .then(function(resp) {
        applyConfig(resp);
      })
      .catch(function(err) {
        console.warn('sendNativeMessage error:', err);
      });
  } catch (e) {}
}

// 2. browser.runtime.sendMessage listener (from content scripts or extension callers)
if (typeof browser !== 'undefined' && browser.runtime && browser.runtime.onMessage) {
  browser.runtime.onMessage.addListener(function(msg, sender, sendResponse) {
    if (msg && typeof msg === 'object') {
      applyConfig(msg);
      if (typeof sendResponse === 'function') {
        sendResponse({ status: 'ok', config: config });
      }
    }
    return true;
  });
}

// 3. browser.storage.local sync if available
try {
  if (typeof browser !== 'undefined' && browser.storage && browser.storage.local) {
    browser.storage.local.get(['slow3g', 'slow3gDelay', 'adBlockEnabled', 'stripTrackingParams']).then(function(items) {
      if (items) applyConfig(items);
    });
    if (browser.storage.onChanged) {
      browser.storage.onChanged.addListener(function(changes, area) {
        if (area === 'local') {
          const updated = {};
          if (changes.slow3g) updated.slow3g = changes.slow3g.newValue;
          if (changes.slow3gDelay) updated.slow3gDelay = changes.slow3gDelay.newValue;
          if (changes.adBlockEnabled) updated.adBlockEnabled = changes.adBlockEnabled.newValue;
          if (changes.stripTrackingParams) updated.stripTrackingParams = changes.stripTrackingParams.newValue;
          applyConfig(updated);
        }
      });
    }
  }
} catch (e) {}

connectNativePort();
