/**
 * patches/theme_sync/custom-theme-ui.js - mounts the "Custom Theme" selector
 * inside Settings -> Application (#agy-application-settings-anchor).
 * Runs inside the theme_sync IIFE scope (shares `doc`).
 */
function getCustomThemeUiCopy() {
  var lang = (typeof window !== 'undefined' && window.__AG_RESOLVED_LANG__) ? String(window.__AG_RESOLVED_LANG__).toLowerCase() : 'en';
  if (lang === 'th') {
    return {
      sectionTitle: 'ธีมกำหนดเอง',
      rowTitle: 'แพ็กธีม (Custom Theme)',
      rowDesc: 'โหลดธีม CSS และพื้นหลังวิดีโอจาก Documents/AGY-Themes/ (ปิด JS เป็นค่าเริ่มต้น)',
      offLabel: 'ค่าเริ่มต้น (ปิด)',
      offBadge: 'OFF',
      refreshTitle: 'รีเฟรชรายการธีม'
    };
  }
  return {
    sectionTitle: 'Custom Theme',
    rowTitle: 'Theme Pack',
    rowDesc: 'Loads CSS & video themes from Documents/AGY-Themes/ (scripts disabled by default).',
    offLabel: 'Default (Off)',
    offBadge: 'OFF',
    refreshTitle: 'Rescan themes folder'
  };
}

function readCustomThemesSafe() {
  try {
    if (window.Android && typeof window.Android.listCustomThemes === 'function') {
      var raw = window.Android.listCustomThemes();
      var parsed = JSON.parse(raw || '[]');
      return Array.isArray(parsed) ? parsed : [];
    }
  } catch (e) {}
  return [];
}

function readActiveCustomThemeSafe() {
  try {
    if (window.Android && typeof window.Android.getCustomTheme === 'function') {
      return String(window.Android.getCustomTheme() || '');
    }
  } catch (e) {}
  return '';
}

function renderCustomThemeSettingsSection() {
  if (!doc || !doc.body) return;
  var container = doc.getElementById('agy-application-settings-anchor');
  if (!container) return;

  var copy = getCustomThemeUiCopy();
  var sec = doc.getElementById('agy-settings-custom-theme-section');
  if (!sec) {
    sec = doc.createElement('div');
    sec.id = 'agy-settings-custom-theme-section';
    sec.className = 'space-y-2';

    var hdrWrap = doc.createElement('div');
    hdrWrap.className = 'flex flex-col gap-1';
    var h3 = doc.createElement('h3');
    h3.id = 'agy-settings-custom-theme-h3';
    h3.className = 'm-0 font-medium';
    hdrWrap.appendChild(h3);

    var card = doc.createElement('div');
    card.className = 'agy-card bg-transparent rounded-xl border border-border overflow-hidden';

    var row = doc.createElement('div');
    row.className = 'py-2.5 px-3 w-full bg-transparent flex flex-wrap justify-between gap-3 items-center';

    var left = doc.createElement('div');
    left.className = 'flex-1 min-w-[190px] flex flex-col gap-0.5';

    var titleLine = doc.createElement('div');
    titleLine.className = 'flex items-center gap-1.5 flex-wrap';

    var labelSpan = doc.createElement('span');
    labelSpan.id = 'agy-settings-custom-theme-title';

    var badgeSpan = doc.createElement('span');
    badgeSpan.id = 'agy-settings-custom-theme-badge';
    badgeSpan.setAttribute('data-no-i18n', '1');
    badgeSpan.className = 'text-[10px] font-semibold leading-none bg-secondary text-secondary-foreground px-1.5 py-0.5 rounded-full select-none border border-border uppercase';

    titleLine.appendChild(labelSpan);
    titleLine.appendChild(badgeSpan);

    var descSpan = doc.createElement('span');
    descSpan.id = 'agy-settings-custom-theme-desc';
    descSpan.className = 'text-sm text-muted-foreground';

    left.appendChild(titleLine);
    left.appendChild(descSpan);

    var right = doc.createElement('div');
    right.className = 'shrink-0 flex items-center gap-1.5';

    var sel = doc.createElement('select');
    sel.id = 'agy-settings-custom-theme-select';
    sel.setAttribute('data-testid', 'agy-settings-custom-theme-select');
    sel.setAttribute('data-no-i18n', '1');
    sel.className = 'px-3 py-1.5 rounded-lg text-xs font-medium bg-secondary text-secondary-foreground border border-border cursor-pointer outline-none';
    sel.style.cssText = 'min-width:152px;max-width:210px;';

    var refreshBtn = doc.createElement('button');
    refreshBtn.id = 'agy-settings-custom-theme-refresh';
    refreshBtn.type = 'button';
    refreshBtn.setAttribute('data-no-i18n', '1');
    refreshBtn.className = 'px-2 py-1.5 rounded-lg text-xs font-medium bg-secondary text-secondary-foreground border border-border cursor-pointer';
    refreshBtn.textContent = '↻';

    sel.addEventListener('change', function () {
      var chosen = sel.value || '';
      try {
        if (window.Android && typeof window.Android.setCustomTheme === 'function') {
          window.Android.setCustomTheme(chosen);
        }
      } catch (e) {}
      renderCustomThemeSettingsSection();
    });

    refreshBtn.addEventListener('click', function () {
      renderCustomThemeSettingsSection();
    });

    right.appendChild(sel);
    right.appendChild(refreshBtn);
    row.appendChild(left);
    row.appendChild(right);
    card.appendChild(row);
    sec.appendChild(hdrWrap);
    sec.appendChild(card);

    var langSec = doc.getElementById('agy-settings-language-section');
    if (langSec && langSec.parentElement === container) {
      container.insertBefore(sec, langSec.nextSibling);
    } else {
      container.appendChild(sec);
    }
  }

  var h3El = doc.getElementById('agy-settings-custom-theme-h3');
  var titleEl = doc.getElementById('agy-settings-custom-theme-title');
  var descEl = doc.getElementById('agy-settings-custom-theme-desc');
  var badgeEl = doc.getElementById('agy-settings-custom-theme-badge');
  var selEl = doc.getElementById('agy-settings-custom-theme-select');
  var refreshEl = doc.getElementById('agy-settings-custom-theme-refresh');

  if (h3El) h3El.textContent = copy.sectionTitle;
  if (titleEl) titleEl.textContent = copy.rowTitle;
  if (descEl) descEl.textContent = copy.rowDesc;
  if (refreshEl) refreshEl.title = copy.refreshTitle;

  var themes = readCustomThemesSafe();
  var activeId = readActiveCustomThemeSafe();

  if (selEl) {
    while (selEl.firstChild) {
      selEl.removeChild(selEl.firstChild);
    }
    var offOpt = doc.createElement('option');
    offOpt.value = '';
    offOpt.textContent = copy.offLabel;
    selEl.appendChild(offOpt);

    var foundActive = false;
    for (var i = 0; i < themes.length; i++) {
      var item = themes[i];
      if (!item || !item.id) continue;
      var opt = doc.createElement('option');
      opt.value = item.id;
      var label = item.name || item.id;
      if (item.hasVideo) label += ' [Video]';
      if (item.hasMascot) label += ' [Mascot]';
      if (item.allowScript) label += ' [JS]';
      opt.textContent = label;
      selEl.appendChild(opt);
      if (item.id === activeId) {
        foundActive = true;
      }
    }
    selEl.value = foundActive ? activeId : '';
  }

  if (badgeEl) {
    badgeEl.textContent = activeId ? activeId : copy.offBadge;
  }
}

function bootCustomThemeSettingsUi() {
  if (!doc) return;
  if (!doc.body) {
    doc.addEventListener('DOMContentLoaded', bootCustomThemeSettingsUi, { once: true });
    return;
  }
  renderCustomThemeSettingsSection();
  if (window.MutationObserver) {
    var watcher = new MutationObserver(function () {
      if (doc.getElementById('agy-application-settings-anchor')
          && !doc.getElementById('agy-settings-custom-theme-section')) {
        renderCustomThemeSettingsSection();
      }
    });
    watcher.observe(doc.body, { childList: true, subtree: true });
  }
  try {
    window.addEventListener('agy:lang-changed', renderCustomThemeSettingsSection);
  } catch (e) {}
}

bootCustomThemeSettingsUi();
