// TV D-pad input focus-vs-edit separation & native prompt helpers.
//
// On Android TV WebView, focusing an editable <input> or <textarea> pops up
// the IME inconsistently and swallows D-pad Up/Down/Left/Right keys, trapping
// remote users whenever they scroll past a search bar or form.
//
// Guarded text inputs stay readOnly while navigating so Up/Down/Left/Right
// glide over them cleanly. Pressing OK (Enter / DPAD_CENTER / click) opens
// MainActivity's native EditText prompt on Android TV (reliable IME, voice
// input, non-occluded card) or falls back to explicit WebView edit mode when
// no native bridge exists or when typing directly on a hardware keyboard.

const NON_TEXT_TYPES = new Set([
  'checkbox', 'radio', 'button', 'submit', 'reset', 'file', 'hidden', 'range', 'color', 'image',
]);

export const TV_GRID_SELECTORS = [
  '.poster-grid',
  '.episode-grid',
  '.category-tabs',
  '.filter-chips',
  '.sort-toggle',
  '.section-tabs',
  '.iptv-grid',
  '.iptv-import-tabs',
  '.iptv-geo-row',
  '.tvbox-grid',
  '.tvbox-chips',
  '.tvbox-filters',
  '.tvbox-episodes',
  '.tvbox-site-grid',
  '.tvbox-preset-grid',
  '.tvbox-search-form',
  '.tvbox-pan-manual',
  '.search-controls',
  '.search-suggestions-grid',
  '.search-history-list',
  '.iptv-search-bar',
  '.iptv-pool-add',
  '.iptv-rename-row',
  '.batch-range',
  '.tv-select-grid',
  '.iptv-line-actions',
  '.tv-detail-actions',
].join(',');

export function isTextInputControl(element) {
  if (!element || !element.tagName) return false;
  const tag = String(element.tagName).toUpperCase();
  if (tag === 'TEXTAREA') return true;
  if (tag !== 'INPUT') return false;
  const type = String(element.type || 'text').toLowerCase();
  return !NON_TEXT_TYPES.has(type);
}

export function isTvEditing(element) {
  return Boolean(element && element.getAttribute && element.getAttribute('data-tv-editing') === '1');
}

export function guardTextInput(element) {
  if (!isTextInputControl(element) || isTvEditing(element)) return false;
  if (element.getAttribute && element.getAttribute('data-tv-native-readonly') === '1') return false;
  if (!element.getAttribute?.('data-tv-guard') && element.readOnly) {
    element.setAttribute?.('data-tv-native-readonly', '1');
    return false;
  }
  element.readOnly = true;
  element.setAttribute?.('data-tv-guard', '1');
  return true;
}

export function guardAllTextInputs(root) {
  if (!root || !root.querySelectorAll) return;
  const nodes = root.querySelectorAll('input,textarea');
  for (let i = 0; i < nodes.length; i++) guardTextInput(nodes[i]);
}

export function enterTvEditMode(element, onKeyboard) {
  if (!isTextInputControl(element)) return false;
  if (element.disabled || element.getAttribute?.('data-tv-native-readonly') === '1') return false;
  element.readOnly = false;
  element.setAttribute?.('data-tv-editing', '1');
  element.focus?.();
  try {
    const len = typeof element.value === 'string' ? element.value.length : 0;
    if (typeof element.setSelectionRange === 'function') {
      element.setSelectionRange(len, len);
    }
  } catch { /* number/email/search inputs on older WebViews may reject setSelectionRange */ }
  onKeyboard?.('show');
  return true;
}

export function exitTvEditMode(element, onKeyboard) {
  if (!element || !isTextInputControl(element)) return false;
  const wasEditing = isTvEditing(element);
  element.readOnly = true;
  element.removeAttribute?.('data-tv-editing');
  element.setAttribute?.('data-tv-guard', '1');
  if (wasEditing) onKeyboard?.('hide');
  return wasEditing;
}

/** Normalize Android TV remote / WebView key variants; returns '' during IME composition. */
export function normalizeTvKey(event) {
  if (!event) return '';
  if (event.isComposing || event.keyCode === 229) return '';
  const key = String(event.key || '');
  if (event.keyCode === 23 || key === 'Accept' || key === 'Select') return 'Enter';
  if (key === 'GoBack' || key === 'BrowserBack') return 'Escape';
  return key;
}

/** True when a hardware/Bluetooth keyboard sends a direct typing key on a guarded input. */
export function isPrintableTypingKey(event) {
  if (!event || event.isComposing || event.keyCode === 229) return false;
  if (event.ctrlKey || event.metaKey || event.altKey) return false;
  const key = String(event.key || '');
  return key === 'Backspace' || (key.length === 1 && key !== ' ');
}

function cleanLabelText(raw) {
  return String(raw || '').replace(/\s+/g, ' ').trim();
}

function resolveLabelText(element) {
  if (!element) return '';
  const explicit = cleanLabelText(element.getAttribute?.('data-tv-title') || element.getAttribute?.('aria-label'));
  if (explicit) return explicit;
  const doc = element.ownerDocument;
  if (element.id && doc?.querySelector) {
    try {
      const escaped = typeof CSS !== 'undefined' && CSS.escape ? CSS.escape(element.id) : String(element.id).replace(/"/g, '\\"');
      const byFor = doc.querySelector(`label[for="${escaped}"]`);
      if (byFor) {
        const text = extractOwnLabelText(byFor);
        if (text) return text;
      }
    } catch { /* ignore invalid selector */ }
  }
  const wrapping = element.closest?.('label');
  if (wrapping) {
    const text = extractOwnLabelText(wrapping);
    if (text) return text;
  }
  const placeholder = cleanLabelText(element.placeholder)
    .replace(/^按确认键(?:输入|筛选)?\s*/, '')
    .trim();
  return placeholder || '输入内容';
}

function extractOwnLabelText(label) {
  if (!label) return '';
  if (label.childNodes && label.childNodes.length) {
    const parts = [];
    for (let i = 0; i < label.childNodes.length; i++) {
      const child = label.childNodes[i];
      if (child.nodeType === 3) {
        parts.push(child.textContent || '');
      } else if (child.nodeType === 1) {
        const tag = String(child.tagName || '').toUpperCase();
        if (tag !== 'INPUT' && tag !== 'TEXTAREA' && tag !== 'SELECT' && tag !== 'BUTTON') {
          parts.push(child.textContent || '');
        }
      }
    }
    const joined = cleanLabelText(parts.join(' '));
    if (joined) return joined;
  }
  return cleanLabelText(label.textContent);
}

/** Build native promptTextInput config from any HTML <input> or <textarea>. */
export function extractInputPromptConfig(element) {
  if (!isTextInputControl(element)) return null;
  const tag = String(element.tagName || '').toUpperCase();
  const rawType = String(element.type || 'text').toLowerCase();
  const inputType = tag === 'TEXTAREA'
    ? 'multiline'
    : (['search', 'url', 'password', 'number', 'email'].includes(rawType) ? rawType : 'text');
  const title = resolveLabelText(element).slice(0, 80);
  const rawPlaceholder = cleanLabelText(element.placeholder || '');
  const placeholder = rawPlaceholder.replace(/^按确认键(?:输入|筛选)?\s*/, '').trim() || rawPlaceholder;
  const value = typeof element.value === 'string' ? element.value : '';
  const maxLength = typeof element.maxLength === 'number' && element.maxLength > 0
    ? Math.min(65536, element.maxLength)
    : 0;

  let singleInputForm = false;
  const form = element.form || null;
  if (form && inputType !== 'multiline' && typeof form.querySelectorAll === 'function') {
    const formInputs = [...form.querySelectorAll('input:not(:disabled),textarea:not(:disabled)')]
      .filter(node => isTextInputControl(node) && (!node.getClientRects || node.getClientRects().length > 0));
    singleInputForm = formInputs.length === 1 && formInputs[0] === element;
  }

  const enterHint = String(element.getAttribute?.('enterkeyhint') || '').toLowerCase();
  const isSearchLike = inputType === 'search' || enterHint === 'search'
    || (singleInputForm && /(?:搜索|片名|剧名|频道)/.test(title + ' ' + rawPlaceholder));
  const shouldAutoSubmit = Boolean(form && inputType !== 'multiline' && (isSearchLike || singleInputForm));
  const submitLabel = isSearchLike ? '搜索' : '确定';

  return {
    title,
    value,
    placeholder: placeholder.slice(0, 160),
    inputType: isSearchLike && inputType === 'text' ? 'search' : inputType,
    maxLength,
    submitLabel,
    shouldAutoSubmit,
  };
}

/** Update a React-controlled <input> or <textarea> value and notify listeners reliably. */
export function applyInputValue(element, nextValue) {
  if (!isTextInputControl(element)) return false;
  const valueStr = String(nextValue ?? '');
  const restoreReadOnly = Boolean(element.readOnly && !isTvEditing(element));
  if (restoreReadOnly) element.readOnly = false;
  try {
    const isTextarea = String(element.tagName).toUpperCase() === 'TEXTAREA';
    const proto = isTextarea
      ? (typeof HTMLTextAreaElement !== 'undefined' ? HTMLTextAreaElement.prototype : null)
      : (typeof HTMLInputElement !== 'undefined' ? HTMLInputElement.prototype : null);
    const setter = proto ? Object.getOwnPropertyDescriptor(proto, 'value')?.set : null;
    if (setter) setter.call(element, valueStr);
    else element.value = valueStr;
    if (typeof Event === 'function' && typeof element.dispatchEvent === 'function') {
      element.dispatchEvent(new Event('input', { bubbles: true }));
      element.dispatchEvent(new Event('change', { bubbles: true }));
    }
  } finally {
    if (restoreReadOnly) element.readOnly = true;
  }
  return true;
}

/** Submit the owning <form> of an input element if present. */
export function submitParentForm(element) {
  const form = element?.form;
  if (!form) return false;
  const submitBtn = form.querySelector?.('button[type="submit"]:not(:disabled), input[type="submit"]:not(:disabled)');
  if (submitBtn) {
    submitBtn.click();
    return true;
  }
  if (typeof form.requestSubmit === 'function') {
    try { form.requestSubmit(); return true; } catch { /* fall through */ }
  }
  if (typeof Event === 'function' && typeof form.dispatchEvent === 'function') {
    form.dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));
    return true;
  }
  return false;
}

/**
 * Pure key decision for a focused text input on TV.
 *
 * Returns one of:
 * - 'enter_edit'      : Enter/OK on a guarded (non-editing) input -> enter edit mode / native prompt
 * - 'navigate'        : D-pad navigation away from input (exiting edit mode if needed)
 * - 'exit_edit'       : Escape/Back while editing -> leave edit mode, keep focus
 * - 'submit_and_exit' : Enter on an editing single-line input -> exit edit & submit form
 * - 'passthrough'     : Let the input handle text cursor / newline / typing normally
 */
export function decideTvInputKeyAction({
  tagName,
  type = 'text',
  key,
  isEditing = false,
  selectionStart = 0,
  selectionEnd = 0,
  valueLength = 0,
}) {
  const tag = String(tagName || '').toUpperCase();
  const isTextarea = tag === 'TEXTAREA';
  const isText = isTextarea || (tag === 'INPUT' && !NON_TEXT_TYPES.has(String(type || 'text').toLowerCase()));
  if (!isText) return 'passthrough';

  const isArrow = key === 'ArrowUp' || key === 'ArrowDown' || key === 'ArrowLeft' || key === 'ArrowRight';
  if (!isEditing) {
    if (key === 'Enter' || key === ' ') return 'enter_edit';
    if (isArrow) return 'navigate';
    return 'passthrough';
  }

  // Explicitly editing
  if (key === 'Escape') return 'exit_edit';
  if (!isTextarea) {
    if (key === 'ArrowUp' || key === 'ArrowDown') return 'navigate';
    if (key === 'Enter') return 'submit_and_exit';
    return 'passthrough';
  }

  // Multi-line textarea editing: allow internal navigation, escape cleanly at top/bottom edge
  if (key === 'ArrowUp' && selectionStart === 0 && selectionEnd === 0) return 'navigate';
  if (key === 'ArrowDown' && selectionStart >= valueLength && selectionEnd >= valueLength) return 'navigate';
  return 'passthrough';
}
